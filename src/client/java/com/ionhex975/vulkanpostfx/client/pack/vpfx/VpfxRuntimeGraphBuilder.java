package com.ionhex975.vulkanpostfx.client.pack.vpfx;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds a backend-neutral RuntimeGraph from already parsed VPFX definitions.
 *
 * The current v1 graph validator still enforces declaration-order availability
 * for intermediate targets. Therefore the execution order produced here is
 * deterministic and equal to the validated source order. Keeping it as an
 * explicit list gives backends a single hand-off point and leaves room for a
 * future topological scheduler without changing pack parsing again.
 */
public final class VpfxRuntimeGraphBuilder {

    public VpfxRuntimeGraph build(VpfxPackManifest manifest, VpfxGraphDefinition graph) {
        Map<String, String> targetProducers = new LinkedHashMap<>();
        Map<String, Map<String, VpfxUniformBinding>> passUniformBindings = new LinkedHashMap<>();
        List<VpfxRuntimePassNode> runtimePasses = new ArrayList<>();
        List<String> executionOrder = new ArrayList<>();

        for (int i = 0; i < graph.getPasses().size(); i++) {
            VpfxPassDefinition sourcePass = graph.getPasses().get(i);
            String passId = sourcePass.stableId(i);
            List<String> inputTargets = new ArrayList<>();
            List<String> inputTextures = new ArrayList<>();

            for (VpfxPassInput input : sourcePass.getInputs()) {
                if (input.isTargetInput()) {
                    inputTargets.add(input.getTarget());
                } else if (input.isTextureInput()) {
                    inputTextures.add(input.getTexture());
                }
            }

            VpfxRuntimePassNode runtimePass = new VpfxRuntimePassNode(
                    i,
                    passId,
                    sourcePass.getDebugLabel(),
                    sourcePass.getVertexShader(),
                    sourcePass.getFragmentShader(),
                    sourcePass.getInputs(),
                    inputTargets,
                    inputTextures,
                    sourcePass.getOutput(),
                    sourcePass.getUniformBindings()
            );

            runtimePasses.add(runtimePass);
            executionOrder.add(passId);

            if (!"minecraft:main".equals(sourcePass.getOutput())) {
                targetProducers.put(sourcePass.getOutput(), passId);
            }

            if (!sourcePass.getUniformBindings().isEmpty()) {
                passUniformBindings.put(passId, sourcePass.getUniformBindings());
            }
        }

        return new VpfxRuntimeGraph(
                manifest.getPackId(),
                manifest.getEntryPostEffect(),
                graph.getTargets(),
                manifest.getParameters(),
                runtimePasses,
                executionOrder,
                targetProducers,
                passUniformBindings
        );
    }
}
