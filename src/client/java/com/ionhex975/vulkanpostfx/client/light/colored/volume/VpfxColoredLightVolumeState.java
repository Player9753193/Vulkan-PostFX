package com.ionhex975.vulkanpostfx.client.light.colored.volume;

import net.minecraft.resources.Identifier;

/**
 * CPU-built colored-light volume atlas status.
 *
 * This is diagnostic-first so /vpfx doctor can tell whether the atlas is
 * uploaded, whether occlusion participated, and whether spatial / temporal
 * stabilization is currently active.
 */
public record VpfxColoredLightVolumeState(
        boolean enabled,
        boolean atlasReady,
        int atlasWidth,
        int atlasHeight,
        int volumeSizeX,
        int volumeSizeY,
        int volumeSizeZ,
        int tilesPerRow,
        float voxelWorldSize,
        double originX,
        double originY,
        double originZ,
        long frameEpoch,
        long lastBuildNanos,
        int sourceLightCount,
        int contributingLightCount,
        boolean occlusionEnabled,
        int occlusionRayCount,
        int occlusionBlockedRayCount,
        int occlusionSampleCount,
        float averageOcclusionTransmission,
        boolean smoothingEnabled,
        int smoothingPasses,
        int smoothingSampleCount,
        boolean temporalEnabled,
        float temporalBlend,
        boolean temporalHistoryValid,
        String temporalReason,
        float maxRed,
        float maxGreen,
        float maxBlue,
        float maxAlpha,
        Identifier textureId,
        String reason
) {
    public static VpfxColoredLightVolumeState unavailable(String reason) {
        return new VpfxColoredLightVolumeState(
                false,
                false,
                VpfxColoredLightVolumeAtlas.ATLAS_WIDTH,
                VpfxColoredLightVolumeAtlas.ATLAS_HEIGHT,
                VpfxColoredLightVolumeAtlas.VOLUME_SIZE_X,
                VpfxColoredLightVolumeAtlas.VOLUME_SIZE_Y,
                VpfxColoredLightVolumeAtlas.VOLUME_SIZE_Z,
                VpfxColoredLightVolumeAtlas.TILES_PER_ROW,
                VpfxColoredLightVolumeAtlas.VOXEL_WORLD_SIZE,
                0.0D,
                0.0D,
                0.0D,
                -1L,
                0L,
                0,
                0,
                VpfxColoredLightVolumeAtlas.OCCLUSION_ENABLED,
                0,
                0,
                0,
                1.0F,
                VpfxColoredLightVolumeAtlas.SMOOTHING_ENABLED,
                VpfxColoredLightVolumeAtlas.SMOOTHING_PASSES,
                0,
                VpfxColoredLightVolumeAtlas.TEMPORAL_STABILIZATION_ENABLED,
                VpfxColoredLightVolumeAtlas.TEMPORAL_HISTORY_WEIGHT,
                false,
                "no history",
                0.0F,
                0.0F,
                0.0F,
                0.0F,
                VpfxColoredLightVolumeAtlas.TEXTURE_ID,
                reason == null || reason.isBlank() ? "unavailable" : reason
        );
    }

    public VpfxColoredLightVolumeState {
        if (reason == null || reason.isBlank()) {
            reason = atlasReady ? "ok" : "not ready";
        }
        if (temporalReason == null || temporalReason.isBlank()) {
            temporalReason = temporalHistoryValid ? "history reused" : "history unavailable";
        }
        if (textureId == null) {
            textureId = VpfxColoredLightVolumeAtlas.TEXTURE_ID;
        }
    }

    public String atlasSizeString() {
        return atlasWidth + "x" + atlasHeight;
    }

    public String volumeSizeString() {
        return volumeSizeX + "x" + volumeSizeY + "x" + volumeSizeZ;
    }

    public String originString() {
        return "%.2f/%.2f/%.2f".formatted(originX, originY, originZ);
    }

    public String maxRgbString() {
        return "%.3f/%.3f/%.3f a=%.3f".formatted(maxRed, maxGreen, maxBlue, maxAlpha);
    }

    public String summary() {
        return "enabled=" + enabled
                + ", ready=" + atlasReady
                + ", atlas=" + atlasSizeString()
                + ", volume=" + volumeSizeString()
                + ", lights=" + contributingLightCount + "/" + sourceLightCount
                + ", occlusion=" + occlusionSummary()
                + ", smoothing=" + smoothingSummary()
                + ", temporal=" + temporalSummary()
                + ", frame=" + frameEpoch
                + ", origin=" + originString()
                + ", reason=" + reason;
    }

    public String occlusionSummary() {
        if (!occlusionEnabled) {
            return "disabled";
        }
        return "rays=" + occlusionRayCount
                + ", blocked=" + occlusionBlockedRayCount
                + ", samples=" + occlusionSampleCount
                + ", avgTransmission=" + "%.3f".formatted(averageOcclusionTransmission);
    }

    public String smoothingSummary() {
        if (!smoothingEnabled) {
            return "disabled";
        }
        return "passes=" + smoothingPasses + ", samples=" + smoothingSampleCount;
    }

    public String temporalSummary() {
        if (!temporalEnabled) {
            return "disabled";
        }
        return "history=" + temporalHistoryValid
                + ", blend=" + "%.2f".formatted(temporalBlend)
                + ", reason=" + temporalReason;
    }
}
