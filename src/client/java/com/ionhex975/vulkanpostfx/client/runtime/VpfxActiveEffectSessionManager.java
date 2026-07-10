package com.ionhex975.vulkanpostfx.client.runtime;

import com.ionhex975.vulkanpostfx.VulkanPostFX;
import net.minecraft.client.Minecraft;

public final class VpfxActiveEffectSessionManager {
    private static volatile VpfxActiveEffectSession activeSession = VpfxActiveEffectSession.none();
    private static boolean levelWasPresent;

    private VpfxActiveEffectSessionManager() {
    }

    public static VpfxActiveEffectSession getActiveSession() {
        return activeSession;
    }

    public static void setActiveSession(VpfxActiveEffectSession session) {
        VpfxActiveEffectSession previous = activeSession;
        activeSession = session == null ? VpfxActiveEffectSession.none() : session;
        if (previous != activeSession) {
            previous.disposeNativeTargetResources("active session replaced");
        }
        VulkanPostFX.LOGGER.info(
                "[{}] VPFX active effect session prepared: {}",
                VulkanPostFX.MOD_ID,
                activeSession.describe()
        );
    }

    public static void clear(String reason) {
        VpfxActiveEffectSession previous = activeSession;
        activeSession = VpfxActiveEffectSession.none();
        previous.disposeNativeTargetResources(
                "session cleared: " + (reason == null || reason.isBlank() ? "unspecified" : reason)
        );
        VulkanPostFX.LOGGER.info(
                "[{}] VPFX active effect session cleared: {}",
                VulkanPostFX.MOD_ID,
                reason == null || reason.isBlank() ? "unspecified" : reason
        );
    }

    /**
     * NR-3.0: frees the active session's native targets without ending the session.
     * The session stays active and rebuilds its targets lazily on the next native frame.
     */
    public static void releaseActiveSessionTargetResources(String reason) {
        activeSession.releaseNativeTargetResources(reason);
    }

    /**
     * NR-3.0: terminal dispose of the active session's native targets (client shutdown).
     */
    public static void disposeActiveSessionTargetResources(String reason) {
        activeSession.disposeNativeTargetResources(reason);
    }

    /**
     * NR-3.0: world-unload detection. Called from the client tick event; when the client
     * level transitions from present to absent, session-owned native targets are released
     * (not terminally disposed, so re-entering a world keeps native available).
     */
    public static void onClientTick(Minecraft client) {
        boolean levelPresent = client != null && client.level != null;
        if (levelWasPresent && !levelPresent) {
            releaseActiveSessionTargetResources("world unloaded");
        }
        levelWasPresent = levelPresent;
    }
}
