package com.ionhex975.vulkanpostfx.client.pack.vpfx.param;

import java.util.Arrays;

public final class VpfxPackParameterDefinition {
    private final String id;
    private final VpfxPackParameterType type;
    private final String label;
    private final String description;
    private final float[] defaultVec4;
    private final float min;
    private final float max;
    private final int slot;

    public VpfxPackParameterDefinition(
            String id,
            VpfxPackParameterType type,
            String label,
            String description,
            float[] defaultVec4,
            float min,
            float max,
            int slot
    ) {
        this.id = id;
        this.type = type;
        this.label = label == null || label.isBlank() ? id : label;
        this.description = description == null ? "" : description;
        this.defaultVec4 = normalize(defaultVec4);
        this.min = min;
        this.max = max;
        this.slot = slot;
    }

    public String id() {
        return id;
    }

    public VpfxPackParameterType type() {
        return type;
    }

    public String label() {
        return label;
    }

    public String description() {
        return description;
    }

    public float[] defaultVec4() {
        return Arrays.copyOf(defaultVec4, 4);
    }

    public float min() {
        return min;
    }

    public float max() {
        return max;
    }

    public int slot() {
        return slot;
    }

    public float[] clamp(float[] value) {
        float[] out = normalize(value);
        switch (type) {
            case FLOAT -> out[0] = clampScalar(out[0]);
            case INT -> out[0] = Math.round(clampScalar(out[0]));
            case BOOL -> out[0] = out[0] >= 0.5F ? 1.0F : 0.0F;
            case COLOR -> {
                out[0] = clamp01(out[0]);
                out[1] = clamp01(out[1]);
                out[2] = clamp01(out[2]);
                out[3] = clamp01(out[3] == 0.0F ? 1.0F : out[3]);
            }
        }
        return out;
    }

    public String formatValue(float[] value) {
        float[] v = clamp(value);
        return switch (type) {
            case FLOAT -> String.format(java.util.Locale.ROOT, "%.3f", v[0]);
            case INT -> String.valueOf(Math.round(v[0]));
            case BOOL -> v[0] >= 0.5F ? "true" : "false";
            case COLOR -> String.format(java.util.Locale.ROOT, "%.2f / %.2f / %.2f", v[0], v[1], v[2]);
        };
    }

    public float[] nextValue(float[] current) {
        float[] value = clamp(current == null ? defaultVec4 : current);
        switch (type) {
            case BOOL -> value[0] = value[0] >= 0.5F ? 0.0F : 1.0F;
            case INT -> {
                int minI = Math.round(min);
                int maxI = Math.round(max);
                int next = Math.round(value[0]) + 1;
                if (next > maxI) {
                    next = minI;
                }
                value[0] = next;
            }
            case FLOAT -> {
                float range = Math.max(0.0001F, max - min);
                float step = range / 20.0F;
                float next = value[0] + step;
                if (next > max + step * 0.5F) {
                    next = min;
                }
                value[0] = clampScalar(next);
            }
            case COLOR -> {
                float[][] presets = {
                        {1.0F, 1.0F, 1.0F, 1.0F},
                        {1.0F, 0.72F, 0.38F, 1.0F},
                        {0.35F, 0.70F, 1.0F, 1.0F},
                        {1.0F, 0.20F, 0.16F, 1.0F},
                        {0.35F, 1.0F, 0.55F, 1.0F},
                        {0.75F, 0.45F, 1.0F, 1.0F}
                };
                int best = 0;
                float bestDist = Float.MAX_VALUE;
                for (int i = 0; i < presets.length; i++) {
                    float dr = value[0] - presets[i][0];
                    float dg = value[1] - presets[i][1];
                    float db = value[2] - presets[i][2];
                    float dist = dr * dr + dg * dg + db * db;
                    if (dist < bestDist) {
                        bestDist = dist;
                        best = i;
                    }
                }
                value = Arrays.copyOf(presets[(best + 1) % presets.length], 4);
            }
        }
        return clamp(value);
    }

    private float clampScalar(float value) {
        return Math.max(min, Math.min(max, value));
    }

    private static float clamp01(float value) {
        return Math.max(0.0F, Math.min(1.0F, value));
    }

    private static float[] normalize(float[] value) {
        float[] out = new float[]{0.0F, 0.0F, 0.0F, 0.0F};
        if (value != null) {
            for (int i = 0; i < Math.min(4, value.length); i++) {
                out[i] = value[i];
            }
        }
        return out;
    }
}
