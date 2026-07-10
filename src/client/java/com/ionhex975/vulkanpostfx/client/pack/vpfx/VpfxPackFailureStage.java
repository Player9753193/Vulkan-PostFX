package com.ionhex975.vulkanpostfx.client.pack.vpfx;

/**
 * Coarse pack-load stage used for diagnostics and safe fallback decisions.
 */
public enum VpfxPackFailureStage {
    NONE,
    PACK_DISCOVERY,
    MANIFEST_READ,
    MANIFEST_PARSE,
    MANIFEST_VALIDATE,
    GRAPH_READ,
    GRAPH_PARSE,
    GRAPH_VALIDATE,
    RUNTIME_GRAPH_BUILD,
    RESOURCE_RESOLVE,
    SHADER_PREPROCESS,
    ZIP_OPEN
}
