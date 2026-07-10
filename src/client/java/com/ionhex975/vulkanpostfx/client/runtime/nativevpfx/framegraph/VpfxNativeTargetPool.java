package com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.framegraph;

import com.ionhex975.vulkanpostfx.VulkanPostFX;
import com.ionhex975.vulkanpostfx.client.depth.VpfxSceneDepthProvider;
import com.ionhex975.vulkanpostfx.client.depth.VpfxSceneDepthState;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.VpfxTargetDefinition;
import com.ionhex975.vulkanpostfx.client.postfx.SceneDepthCaptureTargets;
import com.ionhex975.vulkanpostfx.client.shadow.ShadowRenderTargetsLite;
import com.ionhex975.vulkanpostfx.client.shadow.VpfxShadowDepthProvider;
import com.ionhex975.vulkanpostfx.client.shadow.VpfxShadowDepthState;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Per-frame native VPFX target pool (NR-3.2: session-only).
 *
 * The pool is a per-frame VIEW over resources whose GPU ownership lives elsewhere:
 * - VPFX session-owned (created/destroyed by VpfxNativeTargetResourceSession):
 *   scene_color snapshot, transient graph targets, diagnostic transient, and
 *   persistent/history/ping-pong buffers (via the session's persistent store);
 * - external borrowed (owned by Minecraft or other VPFX modules): minecraft:main,
 *   captured scene depth, shadow depth, external runtime textures.
 * Frame wrappers never own GPU memory; close() only drops references. Whether a wrapper
 * is closed never determines GPU ownership.
 *
 * A session-less framegraph pool is rejected: the native framegraph only runs inside an
 * active session. The legacy diagnostic path (VpfxNativeTransientTargetDryRun) is fully
 * separate and does not use this pool.
 *
 * Native clear/load policy lives in {@link VpfxNativeClearPolicy}; the executor asks
 * {@link #beginWrite(String)} before each pass:
 * - transient first write per frame: clear (declared clear_color or transparent-black
 *   default; depth 1.0 when useDepth) — later writes load;
 * - persistent/history and minecraft:main: always load;
 * - persistent initialization happens at (re)creation inside the session store.
 */
public final class VpfxNativeTargetPool implements AutoCloseable {
    private static boolean firstSceneDepthAliasLogged;
    private static boolean firstShadowDepthInputLogged;

    private enum WriteKind {
        MAIN,
        TRANSIENT,
        PERSISTENT
    }

    private record WritePolicy(WriteKind kind, float[] declaredClearColor, boolean useDepth) {
    }

    private final RenderTarget mainTarget;
    private final int mainWidth;
    private final int mainHeight;
    private final String runtimeNamespace;
    private final VpfxNativeTargetResourceSession sessionResources;
    private final Map<String, VpfxNativeFrameTarget> targets = new LinkedHashMap<>();
    private final List<VpfxNativePersistentTargetStore.Binding<RenderTarget>> persistentBindings = new ArrayList<>();
    private final Map<String, WritePolicy> writePolicies = new LinkedHashMap<>();
    private final Set<String> writtenThisFrame = new LinkedHashSet<>();
    private int borrowedPhysicalResourceCount;
    private boolean committed;

    private VpfxNativeTargetPool(RenderTarget mainTarget, VpfxNativeTargetResourceSession sessionResources) {
        this.mainTarget = mainTarget;
        this.mainWidth = mainTarget.width;
        this.mainHeight = mainTarget.height;
        this.sessionResources = sessionResources;
        // Runtime namespace source of truth is the owning VpfxActiveEffectSession (already
        // cross-checked against RuntimeZipPackState by the executor before pool creation).
        this.runtimeNamespace = sessionResources.runtimeNamespace();
        targets.put("minecraft:main", new VpfxNativeFrameTarget("minecraft:main", mainTarget, true, null));
        writePolicies.put("minecraft:main", new WritePolicy(WriteKind.MAIN, null, false));
        borrowedPhysicalResourceCount++;
    }

    public static VpfxNativeTargetPool create(
            RenderTarget mainTarget,
            Map<String, VpfxTargetDefinition> declaredTargets,
            VpfxNativeTargetResourceSession sessionResources
    ) {
        if (sessionResources == null) {
            throw new IllegalStateException(
                    "native framegraph requires session-scoped target resources; session-less execution is not supported");
        }
        if (sessionResources.disposed()) {
            // NR-3.1: a disposed resource session must never silently fall back to
            // per-frame allocation; the executor turns this into a native failure.
            throw new IllegalStateException(
                    "session target resources are disposed; refusing per-frame native target allocation");
        }

        VpfxNativeTargetPool pool = new VpfxNativeTargetPool(mainTarget, sessionResources);
        try {
            pool.createSceneColorSnapshot();
            pool.registerSceneDepthInputIfReady();
            pool.registerShadowDepthInputIfReady();
            pool.createDeclaredTargets(declaredTargets);
            return pool;
        } catch (Throwable t) {
            // Mid-construction rollback: frame wrappers are dropped here; session-owned
            // GPU resources stay with the session (cleaned by its release/dispose), and
            // borrowed resources are never ours to destroy.
            pool.close();
            throw t;
        }
    }

    /** External physical resources referenced this frame (main, scene depth, shadow depth). */
    public int borrowedPhysicalResourceCount() {
        return borrowedPhysicalResourceCount;
    }

    /**
     * Clear/load decision for the next render pass writing {@code targetId}; also marks
     * the target as written for same-frame load semantics.
     */
    public VpfxNativeClearPolicy.RenderPassClear beginWrite(String targetId) {
        WritePolicy policy = writePolicies.get(targetId);
        if (policy == null) {
            return VpfxNativeClearPolicy.RenderPassClear.LOAD;
        }
        boolean firstWrite = writtenThisFrame.add(targetId);
        return switch (policy.kind()) {
            case MAIN -> VpfxNativeClearPolicy.mainWrite();
            case PERSISTENT -> VpfxNativeClearPolicy.persistentWrite();
            case TRANSIENT -> firstWrite
                    ? VpfxNativeClearPolicy.transientFirstWrite(policy.declaredClearColor(), policy.useDepth())
                    : VpfxNativeClearPolicy.transientSubsequentWrite();
        };
    }

    public VpfxNativeFrameTarget resolve(String targetId) {
        if (targetId == null || targetId.isBlank()) {
            return null;
        }
        return targets.get(targetId);
    }

    public VpfxNativeFrameTarget resolveInput(String targetId) {
        return resolveInput(targetId, false);
    }

    public VpfxNativeFrameTarget resolveInput(String targetId, boolean depthInput) {
        if (targetId == null || targetId.isBlank()) {
            return null;
        }

        if (depthInput) {
            if (isSceneDepthTarget(targetId)) {
                return targets.get("vulkanpostfx:scene_depth");
            }

            if (isShadowDepthTarget(targetId)) {
                return targets.get("vulkanpostfx:shadow_depth");
            }

            if ("minecraft:main".equals(targetId) || "minecraft:scene_color".equals(targetId)) {
                VpfxNativeFrameTarget capturedSceneDepth = targets.get("vulkanpostfx:scene_depth");
                if (capturedSceneDepth != null && capturedSceneDepth.depthView() != null) {
                    return capturedSceneDepth;
                }
                return targets.get("minecraft:main");
            }

            return targets.get(targetId);
        }

        if ("minecraft:main".equals(targetId) || "minecraft:scene_color".equals(targetId)) {
            return targets.get("minecraft:scene_color");
        }

        if (isSceneDepthTarget(targetId)) {
            return targets.get("vulkanpostfx:scene_depth");
        }

        if (isShadowDepthTarget(targetId)) {
            return targets.get("vulkanpostfx:shadow_depth");
        }

        return targets.get(targetId);
    }

    public VpfxNativeFrameTarget resolveOutput(String targetId) {
        VpfxNativeFrameTarget target = resolve(targetId);
        if (target == null || !target.outputCapable()) {
            return null;
        }
        return target;
    }

    public int targetCount() {
        return targets.size();
    }

    public void commitFrame() {
        if (committed) {
            return;
        }
        committed = true;
        commitWrittenBindings(persistentBindings, writtenThisFrame);
    }

    /**
     * Commit gating for persistent/history/ping-pong bindings: only a binding whose target
     * was actually written this frame may advance (swap + historyValid=true). An untouched
     * binding must keep its writeIndex/readIndex/historyValid exactly as they were.
     *
     * Extracted as its own method (rather than inlined in {@link #commitFrame()}) so the
     * production decision can be exercised directly from tests without needing a
     * GPU-backed {@link VpfxNativeTargetPool} instance; {@link #commitFrame()} is the only
     * production caller.
     */
    public static <R> void commitWrittenBindings(
            List<VpfxNativePersistentTargetStore.Binding<R>> persistentBindings,
            Set<String> writtenThisFrame
    ) {
        for (VpfxNativePersistentTargetStore.Binding<R> binding : persistentBindings) {
            if (writtenThisFrame.contains(binding.targetId())) {
                binding.commit();
            }
        }
    }

    private void createSceneColorSnapshot() {
        RenderTarget snapshot = sessionResources.acquireSceneColorSnapshot(mainWidth, mainHeight);
        if (snapshot == null) {
            // NR-3.1: no silent per-frame fallback in session-scoped mode; fail the frame
            // so the session enters its PostChain fallback. Include the real cause.
            throw new IllegalStateException(
                    "session-scoped scene_color snapshot unavailable: "
                            + sessionResources.lastCreateFailureDescription());
        }

        targets.put("minecraft:scene_color",
                new VpfxNativeFrameTarget("minecraft:scene_color", snapshot, false, null));
        copyMainColorTo(snapshot);
    }

    private void registerSceneDepthInputIfReady() {
        SceneDepthCaptureTargets sceneDepth = SceneDepthCaptureTargets.get();
        VpfxSceneDepthState depthState = VpfxSceneDepthProvider.currentState();
        if (!sceneDepth.isReady() || !depthState.available() || sceneDepth.getSceneDepthTarget() == null) {
            return;
        }

        RenderTarget depthTarget = sceneDepth.getSceneDepthTarget();
        if (depthTarget.getDepthTextureView() == null) {
            return;
        }

        targets.put(
                "vulkanpostfx:scene_depth",
                new VpfxNativeFrameTarget(
                        "vulkanpostfx:scene_depth",
                        depthTarget,
                        false,
                        depthTarget.getDepthTextureView()
                )
        );
        targets.put(
                "minecraft:scene_depth",
                new VpfxNativeFrameTarget(
                        "minecraft:scene_depth",
                        depthTarget,
                        false,
                        depthTarget.getDepthTextureView()
                )
        );
        borrowedPhysicalResourceCount++;

        if (!firstSceneDepthAliasLogged) {
            firstSceneDepthAliasLogged = true;
            VulkanPostFX.LOGGER.info(
                    "[{}] VPFX NR-2.4: registered native scene depth input aliases: vulkanpostfx:scene_depth, minecraft:scene_depth, size={}x{}",
                    VulkanPostFX.MOD_ID,
                    depthTarget.width,
                    depthTarget.height
            );
        }
    }

    private void registerShadowDepthInputIfReady() {
        ShadowRenderTargetsLite shadowTargets = ShadowRenderTargetsLite.get();
        VpfxShadowDepthState shadowDepthState = VpfxShadowDepthProvider.currentState();
        if (!shadowTargets.isReady() || !shadowDepthState.available() || shadowTargets.getShadowDepthTarget() == null) {
            return;
        }

        RenderTarget shadowTarget = shadowTargets.getShadowDepthTarget();
        if (shadowTarget.getDepthTextureView() == null) {
            return;
        }

        targets.put(
                "vulkanpostfx:shadow_depth",
                new VpfxNativeFrameTarget(
                        "vulkanpostfx:shadow_depth",
                        shadowTarget,
                        false,
                        shadowTarget.getDepthTextureView()
                )
        );
        targets.put(
                "minecraft:shadow_depth",
                new VpfxNativeFrameTarget(
                        "minecraft:shadow_depth",
                        shadowTarget,
                        false,
                        shadowTarget.getDepthTextureView()
                )
        );
        borrowedPhysicalResourceCount++;

        if (!firstShadowDepthInputLogged) {
            firstShadowDepthInputLogged = true;
            VulkanPostFX.LOGGER.info(
                    "[{}] VPFX NR-2.4: registered native shadow depth input aliases: vulkanpostfx:shadow_depth, minecraft:shadow_depth, size={}x{}",
                    VulkanPostFX.MOD_ID,
                    shadowTarget.width,
                    shadowTarget.height
            );
        }
    }

    private static boolean isSceneDepthTarget(String targetId) {
        return "vulkanpostfx:scene_depth".equals(targetId)
                || "minecraft:scene_depth".equals(targetId);
    }

    private static boolean isShadowDepthTarget(String targetId) {
        return "vulkanpostfx:shadow_depth".equals(targetId)
                || "minecraft:shadow_depth".equals(targetId);
    }

    private void createDeclaredTargets(Map<String, VpfxTargetDefinition> declaredTargets) {
        if (declaredTargets == null || declaredTargets.isEmpty()) {
            return;
        }

        for (VpfxTargetDefinition definition : declaredTargets.values()) {
            String id = definition.getId();
            if (id == null || id.isBlank() || targets.containsKey(id)) {
                continue;
            }

            double scale = definition.getScale().orElse(1.0D);
            int width = Math.max(1, (int) Math.round(mainWidth * scale));
            int height = Math.max(1, (int) Math.round(mainHeight * scale));

            if (definition.isPersistent()) {
                createPersistentTarget(definition, id, width, height);
            } else {
                createTransientTarget(definition, id, width, height);
            }
        }
    }

    private void createTransientTarget(VpfxTargetDefinition definition, String id, int width, int height) {
        RenderTarget sessionTarget = sessionResources.acquireOwnedTarget(id, width, height, definition.isUseDepth());
        if (sessionTarget == null) {
            // NR-3.1: no silent per-frame fallback; surface the actual creation failure.
            throw new IllegalStateException(
                    "session-scoped transient target unavailable: " + id + " ("
                            + sessionResources.lastCreateFailureDescription() + ")");
        }
        // Session-owned reusable target: the pool must not destroy it on close().
        targets.put(id, new VpfxNativeFrameTarget(id, sessionTarget, true, null));
        writePolicies.put(id, new WritePolicy(
                WriteKind.TRANSIENT,
                definition.getClearColor().orElse(null),
                definition.isUseDepth()
        ));
    }

    private void createPersistentTarget(VpfxTargetDefinition definition, String id, int width, int height) {
        VpfxNativePersistentTargetStore.Binding<RenderTarget> binding;
        try {
            binding = sessionResources.acquirePersistent(
                    id,
                    width,
                    height,
                    definition.isUseDepth(),
                    definition.isHistory(),
                    definition.isPingPong(),
                    definition.getClearColor().orElse(null)
            );
        } catch (Exception e) {
            throw new IllegalStateException(
                    "session-scoped persistent target unavailable: " + id + " (" + e.getMessage() + ")", e);
        }
        persistentBindings.add(binding);

        // Persistent buffers are session-OWNED physical resources (counted by the session
        // store, double-buffered pairs as two); they are not borrowed externals.
        targets.put(id, new VpfxNativeFrameTarget(id, binding.writeTarget(), true, null));
        writePolicies.put(id, new WritePolicy(WriteKind.PERSISTENT, null, definition.isUseDepth()));

        if (binding.hasHistoryInput()) {
            String historyAlias = VpfxNativePersistentTargetStore.historyAlias(id);
            targets.put(historyAlias, new VpfxNativeFrameTarget(
                    historyAlias,
                    binding.readTarget(),
                    false,
                    binding.readTarget().getColorTextureView()
            ));
        }
        // Allocation/recreation logging happens inside the session store; a per-frame
        // attach log here would spam every frame.
    }

    private void copyMainColorTo(RenderTarget destination) {
        GpuTexture sourceTexture = mainTarget.getColorTexture();
        GpuTexture destinationTexture = destination.getColorTexture();

        if (sourceTexture == null || destinationTexture == null
                || sourceTexture.isClosed() || destinationTexture.isClosed()) {
            throw new IllegalStateException("main or scene_color texture is unavailable");
        }

        CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
        encoder.copyTextureToTexture(
                sourceTexture,
                destinationTexture,
                0, 0, 0, 0, 0,
                Math.min(mainWidth, destination.width),
                Math.min(mainHeight, destination.height)
        );
    }

    @Override
    public void close() {
        // Frame wrappers never own GPU memory (see class javadoc); close() only drops the
        // pool's own Java-side references (Map/List/Set), it never destroys GPU resources.
        targets.clear();
        persistentBindings.clear();
        writePolicies.clear();
        writtenThisFrame.clear();
    }
}
