package com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.framegraph;

import com.ionhex975.vulkanpostfx.VulkanPostFX;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.RenderSystem;
import org.joml.Vector4f;

import java.util.function.BooleanSupplier;

/**
 * Session-scoped reusable native render target resources (NR-3.0 → NR-3.2).
 *
 * One instance is owned by exactly one VpfxActiveEffectSession and owns ALL session GPU
 * targets:
 * - transient resources (scene_color snapshot, graph transients, diagnostic transient)
 *   in a {@link VpfxNativeTargetSlotCache};
 * - persistent / history / ping-pong resources in an instance
 *   {@link VpfxNativePersistentTargetStore} — there is no global store, so two sessions
 *   sharing a runtime namespace are fully isolated and an old session's delayed
 *   release/dispose can never destroy a newer session's targets.
 *
 * Lifecycle:
 * - {@link #release(String)} frees all GPU resources but keeps the session usable
 *   (effect re-enabled, world re-entered, per-session native fallback);
 * - {@link #dispose(String)} is terminal (pack switch, client shutdown). A disposed
 *   resource session hands out nothing; the native executor must fail the frame into the
 *   session's PostChain fallback and never silently allocate per-frame targets.
 *
 * The runtime namespace recorded here comes from the owning VpfxActiveEffectSession,
 * which is the source of truth (the executor cross-checks RuntimeZipPackState).
 *
 * Thread ownership (NR-3.4): this is the seam where pure-Java decision logic ({@link
 * VpfxNativeTargetSlotCache}, {@link VpfxNativePersistentTargetStore} — deliberately
 * Minecraft/GPU-agnostic so they're unit-testable without a render thread) meets actual GPU
 * calls (TextureTarget construction/destruction, CommandEncoder clears). VPFX's single
 * client/render thread contract requires every GPU-touching entry point here (the acquire
 * methods, release, dispose) to run on that one thread; {@code threadCheck} enforces it and
 * fails loudly instead of silently creating/destroying a GPU resource off-thread. Injectable
 * (not a hardcoded {@code RenderSystem.isOnRenderThread()} call) so thread-ownership policy
 * itself is testable without a real render thread — see VpfxThreadOwnershipSmokeTest.
 */
public final class VpfxNativeTargetResourceSession {
    private static final GpuFormat COLOR_FORMAT = GpuFormat.RGBA8_UNORM;
    private static final String SCENE_COLOR_KEY = "minecraft:scene_color";
    private static final String DIAGNOSTIC_TRANSIENT_KEY = "vulkanpostfx:diagnostic_transient";

    private final String sessionLabel;
    private final String runtimeNamespace;
    private final VpfxNativeTargetSlotCache<RenderTarget> cache;
    private final VpfxNativePersistentTargetStore<RenderTarget> persistentStore;
    private final BooleanSupplier threadCheck;

    private volatile int lastFramebufferWidth;
    private volatile int lastFramebufferHeight;
    private volatile int lastFrameBorrowedPhysicalResourceCount;
    private volatile int lastFrameDistinctExternalTextureInputCount;
    private volatile boolean disposed;
    private volatile String lastReleaseReason = "none";

    public VpfxNativeTargetResourceSession(String sessionLabel, String runtimeNamespace) {
        this(
                sessionLabel,
                runtimeNamespace,
                descriptor -> new TextureTarget(
                        "VPFX session target " + descriptor.logicalTargetId(),
                        descriptor.width(),
                        descriptor.height(),
                        descriptor.useDepth(),
                        descriptor.format()
                ),
                (targetId, target) -> target.destroyBuffers(),
                VpfxNativeTargetResourceSession::initializeOnGpu,
                RenderSystem::isOnRenderThread
        );
    }

    /**
     * Full-injection constructor without an explicit thread policy: the thread check always
     * passes. Used by lifecycle/ownership tests that exercise resource create/reuse/destroy
     * rules and don't care about threading. Production always goes through the 2-arg
     * constructor above, which wires the real render-thread check.
     */
    public VpfxNativeTargetResourceSession(
            String sessionLabel,
            String runtimeNamespace,
            VpfxNativeResourceFactory<RenderTarget> factory,
            VpfxNativeResourceDestroyer<RenderTarget> destroyer,
            VpfxNativePersistentTargetStore.Initializer<RenderTarget> initializer
    ) {
        this(sessionLabel, runtimeNamespace, factory, destroyer, initializer, () -> true);
    }

    /**
     * Full-injection constructor with an explicit thread-ownership policy (NR-3.4). Tests can
     * inject a fake {@code threadCheck} to exercise both outcomes (allowed / rejected)
     * without a real render thread, calling the exact same {@link #requireOwnerThread} used
     * in production.
     */
    public VpfxNativeTargetResourceSession(
            String sessionLabel,
            String runtimeNamespace,
            VpfxNativeResourceFactory<RenderTarget> factory,
            VpfxNativeResourceDestroyer<RenderTarget> destroyer,
            VpfxNativePersistentTargetStore.Initializer<RenderTarget> initializer,
            BooleanSupplier threadCheck
    ) {
        this.sessionLabel = sessionLabel == null || sessionLabel.isBlank() ? "unknown" : sessionLabel;
        this.runtimeNamespace = runtimeNamespace == null ? "" : runtimeNamespace;
        this.threadCheck = threadCheck == null ? () -> true : threadCheck;

        // Thread-checked wrappers for CREATION only. Destruction is guarded separately at
        // the outer release()/dispose() methods (see below) rather than by wrapping
        // `destroyer`: VpfxNativeTargetSlotCache/VpfxNativePersistentTargetStore treat any
        // destroyer exception as a tolerated "destroy failure" (logged, cleanup continues) —
        // the right behavior for a real GPU exception on one resource, but wrong for a
        // thread-ownership violation, which must stop and surface clearly rather than be
        // absorbed as "one of the resources failed to clean up, moving on".
        VpfxNativeResourceFactory<RenderTarget> loggingFactory = descriptor -> {
            requireOwnerThread("create:" + descriptor.logicalTargetId());
            RenderTarget target = factory.create(descriptor);
            VulkanPostFX.LOGGER.info(
                    "[{}] VPFX NR-3.2: created session native target: session={}, {}",
                    VulkanPostFX.MOD_ID,
                    this.sessionLabel,
                    descriptor.shortDescribe()
            );
            return target;
        };
        VpfxNativePersistentTargetStore.Initializer<RenderTarget> threadCheckedInitializer = (target, useDepth, initColor) -> {
            requireOwnerThread("initializePersistent");
            initializer.initialize(target, useDepth, initColor);
        };
        VpfxNativeTargetSlotCache.DestroyFailureHandler destroyFailureHandler =
                (label, targetId, reason, exception) -> VulkanPostFX.LOGGER.warn(
                        "[{}] VPFX NR-3.2: failed to destroy session native target (continuing cleanup): session={}, targetId={}, reason={}",
                        VulkanPostFX.MOD_ID,
                        label,
                        targetId,
                        reason,
                        exception
                );

        this.cache = new VpfxNativeTargetSlotCache<>(
                this.sessionLabel,
                loggingFactory,
                destroyer,
                destroyFailureHandler,
                (label, descriptor, exception) -> VulkanPostFX.LOGGER.warn(
                        "[{}] VPFX NR-3.2: session native target creation failed: session={}, descriptor={}, exception={}: {}",
                        VulkanPostFX.MOD_ID,
                        label,
                        descriptor.shortDescribe(),
                        exception.getClass().getName(),
                        exception.getMessage(),
                        exception
                )
        );
        this.persistentStore = new VpfxNativePersistentTargetStore<>(
                this.sessionLabel,
                loggingFactory,
                destroyer,
                threadCheckedInitializer,
                (label, targetId, reason, exception) -> VulkanPostFX.LOGGER.warn(
                        "[{}] VPFX NR-3.2: failed to destroy persistent session target (continuing cleanup): session={}, targetId={}, reason={}",
                        VulkanPostFX.MOD_ID,
                        label,
                        targetId,
                        reason,
                        exception
                )
        );
    }

    /**
     * Deterministic GPU initialization of persistent buffers. Real API (verified against
     * the 26.2 jar): CommandEncoder.clearColorTexture(GpuTexture, Vector4fc) and
     * CommandEncoder.clearDepthTexture(GpuTexture, double).
     */
    private static void initializeOnGpu(RenderTarget target, boolean useDepth, float[] initColor) {
        float[] color = VpfxNativeClearPolicy.persistentInitColor(initColor);
        CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
        if (target.getColorTexture() != null) {
            encoder.clearColorTexture(
                    target.getColorTexture(),
                    new Vector4f(color[0], color[1], color[2], color.length > 3 ? color[3] : 1.0F)
            );
        }
        if (useDepth && target.getDepthTexture() != null) {
            encoder.clearDepthTexture(target.getDepthTexture(), VpfxNativeClearPolicy.DEPTH_CLEAR_VALUE);
        }
    }

    public String runtimeNamespace() {
        return runtimeNamespace;
    }

    /**
     * Fails loudly instead of letting a GPU create/destroy call run on the wrong thread.
     * Guards two things, both narrowly: (1) real creation, called from inside the
     * factory/initializer wrappers built in the constructor, never on a cache hit; (2) real
     * destruction, called explicitly from release()/dispose() but only when
     * {@link #hasAnyActiveResources()} — an idle release()/dispose() (nothing to destroy)
     * never requires the render thread. {@code threadCheck} is injectable precisely so this
     * policy is testable without
     * a real render thread (see VpfxThreadOwnershipSmokeTest); production always wires
     * {@code RenderSystem::isOnRenderThread}.
     */
    private void requireOwnerThread(String operation) {
        if (!threadCheck.getAsBoolean()) {
            throw new IllegalStateException(
                    "VPFX session GPU resource operation '" + operation
                            + "' must run on the render thread: session=" + sessionLabel);
        }
    }

    public RenderTarget acquireSceneColorSnapshot(int width, int height) {
        if (width <= 0 || height <= 0) {
            return null;
        }
        lastFramebufferWidth = width;
        lastFramebufferHeight = height;
        return cache.acquire(new VpfxNativeTargetDescriptor(
                SCENE_COLOR_KEY, width, height, COLOR_FORMAT, false,
                VpfxNativeTargetDescriptor.Kind.SCENE_COLOR_SNAPSHOT));
    }

    public RenderTarget acquireOwnedTarget(String targetId, int width, int height, boolean useDepth) {
        if (targetId == null || targetId.isBlank() || width <= 0 || height <= 0) {
            return null;
        }
        return cache.acquire(new VpfxNativeTargetDescriptor(
                targetId, width, height, COLOR_FORMAT, useDepth,
                VpfxNativeTargetDescriptor.Kind.TRANSIENT));
    }

    public RenderTarget acquireDiagnosticTransient(int width, int height) {
        if (width <= 0 || height <= 0) {
            return null;
        }
        return cache.acquire(new VpfxNativeTargetDescriptor(
                DIAGNOSTIC_TRANSIENT_KEY, width, height, COLOR_FORMAT, false,
                VpfxNativeTargetDescriptor.Kind.DIAGNOSTIC_TRANSIENT));
    }

    /**
     * Acquires the frame binding for a session-owned persistent/history/ping-pong target.
     * Creation failure propagates (old buffers stay valid); a disposed session throws.
     */
    public VpfxNativePersistentTargetStore.Binding<RenderTarget> acquirePersistent(
            String targetId,
            int width,
            int height,
            boolean useDepth,
            boolean history,
            boolean pingPong,
            float[] declaredClearColor
    ) throws Exception {
        if (disposed) {
            throw new IllegalStateException(
                    "session target resources are disposed; refusing persistent target acquire: " + targetId);
        }
        return persistentStore.acquire(
                targetId,
                width,
                height,
                useDepth,
                COLOR_FORMAT,
                history,
                pingPong,
                VpfxNativeClearPolicy.persistentInitColor(declaredClearColor)
        );
    }

    /**
     * Reported by the frame executor. {@code physicalResourceCount} is a true physical GPU
     * resource count (main framebuffer, captured scene/shadow depth — each is exactly one
     * external resource). {@code distinctExternalTextureInputCount} is the number of
     * distinct external runtime texture logical names bound this frame — it is NOT
     * deduplicated by real GPU identity, so it must never be reported as a physical resource
     * count (two logical names could in principle alias the same GPU texture).
     */
    public void setLastFrameBorrowedCounts(int physicalResourceCount, int distinctExternalTextureInputCount) {
        lastFrameBorrowedPhysicalResourceCount = Math.max(0, physicalResourceCount);
        lastFrameDistinctExternalTextureInputCount = Math.max(0, distinctExternalTextureInputCount);
    }

    /** Diagnostic detail of the most recent transient creation failure ("none" initially). */
    public String lastCreateFailureDescription() {
        return cache.lastCreateFailureDescription();
    }

    /** True if any owned GPU resource actually exists and would need destroying. */
    private boolean hasAnyActiveResources() {
        return cache.activeOwnedTargetCount() > 0 || persistentStore.activePhysicalResourceCount() > 0;
    }

    /**
     * Frees all owned GPU resources (transient AND persistent) but keeps this resource
     * session usable; targets rebuild lazily on the next native frame.
     */
    public void release(String reason) {
        // Checked here (not by wrapping the destroyer) so a real destroy call is never
        // silently skipped-and-logged as a tolerated per-resource failure; only gated on
        // "there is actually something to destroy" so an idle release() never requires the
        // render thread.
        if (hasAnyActiveResources()) {
            requireOwnerThread("release");
        }
        String effective = reason == null || reason.isBlank() ? "unspecified" : reason;
        int destroyed = cache.releaseAll(effective) + persistentStore.clear(effective);
        lastFrameBorrowedPhysicalResourceCount = 0;
        lastFrameDistinctExternalTextureInputCount = 0;
        lastReleaseReason = effective;
        if (destroyed > 0) {
            VulkanPostFX.LOGGER.info(
                    "[{}] VPFX NR-3.2: released session native targets (reusable session kept): session={}, destroyedPhysicalTargets={}, reason={}",
                    VulkanPostFX.MOD_ID,
                    sessionLabel,
                    destroyed,
                    effective
            );
        }
    }

    /** Terminal dispose for session end (pack switch, client shutdown). Idempotent. */
    public void dispose(String reason) {
        if (!disposed && hasAnyActiveResources()) {
            requireOwnerThread("dispose");
        }
        String effective = reason == null || reason.isBlank() ? "unspecified" : reason;
        int destroyedTransient = cache.dispose(effective);
        if (destroyedTransient < 0) {
            return; // already disposed; repeated dispose is a no-op
        }
        disposed = true;
        int destroyed = destroyedTransient + persistentStore.clear(effective);
        lastFrameBorrowedPhysicalResourceCount = 0;
        lastFrameDistinctExternalTextureInputCount = 0;
        VulkanPostFX.LOGGER.info(
                "[{}] VPFX NR-3.2: disposed session native targets: session={}, destroyedPhysicalTargets={}, resourceGeneration={}, reason={}",
                VulkanPostFX.MOD_ID,
                sessionLabel,
                destroyed,
                resourceGeneration(),
                effective
        );
    }

    public boolean disposed() {
        return disposed;
    }

    public String lastReleaseReason() {
        return lastReleaseReason;
    }

    /**
     * Aggregated generation over transient cache and persistent store; increments on any
     * change of the active GPU resource set (allocation, recreation, release, dispose).
     */
    public int resourceGeneration() {
        return cache.resourceGeneration() + persistentStore.resourceGeneration();
    }

    public VpfxNativeTargetResourceStats stats() {
        return new VpfxNativeTargetResourceStats(
                cache.allocationCount() + persistentStore.allocationCount(),
                cache.reuseCount() + persistentStore.reuseCount(),
                cache.recreateCount() + persistentStore.recreateCount(),
                cache.destroyAttemptCount() + persistentStore.destroyAttemptCount(),
                cache.destroySuccessCount() + persistentStore.destroySuccessCount(),
                cache.destroyFailureCount() + persistentStore.destroyFailureCount(),
                cache.createFailureCount() + persistentStore.createFailureCount(),
                cache.activeOwnedTargetCount() + persistentStore.activePhysicalResourceCount(),
                lastFrameBorrowedPhysicalResourceCount,
                lastFrameDistinctExternalTextureInputCount,
                lastFramebufferWidth,
                lastFramebufferHeight,
                resourceGeneration(),
                disposed
        );
    }

    public String describe() {
        return "targetResources{" + stats().summary() + '}';
    }
}
