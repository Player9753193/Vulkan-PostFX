package com.ionhex975.vulkanpostfx.client.shader.param;

import com.ionhex975.vulkanpostfx.client.pack.vpfx.VpfxPackManifest;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.param.VpfxPackParameterDefinition;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.param.VpfxPackParameterType;

public final class VpfxPackParameterSourceInjector {
    private VpfxPackParameterSourceInjector() {
    }

    public static String inject(String source, VpfxPackManifest manifest) {
        if (source == null || manifest == null || manifest.getParameters().isEmpty()) {
            return source;
        }
        if (source.contains("VPFX_PACK_PARAMETER_ALIASES")) {
            return source;
        }

        String aliases = buildAliasBlock(manifest);
        if (aliases.isBlank()) {
            return source;
        }

        // Keep GLSL #version as the first directive in the file. The builtin
        // injector already inserts VpfxBuiltins/VpfxParams after #version; this
        // parameter alias block must obey the same rule. Putting macro aliases
        // before #version makes native pipeline compilation fail with a generic
        // "Pipeline is not valid" error, while PostChain may still appear to run.
        int versionIndex = source.indexOf("#version");
        if (versionIndex < 0) {
            return aliases + "\n" + source;
        }

        int lineEnd = source.indexOf('\n', versionIndex);
        if (lineEnd < 0) {
            return source + "\n" + aliases + "\n";
        }

        return source.substring(0, lineEnd + 1)
                + "\n"
                + aliases
                + "\n"
                + source.substring(lineEnd + 1);
    }

    private static String buildAliasBlock(VpfxPackManifest manifest) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("#ifndef VPFX_PACK_PARAMETER_ALIASES\n");
        sb.append("#define VPFX_PACK_PARAMETER_ALIASES\n");
        for (VpfxPackParameterDefinition definition : manifest.getParameters().values()) {
            String id = definition.id();
            int slot = definition.slot();
            if (slot < 0 || slot >= 32) {
                continue;
            }
            if (definition.type() == VpfxPackParameterType.COLOR) {
                sb.append("#define vpfx_Param_").append(id).append(" (vpfx_ParamVec4[").append(slot).append("].rgb)\n");
                sb.append("#define vpfx_Param_").append(id).append("_a (vpfx_ParamVec4[").append(slot).append("].a)\n");
            } else if (definition.type() == VpfxPackParameterType.BOOL) {
                sb.append("#define vpfx_Param_").append(id).append(" (vpfx_ParamVec4[").append(slot).append("].x > 0.5)\n");
                sb.append("#define vpfx_Param_").append(id).append("_raw (vpfx_ParamVec4[").append(slot).append("].x)\n");
            } else if (definition.type() == VpfxPackParameterType.INT) {
                sb.append("#define vpfx_Param_").append(id).append(" (int(floor(vpfx_ParamVec4[").append(slot).append("].x + 0.5)))\n");
                sb.append("#define vpfx_Param_").append(id).append("_raw (vpfx_ParamVec4[").append(slot).append("].x)\n");
            } else {
                sb.append("#define vpfx_Param_").append(id).append(" (vpfx_ParamVec4[").append(slot).append("].x)\n");
            }
        }
        sb.append("#endif\n");
        return sb.toString();
    }
}
