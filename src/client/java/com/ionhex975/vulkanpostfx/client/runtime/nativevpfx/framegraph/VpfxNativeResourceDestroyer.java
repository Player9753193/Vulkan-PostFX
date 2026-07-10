package com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.framegraph;

/**
 * Destroys a GPU resource previously produced by {@link VpfxNativeResourceFactory}.
 * A destroy failure must never abort cleanup of other resources; callers report it
 * through their destroy-failure handler and continue.
 */
@FunctionalInterface
public interface VpfxNativeResourceDestroyer<R> {
    void destroy(String logicalTargetId, R resource) throws Exception;
}
