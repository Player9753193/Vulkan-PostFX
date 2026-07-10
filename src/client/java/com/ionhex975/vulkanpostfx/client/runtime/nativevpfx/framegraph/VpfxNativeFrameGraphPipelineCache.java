package com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.framegraph;

import com.ionhex975.vulkanpostfx.VulkanPostFX;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.VpfxNativePipelineKey;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.graph.VpfxNativeInputBinding;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.graph.VpfxNativePassNode;
import com.ionhex975.vulkanpostfx.client.shader.uniform.VpfxBuiltinUniformBuffer;
import com.ionhex975.vulkanpostfx.client.params.VpfxParameterUniformBuffer;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.pipeline.BindGroupLayout;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.shaders.UniformType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.resources.Identifier;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

public final class VpfxNativeFrameGraphPipelineCache {
    /**
     * VPFX-owned uniform blocks must live in the same native bind group.
     *
     * Minecraft/PostChain can represent custom uniform blocks by name, but the
     * native RenderPipeline path is stricter about bind-group layout ordering.
     * Keeping VpfxBuiltins and VpfxParams in separate VPFX bind groups caused
     * user pipelines to become invalid on some backends and forced every VPFX
     * pack through the PostChain fallback after parameter support was added.
     *
     * One VPFX uniform bind group with both UBOs preserves the old group count:
     *   0 = globals
     *   1 = samplers
     *   2 = VPFX uniforms { VpfxBuiltins, VpfxParams }
     */
    private static final BindGroupLayout VPFX_UNIFORMS_LAYOUT =
            BindGroupLayout.builder()
                    .withUniform(VpfxBuiltinUniformBuffer.BLOCK_NAME, UniformType.UNIFORM_BUFFER)
                    .withUniform(VpfxParameterUniformBuffer.BLOCK_NAME, UniformType.UNIFORM_BUFFER)
                    .build();

    private static final Map<VpfxNativePipelineKey, RenderPipeline> SUCCESS_CACHE = new LinkedHashMap<>();
    private static final Map<VpfxNativePipelineKey, String> FAILURE_CACHE = new LinkedHashMap<>();

    private VpfxNativeFrameGraphPipelineCache() {
    }

    public static RenderPipeline getOrCreate(
            String runtimeNamespace,
            String packId,
            VpfxNativePassNode pass
    ) {
        VpfxNativePipelineKey key = createKey(runtimeNamespace, packId, pass);

        RenderPipeline cached = SUCCESS_CACHE.get(key);
        if (cached != null) {
            return cached;
        }

        if (FAILURE_CACHE.containsKey(key)) {
            throw new IllegalStateException("cached pipeline failure: " + FAILURE_CACHE.get(key));
        }

        try {
            Identifier vertexShaderId = Identifier.fromNamespaceAndPath(
                    runtimeNamespace,
                    extractShaderPath(pass.vertexShaderRef())
            );
            Identifier fragmentShaderId = Identifier.fromNamespaceAndPath(
                    runtimeNamespace,
                    extractShaderPath(pass.fragmentShaderRef())
            );

            verifyRuntimeShaderSourceAvailable(vertexShaderId, fragmentShaderId);

            BindGroupLayout samplerLayout = buildSamplerLayout(pass);

            RenderPipeline pipeline = RenderPipeline.builder()
                    .withBindGroupLayout(BindGroupLayouts.GLOBALS)
                    .withBindGroupLayout(samplerLayout)
                    .withBindGroupLayout(VPFX_UNIFORMS_LAYOUT)
                    .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                    .withCull(false)
                    .withVertexShader(vertexShaderId)
                    .withFragmentShader(fragmentShaderId)
                    .withLocation("pipeline/vpfx_native_framegraph/" + safeLocation(pass.passId()))
                    .build();

            SUCCESS_CACHE.put(key, pipeline);

            VulkanPostFX.LOGGER.info(
                    "[{}] VPFX NR-2.0: RenderPipeline created for pass '{}': vs={}, fs={}, samplers=[{}], uniforms=[{}]",
                    VulkanPostFX.MOD_ID,
                    pass.passId(),
                    vertexShaderId,
                    fragmentShaderId,
                    samplerConvention(pass),
                    VpfxBuiltinUniformBuffer.BLOCK_NAME + "," + VpfxParameterUniformBuffer.BLOCK_NAME
            );
            return pipeline;
        } catch (Throwable t) {
            String message = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
            if (!isTransientResourceLoadFailure(message)) {
                FAILURE_CACHE.put(key, message);
            }
            throw new IllegalStateException(
                    "failed to create native framegraph pipeline for pass '" + pass.passId() + "': " + message,
                    t
            );
        }
    }

    public static void clear() {
        SUCCESS_CACHE.clear();
        FAILURE_CACHE.clear();
    }

    /**
     * NR-3.3: failure decisions are activation-scoped and must be recomputed by every new
     * activation; successfully created pipelines are safe reusable compiled resources and
     * stay cached. Called at every activation start.
     */
    public static void clearFailures() {
        FAILURE_CACHE.clear();
    }

    private static void verifyRuntimeShaderSourceAvailable(Identifier vertexShaderId, Identifier fragmentShaderId) {
        if (!runtimeShaderSourceAvailable(vertexShaderId, true)
                || !runtimeShaderSourceAvailable(fragmentShaderId, false)) {
            throw new IllegalStateException(
                    "runtime shader source unavailable; Minecraft resource reload required before native pipeline creation: "
                            + "vs=" + vertexShaderId + ", fs=" + fragmentShaderId
            );
        }
    }

    private static boolean runtimeShaderSourceAvailable(Identifier shaderId, boolean vertex) {
        if (shaderId == null) {
            return false;
        }

        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.getResourceManager() == null) {
            return false;
        }

        Identifier sourceId = Identifier.fromNamespaceAndPath(
                shaderId.getNamespace(),
                "shaders/" + shaderId.getPath() + (vertex ? ".vsh" : ".fsh")
        );
        return minecraft.getResourceManager().getResource(sourceId).isPresent();
    }

    private static boolean isTransientResourceLoadFailure(String message) {
        return message != null && message.contains("runtime shader source unavailable");
    }

    private static VpfxNativePipelineKey createKey(String runtimeNamespace, String packId, VpfxNativePassNode pass) {
        String namespace = runtimeNamespace == null || runtimeNamespace.isBlank() ? "unknown_namespace" : runtimeNamespace;
        return new VpfxNativePipelineKey(
                packId + "@" + namespace,
                pass.passId(),
                pass.passType(),
                pass.vertexShaderRef(),
                pass.fragmentShaderRef(),
                "RGBA8_UNORM",
                "",
                "",
                samplerConvention(pass)
                        + ";runtimeNamespace=" + namespace
                        + ";uniforms=" + VpfxBuiltinUniformBuffer.BLOCK_NAME + "+" + VpfxParameterUniformBuffer.BLOCK_NAME
        );
    }

    private static BindGroupLayout buildSamplerLayout(VpfxNativePassNode pass) {
        var builder = BindGroupLayout.builder();
        for (VpfxNativeInputBinding input : pass.inputs()) {
            builder.withSampler(input.glslSamplerName());
        }
        return builder.build();
    }

    private static String samplerConvention(VpfxNativePassNode pass) {
        return pass.inputs().stream()
                .map(VpfxNativeInputBinding::glslSamplerName)
                .collect(Collectors.joining(","));
    }

    private static String extractShaderPath(String ref) {
        if (ref == null) {
            throw new IllegalArgumentException("shader ref is null");
        }
        int colon = ref.indexOf(':');
        if (colon < 0 || colon == ref.length() - 1) {
            throw new IllegalArgumentException("shader ref must be namespace:path, got " + ref);
        }
        return ref.substring(colon + 1);
    }

    private static String safeLocation(String passId) {
        return passId == null ? "pass" : passId.replaceAll("[^A-Za-z0-9_./-]", "_");
    }
}
