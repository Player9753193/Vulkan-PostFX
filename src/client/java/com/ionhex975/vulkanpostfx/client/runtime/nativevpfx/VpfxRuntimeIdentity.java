package com.ionhex975.vulkanpostfx.client.runtime.nativevpfx;

import com.ionhex975.vulkanpostfx.client.pack.vpfx.VpfxRuntimeGraph;
import com.ionhex975.vulkanpostfx.client.runtime.VpfxActiveEffectSession;
import net.minecraft.resources.Identifier;

/**
 * The identity of one VPFX activation, as seen from a particular source (NR-3.4).
 *
 * A single native frame touches identity-relevant state through several independent
 * globals: {@code ActiveShaderPackManager}, {@code RuntimeZipPackState}, and
 * {@code VpfxActiveEffectSessionManager}. Under normal operation they are always set
 * together by the same activation call, so all five fields below agree. This type exists
 * so that agreement is checked explicitly (see {@link VpfxRuntimeIdentityValidator}) instead
 * of assumed — and so a single {@code runtimeNamespace} comparison, which can coincidentally
 * match across two different activations of the same pack, is never mistaken for full
 * activation identity.
 *
 * {@code runtimeGraph} is compared by reference: a new activation always builds a fresh
 * RuntimeGraph, even when re-selecting a pack whose parsed manifest is otherwise unchanged.
 */
public record VpfxRuntimeIdentity(
        String packId,
        Identifier externalPostEffectId,
        String runtimeNamespace,
        VpfxRuntimeGraph runtimeGraph,
        long activationGeneration
) {
    /** The session that owns this frame's target resources — the expected identity. */
    public static VpfxRuntimeIdentity fromSession(VpfxActiveEffectSession session) {
        if (session == null) {
            return new VpfxRuntimeIdentity(null, null, null, null, -1L);
        }
        return new VpfxRuntimeIdentity(
                session.packId(),
                session.externalPostEffectId(),
                session.runtimeNamespace(),
                session.runtimeGraph(),
                session.activationGeneration()
        );
    }

    /**
     * What is actually visible right now via the global pack/runtime-pack state, plus the
     * generation of whichever session is currently installed — the actual identity a native
     * frame is about to execute against.
     */
    public static VpfxRuntimeIdentity fromGlobalState(
            String packId,
            Identifier externalPostEffectId,
            String runtimeNamespace,
            VpfxRuntimeGraph runtimeGraph,
            long currentlyActiveSessionGeneration
    ) {
        return new VpfxRuntimeIdentity(
                packId,
                externalPostEffectId,
                runtimeNamespace,
                runtimeGraph,
                currentlyActiveSessionGeneration
        );
    }

    public String describe() {
        return "identity{packId='" + packId + '\''
                + ", externalPostEffectId=" + externalPostEffectId
                + ", runtimeNamespace='" + runtimeNamespace + '\''
                + ", runtimeGraph=" + (runtimeGraph == null ? "none" : System.identityHashCode(runtimeGraph))
                + ", activationGeneration=" + activationGeneration
                + '}';
    }
}
