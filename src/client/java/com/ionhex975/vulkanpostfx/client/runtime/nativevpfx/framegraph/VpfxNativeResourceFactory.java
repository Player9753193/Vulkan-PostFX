package com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.framegraph;

/**
 * Creates the GPU resource for a descriptor. Pure seam so the cache decision layer can be
 * tested with fake resources; production wires this to TextureTarget construction.
 */
@FunctionalInterface
public interface VpfxNativeResourceFactory<R> {
    R create(VpfxNativeTargetDescriptor descriptor) throws Exception;
}
