package com.ionhex975.vulkanpostfx.client.debug;

import com.ionhex975.vulkanpostfx.client.depth.VpfxSceneDepthProvider;
import com.ionhex975.vulkanpostfx.client.depth.VpfxSceneDepthState;
import com.ionhex975.vulkanpostfx.client.light.VpfxHeldLightInfo;
import com.ionhex975.vulkanpostfx.client.light.VpfxHeldLightProvider;
import com.ionhex975.vulkanpostfx.client.light.colored.VpfxColoredLightCollector;
import com.ionhex975.vulkanpostfx.client.light.colored.VpfxColoredLightSnapshot;
import com.ionhex975.vulkanpostfx.client.light.colored.volume.VpfxColoredLightVolumeAtlas;
import com.ionhex975.vulkanpostfx.client.light.colored.volume.VpfxColoredLightVolumeState;
import com.ionhex975.vulkanpostfx.client.pack.ActiveShaderPackManager;
import com.ionhex975.vulkanpostfx.client.pack.ShaderPackContainer;
import com.ionhex975.vulkanpostfx.client.runtime.ActivePostEffectBridge;
import com.ionhex975.vulkanpostfx.client.runtime.ActivePostEffectSource;
import com.ionhex975.vulkanpostfx.client.runtime.VpfxActiveEffectSession;
import com.ionhex975.vulkanpostfx.client.runtime.VpfxActiveEffectSessionManager;
import com.ionhex975.vulkanpostfx.client.shadow.ShadowFrameState;
import com.ionhex975.vulkanpostfx.client.shadow.ShadowRenderTargetsLite;
import com.ionhex975.vulkanpostfx.client.shadow.VpfxShadowDepthProvider;
import com.ionhex975.vulkanpostfx.client.shadow.VpfxShadowDepthState;
import com.ionhex975.vulkanpostfx.client.state.PostFxRuntimeState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;
import net.minecraft.network.chat.Component;

import java.util.Locale;

/**
 * Lightweight VPFX runtime HUD.
 *
 * 1.15.x role:
 * - make pack/backend/fallback state visible without opening logs;
 * - keep the overlay compact enough for normal development use;
 * - do not change rendering behavior.
 */
public final class VpfxDebugHud {
	private static final int BASE_X = 4;
	private static final int LINE_HEIGHT = 10;
	private static final int COLOR_HEADER = 0xFF66CCFF;
	private static final int COLOR_ON = 0xFF55FF55;
	private static final int COLOR_OFF = 0xFFFF5555;
	private static final int COLOR_WARN = 0xFFFFFF55;
	private static final int COLOR_INFO = 0xFFCCCCCC;
	private static final int COLOR_LABEL = 0xFFAAAAAA;
	private static final int MAX_VALUE_LENGTH = 96;

	private VpfxDebugHud() {
	}

	public static void render(GuiGraphicsExtractor graphics) {
		if (!shouldRender()) {
			return;
		}

		Minecraft client = Minecraft.getInstance();
		if (client.player == null) {
			return;
		}

		int y = 4;

		String stateLabel = runtimeStateLabel();
		int stateColor = runtimeStateColor();
		graphics.text(client.font, "[VPFX] " + stateLabel, BASE_X, y, stateColor);
		y += LINE_HEIGHT;

		graphics.text(client.font, tr("vulkanpostfx.hud.pack", activePackLabel()), BASE_X, y, COLOR_INFO);
		y += LINE_HEIGHT;

		graphics.text(client.font, tr("vulkanpostfx.hud.backend", PostFxRuntimeState.getBackendName()
				+ " / " + runtimeBackendLabel()), BASE_X, y, COLOR_INFO);
		y += LINE_HEIGHT;

		String sessionLabel = activeSessionLabel();
		if (!sessionLabel.isBlank()) {
			graphics.text(client.font, "Session: " + sessionLabel, BASE_X, y, COLOR_LABEL);
			y += LINE_HEIGHT;
		}

		String targetStatsLabel = sessionTargetStatsLabel();
		if (!targetStatsLabel.isBlank()) {
			graphics.text(client.font, "Targets: " + targetStatsLabel, BASE_X, y, COLOR_LABEL);
			y += LINE_HEIGHT;
		}

		graphics.text(client.font, tr("vulkanpostfx.hud.effect", activeEffectLabel()), BASE_X, y, COLOR_INFO);
		y += LINE_HEIGHT;

		graphics.text(client.font, tr("vulkanpostfx.hud.scene_depth", sceneDepthLabel()), BASE_X, y, COLOR_LABEL);
		y += LINE_HEIGHT;

		graphics.text(client.font, tr("vulkanpostfx.hud.held_light", heldLightLabel()), BASE_X, y, COLOR_LABEL);
		y += LINE_HEIGHT;

		graphics.text(client.font, tr("vulkanpostfx.hud.colored_lights", coloredLightsLabel()), BASE_X, y, COLOR_LABEL);
		y += LINE_HEIGHT;

		graphics.text(client.font, tr("vulkanpostfx.hud.colored_light_volume", coloredLightVolumeLabel()), BASE_X, y, COLOR_LABEL);
		y += LINE_HEIGHT;

		if (PostFxRuntimeState.isNativeRuntimeFallbackActive()) {
			graphics.text(client.font, tr("vulkanpostfx.hud.native_fallback", fallbackLabel()), BASE_X, y, COLOR_WARN);
			y += LINE_HEIGHT;
		}

		String sourceLabel = activeSourceLabel();
		if (!sourceLabel.isBlank()) {
			graphics.text(client.font, tr("vulkanpostfx.hud.source", sourceLabel), BASE_X, y, COLOR_LABEL);
			y += LINE_HEIGHT;
		}

		ShadowFrameState shadowState = ShadowFrameState.get();
		ShadowRenderTargetsLite shadowTargets = ShadowRenderTargetsLite.get();
		VpfxShadowDepthState shadowDepthState = VpfxShadowDepthProvider.currentState();

		graphics.text(client.font, tr("vulkanpostfx.hud.shadow_depth", shadowDepthLabel(shadowDepthState)), BASE_X, y,
				shadowDepthState.available() ? COLOR_LABEL : COLOR_WARN);
		y += LINE_HEIGHT;

		int shadowColor = shadowState.isShadowPassEnabled() ? COLOR_ON : COLOR_OFF;
		String shadowStatus = shadowState.isShadowPassEnabled()
				? tr("vulkanpostfx.hud.shadow.on", shadowState.wasShadowPassExecuted(), shadowState.wereShadowCastersRendered())
				: tr("vulkanpostfx.hud.shadow.off");
		graphics.text(client.font, shadowStatus, BASE_X, y, shadowColor);
		y += LINE_HEIGHT;

		if (shadowState.isShadowPassEnabled() && shadowState.isShadowTargetReady()) {
			graphics.text(client.font, tr("vulkanpostfx.hud.shadow.size", shadowState.getShadowMapSize(),
							formatDist(shadowState.getTerrainShadowDistance()),
							formatDist(shadowState.getEntityShadowDistance())),
					BASE_X, y, COLOR_LABEL);
			y += LINE_HEIGHT;

			String targetInfo = tr("vulkanpostfx.hud.shadow.target_info", shadowTargets.isReady(),
					shadowState.wasShadowPassExecuted(), shadowState.wereShadowCastersRendered());
			graphics.text(client.font, targetInfo, BASE_X, y, COLOR_LABEL);
			y += LINE_HEIGHT;
		}
	}

	private static boolean shouldRender() {
		// The VPFX Status HUD overlay must obey the explicit HUD switch.
		// Shader enabled / shadow debug / failed-pack state should not force
		// the overlay visible after the user turns the HUD off in the GUI.
		return PostFxRuntimeState.isDebugHudVisible();
	}

	private static String runtimeStateLabel() {
		if (PostFxRuntimeState.isShadowDepthDebugViewEnabled()) {
			return tr("vulkanpostfx.hud.state.debug");
		}
		if (PostFxRuntimeState.isExternalPackMarkedFailed()) {
			return tr("vulkanpostfx.hud.state.failed_to_vanilla");
		}
		if (PostFxRuntimeState.isNativeRuntimeFallbackActive()) {
			return tr("vulkanpostfx.hud.state.native_to_postchain");
		}
		if (!PostFxRuntimeState.isDebugEffectEnabled()) {
			return tr("vulkanpostfx.common.off");
		}
		if (PostFxRuntimeState.getActiveExternalPostEffectId() != null) {
			return tr("vulkanpostfx.common.on");
		}
		return tr("vulkanpostfx.hud.state.on_builtin");
	}

	private static int runtimeStateColor() {
		if (PostFxRuntimeState.isExternalPackMarkedFailed()) {
			return COLOR_OFF;
		}
		if (PostFxRuntimeState.isNativeRuntimeFallbackActive()) {
			return COLOR_WARN;
		}
		if (PostFxRuntimeState.isShadowDepthDebugViewEnabled()) {
			return COLOR_WARN;
		}
		return PostFxRuntimeState.isDebugEffectEnabled() ? COLOR_ON : COLOR_OFF;
	}

	private static String activePackLabel() {
		ShaderPackContainer pack = ActiveShaderPackManager.getActivePack();
		if (pack == null) {
			return tr("vulkanpostfx.common.none");
		}

		String label = pack.manifest().name()
				+ " [" + pack.manifest().id() + "]"
				+ " <" + pack.sourceId() + ">";

		if (PostFxRuntimeState.isExternalPackMarkedFailed()) {
			Identifier failedId = PostFxRuntimeState.getFailedExternalPostEffectId();
			label += " FAILED" + (failedId == null ? "" : " (" + failedId + ")");
		} else if (PostFxRuntimeState.isNativeRuntimeFallbackActive()) {
			label += " NATIVE_FALLBACK";
		}

		return clamp(label);
	}

	private static String runtimeBackendLabel() {
		String backendId = PostFxRuntimeState.getActiveRuntimeBackendId();
		String displayName = PostFxRuntimeState.getActiveRuntimeBackendDisplayName();

		if (backendId == null || backendId.isBlank()) {
			return tr("vulkanpostfx.backend.kind.unknown");
		}

		String mode;
		if (PostFxRuntimeState.isExternalPackMarkedFailed()) {
			mode = tr("vulkanpostfx.hud.backend_mode.vanilla_fallback");
		} else if (PostFxRuntimeState.isNativeRuntimeFallbackActive()) {
			mode = tr("vulkanpostfx.hud.backend_mode.postchain_fallback");
		} else if (PostFxRuntimeState.isActiveNativeRuntimeBackend()) {
			mode = tr("vulkanpostfx.backend.kind.native");
		} else if (PostFxRuntimeState.activeRuntimeBackendUsesPostChain()) {
			mode = tr("vulkanpostfx.backend.kind.postchain");
		} else {
			mode = tr("vulkanpostfx.hud.backend_mode.custom");
		}

		String label = backendId + " (" + mode + ")";
		if (displayName != null && !displayName.isBlank() && !displayName.equals(backendId)) {
			label += " / " + displayName;
		}
		return clamp(label);
	}

	private static String activeSessionLabel() {
		VpfxActiveEffectSession session = VpfxActiveEffectSessionManager.getActiveSession();
		if (session == null || !session.active()) {
			return "";
		}

		String fallbackSummary = "n/a";
		if (session.backendSelection() != null && session.backendSelection().requirements() != null) {
			var selection = session.backendSelection();
			fallbackSummary = selection.fallbackAllowed()
					? "ok"
					: "unavailable(" + (selection.postChainCompatibility() == null
							? "?"
							: selection.postChainCompatibility().missingRequiredCapabilities().size()) + " missing)";
			fallbackSummary += " req=" + selection.requirements().required().size();
		}
		String label = "act=" + session.activationGeneration()
				+ " " + session.packId()
				+ " attempts=" + session.nativeAttemptCount()
				+ " fb=" + fallbackSummary
				+ " backend=" + (session.activeBackend() == null ? "none" : session.activeBackend().id())
				+ " graph=" + (session.runtimeGraph() == null ? "none"
						: session.runtimeGraph().passCount() + "p/" + session.runtimeGraph().targetCount() + "t")
				+ " fallback=" + session.nativeFallbackActive();
		if (session.nativeFallbackActive()) {
			label += " " + session.nativeFallbackStage();
		}
		return clamp(label);
	}

	private static String sessionTargetStatsLabel() {
		VpfxActiveEffectSession session = VpfxActiveEffectSessionManager.getActiveSession();
		if (session == null || !session.active() || session.targetResourceSession() == null) {
			return "";
		}
		return clamp(session.targetResourceSession().stats().summary());
	}

	private static String activeEffectLabel() {
		if (PostFxRuntimeState.isShadowDepthDebugViewEnabled()) {
			return tr("vulkanpostfx.hud.effect.shadow_depth_debug");
		}

		Identifier externalId = PostFxRuntimeState.getActiveExternalPostEffectId();
		if (externalId != null) {
			return clamp(externalId.toString());
		}

		String effectKey = PostFxRuntimeState.getActiveEffectKey();
		return effectKey == null || effectKey.isBlank() ? tr("vulkanpostfx.common.none") : clamp(effectKey);
	}

	private static String fallbackLabel() {
		return clamp(PostFxRuntimeState.getNativeRuntimeFallbackSummary());
	}

	private static String sceneDepthLabel() {
		VpfxSceneDepthState state = VpfxSceneDepthProvider.currentState();
		if (state.available()) {
			return clamp(state.sizeString() + " source=" + state.source() + " frame=" + state.frameEpoch());
		}
		return clamp("unavailable: " + state.reason());
	}

	private static String shadowDepthLabel(VpfxShadowDepthState state) {
		if (state == null) {
			return "unavailable: no state";
		}
		if (state.available()) {
			return clamp(state.sizeString()
					+ " source=" + state.source()
					+ " frame=" + state.frameEpoch()
					+ " light=" + state.primaryLight()
					+ " casters=" + state.castersRendered());
		}
		return clamp("unavailable: " + state.reason());
	}

	private static String heldLightLabel() {
		VpfxHeldLightInfo heldLight = VpfxHeldLightProvider.currentHeldLight();
		if (heldLight == null || !heldLight.enabled()) {
			return tr("vulkanpostfx.common.none");
		}
		return clamp(String.format(Locale.ROOT, "%s rgb=%.2f/%.2f/%.2f intensity=%.2f radius=%.2f",
				heldLight.debugName(),
				heldLight.red(),
				heldLight.green(),
				heldLight.blue(),
				heldLight.intensity(),
				heldLight.radius()));
	}

	private static String coloredLightsLabel() {
		VpfxColoredLightSnapshot snapshot = VpfxColoredLightCollector.currentSnapshot();
		if (snapshot == null || !snapshot.enabled()) {
			return clamp("unavailable: " + (snapshot == null ? "no state" : snapshot.reason()));
		}
		return clamp("count=" + snapshot.lightCount()
				+ " raw=" + snapshot.rawLightCount()
				+ " radius=" + snapshot.scanRadius()
				+ " origin=" + snapshot.originString());
	}

	private static String coloredLightVolumeLabel() {
		VpfxColoredLightVolumeState state = VpfxColoredLightVolumeAtlas.currentState();
		if (state == null || !state.atlasReady()) {
			return clamp("unavailable: " + (state == null ? "no state" : state.reason()));
		}
		return clamp("atlas=" + state.atlasSizeString()
				+ " volume=" + state.volumeSizeString()
				+ " lights=" + state.sourceLightCount()
				+ " voxels=" + state.contributingLightCount()
				+ " occlusion=" + state.occlusionSummary()
				+ " smooth=" + state.smoothingSummary()
				+ " temporal=" + state.temporalSummary());
	}

	private static String activeSourceLabel() {
		ActivePostEffectSource source = ActivePostEffectBridge.getActiveSource();
		if (source == null || !source.isPresent()) {
			return "";
		}

		String label = source.sourceKind();
		if (source.parsedConfig() != null) {
			label += " targets=" + source.parsedConfig().targets().size()
					+ " passes=" + source.parsedConfig().passes().size();
		}
		return clamp(label);
	}

	private static String formatDist(float value) {
		return String.format("%.0f", value);
	}

	private static String clamp(String value) {
		if (value == null) {
			return "";
		}
		if (value.length() <= MAX_VALUE_LENGTH) {
			return value;
		}
		return value.substring(0, Math.max(0, MAX_VALUE_LENGTH - 3)) + "...";
	}
	private static String tr(String key, Object... args) {
		return Component.translatable(key, args).getString();
	}

}
