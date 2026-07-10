package com.ionhex975.vulkanpostfx.client.runtime;

import com.ionhex975.vulkanpostfx.VulkanPostFX;
import com.ionhex975.vulkanpostfx.client.diagnostics.VpfxFailureDiagnostics;
import com.ionhex975.vulkanpostfx.client.effect.PostFxEffectRegistry;
import com.ionhex975.vulkanpostfx.client.pack.ActiveShaderPackManager;
import com.ionhex975.vulkanpostfx.client.pack.ShaderPackContainer;
import com.ionhex975.vulkanpostfx.client.pack.ZipShaderPackReader;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.VpfxNativePackDefinition;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.VpfxBackendSelectionResult;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.VpfxNativeFullscreenDryRun;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.VpfxNativeFullscreenExecutor;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.VpfxNativeRuntimeSupport;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.VpfxNativeUserPipelineCache;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.framegraph.VpfxNativeFrameGraphPipelineCache;
import com.ionhex975.vulkanpostfx.client.runtime.posteffect.ZipPostEffectConfig;
import com.ionhex975.vulkanpostfx.client.runtime.posteffect.ZipPostEffectParser;
import com.ionhex975.vulkanpostfx.client.runtime.posteffect.ZipShaderReferenceValidationResult;
import com.ionhex975.vulkanpostfx.client.runtime.posteffect.ZipShaderReferenceValidator;
import com.ionhex975.vulkanpostfx.client.runtime.texture.VpfxRuntimeTextureBootstrap;
import com.ionhex975.vulkanpostfx.client.runtime.texture.VpfxRuntimeTextureRegistry;
import com.ionhex975.vulkanpostfx.client.runtime.vpfx.VpfxPostChainBackend;
import com.ionhex975.vulkanpostfx.client.runtime.vpfx.VpfxRuntimeBackend;
import com.ionhex975.vulkanpostfx.client.runtime.zip.RuntimeZipPackMaterializationResult;
import com.ionhex975.vulkanpostfx.client.runtime.zip.RuntimeZipPackState;
import com.ionhex975.vulkanpostfx.client.state.PostFxRuntimeState;
import net.minecraft.client.Minecraft;

public final class ActivePostEffectBridge {
    private static ActivePostEffectSource activeSource = ActivePostEffectSource.NONE;

    private ActivePostEffectBridge() {
    }

    /**
     * NR-3.3: activation-start cleanup, extracted so production and regression tests share
     * the exact same logic. Everything cleared here is activation-scoped and must never
     * survive into the next activation:
     * - the PostFxRuntimeState fallback mirror (HUD/compat only, never a decision input);
     * - failed external post-effect id and pending native runtime checks;
     * - cached FAILURE decisions of the pipeline caches (success caches — safe reusable
     *   compiled resources — are intentionally kept);
     * - the previous VpfxActiveEffectSession (disposed with its owned targets).
     * Kept across activations: parsed pack, RuntimeGraph, shader sources, success caches.
     */
    public static void beginNewActivation(String reason) {
        String effective = reason == null || reason.isBlank() ? "unspecified" : reason;
        PostFxRuntimeState.clearNativeRuntimeFallback("new activation: " + effective);
        PostFxRuntimeState.clearFailedExternalPostEffectId();
        PostFxRuntimeState.clearPendingNativeRuntimeChecks();
        VpfxNativeFrameGraphPipelineCache.clearFailures();
        VpfxNativeUserPipelineCache.clearFailures();
        VpfxNativeFullscreenExecutor.clearFailureState();
        VpfxActiveEffectSessionManager.clear("new activation: " + effective);
        VulkanPostFX.LOGGER.info(
                "[{}] activation state cleared for new activation: reason={}",
                VulkanPostFX.MOD_ID,
                effective
        );
    }

    public static void refreshFromActivePack() {
        // Native-first policy:
        // Every active pack refresh starts from a fresh native attempt. A native failure is only
        // sticky for the current activation (session), so the same pack can be selected again
        // later and still try native before falling back to minecraft_postchain.
        //
        // Do not cache negative native decisions by pack id. Support checks, prepare checks and
        // first-frame execution checks must be re-run for each selection/re-materialization because
        // native capability can change after code fixes, shader edits, resource reloads, or runtime
        // namespace changes.
        beginNewActivation("active shader pack refresh started");

        ShaderPackContainer activePack = ActiveShaderPackManager.getActivePack();
        if (activePack == null) {
            activeSource = ActivePostEffectSource.NONE;
            RuntimeZipPackState.clear();
            VpfxRuntimeTextureRegistry.clear();
            PostFxRuntimeState.clearActiveExternalPostEffectId();
            PostFxRuntimeState.setActiveEffectKey(PostFxEffectRegistry.DEBUG_INVERT);
            PostFxRuntimeState.setActiveRuntimeBackend(new VpfxPostChainBackend());

            VulkanPostFX.LOGGER.warn(
                    "[{}] No active shader pack; active post effect source cleared",
                    VulkanPostFX.MOD_ID
            );
            return;
        }

        String entryPostEffect = activePack.manifest().entryPostEffect();
        if (entryPostEffect == null || entryPostEffect.isBlank()) {
            activeSource = ActivePostEffectSource.NONE;
            RuntimeZipPackState.clear();
            VpfxRuntimeTextureRegistry.clear();
            PostFxRuntimeState.clearActiveExternalPostEffectId();
            PostFxRuntimeState.setActiveEffectKey(PostFxEffectRegistry.DEBUG_INVERT);
            PostFxRuntimeState.setActiveRuntimeBackend(new VpfxPostChainBackend());

            VulkanPostFX.LOGGER.warn(
                    "[{}] Active shader pack '{}' does not declare entry_post_effect",
                    VulkanPostFX.MOD_ID,
                    activePack.manifest().name()
            );
            return;
        }

        if ("builtin".equals(activePack.sourceId())) {
            activeSource = new ActivePostEffectSource(
                    "builtin",
                    entryPostEffect,
                    "",
                    null,
                    null
            );

            RuntimeZipPackState.clear();
            VpfxRuntimeTextureRegistry.clear();
            PostFxRuntimeState.clearActiveExternalPostEffectId();
            PostFxRuntimeState.setActiveEffectKey(ActiveShaderPackManager.getActiveEffectKey());
            PostFxRuntimeState.setActiveRuntimeBackend(new VpfxPostChainBackend());

            VulkanPostFX.LOGGER.info(
                    "[{}] Active post effect source prepared from builtin pack: {}, resolvedBuiltinEffectKey={}",
                    VulkanPostFX.MOD_ID,
                    entryPostEffect,
                    PostFxRuntimeState.getActiveEffectKey()
            );
            return;
        }

        if ("zip".equals(activePack.sourceId())) {
            try {
                String rawJson = ZipShaderPackReader.readText(activePack.sourcePath(), entryPostEffect);
                ZipPostEffectConfig parsedConfig = ZipPostEffectParser.parse(rawJson);
                ZipShaderReferenceValidationResult validationResult =
                        ZipShaderReferenceValidator.validate(activePack, parsedConfig);

                if (!validationResult.isValid()) {
                    activeSource = ActivePostEffectSource.NONE;
                    RuntimeZipPackState.clear();
                    VpfxRuntimeTextureRegistry.clear();
                    PostFxRuntimeState.clearActiveExternalPostEffectId();
                    PostFxRuntimeState.setActiveEffectKey(PostFxEffectRegistry.DEBUG_INVERT);
                    PostFxRuntimeState.setActiveRuntimeBackend(new VpfxPostChainBackend());

                    VulkanPostFX.LOGGER.error(
                            "[{}] Active ZIP post effect source failed shader validation: checked={}, missing={}",
                            VulkanPostFX.MOD_ID,
                            validationResult.checkedCount(),
                            validationResult.missingReferences()
                    );
                    return;
                }

                VpfxBackendSelectionResult backendSelection = selectRuntimeBackend(activePack);

                // 1.16.0: neither backend can express this pack → reject BEFORE any
                // materialization. No runtime pack is generated, nothing renders, and a
                // full compatibility report is logged. Not a blacklist: the next
                // activation re-resolves capabilities from scratch.
                if (backendSelection.packRejected()) {
                    activeSource = ActivePostEffectSource.NONE;
                    RuntimeZipPackState.clear();
                    VpfxRuntimeTextureRegistry.clear();
                    PostFxRuntimeState.clearActiveExternalPostEffectId();
                    PostFxRuntimeState.setActiveEffectKey(PostFxEffectRegistry.DEBUG_INVERT);
                    PostFxRuntimeState.setActiveRuntimeBackend(new VpfxPostChainBackend());
                    VulkanPostFX.LOGGER.error(
                            "[{}] VPFX pack '{}' rejected: no compatible backend. reason={}\n{}",
                            VulkanPostFX.MOD_ID,
                            activePack.manifest().name(),
                            backendSelection.fallbackReason(),
                            backendSelection.compatibilityReport()
                    );
                    return;
                }

                VpfxRuntimeBackend backend = backendSelection.backend();
                PostFxRuntimeState.setActiveRuntimeBackend(backend);

                // Materialization guard: a PostChain materialization may only start when
                // PostChain compatibility was established (belt-and-braces; the selector
                // never selects an incompatible PostChain backend).
                if (backend.capabilities().usesPostChain()
                        && backendSelection.postChainCompatibility() != null
                        && !backendSelection.postChainCompatibility().compatible()) {
                    throw new IllegalStateException(
                            "PostChain materialization refused: " + backendSelection.postChainCompatibility().recommendation());
                }

                String nativeFallbackStage = backendSelection.fallbackUsed()
                        ? backendSelection.fallbackStage()
                        : null;
                String nativeFallbackReason = backendSelection.fallbackUsed()
                        ? backendSelection.fallbackReason()
                        : null;

                /*
                 * Materialize before any native shader/pipeline preflight.
                 *
                 * Native RenderPipeline lookup is namespace based. The previous implementation
                 * ran VpfxNativeFullscreenDryRun before RuntimeZipPackState.apply(materialized),
                 * so switching from one ZIP pack to another could make the dry-run resolve the
                 * new pack's shader ids through the old active runtime namespace. That produced
                 * errors like:
                 *   original = vpfx_fake_held_light_glow:composite/final
                 *   runtime  = vpfxzip_vpfx_bsl_tone_showcase:composite/final
                 *
                 * Write the new runtime pack first, apply its runtime namespace, then run native
                 * diagnostics against the current materialized state.
                 */
                RuntimeZipPackMaterializationResult materialized = backend.materialize(
                        activePack,
                        Minecraft.getInstance().gameDirectory.toPath()
                );

                RuntimeZipPackState.apply(materialized);

                // 注册 runtime texture manifest，供后续 pass/sampler 绑定使用
                VpfxRuntimeTextureRegistry.clear();
                VpfxRuntimeTextureBootstrap.registerRuntimeTextureManifest(
                        materialized.runtimeTextureManifestPath()
                );

                boolean prepareFallbackRejected = false;
                if (activePack.isVpfxNativePack()
                        && activePack.vpfxDefinition() != null
                        && backend.capabilities().nativeRuntime()) {
                    VpfxNativePackDefinition vpfxDef = activePack.vpfxDefinition();
                    try {
                        if (vpfxDef.hasRuntimeGraph()) {
                            VpfxNativeRuntimeSupport.runDryRunCheck(vpfxDef.getManifest(), vpfxDef.getRuntimeGraph());
                        } else {
                            VpfxNativeRuntimeSupport.runDryRunCheck(vpfxDef.getManifest(), vpfxDef.getGraph());
                        }
                        VpfxNativeFullscreenDryRun.run(Minecraft.getInstance(), vpfxDef.getManifest(), vpfxDef.getGraph());
                    } catch (Throwable t) {
                        nativeFallbackStage = VpfxBackendSelectionResult.STAGE_PREPARE;
                        nativeFallbackReason = "native backend preparation failed after materialization: "
                                + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
                        // 1.16.0 fallback capability gate also applies at the PREPARE stage.
                        if (!backendSelection.fallbackAllowed()) {
                            nativeFallbackStage = VpfxBackendSelectionResult.STAGE_FALLBACK_COMPATIBILITY;
                            nativeFallbackReason = "native preparation failed and PostChain fallback rejected: "
                                    + backendSelection.fallbackRejectionReason();
                            prepareFallbackRejected = true;
                        } else {
                        backend = new VpfxPostChainBackend();
                        PostFxRuntimeState.setActiveRuntimeBackend(backend);
                        }

                        VulkanPostFX.LOGGER.warn(
                                "[{}] VPFX native backend preparation failed after runtime namespace activation. Falling back to minecraft_postchain without marking the pack failed: pack='{}', runtimeNamespace={}, stage={}, reason={}",
                                VulkanPostFX.MOD_ID,
                                activePack.manifest().name(),
                                materialized.runtimeNamespace(),
                                nativeFallbackStage,
                                nativeFallbackReason,
                                t
                        );
                    }
                }

                PostFxRuntimeState.setActiveExternalPostEffectId(materialized.externalPostEffectId());
                PostFxRuntimeState.setActiveEffectKey("external_zip");
                if (nativeFallbackReason != null) {
                    PostFxRuntimeState.markNativeRuntimeFallback(
                            materialized.externalPostEffectId(),
                            nativeFallbackStage,
                            nativeFallbackReason
                    );
                }
                if (prepareFallbackRejected) {
                    // Must run after setActiveExternalPostEffectId (which clears the marker):
                    // the effect stays disabled for this activation, vanilla rendering is used.
                    PostFxRuntimeState.setFailedExternalPostEffectId(materialized.externalPostEffectId());
                    VulkanPostFX.LOGGER.error(
                            "[{}] VPFX native preparation failed and PostChain fallback was REJECTED by the capability gate; "
                                    + "pack '{}' is disabled for this activation.\n{}",
                            VulkanPostFX.MOD_ID,
                            activePack.manifest().name(),
                            backendSelection.compatibilityReport()
                    );
                }

                VpfxActiveEffectSessionManager.setActiveSession(
                        VpfxActiveEffectSession.create(
                                activePack.manifest().id(),
                                activePack.manifest().name(),
                                materialized.externalPostEffectId(),
                                materialized.runtimeNamespace(),
                                activePack.isVpfxNativePack() && activePack.vpfxDefinition() != null
                                        ? activePack.vpfxDefinition().getRuntimeGraph()
                                        : null,
                                backend,
                                backendSelection,
                                nativeFallbackStage,
                                nativeFallbackReason
                        )
                );

                activeSource = new ActivePostEffectSource(
                        "zip",
                        activePack.sourcePath() + "!/" + entryPostEffect,
                        rawJson,
                        parsedConfig,
                        validationResult
                );

                VulkanPostFX.LOGGER.info(
                        "[{}] Active post effect source loaded from zip: {} ({} chars, {} targets, {} passes, checkedShaders={}, runtimeNamespace={}, externalPostEffectId={}, runtimeTextureManifest={}, backend={}, backendCaps={})",
                        VulkanPostFX.MOD_ID,
                        activeSource.displayPath(),
                        rawJson.length(),
                        parsedConfig.targets().size(),
                        parsedConfig.passes().size(),
                        validationResult.checkedCount(),
                        materialized.runtimeNamespace(),
                        materialized.externalPostEffectId(),
                        materialized.runtimeTextureManifestPath(),
                        backend.id(),
                        backend.capabilities()
                );
                return;
            } catch (Exception e) {
                activeSource = ActivePostEffectSource.NONE;
                RuntimeZipPackState.clear();
                VpfxRuntimeTextureRegistry.clear();
                PostFxRuntimeState.clearActiveExternalPostEffectId();
                PostFxRuntimeState.setActiveEffectKey(PostFxEffectRegistry.DEBUG_INVERT);
                PostFxRuntimeState.setActiveRuntimeBackend(new VpfxPostChainBackend());
                VpfxFailureDiagnostics.write("materialize/activate", e, activePack.manifest().name());

                VulkanPostFX.LOGGER.error(
                        "[{}] Failed to load active ZIP post effect source from '{}'",
                        VulkanPostFX.MOD_ID,
                        entryPostEffect,
                        e
                );
                return;
            }
        }

        activeSource = ActivePostEffectSource.NONE;
        RuntimeZipPackState.clear();
        VpfxRuntimeTextureRegistry.clear();
        PostFxRuntimeState.clearActiveExternalPostEffectId();
        PostFxRuntimeState.setActiveEffectKey(PostFxEffectRegistry.DEBUG_INVERT);
        PostFxRuntimeState.setActiveRuntimeBackend(new VpfxPostChainBackend());

        VulkanPostFX.LOGGER.warn(
                "[{}] Unsupported shader pack source '{}'; active post effect source cleared",
                VulkanPostFX.MOD_ID,
                activePack.sourceId()
        );
    }

    private static VpfxBackendSelectionResult selectRuntimeBackend(ShaderPackContainer activePack) {
        if (activePack != null && activePack.isVpfxNativePack() && activePack.vpfxDefinition() != null) {
            VpfxNativePackDefinition vpfxDef = activePack.vpfxDefinition();
            if (vpfxDef.hasRuntimeGraph()) {
                return VpfxNativeRuntimeSupport.selectBackendResult(
                        vpfxDef.getManifest(),
                        vpfxDef.getRuntimeGraph()
                );
            }

            return VpfxNativeRuntimeSupport.selectBackendResult(
                    vpfxDef.getManifest(),
                    vpfxDef.getGraph()
            );
        }

        return VpfxBackendSelectionResult.postChainSelected(
                new VpfxPostChainBackend(),
                "pack is not a VPFX native graph pack; selecting minecraft_postchain"
        );
    }

    public static ActivePostEffectSource getActiveSource() {
        return activeSource;
    }
}