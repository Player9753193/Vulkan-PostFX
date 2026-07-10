package com.ionhex975.vulkanpostfx.client.runtime.nativevpfx;

import com.ionhex975.vulkanpostfx.VulkanPostFX;
import com.ionhex975.vulkanpostfx.client.diagnostics.VpfxDiagnosticsConfig;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.VpfxGraphDefinition;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.VpfxPackManifest;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.VpfxPassDefinition;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.VpfxPassInput;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.VpfxTargetDefinition;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.VpfxRuntimeGraph;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.VpfxRuntimePassNode;
import com.ionhex975.vulkanpostfx.client.runtime.VpfxActiveEffectSession;
import com.ionhex975.vulkanpostfx.client.runtime.VpfxActiveEffectSessionManager;
import com.ionhex975.vulkanpostfx.client.runtime.vpfx.VpfxPostChainBackend;
import com.ionhex975.vulkanpostfx.client.runtime.texture.dynamic.VpfxRuntimeTextureBus;
import com.ionhex975.vulkanpostfx.client.runtime.vpfx.VpfxRuntimeBackend;

public final class VpfxNativeRuntimeSupport {

    private static final String SYSTEM_PROPERTY = "vulkanpostfx.vpfx.nativeRuntime";
    private static final String SYSTEM_PROPERTY_EXECUTE = "vulkanpostfx.vpfx.nativeRuntime.execute";
    private static final String SYSTEM_PROPERTY_FORCE = "vulkanpostfx.vpfx.nativeRuntime.force";

    /**
     * Runtime backend priority only.
     *
     * Default policy is native-first:
     * - If the selected VPFX pack passes the native framegraph support check, use the native backend.
     * - If the selected pack does not pass the native support check, fall back to minecraft_postchain.
     * - If the user explicitly sets -Dvulkanpostfx.vpfx.nativeRuntime=false, force minecraft_postchain.
     *
     * This class only decides backend priority. It must not change native execution semantics,
     * PostChain execution, shaders, vignette behavior, or shadow rendering.
     */
    private static final boolean DEFAULT_NATIVE_RUNTIME_ENABLED = true;

    private static boolean executeFlagLogged;
    private static boolean flagVisibilityLogged;
    private static boolean executeImpliesNativeLogged;
    private static boolean defaultNativeRuntimeLogged;

    private VpfxNativeRuntimeSupport() {
    }

    private static void logFlagVisibilityOnce() {
        if (flagVisibilityLogged) {
            return;
        }

        flagVisibilityLogged = true;

        String nativeRuntimeRaw = System.getProperty(SYSTEM_PROPERTY);
        String executeRaw = System.getProperty(SYSTEM_PROPERTY_EXECUTE);
        String forceRaw = System.getProperty(SYSTEM_PROPERTY_FORCE);

        boolean execute = Boolean.getBoolean(SYSTEM_PROPERTY_EXECUTE);
        boolean force = Boolean.getBoolean(SYSTEM_PROPERTY_FORCE);
        boolean nativeRequested = isNativeRuntimeRequested();

        VulkanPostFX.LOGGER.info(
                "[{}] VPFX Native Runtime flags: nativeRuntimeProperty={}, nativeRuntimeDefaultEnabled={}, nativeRuntimeEffective={}, nativeRuntime.execute={}, nativeRuntime.force={}, isExecuteEnabled={}",
                VulkanPostFX.MOD_ID,
                nativeRuntimeRaw == null ? "<unset>" : nativeRuntimeRaw,
                DEFAULT_NATIVE_RUNTIME_ENABLED,
                nativeRequested,
                executeRaw == null ? execute : executeRaw,
                forceRaw == null ? force : forceRaw,
                isExecuteEnabled()
        );

        if (nativeRuntimeRaw == null && DEFAULT_NATIVE_RUNTIME_ENABLED && !defaultNativeRuntimeLogged) {
            defaultNativeRuntimeLogged = true;
            VulkanPostFX.LOGGER.info(
                    "[{}] VPFX Native Runtime defaults to native-first priority. Use -D{}=false to force minecraft_postchain.",
                    VulkanPostFX.MOD_ID,
                    SYSTEM_PROPERTY
            );
        }
    }

    public static VpfxRuntimeBackend selectBackend(VpfxPackManifest manifest, VpfxGraphDefinition graph) {
        return selectBackendResult(manifest, graph).backend();
    }

    public static VpfxRuntimeBackend selectBackend(VpfxPackManifest manifest, VpfxRuntimeGraph runtimeGraph) {
        return selectBackendResult(manifest, runtimeGraph).backend();
    }

    /**
     * 1.16.0 capability-aware backend selection state machine.
     *
     * resolveRequirements → evaluate native compatibility (capability profile + structural
     * graph check) → evaluate PostChain compatibility → apply manifest backend policy →
     * produce a selection result carrying the full capability picture. Selection is
     * stateless per activation; a previous native failure never influences it.
     */
    public static VpfxBackendSelectionResult selectBackendResult(VpfxPackManifest manifest, VpfxRuntimeGraph runtimeGraph) {
        logFlagVisibilityOnce();

        String packId = manifest == null ? "unknown" : manifest.getPackId();
        boolean nativeRequested = isNativeRuntimeRequested();
        boolean force = Boolean.getBoolean(SYSTEM_PROPERTY_FORCE);

        com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxCapabilityRequirements requirements =
                com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxPackCapabilityResolver
                        .resolve(manifest, runtimeGraph);
        var nativeProfile = com.ionhex975.vulkanpostfx.client.pack.vpfx.capability
                .VpfxBackendCapabilityProfile.nativeProfile();
        var postChainProfile = com.ionhex975.vulkanpostfx.client.pack.vpfx.capability
                .VpfxBackendCapabilityProfile.postChainProfile();
        var environment = com.ionhex975.vulkanpostfx.client.pack.vpfx.capability
                .VpfxBackendCapabilityProfile.OPTIMISTIC;

        com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxBackendCompatibilityResult nativeCompat =
                nativeProfile.evaluate(requirements, environment);
        // The structural RuntimeGraph support check stays part of native compatibility.
        VpfxNativeRuntimeSupportResult structural = check(runtimeGraph, manifest);
        if (!structural.isSupported() && nativeCompat.compatible()) {
            nativeCompat = com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxBackendCompatibilityResult
                    .builder(nativeProfile.backendId())
                    .requiredCapabilities(requirements.required())
                    .supportedCapabilities(nativeCompat.supportedCapabilities())
                    .conditionalFailure(
                            com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxCapability.NATIVE_FRAMEGRAPH,
                            structural.reason())
                    .build();
        }
        com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxBackendCompatibilityResult postCompat =
                postChainProfile.evaluate(requirements, environment);

        var policy = manifest == null
                ? com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxBackendPolicy.DEFAULT
                : manifest.getBackendPolicy();

        boolean nativeUsable = nativeRequested && nativeCompat.compatible();
        boolean postChainUsable = postCompat.compatible();
        boolean fallbackAllowed = policy.fallbackAllowsPostChain() && postChainUsable;
        String fallbackRejection = !policy.fallbackAllowsPostChain()
                ? "backend.fallback=" + policy.fallback().jsonName() + " forbids the PostChain fallback"
                : (!postChainUsable ? postCompat.recommendation() : null);

        VpfxBackendSelectionResult selection;
        switch (policy.preferred()) {
            case POSTCHAIN -> {
                if (postChainUsable) {
                    selection = VpfxBackendSelectionResult.capabilityAware(
                            new VpfxPostChainBackend(), false, nativeCompat.compatible(), false,
                            VpfxBackendSelectionResult.STAGE_NONE,
                            "backend.preferred=postchain",
                            requirements, nativeCompat, postCompat,
                            false, "postchain selected by preference; no further fallback");
                } else if (policy.fallback() == com.ionhex975.vulkanpostfx.client.pack.vpfx.capability
                        .VpfxBackendPolicy.Fallback.AUTO && nativeUsable) {
                    selection = VpfxBackendSelectionResult.capabilityAware(
                            new VpfxNativeRuntimeBackend(false), true, true, true,
                            VpfxBackendSelectionResult.STAGE_BACKEND_COMPATIBILITY,
                            "preferred postchain incompatible (" + postCompat.recommendation()
                                    + "); fallback=auto selected native",
                            requirements, nativeCompat, postCompat,
                            false, "postchain already incompatible");
                } else {
                    selection = VpfxBackendSelectionResult.packRejected(
                            new VpfxPostChainBackend(),
                            "preferred postchain incompatible and no usable fallback: " + postCompat.recommendation(),
                            requirements, nativeCompat, postCompat);
                }
            }
            case NATIVE, AUTO -> {
                if (nativeUsable || (force && nativeRequested)) {
                    boolean forced = !nativeUsable;
                    selection = VpfxBackendSelectionResult.capabilityAware(
                            new VpfxNativeRuntimeBackend(forced), true, nativeCompat.compatible(), false,
                            VpfxBackendSelectionResult.STAGE_NONE,
                            forced ? "force flag selected native despite: " + nativeCompat.recommendation() : "none",
                            requirements, nativeCompat, postCompat,
                            fallbackAllowed, fallbackRejection);
                } else if (postChainUsable && policy.fallbackAllowsPostChain()) {
                    // Compatibility selection, NOT a native runtime failure.
                    String reason = nativeRequested
                            ? "native incompatible for this activation: " + nativeCompat.recommendation()
                            : "native runtime priority disabled by property";
                    selection = VpfxBackendSelectionResult.capabilityAware(
                            new VpfxPostChainBackend(), nativeRequested, false, true,
                            nativeRequested
                                    ? VpfxBackendSelectionResult.STAGE_BACKEND_COMPATIBILITY
                                    : VpfxBackendSelectionResult.STAGE_NATIVE_DISABLED,
                            reason,
                            requirements, nativeCompat, postCompat,
                            false, "already running on the PostChain fallback");
                } else {
                    selection = VpfxBackendSelectionResult.packRejected(
                            new VpfxPostChainBackend(),
                            "no compatible backend: native=" + nativeCompat.recommendation()
                                    + "; postchain=" + postCompat.recommendation()
                                    + (policy.fallbackAllowsPostChain() ? "" : "; fallback=" + policy.fallback().jsonName()),
                            requirements, nativeCompat, postCompat);
                }
            }
            default -> throw new IllegalStateException("unhandled backend preference: " + policy.preferred());
        }

        VulkanPostFX.LOGGER.info(
                "[{}] VPFX 1.16 backend selection for pack '{}': backend={}, preferred={}, fallback={}, "
                        + "nativeCompatible={}, postChainCompatible={}, fallbackAllowed={}, packRejected={}, required={}",
                VulkanPostFX.MOD_ID,
                packId,
                selection.backend() == null ? "none" : selection.backend().id(),
                policy.preferred().jsonName(),
                policy.fallback().jsonName(),
                nativeCompat.compatible(),
                postCompat.compatible(),
                selection.fallbackAllowed(),
                selection.packRejected(),
                requirements.required().size()
        );
        if (selection.packRejected() || !selection.fallbackAllowed()) {
            VulkanPostFX.LOGGER.warn(
                    "[{}] VPFX 1.16 compatibility report for pack '{}':\n{}",
                    VulkanPostFX.MOD_ID,
                    packId,
                    selection.compatibilityReport()
            );
        }
        return selection;
    }

    public static VpfxBackendSelectionResult selectBackendResult(VpfxPackManifest manifest, VpfxGraphDefinition graph) {
        logFlagVisibilityOnce();

        // Native-first selection is intentionally stateless with respect to pack id.
        // A previous native failure must not blacklist this pack. Each call re-checks support and
        // returns either a native backend or a PostChain fallback for this activation only.
        String packId = manifest == null ? "unknown" : manifest.getPackId();
        boolean nativeRequested = isNativeRuntimeRequested();
        if (!nativeRequested) {
            String reason = "native runtime priority disabled by property; selecting minecraft_postchain";
            VulkanPostFX.LOGGER.info(
                    "[{}] VPFX Native Runtime priority disabled by property. Selecting minecraft_postchain for pack '{}'.",
                    VulkanPostFX.MOD_ID,
                    packId
            );
            return VpfxBackendSelectionResult.postChainSelected(new VpfxPostChainBackend(), reason);
        }

        VpfxNativeRuntimeSupportResult result = check(graph, manifest);
        boolean force = Boolean.getBoolean(SYSTEM_PROPERTY_FORCE);

        if (result.isSupported()) {
            VulkanPostFX.LOGGER.info(
                    "[{}] VPFX Native Runtime NR-2.3: support check PASSED for pack '{}'. "
                            + "Selecting native framegraph backend and bypassing minecraft_postchain at render time.",
                    VulkanPostFX.MOD_ID,
                    packId
            );
            return VpfxBackendSelectionResult.nativeSelected(new VpfxNativeRuntimeBackend(false));
        }

        if (force) {
            VulkanPostFX.LOGGER.warn(
                    "[{}] VPFX Native Runtime NR-2.3: support check FAILED for pack '{}': {}. "
                            + "Force flag is enabled, so native backend will still be selected. "
                            + "If native preparation or execution fails, VPFX will still fall back to minecraft_postchain.",
                    VulkanPostFX.MOD_ID,
                    packId,
                    result.reason()
            );
            return VpfxBackendSelectionResult.nativeForced(new VpfxNativeRuntimeBackend(true), result.reason());
        }

        String fallbackReason = result.reason();
        VulkanPostFX.LOGGER.warn(
                "[{}] VPFX Native Runtime NR-2.3: support check FAILED for pack '{}': {}. Falling back to minecraft_postchain.",
                VulkanPostFX.MOD_ID,
                packId,
                fallbackReason
        );
        return VpfxBackendSelectionResult.postChainFallback(
                new VpfxPostChainBackend(),
                true,
                false,
                VpfxBackendSelectionResult.STAGE_SUPPORT_CHECK,
                fallbackReason
        );
    }

    public static VpfxNativeRuntimeSupportResult check(VpfxRuntimeGraph graph, VpfxPackManifest manifest) {
        if (graph == null) {
            return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: null runtime graph");
        }

        if (graph.passes().isEmpty()) {
            return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: runtime graph has no passes");
        }

        boolean writesMain = false;
        for (VpfxRuntimePassNode pass : graph.passes()) {
            if (pass.vertexShader() == null || pass.vertexShader().isBlank()
                    || pass.fragmentShader() == null || pass.fragmentShader().isBlank()) {
                return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: pass has blank shader reference");
            }

            if (pass.inputs().isEmpty() && pass.inputTargets().isEmpty() && pass.inputTextures().isEmpty()) {
                return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: pass has no inputs");
            }

            java.util.List<VpfxPassInput> inputs = !pass.inputs().isEmpty()
                    ? pass.inputs()
                    : rebuildInputsForRuntimeCheck(pass);

            for (VpfxPassInput input : inputs) {
                if (input.isTextureInput()) {
                    if (input.isUseDepthBuffer()) {
                        return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: texture input does not support use_depth_buffer=true");
                    }

                    String texture = input.getTexture();
                    if (texture == null || texture.isBlank()) {
                        return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: blank texture input");
                    }
                    if ((manifest == null || !manifest.getTextures().containsKey(texture))
                            && !VpfxRuntimeTextureBus.isRuntimeBusTexture(texture)) {
                        return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: undeclared texture input: " + texture);
                    }
                    continue;
                }

                String target = input.getTarget();
                if (target == null || target.isBlank()) {
                    return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: blank input target");
                }

                if (target.startsWith("history:")) {
                    if (input.isUseDepthBuffer()) {
                        return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: history input does not support use_depth_buffer=true: " + target);
                    }

                    String baseTargetId = target.substring("history:".length());
                    VpfxTargetDefinition definition = graph.targets().get(baseTargetId);
                    if (definition == null) {
                        return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: history input refers to undeclared target: " + baseTargetId);
                    }
                    if (!definition.isHistory()) {
                        return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: history input requires target history=true or ping_pong=true: " + baseTargetId);
                    }
                }

                if (target.contains("shadow") && !isShadowDepthTarget(target)) {
                    return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: unknown shadow input target: " + target);
                }

                if (target.contains("depth") && !isSceneDepthTarget(target) && !isShadowDepthTarget(target)) {
                    return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: unknown depth input target: " + target);
                }

                if (!isBuiltInReadableTarget(target)
                        && !graph.targets().containsKey(target)
                        && !target.startsWith("history:")) {
                    return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: input target is not declared: " + target);
                }

                if (input.isUseDepthBuffer()) {
                    String depthValidationError = validateDepthInputTarget(target, graph.targets());
                    if (depthValidationError != null) {
                        return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: " + depthValidationError);
                    }
                }
            }

            String output = pass.outputTarget();
            if (output == null || output.isBlank()) {
                return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: pass has blank output");
            }
            if ("minecraft:main".equals(output)) {
                writesMain = true;
            } else if (!graph.targets().containsKey(output)) {
                return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: output target is not declared: " + output);
            }
        }

        if (!writesMain) {
            return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: graph does not write to minecraft:main");
        }

        return VpfxNativeRuntimeSupportResult.supported();
    }

    public static VpfxNativeRuntimeSupportResult check(VpfxGraphDefinition graph, VpfxPackManifest manifest) {
        if (graph == null) {
            return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: null graph");
        }

        if (graph.getPasses().isEmpty()) {
            return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: graph has no passes");
        }

        boolean writesMain = false;
        for (VpfxPassDefinition pass : graph.getPasses()) {
            if (pass.getVertexShader() == null || pass.getVertexShader().isBlank()
                    || pass.getFragmentShader() == null || pass.getFragmentShader().isBlank()) {
                return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: pass has blank shader reference");
            }

            if (pass.getInputs().isEmpty()) {
                return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: pass has no inputs");
            }

            for (VpfxPassInput input : pass.getInputs()) {
                if (input.isTextureInput()) {
                    if (input.isUseDepthBuffer()) {
                        return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: texture input does not support use_depth_buffer=true");
                    }

                    String texture = input.getTexture();
                    if (texture == null || texture.isBlank()) {
                        return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: blank texture input");
                    }
                    if ((manifest == null || !manifest.getTextures().containsKey(texture))
                            && !VpfxRuntimeTextureBus.isRuntimeBusTexture(texture)) {
                        return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: undeclared texture input: " + texture);
                    }
                    continue;
                }

                String target = input.getTarget();
                if (target == null || target.isBlank()) {
                    return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: blank input target");
                }

                if (target.startsWith("history:")) {
                    if (input.isUseDepthBuffer()) {
                        return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: history input does not support use_depth_buffer=true: " + target);
                    }

                    String baseTargetId = target.substring("history:".length());
                    VpfxTargetDefinition definition = graph.getTargets().get(baseTargetId);
                    if (definition == null) {
                        return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: history input refers to undeclared target: " + baseTargetId);
                    }
                    if (!definition.isHistory()) {
                        return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: history input requires target history=true or ping_pong=true: " + baseTargetId);
                    }
                    continue;
                }

                if (target.contains("shadow") && !isShadowDepthTarget(target)) {
                    return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: unknown shadow input target: " + target);
                }
                if (target.contains("depth") && !isSceneDepthTarget(target) && !isShadowDepthTarget(target)) {
                    return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: unknown depth input target: " + target);
                }

                if (!"minecraft:main".equals(target)
                        && !"minecraft:scene_color".equals(target)
                        && !isSceneDepthTarget(target)
                        && !isShadowDepthTarget(target)
                        && !graph.getTargets().containsKey(target)) {
                    return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: input target is not declared: " + target);
                }

                if (input.isUseDepthBuffer()) {
                    String depthValidationError = validateDepthInputTarget(target, graph);
                    if (depthValidationError != null) {
                        return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: " + depthValidationError);
                    }
                }
            }

            String output = pass.getOutput();
            if (output == null || output.isBlank()) {
                return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: pass has blank output");
            }
            if ("minecraft:main".equals(output)) {
                writesMain = true;
            } else if (!graph.getTargets().containsKey(output)) {
                return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: output target is not declared: " + output);
            }
        }

        if (!writesMain) {
            return VpfxNativeRuntimeSupportResult.unsupported("native framegraph unsupported: graph does not write to minecraft:main");
        }

        return VpfxNativeRuntimeSupportResult.supported();
    }


    private static java.util.List<VpfxPassInput> rebuildInputsForRuntimeCheck(VpfxRuntimePassNode pass) {
        java.util.List<VpfxPassInput> inputs = new java.util.ArrayList<>();
        for (String target : pass.inputTargets()) {
            inputs.add(new VpfxPassInput(null, target, null, false));
        }
        for (String texture : pass.inputTextures()) {
            inputs.add(new VpfxPassInput(null, null, texture, false));
        }
        return inputs;
    }

    private static boolean isBuiltInReadableTarget(String target) {
        return "minecraft:main".equals(target)
                || "minecraft:scene_color".equals(target)
                || isSceneDepthTarget(target)
                || isShadowDepthTarget(target);
    }

    private static String validateDepthInputTarget(String target, java.util.Map<String, VpfxTargetDefinition> targets) {
        if ("minecraft:main".equals(target)
                || "minecraft:scene_color".equals(target)
                || isSceneDepthTarget(target)
                || isShadowDepthTarget(target)) {
            return null;
        }

        VpfxTargetDefinition targetDefinition = targets.get(target);
        if (targetDefinition == null) {
            return "use_depth_buffer=true target is not declared: " + target;
        }
        if (!targetDefinition.isUseDepth()) {
            return "use_depth_buffer=true but target is not declared with use_depth=true: " + target;
        }
        return null;
    }

    private static String validateDepthInputTarget(String target, VpfxGraphDefinition graph) {
        if ("minecraft:main".equals(target)
                || "minecraft:scene_color".equals(target)
                || isSceneDepthTarget(target)
                || isShadowDepthTarget(target)) {
            return null;
        }

        VpfxTargetDefinition targetDefinition = graph.getTargets().get(target);
        if (targetDefinition == null) {
            return "use_depth_buffer=true target is not declared: " + target;
        }
        if (!targetDefinition.isUseDepth()) {
            return "use_depth_buffer=true but target is not declared with use_depth=true: " + target;
        }
        return null;
    }

    private static boolean isSceneDepthTarget(String target) {
        return "vulkanpostfx:scene_depth".equals(target)
                || "minecraft:scene_depth".equals(target);
    }

    private static boolean isShadowDepthTarget(String target) {
        return "vulkanpostfx:shadow_depth".equals(target)
                || "minecraft:shadow_depth".equals(target);
    }

    public static boolean isNativeRuntimeRequested() {
        boolean execute = Boolean.getBoolean(SYSTEM_PROPERTY_EXECUTE);
        boolean force = Boolean.getBoolean(SYSTEM_PROPERTY_FORCE);

        if (force) {
            return true;
        }

        if (execute) {
            if (!Boolean.getBoolean(SYSTEM_PROPERTY) && !executeImpliesNativeLogged) {
                executeImpliesNativeLogged = true;
                VulkanPostFX.LOGGER.warn(
                        "[{}] VPFX Native Runtime: -D{}=true was set without -D{}=true. "
                                + "For native activation, execute=true will imply nativeRuntime=true.",
                        VulkanPostFX.MOD_ID,
                        SYSTEM_PROPERTY_EXECUTE,
                        SYSTEM_PROPERTY
                );
            }
            return true;
        }

        String nativeRuntimeRaw = System.getProperty(SYSTEM_PROPERTY);
        if (nativeRuntimeRaw != null) {
            return Boolean.parseBoolean(nativeRuntimeRaw);
        }

        return DEFAULT_NATIVE_RUNTIME_ENABLED;
    }

    public static boolean isExecuteRequested() {
        return Boolean.getBoolean(SYSTEM_PROPERTY_EXECUTE);
    }

    /**
     * Activation-scoped native execution gate (NR-3.3 regression fix).
     *
     * The ONLY veto sources are the given session's own state and the JVM flags. The
     * PostFxRuntimeState fallback mirror is deliberately NOT consulted: it is a HUD /
     * compatibility mirror, and reading it here previously let a previous activation's
     * failure leak into the next activation of the same pack (permanent PostChain lock).
     */
    public static boolean isExecutionAllowedForSession(VpfxActiveEffectSession session) {
        if (session == null || !session.active()) {
            return false;
        }
        if (session.nativeFallbackActive()) {
            // This activation already failed natively; per-session fallback, no per-frame retry.
            return false;
        }
        VpfxRuntimeBackend backend = session.activeBackend();
        if (backend != null && backend.capabilities() != null && backend.capabilities().nativeRuntime()) {
            return true;
        }
        return isNativeRuntimeRequested() && Boolean.getBoolean(SYSTEM_PROPERTY_EXECUTE);
    }

    public static boolean isExecuteEnabled() {
        // Source of truth is the current activation's session, never the PostFxRuntimeState
        // mirror (see isExecutionAllowedForSession). Without an active session (activation
        // in progress, diagnostics), fall back to pure flag logic.
        VpfxActiveEffectSession session = VpfxActiveEffectSessionManager.getActiveSession();
        if (session != null && session.active()) {
            return isExecutionAllowedForSession(session);
        }

        boolean nativeRuntimeEnabled = isNativeRuntimeRequested();
        boolean executeEnabled = Boolean.getBoolean(SYSTEM_PROPERTY_EXECUTE);

        if (!executeEnabled) {
            return false;
        }

        if (!nativeRuntimeEnabled) {
            if (!executeFlagLogged) {
                executeFlagLogged = true;
                VulkanPostFX.LOGGER.warn(
                        "[{}] VPFX Native Runtime: -D{}=true is ignored because native runtime was not requested.",
                        VulkanPostFX.MOD_ID,
                        SYSTEM_PROPERTY_EXECUTE
                );
            }
            return false;
        }

        return true;
    }

    public static void runDryRunCheck(VpfxPackManifest manifest, VpfxRuntimeGraph runtimeGraph) {
        logFlagVisibilityOnce();

        if (!isNativeRuntimeRequested() || !VpfxDiagnosticsConfig.legacyNativeDiagnosticsEnabled()) {
            return;
        }

        VulkanPostFX.LOGGER.info(
                "[{}] VPFX Native Runtime NR-2.5: legacy dry-run/support diagnostics enabled for RuntimeGraph",
                VulkanPostFX.MOD_ID
        );

        VpfxNativeRuntimeSupportResult result = check(runtimeGraph, manifest);

        if (result.isSupported()) {
            VulkanPostFX.LOGGER.info(
                    "[{}] VPFX Native Runtime NR-2.5: pack '{}' (id={}) RuntimeGraph is COMPATIBLE with native framegraph backend.",
                    VulkanPostFX.MOD_ID,
                    manifest == null ? "unknown" : manifest.getName(),
                    manifest == null ? "unknown" : manifest.getPackId()
            );
        } else {
            VulkanPostFX.LOGGER.info(
                    "[{}] VPFX Native Runtime NR-2.5: pack '{}' (id={}) RuntimeGraph is NOT compatible with native framegraph backend: {}.",
                    VulkanPostFX.MOD_ID,
                    manifest == null ? "unknown" : manifest.getName(),
                    manifest == null ? "unknown" : manifest.getPackId(),
                    result.reason()
            );
        }
    }

    public static void runDryRunCheck(VpfxPackManifest manifest, VpfxGraphDefinition graph) {
        logFlagVisibilityOnce();

        if (!isNativeRuntimeRequested() || !VpfxDiagnosticsConfig.legacyNativeDiagnosticsEnabled()) {
            return;
        }

        VulkanPostFX.LOGGER.info(
                "[{}] VPFX Native Runtime NR-2.3: legacy dry-run/support diagnostics enabled",
                VulkanPostFX.MOD_ID
        );

        VpfxNativeRuntimeSupportResult result = check(graph, manifest);

        if (result.isSupported()) {
            VulkanPostFX.LOGGER.info(
                    "[{}] VPFX Native Runtime NR-2.3: pack '{}' (id={}) is COMPATIBLE with native framegraph backend.",
                    VulkanPostFX.MOD_ID,
                    manifest == null ? "unknown" : manifest.getName(),
                    manifest == null ? "unknown" : manifest.getPackId()
            );
        } else {
            VulkanPostFX.LOGGER.info(
                    "[{}] VPFX Native Runtime NR-2.3: pack '{}' (id={}) is NOT compatible with native framegraph backend: {}.",
                    VulkanPostFX.MOD_ID,
                    manifest == null ? "unknown" : manifest.getName(),
                    manifest == null ? "unknown" : manifest.getPackId(),
                    result.reason()
            );
        }
    }
}
