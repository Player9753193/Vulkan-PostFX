package com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.framegraph;

/**
 * Immutable snapshot of session-scoped native target resource statistics (NR-3.2 → NR-3.4).
 *
 * {@code allocationCount}/{@code reuseCount}/{@code recreateCount}/{@code createFailureCount}
 * and {@code activeOwnedPhysicalResourceCount} aggregate the transient slot cache AND the
 * persistent/history store, and count PHYSICAL GPU resources: a double-buffered history
 * pair contributes two resources, never one logical alias.
 *
 * {@code destroyAttemptCount} is incremented for every destroy call, regardless of outcome;
 * {@code destroySuccessCount} only when the destroyer returned normally;
 * {@code destroyFailureCount} only when it threw (a warning is also logged at the source).
 * {@code destroyAttemptCount == destroySuccessCount + destroyFailureCount} always.
 *
 * "Owned" means the session created and will destroy the resource; {@code
 * activeBorrowedPhysicalResourceCount} is a true physical count of externally-owned
 * resources referenced this frame (main framebuffer, captured scene depth, shadow depth) —
 * whether a per-frame wrapper is closed never changes GPU ownership. {@code
 * distinctExternalTextureInputCount} is a SEPARATE, logical-name count of external runtime
 * texture bindings referenced this frame; it is deliberately not folded into the physical
 * borrowed count because it is deduplicated by logical name, not by verified GPU resource
 * identity — two logical names could in principle alias the same underlying GPU texture.
 *
 * Surfaced through the debug HUD and the active session summary; never logged per frame.
 */
public record VpfxNativeTargetResourceStats(
        long allocationCount,
        long reuseCount,
        long recreateCount,
        long destroyAttemptCount,
        long destroySuccessCount,
        long destroyFailureCount,
        long createFailureCount,
        int activeOwnedPhysicalResourceCount,
        int activeBorrowedPhysicalResourceCount,
        int distinctExternalTextureInputCount,
        int framebufferWidth,
        int framebufferHeight,
        int resourceGeneration,
        boolean disposed
) {
    public String summary() {
        return "owned=" + activeOwnedPhysicalResourceCount
                + " borrowed=" + activeBorrowedPhysicalResourceCount
                + " externalTextureInputs=" + distinctExternalTextureInputCount
                + " alloc=" + allocationCount
                + " reuse=" + reuseCount
                + " recreate=" + recreateCount
                + " destroy=" + destroySuccessCount + "/" + destroyAttemptCount
                + (destroyFailureCount > 0 ? " destroyFail=" + destroyFailureCount : "")
                + (createFailureCount > 0 ? " createFail=" + createFailureCount : "")
                + " gen=" + resourceGeneration
                + " fb=" + framebufferWidth + "x" + framebufferHeight
                + (disposed ? " DISPOSED" : "");
    }
}
