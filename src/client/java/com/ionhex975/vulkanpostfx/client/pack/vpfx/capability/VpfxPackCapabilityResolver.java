package com.ionhex975.vulkanpostfx.client.pack.vpfx.capability;

import com.ionhex975.vulkanpostfx.client.pack.vpfx.VpfxPackManifest;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.VpfxPassInput;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.VpfxRuntimeGraph;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.VpfxRuntimePassNode;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.VpfxTargetDefinition;
import com.ionhex975.vulkanpostfx.client.runtime.texture.dynamic.VpfxRuntimeTextureBus;

import java.util.ArrayList;
import java.util.List;

/**
 * THE single source of truth for pack capability requirements (1.16.0).
 *
 * Merges explicit manifest declarations (features.required/optional plus the legacy
 * "capabilities" booleans) with requirements inferred from the VALIDATED RuntimeGraph.
 * Native selector, PostChain orchestration, loader validation and tests must all call
 * this — nobody re-implements inference or guesses from raw JSON.
 *
 * Explicit declarations never weaken inference: a graph that uses history targets gets
 * HISTORY_TARGET required even if the author declared nothing, and an author-declared
 * optional that the graph hard-depends on is promoted to required with a warning.
 */
public final class VpfxPackCapabilityResolver {

    private VpfxPackCapabilityResolver() {
    }

    public static VpfxCapabilityRequirements resolve(VpfxPackManifest manifest, VpfxRuntimeGraph graph) {
        VpfxCapabilityRequirements.Builder builder = VpfxCapabilityRequirements.builder();

        // 1) Explicit declarations first (so inference can promote optionals).
        if (manifest != null) {
            for (VpfxCapability capability : manifest.getDeclaredRequiredFeatures()) {
                builder.requireExplicit(capability, "manifest", "features.required declares '" + capability.jsonName() + "'");
            }
            for (VpfxCapability capability : manifest.getDeclaredOptionalFeatures()) {
                if (builder.isRequired(capability)) {
                    builder.warning("capability '" + capability.jsonName()
                            + "' is declared both required and optional; required wins");
                    continue;
                }
                builder.optionalExplicit(capability, "manifest", "features.optional declares '" + capability.jsonName() + "'");
            }

            // Legacy capabilities booleans remain first-class explicit declarations.
            if (manifest.getCapabilities() != null) {
                if (manifest.getCapabilities().isSceneDepth()) {
                    requireMerged(builder, VpfxCapability.SCENE_DEPTH, "manifest", "capabilities.scene_depth=true");
                }
                if (manifest.getCapabilities().isShadowDepth()) {
                    requireMerged(builder, VpfxCapability.SHADOW_DEPTH, "manifest", "capabilities.shadow_depth=true");
                }
                if (manifest.getCapabilities().isCompute()) {
                    builder.warning("capabilities.compute=true is declared but compute is not supported by any backend yet");
                }
            }
        }

        if (graph == null) {
            builder.warning("no RuntimeGraph available; only explicit declarations were resolved");
            return builder.build();
        }

        // 2) Inference from the validated RuntimeGraph.
        requireMerged(builder, VpfxCapability.BASIC_POST_PROCESS, "graph", "declares " + graph.passCount() + " post-process pass(es)");

        if (graph.passCount() > 1) {
            requireMerged(builder, VpfxCapability.MULTI_PASS, "graph", "declares " + graph.passCount() + " passes");
        }
        if (graph.parameterCount() > 0) {
            requireMerged(builder, VpfxCapability.PARAMETERS, "manifest/graph",
                    "declares " + graph.parameterCount() + " pack parameter(s)");
        }
        if (graph.hasUniformBindings()) {
            requireMerged(builder, VpfxCapability.BUILTIN_UNIFORMS, "graph", "passes declare uniform bindings");
        }

        for (VpfxRuntimePassNode pass : graph.passes()) {
            for (VpfxPassInput input : resolvedInputs(pass)) {
                inferFromInput(builder, pass.passId(), input);
            }
        }

        for (VpfxTargetDefinition target : graph.targets().values()) {
            String source = "target '" + target.getId() + "'";
            requireMerged(builder, VpfxCapability.TARGET_FORMAT_RGBA8, source, "uses the schema's rgba8 target format");
            if (target.isUseDepth()) {
                requireMerged(builder, VpfxCapability.DEPTH_TARGET, source, "declares use_depth=true");
            }
            if (target.isPingPong()) {
                requireMerged(builder, VpfxCapability.CROSS_FRAME_PING_PONG, source, "declares ping_pong=true");
            }
            if (target.isHistory()) {
                requireMerged(builder, VpfxCapability.HISTORY_TARGET, source,
                        target.isPingPong() ? "declares ping_pong=true (implies history)" : "declares history=true");
            }
            if (target.isPersistent()) {
                requireMerged(builder, VpfxCapability.PERSISTENT_TARGET, source,
                        "declares persistent/history/ping_pong storage");
            } else {
                requireMerged(builder, VpfxCapability.TRANSIENT_TARGET, source, "declares a transient target");
            }
        }

        return builder.build();
    }

    private static void inferFromInput(VpfxCapabilityRequirements.Builder builder, String passId, VpfxPassInput input) {
        String source = "pass '" + passId + "'";

        if (input.isTextureInput()) {
            String texture = input.getTexture();
            if (texture == null || texture.isBlank()) {
                return;
            }
            if (VpfxRuntimeTextureBus.isRuntimeBusTexture(texture)) {
                requireMerged(builder, VpfxCapability.NATIVE_TEXTURE_BUS, source,
                        "consumes runtime bus texture '" + texture + "'");
                if (VpfxRuntimeTextureBus.COLORED_LIGHT_VOLUME.equals(texture)) {
                    requireMerged(builder, VpfxCapability.COLORED_LIGHT_VOLUME, source,
                            "consumes the colored light volume atlas");
                }
            } else {
                requireMerged(builder, VpfxCapability.EXTERNAL_TEXTURE_INPUT, source,
                        "consumes external texture '" + texture + "'");
            }
            return;
        }

        String target = input.getTarget();
        if (target == null || target.isBlank()) {
            return;
        }

        requireMerged(builder, VpfxCapability.TARGET_INPUT, source, "samples target '" + target + "'");

        if ("minecraft:scene_color".equals(target) || "minecraft:main".equals(target)) {
            requireMerged(builder, VpfxCapability.SCENE_COLOR, source, "consumes " + target);
            if (input.isUseDepthBuffer()) {
                requireMerged(builder, VpfxCapability.SCENE_DEPTH, source,
                        "consumes " + target + " with use_depth_buffer=true");
            }
        } else if ("minecraft:scene_depth".equals(target) || "vulkanpostfx:scene_depth".equals(target)) {
            requireMerged(builder, VpfxCapability.SCENE_DEPTH, source, "consumes " + target);
        } else if ("minecraft:shadow_depth".equals(target) || "vulkanpostfx:shadow_depth".equals(target)) {
            requireMerged(builder, VpfxCapability.SHADOW_DEPTH, source, "consumes " + target);
        } else if (target.startsWith("history:")) {
            requireMerged(builder, VpfxCapability.HISTORY_TARGET, source, "consumes " + target);
        } else if (input.isUseDepthBuffer()) {
            requireMerged(builder, VpfxCapability.DEPTH_TARGET, source,
                    "consumes '" + target + "' with use_depth_buffer=true");
        }
    }

    /** Inference entry that respects explicit optional declarations by promoting them. */
    private static void requireMerged(
            VpfxCapabilityRequirements.Builder builder,
            VpfxCapability capability,
            String source,
            String detail
    ) {
        if (builder.isOptional(capability)) {
            builder.promoteOptionalToRequired(capability, source, detail);
            return;
        }
        if (!builder.isRequired(capability)) {
            builder.requireInferred(capability, source, detail);
        } else {
            // Already required (explicitly or by earlier inference) — just add evidence.
            builder.requireInferred(capability, source, detail);
        }
    }

    private static List<VpfxPassInput> resolvedInputs(VpfxRuntimePassNode pass) {
        if (!pass.inputs().isEmpty()) {
            return pass.inputs();
        }
        List<VpfxPassInput> fallback = new ArrayList<>();
        for (String target : pass.inputTargets()) {
            fallback.add(new VpfxPassInput(null, target, null, false));
        }
        for (String texture : pass.inputTextures()) {
            fallback.add(new VpfxPassInput(null, null, texture, false));
        }
        return fallback;
    }
}
