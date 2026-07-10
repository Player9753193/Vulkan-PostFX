package com.ionhex975.vulkanpostfx.client.light.colored.volume;

import com.ionhex975.vulkanpostfx.VulkanPostFX;
import com.ionhex975.vulkanpostfx.client.light.colored.VpfxColoredLightCollector;
import com.ionhex975.vulkanpostfx.client.light.colored.VpfxColoredLightInfo;
import com.ionhex975.vulkanpostfx.client.light.colored.VpfxColoredLightSnapshot;
import com.ionhex975.vulkanpostfx.client.runtime.texture.dynamic.VpfxRuntimeTextureBus;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Arrays;
import java.util.List;

/**
 * CPU-built low-resolution colored-light 3D volume packed into a 2D RGBA8 atlas.
 *
 * This intentionally avoids Iris-level custom images / SSBO / compute shaders.
 * It gives VPFX a conservative, PostChain-friendly data texture that later
 * raymarch shaders can sample as a first colored-light transport approximation.
 */
public final class VpfxColoredLightVolumeAtlas {
    public static final int VOLUME_SIZE_X = 32;
    public static final int VOLUME_SIZE_Y = 16;
    public static final int VOLUME_SIZE_Z = 32;
    public static final int TILES_PER_ROW = 4;
    public static final int ATLAS_WIDTH = VOLUME_SIZE_X * TILES_PER_ROW;
    public static final int ATLAS_HEIGHT = VOLUME_SIZE_Z * ((VOLUME_SIZE_Y + TILES_PER_ROW - 1) / TILES_PER_ROW);
    public static final int VOXEL_COUNT = VOLUME_SIZE_X * VOLUME_SIZE_Y * VOLUME_SIZE_Z;
    private static final int CHANNELS = 4;

    public static final float VOXEL_WORLD_SIZE = 1.5F;

    public static final boolean OCCLUSION_ENABLED = true;
    public static final int OCCLUSION_MAX_STEPS = 10;
    public static final float OCCLUSION_SOLID_TRANSMISSION = 0.18F;
    public static final float OCCLUSION_MIN_TRANSMISSION = 0.035F;

    public static final boolean SMOOTHING_ENABLED = true;
    public static final int SMOOTHING_PASSES = 2;
    public static final float SMOOTHING_CENTER_WEIGHT = 0.58F;
    public static final float SMOOTHING_FACE_WEIGHT = (1.0F - SMOOTHING_CENTER_WEIGHT) / 6.0F;

    public static final boolean TEMPORAL_STABILIZATION_ENABLED = true;
    /**
     * History weight used only when the volume origin is stable. Keeping this
     * lower than a TAA history weight prevents obvious ghosting when lights are
     * added or removed, but still damps atlas flicker from occlusion sampling.
     */
    public static final float TEMPORAL_HISTORY_WEIGHT = 0.62F;

    public static final Identifier TEXTURE_ID = Identifier.fromNamespaceAndPath(VulkanPostFX.MOD_ID, VpfxRuntimeTextureBus.COLORED_LIGHT_VOLUME);

    private static DynamicTexture texture;
    private static NativeImage image;
    private static VpfxColoredLightVolumeState state = VpfxColoredLightVolumeState.unavailable("not built yet");
    private static long lastBuiltCollectorFrame = Long.MIN_VALUE;
    private static int lastOriginX = Integer.MIN_VALUE;
    private static int lastOriginY = Integer.MIN_VALUE;
    private static int lastOriginZ = Integer.MIN_VALUE;
    private static boolean textureRegistered;

    private static float[] rawVolume;
    private static float[] smoothVolume;
    private static float[] temporalOutputVolume;
    private static float[] temporalHistoryVolume;
    private static boolean temporalHistoryValid;
    private static double temporalOriginX = Double.NaN;
    private static double temporalOriginY = Double.NaN;
    private static double temporalOriginZ = Double.NaN;
    private static String lastTemporalReason = "no history";

    private static final ThreadLocal<BlockPos.MutableBlockPos> OCCLUSION_SAMPLE_POS = ThreadLocal.withInitial(BlockPos.MutableBlockPos::new);

    private VpfxColoredLightVolumeAtlas() {
    }

    public static synchronized VpfxColoredLightVolumeState currentState() {
        return state;
    }

    public static synchronized void invalidate(String reason) {
        lastBuiltCollectorFrame = Long.MIN_VALUE;
        lastOriginX = Integer.MIN_VALUE;
        lastOriginY = Integer.MIN_VALUE;
        lastOriginZ = Integer.MIN_VALUE;
        resetTemporalHistory(reason == null || reason.isBlank() ? "invalidated" : reason);
        state = VpfxColoredLightVolumeState.unavailable(reason);
        VpfxRuntimeTextureBus.markUnavailable(VpfxRuntimeTextureBus.COLORED_LIGHT_VOLUME, state.reason());
    }

    public static synchronized VpfxColoredLightVolumeState update(Minecraft minecraft, boolean force) {
        if (minecraft == null || minecraft.level == null || minecraft.player == null) {
            invalidate("client level/player unavailable");
            return state;
        }

        if (!RenderSystem.isOnRenderThread()) {
            // DynamicTexture allocation/upload must stay on the render thread.
            state = VpfxColoredLightVolumeState.unavailable("not on render thread; atlas upload skipped");
            VpfxRuntimeTextureBus.markUnavailable(VpfxRuntimeTextureBus.COLORED_LIGHT_VOLUME, state.reason());
            return state;
        }

        VpfxColoredLightSnapshot snapshot = VpfxColoredLightCollector.currentSnapshot(force);
        if (!snapshot.enabled()) {
            clearTexture(minecraft, snapshot.reason());
            return state;
        }

        boolean sameCollectorFrame = snapshot.frameEpoch() == lastBuiltCollectorFrame;
        boolean sameOrigin = snapshot.originX() == lastOriginX
                && snapshot.originY() == lastOriginY
                && snapshot.originZ() == lastOriginZ;
        if (!force && sameCollectorFrame && sameOrigin && state.atlasReady()) {
            return state;
        }

        ensureTexture(minecraft);
        ensureVolumeArrays();
        buildAtlas(minecraft.level, snapshot);
        texture.upload();

        lastBuiltCollectorFrame = snapshot.frameEpoch();
        lastOriginX = snapshot.originX();
        lastOriginY = snapshot.originY();
        lastOriginZ = snapshot.originZ();

        VpfxRuntimeTextureBus.markReady(
                VpfxRuntimeTextureBus.COLORED_LIGHT_VOLUME,
                ATLAS_WIDTH,
                ATLAS_HEIGHT,
                snapshot.frameEpoch(),
                "colored light volume atlas uploaded: " + state.summary()
        );
        return state;
    }

    private static void ensureTexture(Minecraft minecraft) {
        if (image == null || image.isClosed() || image.getWidth() != ATLAS_WIDTH || image.getHeight() != ATLAS_HEIGHT) {
            if (texture != null) {
                texture.close();
                texture = null;
                textureRegistered = false;
            }
            image = new NativeImage(ATLAS_WIDTH, ATLAS_HEIGHT, true);
            texture = new DynamicTexture(() -> "VPFX Colored Light Volume Atlas", image);
            textureRegistered = false;
        }

        if (!textureRegistered) {
            minecraft.getTextureManager().register(TEXTURE_ID, texture);
            textureRegistered = true;
        }
    }

    private static void ensureVolumeArrays() {
        int size = VOXEL_COUNT * CHANNELS;
        if (rawVolume == null || rawVolume.length != size) {
            rawVolume = new float[size];
        }
        if (smoothVolume == null || smoothVolume.length != size) {
            smoothVolume = new float[size];
        }
        if (temporalOutputVolume == null || temporalOutputVolume.length != size) {
            temporalOutputVolume = new float[size];
        }
        if (temporalHistoryVolume == null || temporalHistoryVolume.length != size) {
            temporalHistoryVolume = new float[size];
            resetTemporalHistory("history buffer recreated");
        }
    }

    private static void clearTexture(Minecraft minecraft, String reason) {
        if (!RenderSystem.isOnRenderThread()) {
            resetTemporalHistory(reason);
            state = VpfxColoredLightVolumeState.unavailable(reason);
            VpfxRuntimeTextureBus.markUnavailable(VpfxRuntimeTextureBus.COLORED_LIGHT_VOLUME, state.reason());
            return;
        }

        ensureTexture(minecraft);
        ensureVolumeArrays();
        Arrays.fill(rawVolume, 0.0F);
        Arrays.fill(smoothVolume, 0.0F);
        Arrays.fill(temporalOutputVolume, 0.0F);
        resetTemporalHistory(reason == null || reason.isBlank() ? "no colored lights" : reason);
        fillImage(0);
        texture.upload();
        state = new VpfxColoredLightVolumeState(
                true,
                true,
                ATLAS_WIDTH,
                ATLAS_HEIGHT,
                VOLUME_SIZE_X,
                VOLUME_SIZE_Y,
                VOLUME_SIZE_Z,
                TILES_PER_ROW,
                VOXEL_WORLD_SIZE,
                0.0D,
                0.0D,
                0.0D,
                minecraft.level == null ? -1L : minecraft.level.getGameTime(),
                0L,
                0,
                0,
                OCCLUSION_ENABLED,
                0,
                0,
                0,
                1.0F,
                SMOOTHING_ENABLED,
                SMOOTHING_PASSES,
                0,
                TEMPORAL_STABILIZATION_ENABLED,
                TEMPORAL_HISTORY_WEIGHT,
                false,
                lastTemporalReason,
                0.0F,
                0.0F,
                0.0F,
                0.0F,
                TEXTURE_ID,
                reason == null || reason.isBlank() ? "no colored lights" : reason
        );
        VpfxRuntimeTextureBus.markReady(
                VpfxRuntimeTextureBus.COLORED_LIGHT_VOLUME,
                ATLAS_WIDTH,
                ATLAS_HEIGHT,
                state.frameEpoch(),
                "colored light volume atlas blank: " + state.reason()
        );
    }

    private static void buildAtlas(Level level, VpfxColoredLightSnapshot snapshot) {
        long startNanos = System.nanoTime();
        List<VpfxColoredLightInfo> lights = snapshot.lights();
        double originX = snapshot.originX() + 0.5D - (VOLUME_SIZE_X * VOXEL_WORLD_SIZE) * 0.5D;
        double originY = snapshot.originY() + 1.0D - (VOLUME_SIZE_Y * VOXEL_WORLD_SIZE) * 0.5D;
        double originZ = snapshot.originZ() + 0.5D - (VOLUME_SIZE_Z * VOXEL_WORLD_SIZE) * 0.5D;

        Arrays.fill(rawVolume, 0.0F);
        OcclusionStats occlusionStats = new OcclusionStats();

        for (int y = 0; y < VOLUME_SIZE_Y; y++) {
            for (int z = 0; z < VOLUME_SIZE_Z; z++) {
                for (int x = 0; x < VOLUME_SIZE_X; x++) {
                    double wx = originX + (x + 0.5D) * VOXEL_WORLD_SIZE;
                    double wy = originY + (y + 0.5D) * VOXEL_WORLD_SIZE;
                    double wz = originZ + (z + 0.5D) * VOXEL_WORLD_SIZE;

                    float r = 0.0F;
                    float g = 0.0F;
                    float b = 0.0F;

                    for (VpfxColoredLightInfo light : lights) {
                        float radius = Math.max(0.001F, light.radius());
                        double lx = light.blockX() + 0.5D;
                        double ly = light.blockY() + 0.5D;
                        double lz = light.blockZ() + 0.5D;
                        double dx = wx - lx;
                        double dy = wy - ly;
                        double dz = wz - lz;
                        double distSq = dx * dx + dy * dy + dz * dz;
                        double radiusSq = (double) radius * radius;
                        if (distSq >= radiusSq) {
                            continue;
                        }

                        float dist = (float) Math.sqrt(distSq);
                        float falloff = 1.0F - dist / radius;
                        falloff = falloff * falloff;

                        float transmission = occlusionTransmission(level, light, lx, ly, lz, wx, wy, wz, dist, occlusionStats);
                        if (transmission <= OCCLUSION_MIN_TRANSMISSION) {
                            continue;
                        }

                        float energy = light.intensity() * falloff * transmission;
                        r += light.red() * energy;
                        g += light.green() * energy;
                        b += light.blue() * energy;
                    }

                    int base = volumeIndex(x, y, z);
                    rawVolume[base] = compress(r);
                    rawVolume[base + 1] = compress(g);
                    rawVolume[base + 2] = compress(b);
                    rawVolume[base + 3] = Math.min(1.0F, (float) Math.sqrt(r * r + g * g + b * b) * 0.55F);
                }
            }
        }

        int smoothingSamples = 0;
        float[] stabilized = rawVolume;
        if (SMOOTHING_ENABLED && SMOOTHING_PASSES > 0) {
            stabilized = applySmoothing(rawVolume, smoothVolume, SMOOTHING_PASSES);
            smoothingSamples = VOXEL_COUNT * SMOOTHING_PASSES;
        }

        TemporalResult temporal = applyTemporal(stabilized, originX, originY, originZ);
        writeImageFromVolume(temporal.output());

        VolumeStats volumeStats = computeVolumeStats(temporal.output());
        long elapsed = System.nanoTime() - startNanos;
        state = new VpfxColoredLightVolumeState(
                true,
                true,
                ATLAS_WIDTH,
                ATLAS_HEIGHT,
                VOLUME_SIZE_X,
                VOLUME_SIZE_Y,
                VOLUME_SIZE_Z,
                TILES_PER_ROW,
                VOXEL_WORLD_SIZE,
                originX,
                originY,
                originZ,
                snapshot.frameEpoch(),
                elapsed,
                snapshot.lightCount(),
                volumeStats.contributingVoxels,
                OCCLUSION_ENABLED,
                occlusionStats.rayCount,
                occlusionStats.blockedRayCount,
                occlusionStats.sampleCount,
                occlusionStats.averageTransmission(),
                SMOOTHING_ENABLED,
                SMOOTHING_PASSES,
                smoothingSamples,
                TEMPORAL_STABILIZATION_ENABLED,
                TEMPORAL_HISTORY_WEIGHT,
                temporal.historyValidAfter(),
                temporal.reason(),
                volumeStats.maxR,
                volumeStats.maxG,
                volumeStats.maxB,
                volumeStats.maxA,
                TEXTURE_ID,
                snapshot.lightCount() == 0 ? "blank atlas" : "ok"
        );
    }

    private static float[] applySmoothing(float[] source, float[] scratch, int passes) {
        float[] read = source;
        float[] write = scratch;
        for (int pass = 0; pass < passes; pass++) {
            for (int y = 0; y < VOLUME_SIZE_Y; y++) {
                for (int z = 0; z < VOLUME_SIZE_Z; z++) {
                    for (int x = 0; x < VOLUME_SIZE_X; x++) {
                        int base = volumeIndex(x, y, z);
                        int xp = Math.min(VOLUME_SIZE_X - 1, x + 1);
                        int xm = Math.max(0, x - 1);
                        int yp = Math.min(VOLUME_SIZE_Y - 1, y + 1);
                        int ym = Math.max(0, y - 1);
                        int zp = Math.min(VOLUME_SIZE_Z - 1, z + 1);
                        int zm = Math.max(0, z - 1);

                        int xpb = volumeIndex(xp, y, z);
                        int xmb = volumeIndex(xm, y, z);
                        int ypb = volumeIndex(x, yp, z);
                        int ymb = volumeIndex(x, ym, z);
                        int zpb = volumeIndex(x, y, zp);
                        int zmb = volumeIndex(x, y, zm);

                        for (int c = 0; c < CHANNELS; c++) {
                            write[base + c] = read[base + c] * SMOOTHING_CENTER_WEIGHT
                                    + (read[xpb + c]
                                    + read[xmb + c]
                                    + read[ypb + c]
                                    + read[ymb + c]
                                    + read[zpb + c]
                                    + read[zmb + c]) * SMOOTHING_FACE_WEIGHT;
                        }
                    }
                }
            }

            float[] tmp = read;
            read = write;
            write = tmp;
        }
        return read;
    }

    private static TemporalResult applyTemporal(float[] current, double originX, double originY, double originZ) {
        if (!TEMPORAL_STABILIZATION_ENABLED) {
            System.arraycopy(current, 0, temporalOutputVolume, 0, current.length);
            System.arraycopy(temporalOutputVolume, 0, temporalHistoryVolume, 0, current.length);
            temporalHistoryValid = true;
            temporalOriginX = originX;
            temporalOriginY = originY;
            temporalOriginZ = originZ;
            lastTemporalReason = "disabled; current copied to history";
            return new TemporalResult(temporalOutputVolume, temporalHistoryValid, lastTemporalReason);
        }

        boolean sameOrigin = temporalHistoryValid
                && Double.compare(temporalOriginX, originX) == 0
                && Double.compare(temporalOriginY, originY) == 0
                && Double.compare(temporalOriginZ, originZ) == 0;

        if (!sameOrigin) {
            System.arraycopy(current, 0, temporalOutputVolume, 0, current.length);
            System.arraycopy(current, 0, temporalHistoryVolume, 0, current.length);
            temporalHistoryValid = true;
            temporalOriginX = originX;
            temporalOriginY = originY;
            temporalOriginZ = originZ;
            lastTemporalReason = "history reset: volume origin changed or no previous history";
            return new TemporalResult(temporalOutputVolume, temporalHistoryValid, lastTemporalReason);
        }

        float currentWeight = 1.0F - TEMPORAL_HISTORY_WEIGHT;
        for (int i = 0; i < current.length; i++) {
            float blended = temporalHistoryVolume[i] * TEMPORAL_HISTORY_WEIGHT + current[i] * currentWeight;
            temporalOutputVolume[i] = Math.max(0.0F, Math.min(1.0F, blended));
        }
        System.arraycopy(temporalOutputVolume, 0, temporalHistoryVolume, 0, current.length);
        temporalOriginX = originX;
        temporalOriginY = originY;
        temporalOriginZ = originZ;
        lastTemporalReason = "history reused";
        return new TemporalResult(temporalOutputVolume, true, lastTemporalReason);
    }

    private static void resetTemporalHistory(String reason) {
        temporalHistoryValid = false;
        temporalOriginX = Double.NaN;
        temporalOriginY = Double.NaN;
        temporalOriginZ = Double.NaN;
        lastTemporalReason = reason == null || reason.isBlank() ? "history reset" : reason;
        if (temporalHistoryVolume != null) {
            Arrays.fill(temporalHistoryVolume, 0.0F);
        }
    }

    private static void writeImageFromVolume(float[] volume) {
        for (int y = 0; y < VOLUME_SIZE_Y; y++) {
            for (int z = 0; z < VOLUME_SIZE_Z; z++) {
                for (int x = 0; x < VOLUME_SIZE_X; x++) {
                    int base = volumeIndex(x, y, z);
                    setVoxel(
                            x,
                            y,
                            z,
                            volume[base],
                            volume[base + 1],
                            volume[base + 2],
                            volume[base + 3]
                    );
                }
            }
        }
    }

    private static VolumeStats computeVolumeStats(float[] volume) {
        VolumeStats stats = new VolumeStats();
        for (int base = 0; base < volume.length; base += CHANNELS) {
            float r = volume[base];
            float g = volume[base + 1];
            float b = volume[base + 2];
            float a = volume[base + 3];
            if (a > 0.003F) {
                stats.contributingVoxels++;
            }
            stats.maxR = Math.max(stats.maxR, r);
            stats.maxG = Math.max(stats.maxG, g);
            stats.maxB = Math.max(stats.maxB, b);
            stats.maxA = Math.max(stats.maxA, a);
        }
        return stats;
    }

    private static float occlusionTransmission(
            Level level,
            VpfxColoredLightInfo light,
            double lightX,
            double lightY,
            double lightZ,
            double sampleX,
            double sampleY,
            double sampleZ,
            float distance,
            OcclusionStats stats
    ) {
        if (!OCCLUSION_ENABLED || level == null || distance < 2.25F || light.source().contains("hand")) {
            return 1.0F;
        }

        stats.rayCount++;

        int steps = Math.max(2, Math.min(OCCLUSION_MAX_STEPS, (int) Math.ceil(distance / 1.35F)));
        double stepX = (sampleX - lightX) / (double) steps;
        double stepY = (sampleY - lightY) / (double) steps;
        double stepZ = (sampleZ - lightZ) / (double) steps;

        float transmission = 1.0F;
        boolean blocked = false;
        BlockPos.MutableBlockPos mutablePos = OCCLUSION_SAMPLE_POS.get();

        for (int i = 1; i < steps; i++) {
            double px = lightX + stepX * i;
            double py = lightY + stepY * i;
            double pz = lightZ + stepZ * i;
            int bx = (int) Math.floor(px);
            int by = (int) Math.floor(py);
            int bz = (int) Math.floor(pz);

            // Do not let the emitter block itself shadow the entire volume.
            if (bx == light.blockX() && by == light.blockY() && bz == light.blockZ()) {
                continue;
            }

            stats.sampleCount++;
            mutablePos.set(bx, by, bz);
            BlockState state = level.getBlockState(mutablePos);
            float blocker = blockerStrength(state);
            if (blocker <= 0.001F) {
                continue;
            }

            blocked = true;
            transmission *= Math.max(0.0F, 1.0F - blocker);
            if (transmission <= OCCLUSION_MIN_TRANSMISSION) {
                transmission = 0.0F;
                break;
            }
        }

        if (blocked) {
            stats.blockedRayCount++;
        }
        stats.transmissionSum += transmission;
        return transmission;
    }

    private static float blockerStrength(BlockState state) {
        if (state == null || state.isAir()) {
            return 0.0F;
        }
        if (state.isSolidRender()) {
            return 1.0F - OCCLUSION_SOLID_TRANSMISSION;
        }
        if (state.canOcclude()) {
            return 0.48F;
        }
        if (state.getLightEmission() > 0) {
            return 0.0F;
        }
        return 0.18F;
    }

    private static int volumeIndex(int x, int y, int z) {
        return (((y * VOLUME_SIZE_Z) + z) * VOLUME_SIZE_X + x) * CHANNELS;
    }

    private static void setVoxel(int x, int y, int z, float red, float green, float blue, float alpha) {
        int tileX = y % TILES_PER_ROW;
        int tileY = y / TILES_PER_ROW;
        int atlasX = tileX * VOLUME_SIZE_X + x;
        int atlasY = tileY * VOLUME_SIZE_Z + z;
        int pixel = ARGB.color(toByte(alpha), toByte(red), toByte(green), toByte(blue));
        image.setPixel(atlasX, atlasY, pixel);
    }

    private static void fillImage(int pixel) {
        if (image == null || image.isClosed()) {
            return;
        }
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                image.setPixel(x, y, pixel);
            }
        }
    }

    private static float compress(float value) {
        if (!(value > 0.0F)) {
            return 0.0F;
        }
        // Cheap HDR compression for RGBA8 storage. The later raymarch pass can
        // still treat this as perceptual colored-light density rather than raw energy.
        return 1.0F - (float) Math.exp(-value * 0.72F);
    }

    private static int toByte(float value) {
        float clamped = Math.max(0.0F, Math.min(1.0F, value));
        return Math.max(0, Math.min(255, Math.round(clamped * 255.0F)));
    }

    private record TemporalResult(float[] output, boolean historyValidAfter, String reason) {
    }

    private static final class VolumeStats {
        int contributingVoxels;
        float maxR;
        float maxG;
        float maxB;
        float maxA;
    }

    private static final class OcclusionStats {
        int rayCount;
        int blockedRayCount;
        int sampleCount;
        double transmissionSum;

        float averageTransmission() {
            if (rayCount <= 0) {
                return 1.0F;
            }
            return (float) Math.max(0.0D, Math.min(1.0D, transmissionSum / (double) rayCount));
        }
    }
}
