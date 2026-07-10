package com.ionhex975.vulkanpostfx.client.pack.vpfx;

import com.ionhex975.vulkanpostfx.VulkanPostFX;
import com.ionhex975.vulkanpostfx.client.shader.VpfxShaderSourcePreprocessor;
import com.ionhex975.vulkanpostfx.client.shader.include.VpfxShaderIncludeException;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipFile;

/**
 * 正式主线入口：
 * - 只识别 VPFX native packs（zip 根必须存在 pack.json）
 * - parse manifest
 * - resolve runtime capabilities
 * - parse graph
 * - validate graph/capabilities/uniform bindings
 * - build backend-neutral runtime graph
 * - 检查 shader 资源文件存在
 * - 检查 shader include 可展开
 */
public final class VpfxNativeZipPackLoader {
    private final VpfxPackManifestParser manifestParser = new VpfxPackManifestParser();
    private final VpfxGraphParser graphParser = new VpfxGraphParser();
    private final VpfxCapabilityResolver capabilityResolver = new VpfxCapabilityResolver();
    private final VpfxGraphValidator graphValidator = new VpfxGraphValidator();
    private final VpfxRuntimeGraphBuilder runtimeGraphBuilder = new VpfxRuntimeGraphBuilder();

    /**
     * Legacy throwing API.
     *
     * @return null 表示不是 VPFX native pack（没有 pack.json）
     */
    public VpfxNativePackDefinition tryLoad(Path zipPath)
            throws VpfxPackLoadException {
        VpfxPackLoadResult result = loadDetailed(zipPath);
        if (result.notVpfx()) {
            return null;
        }
        if (result.failed()) {
            throw result.toException();
        }
        return result.definition();
    }

    /**
     * New non-throwing API for UI/diagnostics/fallback. A broken pack returns
     * FAILURE instead of escaping as an opaque exception.
     */
    public VpfxPackLoadResult loadDetailed(Path zipPath) {
        try (ZipFile zipFile = new ZipFile(zipPath.toFile())) {
            if (zipFile.getEntry("pack.json") == null) {
                return VpfxPackLoadResult.notVpfx(zipPath);
            }

            VpfxPackManifest manifest;
            try {
                manifest = manifestParser.parse(zipFile);
            } catch (VpfxManifestParseException e) {
                return VpfxPackLoadResult.failure(
                        zipPath,
                        VpfxPackFailureStage.MANIFEST_PARSE,
                        e.getCode(),
                        e.getFieldPath(),
                        e.getMessage()
                );
            }

            VpfxRuntimeCapabilities runtimeCapabilities = capabilityResolver.resolve();
            VpfxGraphDefinition graph;
            try {
                graph = graphParser.parse(zipFile, manifest.getEntryPostEffect());
            } catch (VpfxGraphParseException e) {
                return VpfxPackLoadResult.failure(
                        zipPath,
                        VpfxPackFailureStage.GRAPH_PARSE,
                        e.getCode(),
                        e.getPath(),
                        e.getMessage()
                );
            }

            List<VpfxValidationMessage> messages =
                    graphValidator.validate(manifest, graph, runtimeCapabilities);

            for (VpfxValidationMessage message : messages) {
                if (message.getSeverity() == VpfxValidationMessage.Severity.FATAL) {
                    return VpfxPackLoadResult.failure(
                            zipPath,
                            VpfxPackFailureStage.GRAPH_VALIDATE,
                            message.getCode(),
                            message.getPath(),
                            message.getMessage()
                    );
                }
            }

            VpfxRuntimeGraph runtimeGraph;
            try {
                runtimeGraph = runtimeGraphBuilder.build(manifest, graph);
            } catch (RuntimeException e) {
                return VpfxPackLoadResult.failure(
                        zipPath,
                        VpfxPackFailureStage.RUNTIME_GRAPH_BUILD,
                        "R001",
                        manifest.getEntryPostEffect(),
                        "Failed to build VPFX runtime graph: " + e.getMessage()
                );
            }

            try {
                validateShaderFilesExistAndPreprocess(zipFile, manifest, graph);
            } catch (VpfxPackLoadException e) {
                return VpfxPackLoadResult.failure(
                        zipPath,
                        stageFromShaderCode(e.getCode()),
                        e.getCode(),
                        e.getPath(),
                        e.getMessage()
                );
            }

            // 1.16.0 capability semantic validation (parser handled syntax only). Uses the
            // single production resolver on the validated RuntimeGraph; explicit declarations
            // never bypass inference and unsupported required capabilities fail the load.
            java.util.List<VpfxValidationMessage> capabilityMessages = new java.util.ArrayList<>(messages);
            com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxCapabilityRequirements requirements =
                    com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxPackCapabilityResolver
                            .resolve(manifest, runtimeGraph);
            for (String warning : requirements.warnings()) {
                capabilityMessages.add(new VpfxValidationMessage(
                        VpfxValidationMessage.Severity.WARNING, "C002", "features", warning));
            }
            var nativeProfile = com.ionhex975.vulkanpostfx.client.pack.vpfx.capability
                    .VpfxBackendCapabilityProfile.nativeProfile();
            var postChainProfile = com.ionhex975.vulkanpostfx.client.pack.vpfx.capability
                    .VpfxBackendCapabilityProfile.postChainProfile();
            for (var capability : requirements.required()) {
                boolean anyBackend = nativeProfile.providesUnconditionally(capability)
                        || nativeProfile.providesConditionally(capability)
                        || postChainProfile.providesUnconditionally(capability)
                        || postChainProfile.providesConditionally(capability);
                if (!anyBackend) {
                    return VpfxPackLoadResult.failure(
                            zipPath,
                            VpfxPackFailureStage.GRAPH_VALIDATE,
                            "C001",
                            "features.required",
                            "Required capability '" + capability.jsonName()
                                    + "' is not supported by any backend (maturity="
                                    + capability.maturity() + "). Evidence: "
                                    + requirements.evidenceFor(capability)
                    );
                }
                boolean postChainProvides = postChainProfile.providesUnconditionally(capability)
                        || postChainProfile.providesConditionally(capability);
                if (!postChainProvides
                        && manifest.getBackendPolicy().fallback()
                                == com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxBackendPolicy.Fallback.POSTCHAIN) {
                    capabilityMessages.add(new VpfxValidationMessage(
                            VpfxValidationMessage.Severity.WARNING, "C003", "backend.fallback",
                            "backend.fallback=postchain, but required capability '" + capability.jsonName()
                                    + "' is never provided by minecraft_postchain; the PostChain fallback will be unavailable"));
                }
            }
            messages = capabilityMessages;

            VulkanPostFX.LOGGER.info(
                    "[{}] VPFX native pack loaded: id='{}', name='{}', version='{}', entryPostEffect='{}', runtimeGraph={}, runtimeCapabilities={}",
                    VulkanPostFX.MOD_ID,
                    manifest.getPackId(),
                    manifest.getName(),
                    manifest.getVersion(),
                    manifest.getEntryPostEffect(),
                    runtimeGraph.describe(),
                    runtimeCapabilities
            );

            return VpfxPackLoadResult.success(
                    zipPath,
                    new VpfxNativePackDefinition(zipPath, manifest, graph, runtimeGraph, messages)
            );
        } catch (IOException e) {
            return VpfxPackLoadResult.failure(
                    zipPath,
                    VpfxPackFailureStage.ZIP_OPEN,
                    "Z001",
                    zipPath.toString(),
                    "Failed to open zip file: " + e.getMessage()
            );
        }
    }

    private VpfxPackFailureStage stageFromShaderCode(String code) {
        if ("S004".equals(code) || "S005".equals(code)) {
            return VpfxPackFailureStage.SHADER_PREPROCESS;
        }
        return VpfxPackFailureStage.RESOURCE_RESOLVE;
    }

    private void validateShaderFilesExistAndPreprocess(ZipFile zipFile, VpfxPackManifest manifest, VpfxGraphDefinition graph)
            throws VpfxPackLoadException {
        VpfxShaderSourcePreprocessor preprocessor = new VpfxShaderSourcePreprocessor(zipFile, manifest);

        for (int i = 0; i < graph.getPasses().size(); i++) {
            VpfxPassDefinition pass = graph.getPasses().get(i);
            String passIdentity = pass.identityOrIndex(i);

            String vertexPath = toShaderZipPath(pass.getVertexShader(), true);
            String fragmentPath = toShaderZipPath(pass.getFragmentShader(), false);

            if (zipFile.getEntry(vertexPath) == null) {
                throw new VpfxPackLoadException(
                        "S001",
                        passIdentity + ".vertex_shader",
                        "Vertex shader file not found in zip: " + vertexPath
                );
            }

            if (zipFile.getEntry(fragmentPath) == null) {
                throw new VpfxPackLoadException(
                        "S002",
                        passIdentity + ".fragment_shader",
                        "Fragment shader file not found in zip: " + fragmentPath
                );
            }

            try {
                preprocessor.preprocess(vertexPath);
            } catch (VpfxShaderIncludeException e) {
                throw new VpfxPackLoadException(
                        "S004",
                        passIdentity + ".vertex_shader",
                        "Vertex shader preprocess error [" + e.getCode() + "][" + e.getPath() + "]: " + e.getMessage()
                );
            }

            try {
                preprocessor.preprocess(fragmentPath);
            } catch (VpfxShaderIncludeException e) {
                throw new VpfxPackLoadException(
                        "S005",
                        passIdentity + ".fragment_shader",
                        "Fragment shader preprocess error [" + e.getCode() + "][" + e.getPath() + "]: " + e.getMessage()
                );
            }
        }
    }

    /**
     * 资源 ID 形式：
     *   namespace:any/shader/path
     * ZIP 内部路径映射成：
     *   shaders/any/shader/path.vsh
     *   shaders/any/shader/path.fsh
     *
     * 不再限制必须以 post/ 开头（v1 放开）。
     * 禁止路径逃逸（..）。
     */
    private String toShaderZipPath(String resourceId, boolean vertex) throws VpfxPackLoadException {
        int colon = resourceId.indexOf(':');
        if (colon < 0 || colon == resourceId.length() - 1) {
            throw new VpfxPackLoadException(
                    "S003",
                    resourceId,
                    "Invalid shader resource id, expected namespace:path"
            );
        }

        String path = resourceId.substring(colon + 1);
        if (path.isBlank() || path.contains("..") || path.startsWith("/") || path.contains("\\")) {
            throw new VpfxPackLoadException(
                    "S003",
                    resourceId,
                    "Invalid shader path: must not be blank, escape, or absolute"
            );
        }

        String extension = vertex ? ".vsh" : ".fsh";
        return "shaders/" + path + extension;
    }
}
