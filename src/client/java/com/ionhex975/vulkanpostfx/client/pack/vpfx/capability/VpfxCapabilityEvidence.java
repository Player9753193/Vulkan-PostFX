package com.ionhex975.vulkanpostfx.client.pack.vpfx.capability;

/**
 * Why a capability requirement exists, in pack-author terms.
 * Example: HISTORY_TARGET / "target 'taa_history'" / "declares history=true".
 */
public record VpfxCapabilityEvidence(VpfxCapability capability, String source, String detail) {

    @Override
    public String toString() {
        return capability.jsonName() + " required because: " + source + " " + detail;
    }
}
