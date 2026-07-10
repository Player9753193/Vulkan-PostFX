package com.ionhex975.vulkanpostfx.client.runtime;

import com.ionhex975.vulkanpostfx.VulkanPostFX;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.VpfxRuntimeGraph;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.VpfxBackendSelectionResult;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.VpfxNativeExecutionResult;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.VpfxNativeRuntimeSupport;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.VpfxNativeTransientTargetDryRun;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.framegraph.VpfxNativeTargetResourceSession;
import com.ionhex975.vulkanpostfx.client.runtime.vpfx.VpfxPostChainBackend;
import com.ionhex975.vulkanpostfx.client.runtime.vpfx.VpfxRuntimeBackend;
import com.ionhex975.vulkanpostfx.client.state.PostFxRuntimeState;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;

/**
 * Per-activation VPFX runtime session.
 *
 * This is intentionally an incremental session layer. It owns the backend decision and fallback
 * state for the current active pack, while PostFxRuntimeState remains as a HUD/compatibility mirror
 * for older code paths. A native failure recorded here is scoped to this session only; selecting
 * the same pack again creates a fresh session and retries native.
 */
public final class VpfxActiveEffectSession {
    private static final VpfxRuntimeBackend POSTCHAIN_BACKEND = new VpfxPostChainBackend();

    /**
     * NR-3.3: monotonically increasing activation identity. Every create() call — every
     * real pack apply/re-selection — produces a new generation, even for the same packId.
     * Backend selection results and fallback state belong to exactly one generation.
     */
    private static final java.util.concurrent.atomic.AtomicLong ACTIVATION_COUNTER =
            new java.util.concurrent.atomic.AtomicLong();

    private final boolean active;
    private final long activationGeneration;
    private final String packId;
    private final String packName;
    private final Identifier externalPostEffectId;
    private final String runtimeNamespace;
    private final VpfxRuntimeGraph runtimeGraph;
    private final VpfxBackendSelectionResult backendSelection;
    private final VpfxNativeTargetResourceSession targetResources;
    private VpfxRuntimeBackend activeBackend;
    private boolean nativeFallbackActive;
    private String nativeFallbackStage;
    private String nativeFallbackReason;
    private int nativeSuccessFrames;
    private int nativeFailureFrames;
    private int postChainSkippedFrames;
    private int nativeAttemptCount;

    private VpfxActiveEffectSession(
            boolean active,
            String packId,
            String packName,
            Identifier externalPostEffectId,
            String runtimeNamespace,
            VpfxRuntimeGraph runtimeGraph,
            VpfxRuntimeBackend activeBackend,
            VpfxBackendSelectionResult backendSelection,
            String initialFallbackStage,
            String initialFallbackReason
    ) {
        this.active = active;
        this.activationGeneration = active ? ACTIVATION_COUNTER.incrementAndGet() : 0L;
        this.packId = packId == null || packId.isBlank() ? "unknown" : packId;
        this.packName = packName == null || packName.isBlank() ? this.packId : packName;
        this.externalPostEffectId = externalPostEffectId;
        this.runtimeNamespace = runtimeNamespace == null ? "" : runtimeNamespace;
        this.runtimeGraph = runtimeGraph;
        // NR-3.0: session-scoped reusable native target resources. Inactive ("none") sessions
        // never own GPU resources; the executor falls back to legacy per-frame targets then.
        this.targetResources = active
                ? new VpfxNativeTargetResourceSession(this.packId, this.runtimeNamespace)
                : null;
        this.activeBackend = activeBackend == null ? POSTCHAIN_BACKEND : activeBackend;
        this.backendSelection = backendSelection;
        this.nativeFallbackStage = initialFallbackStage == null || initialFallbackStage.isBlank()
                ? VpfxBackendSelectionResult.STAGE_NONE
                : initialFallbackStage;
        this.nativeFallbackReason = initialFallbackReason == null || initialFallbackReason.isBlank()
                ? "none"
                : initialFallbackReason;
        this.nativeFallbackActive = active
                && initialFallbackReason != null
                && !initialFallbackReason.isBlank()
                && !"none".equalsIgnoreCase(initialFallbackReason);
        if (nativeFallbackActive) {
            this.activeBackend = POSTCHAIN_BACKEND;
        }
    }

    public static VpfxActiveEffectSession none() {
        return new VpfxActiveEffectSession(
                false,
                "none",
                "none",
                null,
                "",
                null,
                POSTCHAIN_BACKEND,
                null,
                VpfxBackendSelectionResult.STAGE_NONE,
                "none"
        );
    }

    public static VpfxActiveEffectSession create(
            String packId,
            String packName,
            Identifier externalPostEffectId,
            String runtimeNamespace,
            VpfxRuntimeGraph runtimeGraph,
            VpfxRuntimeBackend activeBackend,
            VpfxBackendSelectionResult backendSelection,
            String initialFallbackStage,
            String initialFallbackReason
    ) {
        return new VpfxActiveEffectSession(
                true,
                packId,
                packName,
                externalPostEffectId,
                runtimeNamespace,
                runtimeGraph,
                activeBackend,
                backendSelection,
                initialFallbackStage,
                initialFallbackReason
        );
    }

    public boolean active() {
        return active;
    }

    /** Unique per activation; a re-selected pack always gets a new generation. */
    public long activationGeneration() {
        return activationGeneration;
    }

    /** Native frame attempts made by THIS activation (never inherited across activations). */
    public int nativeAttemptCount() {
        return nativeAttemptCount;
    }

    public String packId() {
        return packId;
    }

    public String packName() {
        return packName;
    }

    public Identifier externalPostEffectId() {
        return externalPostEffectId;
    }

    public String runtimeNamespace() {
        return runtimeNamespace;
    }

    public VpfxRuntimeGraph runtimeGraph() {
        return runtimeGraph;
    }

    public VpfxNativeTargetResourceSession targetResourceSession() {
        return targetResources;
    }

    /** Capability picture of this activation (may be null on legacy paths). */
    public VpfxBackendSelectionResult backendSelection() {
        return backendSelection;
    }

    /**
     * Frees session-owned native targets but keeps this session usable; targets rebuild
     * lazily on the next native frame. Used for effect-disabled and world-unload.
     */
    public void releaseNativeTargetResources(String reason) {
        if (targetResources != null) {
            targetResources.release(reason);
        }
    }

    /**
     * Terminal dispose of all session-owned native targets. Used when this session ends
     * (pack switch/session replacement, client shutdown).
     */
    public void disposeNativeTargetResources(String reason) {
        if (targetResources != null) {
            targetResources.dispose(reason);
        }
    }

    public VpfxRuntimeBackend activeBackend() {
        return activeBackend;
    }

    public boolean nativeFallbackActive() {
        return nativeFallbackActive;
    }

    public String nativeFallbackStage() {
        return nativeFallbackStage;
    }

    public String nativeFallbackReason() {
        return nativeFallbackReason;
    }

    public boolean matches(Identifier externalId) {
        return active && externalPostEffectId != null && externalPostEffectId.equals(externalId);
    }

    public boolean shouldAttemptNative(Identifier externalId) {
        if (!matches(externalId)) {
            return false;
        }
        if (nativeFallbackActive) {
            return false;
        }
        if (activeBackend == null || activeBackend.capabilities() == null || !activeBackend.capabilities().nativeRuntime()) {
            return false;
        }
        // NR-3.3: the gate consults only THIS session's state and JVM flags — never the
        // PostFxRuntimeState mirror, which previously leaked a prior activation's failure
        // into new activations of the same pack.
        return VpfxNativeRuntimeSupport.isExecutionAllowedForSession(this);
    }

    public VpfxFrameExecutionResult executeNativeBeforePostChain(Minecraft minecraft, Identifier externalId) {
        if (!shouldAttemptNative(externalId)) {
            return VpfxFrameExecutionResult.notAttempted("session is not using native backend or native fallback is already active");
        }

        nativeAttemptCount++;
        if (nativeAttemptCount == 1) {
            VulkanPostFX.LOGGER.info(
                    "[{}] activation={} pack={} backend=native attempt=1",
                    VulkanPostFX.MOD_ID,
                    activationGeneration,
                    packId
            );
        }

        VpfxNativeExecutionResult nativeResult = null;
        RuntimeException nativeException = null;

        try {
            nativeResult = VpfxNativeTransientTargetDryRun.attemptDiagnosticDraw(minecraft);
        } catch (Throwable t) {
            nativeException = new RuntimeException("native direct runtime threw before PostChain fallback", t);
        }

        if (nativeResult != null && nativeResult.nativeSucceeded()) {
            nativeFallbackActive = false;
            nativeFallbackStage = VpfxBackendSelectionResult.STAGE_NONE;
            nativeFallbackReason = "none";
            nativeSuccessFrames++;
            postChainSkippedFrames++;

            PostFxRuntimeState.clearNativeRuntimeFallback("native session draw succeeded for current effect");
            PostFxRuntimeState.markWorldStageExternalEffectApplied();
            PostFxRuntimeState.markSkipPostChainThisFrame(true,
                    "native session draw succeeded");
            PostFxRuntimeState.incrementNativeDiagnosticDrawSuccess();
            PostFxRuntimeState.incrementPostChainSkipped();
            return VpfxFrameExecutionResult.nativeSucceeded(nativeResult);
        }

        String fallbackReason;
        if (nativeException != null) {
            fallbackReason = nativeException.getMessage();
        } else if (nativeResult != null) {
            fallbackReason = "native session draw failed: stage="
                    + nativeResult.failureStage()
                    + ", message="
                    + nativeResult.failureMessage()
                    + ", fallbackReason="
                    + nativeResult.fallbackReason();
        } else {
            fallbackReason = "native session draw failed before producing a result";
        }

        // 1.16.0 fallback capability gate: a native runtime failure may only fall back to
        // PostChain when this activation's compatibility check said PostChain can actually
        // express the pack. Otherwise the effect is disabled for THIS activation (vanilla
        // rendering, full diagnostic); the next activation retries native as usual.
        if (backendSelection != null && !backendSelection.fallbackAllowed()) {
            rejectFallbackAfterNativeFailure(externalId, fallbackReason);
            nativeFailureFrames++;
            return VpfxFrameExecutionResult.nativeFailed(
                    nativeResult,
                    nativeException,
                    VpfxBackendSelectionResult.STAGE_FALLBACK_COMPATIBILITY,
                    "native failed and PostChain fallback rejected: " + backendSelection.fallbackRejectionReason()
            );
        }

        fallbackToPostChain(VpfxBackendSelectionResult.STAGE_FRAME_EXECUTION, fallbackReason);
        PostFxRuntimeState.fallbackActiveRuntimeBackendToPostChain(
                externalId,
                VpfxBackendSelectionResult.STAGE_FRAME_EXECUTION,
                fallbackReason
        );
        PostFxRuntimeState.markSkipPostChainThisFrame(false,
                "native session draw failed; continuing through minecraft_postchain");
        PostFxRuntimeState.incrementNativeDiagnosticDrawFailure();
        nativeFailureFrames++;
        return VpfxFrameExecutionResult.nativeFailed(
                nativeResult,
                nativeException,
                VpfxBackendSelectionResult.STAGE_FRAME_EXECUTION,
                fallbackReason
        );
    }

    /**
     * Native failed and PostChain cannot express this pack: disable the effect for this
     * activation only. Vanilla rendering resumes (the failed-external marker suppresses
     * both native and PostChain in the hook bridge); no permanent blacklist is created —
     * the next activation clears the marker and retries native.
     */
    private void rejectFallbackAfterNativeFailure(Identifier externalId, String nativeFailureReason) {
        this.nativeFallbackActive = true;
        this.nativeFallbackStage = VpfxBackendSelectionResult.STAGE_FALLBACK_COMPATIBILITY;
        this.nativeFallbackReason = "postchain fallback rejected: " + backendSelection.fallbackRejectionReason();
        releaseNativeTargetResources("native fallback rejected: postchain incompatible");
        PostFxRuntimeState.setFailedExternalPostEffectId(
                externalId != null ? externalId : externalPostEffectId);
        PostFxRuntimeState.markSkipPostChainThisFrame(false,
                "native failed; postchain fallback rejected by capability gate");
        VulkanPostFX.LOGGER.error(
                "[{}] activation={} native failed and PostChain fallback was REJECTED by the capability gate; "
                        + "the effect is disabled for this activation (vanilla rendering). pack={}, nativeFailure={}\n{}",
                VulkanPostFX.MOD_ID,
                activationGeneration,
                packId,
                nativeFailureReason,
                backendSelection.compatibilityReport()
        );
    }

    public void fallbackToPostChain(String stage, String reason) {
        this.activeBackend = POSTCHAIN_BACKEND;
        this.nativeFallbackActive = true;
        this.nativeFallbackStage = stage == null || stage.isBlank()
                ? VpfxBackendSelectionResult.STAGE_FRAME_EXECUTION
                : stage;
        this.nativeFallbackReason = reason == null || reason.isBlank()
                ? "native runtime unavailable; using minecraft_postchain"
                : reason;
        // NR-3.1: this session will not draw natively again, so its native targets are
        // dead weight — release them now. The session itself stays alive (release, not
        // dispose): re-selecting the same pack creates a fresh session that retries
        // native, so this is per-session state, never a permanent pack blacklist.
        releaseNativeTargetResources("native fallback to postchain: stage=" + this.nativeFallbackStage);
        VulkanPostFX.LOGGER.info(
                "[{}] activation={} native failed; current activation fallback=postchain (pack={}, stage={}, reason={})",
                VulkanPostFX.MOD_ID,
                activationGeneration,
                packId,
                this.nativeFallbackStage,
                this.nativeFallbackReason
        );
    }

    public String describe() {
        return "VpfxActiveEffectSession{"
                + "active=" + active
                + ", activation=" + activationGeneration
                + ", nativeAttempts=" + nativeAttemptCount
                + ", pack='" + packId + '\''
                + ", runtimeNamespace='" + runtimeNamespace + '\''
                + ", externalPostEffectId=" + externalPostEffectId
                + ", backend=" + (activeBackend == null ? "null" : activeBackend.id())
                + ", runtimeGraph=" + (runtimeGraph == null ? "none" : runtimeGraph.describe())
                + ", " + (targetResources == null ? "targetResources=none" : targetResources.describe())
                + ", nativeFallbackActive=" + nativeFallbackActive
                + ", fallbackStage='" + nativeFallbackStage + '\''
                + ", fallbackReason='" + nativeFallbackReason + '\''
                + ", nativeSuccessFrames=" + nativeSuccessFrames
                + ", nativeFailureFrames=" + nativeFailureFrames
                + ", postChainSkippedFrames=" + postChainSkippedFrames
                + ", selection=" + backendSelection
                + '}';
    }
}
