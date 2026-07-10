package com.ionhex975.vulkanpostfx.client.runtime.nativevpfx;

import com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxBackendCompatibilityResult;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxCapabilityRequirements;
import com.ionhex975.vulkanpostfx.client.runtime.vpfx.VpfxRuntimeBackend;

/**
 * Backend selection decision for VPFX native-first safe fallback.
 *
 * The selection step happens before the runtime pack has been materialized, so it cannot write
 * fallback state directly to PostFxRuntimeState because the generated external post effect id is
 * not known yet. ActivePostEffectBridge stores this result, materializes the selected backend,
 * then records the fallback stage/reason once the runtime id exists.
 *
 * Important policy: this result is a per-activation decision, not a persistent pack blacklist.
 * Selecting the same pack again must run native support/preparation again before PostChain fallback.
 *
 * 1.16.0: the result also carries the capability picture of THIS activation — resolved
 * requirements, both backend compatibility results, and whether a runtime PostChain
 * fallback is allowed (the fallback capability gate reads exactly this).
 */
public final class VpfxBackendSelectionResult {

    public static final String STAGE_NONE = "NONE";
    public static final String STAGE_NATIVE_DISABLED = "NATIVE_DISABLED";
    public static final String STAGE_SUPPORT_CHECK = "SUPPORT_CHECK";
    public static final String STAGE_PREPARE = "PREPARE";
    public static final String STAGE_FRAME_EXECUTION = "FRAME_EXECUTION";
    // 1.16.0 capability model stages
    public static final String STAGE_CAPABILITY_RESOLUTION = "CAPABILITY_RESOLUTION";
    public static final String STAGE_BACKEND_COMPATIBILITY = "BACKEND_COMPATIBILITY";
    public static final String STAGE_FALLBACK_COMPATIBILITY = "FALLBACK_COMPATIBILITY";
    public static final String STAGE_BACKEND_POLICY_REJECTED = "BACKEND_POLICY_REJECTED";

    private final VpfxRuntimeBackend backend;
    private final boolean nativeAttempted;
    private final boolean nativeSupported;
    private final boolean fallbackUsed;
    private final String fallbackStage;
    private final String fallbackReason;
    private final VpfxCapabilityRequirements requirements;
    private final VpfxBackendCompatibilityResult nativeCompatibility;
    private final VpfxBackendCompatibilityResult postChainCompatibility;
    private final boolean fallbackAllowed;
    private final String fallbackRejectionReason;
    private final boolean packRejected;

    private VpfxBackendSelectionResult(
            VpfxRuntimeBackend backend,
            boolean nativeAttempted,
            boolean nativeSupported,
            boolean fallbackUsed,
            String fallbackStage,
            String fallbackReason,
            VpfxCapabilityRequirements requirements,
            VpfxBackendCompatibilityResult nativeCompatibility,
            VpfxBackendCompatibilityResult postChainCompatibility,
            boolean fallbackAllowed,
            String fallbackRejectionReason,
            boolean packRejected
    ) {
        this.backend = backend;
        this.nativeAttempted = nativeAttempted;
        this.nativeSupported = nativeSupported;
        this.fallbackUsed = fallbackUsed;
        this.fallbackStage = fallbackStage == null || fallbackStage.isBlank() ? STAGE_NONE : fallbackStage;
        this.fallbackReason = fallbackReason == null || fallbackReason.isBlank() ? "none" : fallbackReason;
        this.requirements = requirements;
        this.nativeCompatibility = nativeCompatibility;
        this.postChainCompatibility = postChainCompatibility;
        this.fallbackAllowed = fallbackAllowed;
        this.fallbackRejectionReason = fallbackRejectionReason == null || fallbackRejectionReason.isBlank()
                ? "none"
                : fallbackRejectionReason;
        this.packRejected = packRejected;
    }

    // ---- Legacy factories (pre-capability paths): runtime fallback stays allowed, ----
    // ---- preserving 1.15.x behavior for the VpfxGraphDefinition-only code path.  ----

    public static VpfxBackendSelectionResult nativeSelected(VpfxRuntimeBackend backend) {
        return new VpfxBackendSelectionResult(backend, true, true, false, STAGE_NONE, "none",
                null, null, null, true, null, false);
    }

    public static VpfxBackendSelectionResult nativeForced(VpfxRuntimeBackend backend, String supportFailureReason) {
        String reason = supportFailureReason == null || supportFailureReason.isBlank()
                ? "native support check failed, but force mode selected native backend"
                : supportFailureReason;
        return new VpfxBackendSelectionResult(backend, true, false, false, STAGE_NONE, reason,
                null, null, null, true, null, false);
    }

    public static VpfxBackendSelectionResult postChainSelected(VpfxRuntimeBackend backend, String reason) {
        return new VpfxBackendSelectionResult(backend, false, false, false, STAGE_NATIVE_DISABLED, reason,
                null, null, null, true, null, false);
    }

    public static VpfxBackendSelectionResult postChainFallback(
            VpfxRuntimeBackend backend,
            boolean nativeAttempted,
            boolean nativeSupported,
            String fallbackStage,
            String fallbackReason
    ) {
        return new VpfxBackendSelectionResult(backend, nativeAttempted, nativeSupported, true,
                fallbackStage, fallbackReason, null, null, null, true, null, false);
    }

    // ---- 1.16.0 capability-aware factory ----

    public static VpfxBackendSelectionResult capabilityAware(
            VpfxRuntimeBackend backend,
            boolean nativeAttempted,
            boolean nativeSupported,
            boolean fallbackUsed,
            String fallbackStage,
            String fallbackReason,
            VpfxCapabilityRequirements requirements,
            VpfxBackendCompatibilityResult nativeCompatibility,
            VpfxBackendCompatibilityResult postChainCompatibility,
            boolean fallbackAllowed,
            String fallbackRejectionReason
    ) {
        return new VpfxBackendSelectionResult(backend, nativeAttempted, nativeSupported, fallbackUsed,
                fallbackStage, fallbackReason, requirements, nativeCompatibility, postChainCompatibility,
                fallbackAllowed, fallbackRejectionReason, false);
    }

    /** Neither backend can express the pack: it must not materialize or render. */
    public static VpfxBackendSelectionResult packRejected(
            VpfxRuntimeBackend safeBackend,
            String reason,
            VpfxCapabilityRequirements requirements,
            VpfxBackendCompatibilityResult nativeCompatibility,
            VpfxBackendCompatibilityResult postChainCompatibility
    ) {
        return new VpfxBackendSelectionResult(safeBackend, false, false, true,
                STAGE_BACKEND_POLICY_REJECTED, reason, requirements, nativeCompatibility, postChainCompatibility,
                false, reason, true);
    }

    public VpfxRuntimeBackend backend() {
        return backend;
    }

    public boolean nativeAttempted() {
        return nativeAttempted;
    }

    public boolean nativeSupported() {
        return nativeSupported;
    }

    public boolean fallbackUsed() {
        return fallbackUsed;
    }

    public String fallbackStage() {
        return fallbackStage;
    }

    public String fallbackReason() {
        return fallbackReason;
    }

    public VpfxCapabilityRequirements requirements() {
        return requirements;
    }

    public VpfxBackendCompatibilityResult nativeCompatibility() {
        return nativeCompatibility;
    }

    public VpfxBackendCompatibilityResult postChainCompatibility() {
        return postChainCompatibility;
    }

    /** Runtime fallback capability gate: may a native runtime failure fall back to PostChain? */
    public boolean fallbackAllowed() {
        return fallbackAllowed;
    }

    public String fallbackRejectionReason() {
        return fallbackRejectionReason;
    }

    public boolean packRejected() {
        return packRejected;
    }

    /** Full compatibility report for diagnostics (never printed per frame). */
    public String compatibilityReport() {
        StringBuilder sb = new StringBuilder();
        if (requirements != null) {
            sb.append(requirements.describe());
        }
        if (nativeCompatibility != null) {
            sb.append('\n').append(nativeCompatibility.report());
        }
        if (postChainCompatibility != null) {
            sb.append('\n').append(postChainCompatibility.report());
        }
        if (!fallbackAllowed) {
            sb.append("\nfallback rejected: ").append(fallbackRejectionReason);
        }
        return sb.toString();
    }

    @Override
    public String toString() {
        return "VpfxBackendSelectionResult{"
                + "backend=" + (backend == null ? "null" : backend.id())
                + ", nativeAttempted=" + nativeAttempted
                + ", nativeSupported=" + nativeSupported
                + ", fallbackUsed=" + fallbackUsed
                + ", fallbackStage='" + fallbackStage + '\''
                + ", fallbackReason='" + fallbackReason + '\''
                + ", fallbackAllowed=" + fallbackAllowed
                + (packRejected ? ", packRejected=true" : "")
                + (requirements == null ? "" : ", requirements=" + requirements.required().size())
                + '}';
    }
}
