package com.ionhex975.vulkanpostfx.client;

import com.ionhex975.vulkanpostfx.VulkanPostFX;
import com.ionhex975.vulkanpostfx.client.command.VpfxClientCommands;
import com.ionhex975.vulkanpostfx.client.input.PostFxDebugKeybinds;
import com.ionhex975.vulkanpostfx.client.pack.ActiveShaderPackManager;
import com.ionhex975.vulkanpostfx.client.reload.PostFxReloadHooks;
import com.ionhex975.vulkanpostfx.client.runtime.ActivePostEffectBridge;
import com.ionhex975.vulkanpostfx.client.runtime.VpfxActiveEffectSessionManager;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.VpfxNativeFullscreenExecutor;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.VpfxNativeUserPipelineCache;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.framegraph.VpfxNativeFrameGraphPipelineCache;
import com.ionhex975.vulkanpostfx.client.runtime.texture.dynamic.VpfxRuntimeTextureBus;
import com.ionhex975.vulkanpostfx.client.state.PostFxRuntimeState;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.resource.ResourceManagerHelper;
import net.minecraft.server.packs.PackType;

public class VulkanPostFXClient implements ClientModInitializer {
	@Override
	public void onInitializeClient() {
		VulkanPostFX.LOGGER.info("[{}] Client bootstrap initialized", VulkanPostFX.MOD_ID);
		PostFxRuntimeState.markClientInit();
		VpfxRuntimeTextureBus.bootstrapDefaults();

		ActiveShaderPackManager.bootstrap();
		if (ActiveShaderPackManager.getActivePack() != null) {
			PostFxRuntimeState.setActiveEffectKey(ActiveShaderPackManager.getActiveEffectKey());
		}

		ActivePostEffectBridge.refreshFromActivePack();

		VpfxClientCommands.init();
		PostFxDebugKeybinds.init();
		ResourceManagerHelper.get(PackType.CLIENT_RESOURCES)
				.registerReloadListener(PostFxReloadHooks.createReloadListener());

		// NR-3.0: session-scoped native target lifecycle — release on world unload,
		// terminal dispose on client shutdown.
		ClientTickEvents.END_CLIENT_TICK.register(VpfxActiveEffectSessionManager::onClientTick);
		ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
			VpfxActiveEffectSessionManager.disposeActiveSessionTargetResources("client shutdown");
			// NR-3.4: pipeline caches (success AND failure) are fully released on shutdown —
			// the one lifecycle point where "release everything unconditionally" is correct,
			// unlike a routine pack switch or resource reload preparation.
			VpfxNativeUserPipelineCache.clear();
			VpfxNativeFrameGraphPipelineCache.clear();
			VpfxNativeFullscreenExecutor.invalidatePipeline();
		});

		VulkanPostFX.LOGGER.info("[{}] Runtime texture bus initialized: {}", VulkanPostFX.MOD_ID, VpfxRuntimeTextureBus.debugSummary());
		VulkanPostFX.LOGGER.info("[{}] Command registered: /vpfx reload", VulkanPostFX.MOD_ID);
		VulkanPostFX.LOGGER.info("[{}] Key registered: F7 opens VPFX shader pack menu", VulkanPostFX.MOD_ID);
		VulkanPostFX.LOGGER.info("[{}] Key registered: F8 toggles vanilla/shader", VulkanPostFX.MOD_ID);
		VulkanPostFX.LOGGER.info("[{}] Key registered: F9 toggles shadow depth debug", VulkanPostFX.MOD_ID);
		VulkanPostFX.LOGGER.info("[{}] Key registered: F10 hot-reloads VPFX shader pack", VulkanPostFX.MOD_ID);
		VulkanPostFX.LOGGER.info("[{}] Resource reload listener registered", VulkanPostFX.MOD_ID);
	}
}