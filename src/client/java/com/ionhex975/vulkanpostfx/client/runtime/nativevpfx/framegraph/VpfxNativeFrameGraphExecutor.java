package com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.framegraph;

import com.ionhex975.vulkanpostfx.VulkanPostFX;
import com.ionhex975.vulkanpostfx.client.depth.VpfxSceneDepthProvider;
import com.ionhex975.vulkanpostfx.client.depth.VpfxSceneDepthState;
import com.ionhex975.vulkanpostfx.client.pack.ActiveShaderPackManager;
import com.ionhex975.vulkanpostfx.client.pack.ShaderPackContainer;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.VpfxRuntimeGraph;
import com.ionhex975.vulkanpostfx.client.runtime.VpfxActiveEffectSession;
import com.ionhex975.vulkanpostfx.client.runtime.VpfxActiveEffectSessionManager;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.VpfxNativeExecutionResult;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.VpfxNativeFailureStage;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.VpfxRuntimeIdentity;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.VpfxRuntimeIdentityValidator;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.graph.VpfxNativeGraphPlanResult;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.graph.VpfxNativeGraphPlanner;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.graph.VpfxNativeInputBinding;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.graph.VpfxNativePassNode;
import com.ionhex975.vulkanpostfx.client.runtime.texture.VpfxRuntimeTextureDescriptor;
import com.ionhex975.vulkanpostfx.client.runtime.texture.VpfxRuntimeTextureRegistry;
import com.ionhex975.vulkanpostfx.client.runtime.zip.RuntimeZipPackState;
import com.ionhex975.vulkanpostfx.client.shadow.VpfxShadowDepthProvider;
import com.ionhex975.vulkanpostfx.client.shadow.VpfxShadowDepthState;
import com.ionhex975.vulkanpostfx.client.shader.uniform.VpfxBuiltinUniformBuffer;
import com.ionhex975.vulkanpostfx.client.params.VpfxParameterUniformBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTextureView;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import org.joml.Vector4f;
import org.joml.Vector4fc;

import java.util.Optional;
import java.util.OptionalDouble;

public final class VpfxNativeFrameGraphExecutor {
    private static String lastLoggedSuccessSignature = "";

    private VpfxNativeFrameGraphExecutor() {
    }

    public static VpfxNativeExecutionResult execute(Minecraft minecraft) {
        if (minecraft == null || minecraft.gameRenderer == null) {
            return failed("Minecraft or GameRenderer unavailable", VpfxNativeFailureStage.MAIN_TARGET_UNAVAILABLE);
        }

        if (!RenderSystem.isOnRenderThread()) {
            return failed("native framegraph must execute on render thread", VpfxNativeFailureStage.NOT_RENDER_THREAD);
        }

        RenderTarget mainTarget = minecraft.gameRenderer.mainRenderTarget();
        if (mainTarget == null || mainTarget.width <= 0 || mainTarget.height <= 0) {
            return failed("mainRenderTarget unavailable or invalid", VpfxNativeFailureStage.MAIN_TARGET_UNAVAILABLE);
        }

        ShaderPackContainer activePack = ActiveShaderPackManager.getActivePack();
        if (activePack == null || !activePack.isVpfxNativePack() || activePack.vpfxDefinition() == null) {
            return failed("active VPFX native pack unavailable", VpfxNativeFailureStage.USER_PIPELINE_RESOLVE);
        }

        VpfxRuntimeGraph sourceGraph = activePack.vpfxDefinition().getRuntimeGraph();
        if (sourceGraph == null) {
            return failed("active VPFX RuntimeGraph unavailable", VpfxNativeFailureStage.USER_PIPELINE_RESOLVE);
        }

        String runtimeNamespace = RuntimeZipPackState.getRuntimeNamespace();
        if (runtimeNamespace == null || runtimeNamespace.isBlank()) {
            return failed("runtime namespace unavailable", VpfxNativeFailureStage.USER_PIPELINE_RESOLVE);
        }

        // NR-3.0: borrow session-scoped reusable targets from the active session so
        // scene_color snapshots and transient graph targets survive across frames.
        VpfxActiveEffectSession activeSession = VpfxActiveEffectSessionManager.getActiveSession();
        VpfxNativeTargetResourceSession sessionResources = activeSession.targetResourceSession();

        if (sessionResources == null) {
            // NR-3.2: the native framegraph is session-only; there is no legacy
            // session-less allocation path anymore.
            return failed(
                    "native framegraph requires an active session with target resources",
                    VpfxNativeFailureStage.TARGET_RESOURCES_DISPOSED
            );
        }

        // NR-3.4: gather this frame's full activation identity and cross-check it against
        // the active session BEFORE planning or allocating anything. A namespace-only check
        // (the previous NR-3.1 check) can pass even when the session is stale in every other
        // respect — e.g. re-selecting the same pack keeps the same runtime namespace but gets
        // a new activationGeneration — so all five identity fields are compared together. See
        // VpfxRuntimeIdentityValidator for why "just compare runtimeNamespace" is insufficient.
        VpfxRuntimeIdentity expectedIdentity = VpfxRuntimeIdentity.fromSession(activeSession);
        VpfxRuntimeIdentity actualIdentity = VpfxRuntimeIdentity.fromGlobalState(
                activePack.manifest().id(),
                RuntimeZipPackState.getExternalPostEffectId(),
                runtimeNamespace,
                sourceGraph,
                VpfxActiveEffectSessionManager.getActiveSession().activationGeneration()
        );
        VpfxRuntimeIdentityValidator.Result identityCheck =
                VpfxRuntimeIdentityValidator.validate(expectedIdentity, actualIdentity);
        if (!identityCheck.consistent()) {
            return failed(
                    "runtime identity mismatch before native execution: " + identityCheck.detail(),
                    VpfxNativeFailureStage.IDENTITY_MISMATCH
            );
        }

        if (sessionResources.disposed()) {
            // NR-3.1: never silently return to legacy per-frame allocation after a
            // terminal dispose; fail so the session enters its PostChain fallback.
            return failed(
                    "session target resources are disposed; native execution refused",
                    VpfxNativeFailureStage.TARGET_RESOURCES_DISPOSED
            );
        }

        // Identity is confirmed consistent, so planning from activePack/sourceGraph (already
        // fetched above) is guaranteed to plan the same activation the session belongs to.
        VpfxNativeGraphPlanResult plan =
                VpfxNativeGraphPlanner.plan(activePack.vpfxDefinition().getManifest(), sourceGraph);
        if (!plan.planSupported() || plan.runtimeGraph() == null || plan.graphPlan() == null) {
            return VpfxNativeExecutionResult.builder()
                    .attempted(true)
                    .copySucceeded(false)
                    .fallbackReason(plan.unsupportedReason())
                    .failureStage(plan.failureStage())
                    .failureMessage(plan.unsupportedReason())
                    .postChainFallbackExpected(false)
                    .build();
        }

        VpfxNativeGraphPlanResult planned = plan;
        if (planned.inputBindings().contains("scene_depth")) {
            VpfxSceneDepthState depthState = VpfxSceneDepthProvider.currentState();
            if (!depthState.available()) {
                return failed(
                        "scene_depth input requested but scene depth is not available: " + depthState.reason(),
                        VpfxNativeFailureStage.USER_PIPELINE_RESOLVE
                );
            }
        }

        if (planned.inputBindings().contains("shadow_depth")) {
            VpfxShadowDepthState shadowDepthState = VpfxShadowDepthProvider.currentState();
            if (!shadowDepthState.available()) {
                return failed(
                        "shadow_depth input requested but shadow depth is not available: " + shadowDepthState.reason(),
                        VpfxNativeFailureStage.USER_PIPELINE_RESOLVE
                );
            }
        }

        int executedPasses = 0;

        java.util.Set<String> borrowedTextureInputs = new java.util.LinkedHashSet<>();

        try (VpfxNativeTargetPool targetPool = VpfxNativeTargetPool.create(mainTarget, sourceGraph.targets(), sessionResources)) {
            GpuBufferSlice builtins = VpfxBuiltinUniformBuffer.writeAndGetNativeSlice();
            GpuBufferSlice params = VpfxParameterUniformBuffer.writeAndGetNativeSlice();

            for (VpfxNativePassNode pass : plan.graphPlan().plannedPasses()) {
                VpfxNativeFrameTarget outputTarget = resolveOutputTarget(targetPool, pass);
                RenderPipeline pipeline = VpfxNativeFrameGraphPipelineCache.getOrCreate(
                        runtimeNamespace,
                        activePack.vpfxDefinition().getManifest().getPackId(),
                        pass
                );

                // Native clear policy (NR-3.2, see VpfxNativeClearPolicy): transient
                // targets clear on their first write each frame (declared clear_color or
                // transparent-black default, depth 1.0 when useDepth); later writes and
                // persistent/main targets load the existing content.
                VpfxNativeClearPolicy.RenderPassClear clearSpec = targetPool.beginWrite(outputTarget.id());
                Optional<Vector4fc> clearColor = clearSpec.clearsColor()
                        ? Optional.of(new Vector4f(
                                clearSpec.clearColor()[0],
                                clearSpec.clearColor()[1],
                                clearSpec.clearColor()[2],
                                clearSpec.clearColor().length > 3 ? clearSpec.clearColor()[3] : 1.0F))
                        : Optional.empty();
                OptionalDouble depthClear = clearSpec.clearDepth() && outputTarget.depthView() != null
                        ? OptionalDouble.of(VpfxNativeClearPolicy.DEPTH_CLEAR_VALUE)
                        : OptionalDouble.empty();

                try (RenderPass renderPass = RenderSystem.getDevice()
                        .createCommandEncoder()
                        .createRenderPass(
                                () -> "VPFX NR-2.4 framegraph pass: " + pass.passId(),
                                outputTarget.colorView(),
                                clearColor,
                                outputTarget.depthView(),
                                depthClear
                        )) {
                    RenderSystem.bindDefaultUniforms(renderPass);
                    renderPass.setUniform(VpfxBuiltinUniformBuffer.BLOCK_NAME, builtins);
                    renderPass.setUniform(VpfxParameterUniformBuffer.BLOCK_NAME, params);
                    renderPass.setPipeline(pipeline);

                    for (VpfxNativeInputBinding input : pass.inputs()) {
                        if (input.isTextureInput()) {
                            VpfxRuntimeTextureDescriptor descriptor = VpfxRuntimeTextureRegistry.getTexture(
                                    runtimeNamespace,
                                    input.textureName()
                            );
                            if (descriptor == null) {
                                throw new IllegalStateException(
                                        "texture input is not registered for pass '" + pass.passId() + "': " + input
                                );
                            }

                            GpuTextureView textureView = resolveRuntimeTextureView(minecraft, descriptor);
                            renderPass.bindTexture(
                                    input.glslSamplerName(),
                                    textureView,
                                    VpfxNativeSamplerResolver.forTexture(descriptor)
                            );
                            borrowedTextureInputs.add(input.textureName());
                            continue;
                        }

                        VpfxNativeFrameTarget inputTarget = targetPool.resolveInput(input.targetId(), input.isDepthInput());
                        GpuTextureView sampledView = inputTarget == null
                                ? null
                                : input.isDepthInput() ? inputTarget.depthView() : inputTarget.sampledView();
                        if (inputTarget == null || sampledView == null) {
                            throw new IllegalStateException(
                                    "input target unavailable for pass '" + pass.passId() + "': " + input
                            );
                        }
                        renderPass.bindTexture(
                                input.glslSamplerName(),
                                sampledView,
                                VpfxNativeSamplerResolver.forTarget(input.isDepthInput()
                                        ? com.mojang.blaze3d.textures.FilterMode.NEAREST
                                        : com.mojang.blaze3d.textures.FilterMode.LINEAR)
                        );
                    }

                    renderPass.draw(3, 1, 0, 0);
                    executedPasses++;
                }
            }

            targetPool.commitFrame();
            // Physical borrowed resources this frame: main + captured scene/shadow depth
            // (from the pool). External runtime texture bindings are reported separately —
            // they are counted by logical name, not verified GPU identity, so they must
            // never be folded into a "physical resource" count (see VpfxNativeTargetResourceStats).
            sessionResources.setLastFrameBorrowedCounts(
                    targetPool.borrowedPhysicalResourceCount(), borrowedTextureInputs.size());
        } catch (Throwable t) {
            return VpfxNativeExecutionResult.builder()
                    .attempted(true)
                    .copySucceeded(true)
                    .userPipelineAttempted(true)
                    .userPipelineAvailable(false)
                    .userPipelineFallbackUsed(false)
                    .actualPipeline("native framegraph")
                    .fallbackReason("native framegraph failed: " + t.getMessage())
                    .failureStage(VpfxNativeFailureStage.NATIVE_DRAW_FAILED)
                    .failureMessage(t.getMessage())
                    .postChainFallbackExpected(false)
                    .build();
        }

        String inputBindingSummary = plan.inputBindings();
        String successSignature = activePack.manifest().id() + ":" + executedPasses + ":" + plan.targetCount();
        if (!successSignature.equals(lastLoggedSuccessSignature)) {
            lastLoggedSuccessSignature = successSignature;
            VulkanPostFX.LOGGER.info(
                    "[{}] VPFX NR-2.4: native framegraph executed successfully. passes={}, targets={}, pack={}, sceneDepthInput={}, shadowDepthInput={}, customTextureInput={}, historyInput={}",
                    VulkanPostFX.MOD_ID,
                    executedPasses,
                    plan.targetCount(),
                    activePack.manifest().id(),
                    inputBindingSummary.contains("scene_depth"),
                    inputBindingSummary.contains("shadow_depth"),
                    inputBindingSummary.contains("texture:"),
                    inputBindingSummary.contains("history:")
            );
        }

        return VpfxNativeExecutionResult.builder()
                .attempted(true)
                .copySucceeded(true)
                .pipelineCreated(false)
                .renderPassCreated(true)
                .drawExecuted(executedPasses > 0)
                .nativeSucceeded(executedPasses == plan.passCount())
                .fallbackStillActive(false)
                .diagnosticMode(false)
                .userShaderNativeExecution(true)
                .builtinPassthroughOnly(false)
                .userPipelineAttempted(true)
                .userPipelineAvailable(true)
                .actualPipeline("native framegraph passes=" + executedPasses)
                .pipelineFallbackReason("none")
                .failureStage(VpfxNativeFailureStage.NONE)
                .failureMessage("none")
                .postChainFallbackExpected(false)
                .build();
    }


    private static GpuTextureView resolveRuntimeTextureView(
            Minecraft minecraft,
            VpfxRuntimeTextureDescriptor descriptor
    ) {
        Identifier textureId = parseIdentifier(descriptor.getLocationId());
        GpuTextureView view = minecraft.getTextureManager()
                .getTexture(textureId)
                .getTextureView();

        if (view == null) {
            throw new IllegalStateException(
                    "runtime texture has no texture view: logical="
                            + descriptor.getLogicalName()
                            + ", location="
                            + descriptor.getLocationId()
            );
        }

        return view;
    }

    private static Identifier parseIdentifier(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("blank runtime texture location id");
        }

        int colon = value.indexOf(':');
        if (colon <= 0 || colon == value.length() - 1) {
            throw new IllegalArgumentException("runtime texture location id must be namespace:path, got " + value);
        }

        return Identifier.fromNamespaceAndPath(value.substring(0, colon), value.substring(colon + 1));
    }

    private static VpfxNativeFrameTarget resolveOutputTarget(VpfxNativeTargetPool targetPool, VpfxNativePassNode pass) {
        if (pass.outputs().isEmpty()) {
            throw new IllegalStateException("pass has no output: " + pass.passId());
        }

        String targetId = pass.outputs().get(0).targetId();
        VpfxNativeFrameTarget target = targetPool.resolveOutput(targetId);
        if (target == null || target.colorView() == null) {
            throw new IllegalStateException("output target unavailable for pass '" + pass.passId() + "': " + targetId);
        }
        return target;
    }

    private static VpfxNativeExecutionResult failed(String message, VpfxNativeFailureStage stage) {
        return VpfxNativeExecutionResult.builder()
                .attempted(true)
                .fallbackReason(message)
                .failureStage(stage)
                .failureMessage(message)
                .postChainFallbackExpected(false)
                .build();
    }
}
