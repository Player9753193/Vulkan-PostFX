package com.ionhex975.vulkanpostfx.client.runtime;

import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.VpfxNativeExecutionResult;

/**
 * One world-stage VPFX execution decision.
 *
 * The current pipeline still lets Minecraft PostChain perform fallback rendering. This result
 * tells PostFxHookBridge whether the native session already rendered the frame or whether the
 * hook should continue into the generated PostChain path.
 */
public final class VpfxFrameExecutionResult {
    public enum Action {
        NOT_ATTEMPTED,
        SKIP_POSTCHAIN,
        CONTINUE_POSTCHAIN
    }

    private final Action action;
    private final VpfxNativeExecutionResult nativeResult;
    private final RuntimeException exception;
    private final String fallbackStage;
    private final String fallbackReason;

    private VpfxFrameExecutionResult(
            Action action,
            VpfxNativeExecutionResult nativeResult,
            RuntimeException exception,
            String fallbackStage,
            String fallbackReason
    ) {
        this.action = action == null ? Action.NOT_ATTEMPTED : action;
        this.nativeResult = nativeResult;
        this.exception = exception;
        this.fallbackStage = fallbackStage == null || fallbackStage.isBlank() ? "NONE" : fallbackStage;
        this.fallbackReason = fallbackReason == null || fallbackReason.isBlank() ? "none" : fallbackReason;
    }

    public static VpfxFrameExecutionResult notAttempted(String reason) {
        return new VpfxFrameExecutionResult(Action.NOT_ATTEMPTED, null, null, "NONE", reason);
    }

    public static VpfxFrameExecutionResult nativeSucceeded(VpfxNativeExecutionResult nativeResult) {
        return new VpfxFrameExecutionResult(Action.SKIP_POSTCHAIN, nativeResult, null, "NONE", "none");
    }

    public static VpfxFrameExecutionResult nativeFailed(
            VpfxNativeExecutionResult nativeResult,
            RuntimeException exception,
            String fallbackStage,
            String fallbackReason
    ) {
        return new VpfxFrameExecutionResult(
                Action.CONTINUE_POSTCHAIN,
                nativeResult,
                exception,
                fallbackStage,
                fallbackReason
        );
    }

    public Action action() {
        return action;
    }

    public boolean attemptedNative() {
        return nativeResult != null || exception != null;
    }

    public boolean shouldSkipPostChain() {
        return action == Action.SKIP_POSTCHAIN;
    }

    public boolean shouldContinuePostChain() {
        return action == Action.CONTINUE_POSTCHAIN;
    }

    public boolean nativeFailed() {
        return action == Action.CONTINUE_POSTCHAIN && attemptedNative();
    }

    public VpfxNativeExecutionResult nativeResult() {
        return nativeResult;
    }

    public RuntimeException exception() {
        return exception;
    }

    public String fallbackStage() {
        return fallbackStage;
    }

    public String fallbackReason() {
        return fallbackReason;
    }
}
