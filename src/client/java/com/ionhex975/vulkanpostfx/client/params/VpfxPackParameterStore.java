package com.ionhex975.vulkanpostfx.client.params;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ionhex975.vulkanpostfx.VulkanPostFX;
import com.ionhex975.vulkanpostfx.client.pack.ShaderPackContainer;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.VpfxPackManifest;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.param.VpfxPackParameterDefinition;
import net.minecraft.client.Minecraft;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class VpfxPackParameterStore {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    public static final int PARAMETER_SLOT_COUNT = 32;

    private static boolean loaded;
    private static final Map<String, Map<String, float[]>> VALUES = new LinkedHashMap<>();

    private VpfxPackParameterStore() {
    }

    public static Map<String, float[]> effectiveValues(VpfxPackManifest manifest) {
        ensureLoaded();
        Map<String, float[]> result = new LinkedHashMap<>();
        if (manifest == null || manifest.getParameters().isEmpty()) {
            return result;
        }
        Map<String, float[]> stored = VALUES.getOrDefault(manifest.getPackId(), Map.of());
        for (VpfxPackParameterDefinition definition : manifest.getParameters().values()) {
            float[] value = stored.get(definition.id());
            result.put(definition.id(), definition.clamp(value == null ? definition.defaultVec4() : value));
        }
        return result;
    }

    public static float[] effectiveValue(VpfxPackManifest manifest, VpfxPackParameterDefinition definition) {
        ensureLoaded();
        if (manifest == null || definition == null) {
            return new float[]{0.0F, 0.0F, 0.0F, 0.0F};
        }
        Map<String, float[]> stored = VALUES.getOrDefault(manifest.getPackId(), Map.of());
        float[] value = stored.get(definition.id());
        return definition.clamp(value == null ? definition.defaultVec4() : value);
    }

    public static void cycleNext(ShaderPackContainer pack, String parameterId) {
        if (pack == null || !pack.isVpfxNativePack() || pack.vpfxDefinition() == null) {
            return;
        }
        VpfxPackManifest manifest = pack.vpfxDefinition().getManifest();
        VpfxPackParameterDefinition definition = manifest.getParameters().get(parameterId);
        if (definition == null) {
            return;
        }
        float[] current = effectiveValue(manifest, definition);
        setValue(manifest, definition, definition.nextValue(current));
    }

    public static void resetPack(ShaderPackContainer pack) {
        if (pack == null || !pack.isVpfxNativePack() || pack.vpfxDefinition() == null) {
            return;
        }
        ensureLoaded();
        VALUES.remove(pack.vpfxDefinition().getManifest().getPackId());
        save();
    }

    public static void setValue(VpfxPackManifest manifest, VpfxPackParameterDefinition definition, float[] value) {
        setValueTransient(manifest, definition, value);
        save();
    }

    public static void setValueTransient(VpfxPackManifest manifest, VpfxPackParameterDefinition definition, float[] value) {
        if (manifest == null || definition == null) {
            return;
        }
        ensureLoaded();
        Map<String, float[]> packValues = VALUES.computeIfAbsent(manifest.getPackId(), ignored -> new LinkedHashMap<>());
        packValues.put(definition.id(), definition.clamp(value));
    }

    public static void saveNow() {
        ensureLoaded();
        save();
    }

    public static String valueSummary(VpfxPackManifest manifest) {
        if (manifest == null || manifest.getParameters().isEmpty()) {
            return "no parameters";
        }
        Map<String, float[]> values = effectiveValues(manifest);
        StringBuilder sb = new StringBuilder();
        for (VpfxPackParameterDefinition definition : manifest.getParameters().values()) {
            float[] value = values.get(definition.id());
            if (!sb.isEmpty()) {
                sb.append("; ");
            }
            sb.append(definition.id()).append('=').append(definition.formatValue(value));
        }
        return sb.toString();
    }

    public static List<String> plainTextLines(VpfxPackManifest manifest) {
        if (manifest == null || manifest.getParameters().isEmpty()) {
            return List.of("Parameter count: 0");
        }
        Map<String, float[]> values = effectiveValues(manifest);
        java.util.ArrayList<String> lines = new java.util.ArrayList<>();
        lines.add("Parameter count: " + manifest.getParameters().size());
        for (VpfxPackParameterDefinition definition : manifest.getParameters().values()) {
            float[] value = values.get(definition.id());
            lines.add(definition.id()
                    + " [slot=" + definition.slot()
                    + ", type=" + definition.type().jsonName()
                    + "] = " + definition.formatValue(value)
                    + " default=" + definition.formatValue(definition.defaultVec4())
                    + " range=" + definition.min() + ".." + definition.max());
        }
        return List.copyOf(lines);
    }

    private static void ensureLoaded() {
        if (loaded) {
            return;
        }
        loaded = true;
        Path path = configPath();
        if (path == null || !Files.isRegularFile(path)) {
            return;
        }
        try {
            JsonElement parsed = JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8));
            if (!parsed.isJsonObject()) {
                return;
            }
            JsonObject root = parsed.getAsJsonObject();
            for (Map.Entry<String, JsonElement> packEntry : root.entrySet()) {
                if (!packEntry.getValue().isJsonObject()) {
                    continue;
                }
                Map<String, float[]> packValues = new LinkedHashMap<>();
                JsonObject packObject = packEntry.getValue().getAsJsonObject();
                for (Map.Entry<String, JsonElement> parameterEntry : packObject.entrySet()) {
                    float[] value = parseValue(parameterEntry.getValue());
                    if (value != null) {
                        packValues.put(parameterEntry.getKey(), value);
                    }
                }
                VALUES.put(packEntry.getKey(), packValues);
            }
        } catch (Throwable t) {
            VulkanPostFX.LOGGER.warn("[{}] Failed to load VPFX pack parameter config: {}", VulkanPostFX.MOD_ID, t.getMessage());
        }
    }

    private static float[] parseValue(JsonElement element) {
        try {
            if (element.isJsonPrimitive()) {
                if (element.getAsJsonPrimitive().isBoolean()) {
                    return new float[]{element.getAsBoolean() ? 1.0F : 0.0F, 0.0F, 0.0F, 0.0F};
                }
                if (element.getAsJsonPrimitive().isNumber()) {
                    return new float[]{element.getAsFloat(), 0.0F, 0.0F, 0.0F};
                }
            }
            if (element.isJsonArray()) {
                JsonArray array = element.getAsJsonArray();
                float[] value = new float[]{0.0F, 0.0F, 0.0F, 0.0F};
                for (int i = 0; i < Math.min(4, array.size()); i++) {
                    value[i] = array.get(i).getAsFloat();
                }
                return value;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void save() {
        Path path = configPath();
        if (path == null) {
            return;
        }
        try {
            Files.createDirectories(path.getParent());
            JsonObject root = new JsonObject();
            for (Map.Entry<String, Map<String, float[]>> packEntry : VALUES.entrySet()) {
                JsonObject packObject = new JsonObject();
                for (Map.Entry<String, float[]> parameterEntry : packEntry.getValue().entrySet()) {
                    float[] value = Arrays.copyOf(parameterEntry.getValue(), 4);
                    JsonArray array = new JsonArray();
                    array.add(value[0]);
                    array.add(value[1]);
                    array.add(value[2]);
                    array.add(value[3]);
                    packObject.add(parameterEntry.getKey(), array);
                }
                root.add(packEntry.getKey(), packObject);
            }
            Files.writeString(path, GSON.toJson(root) + "\n", StandardCharsets.UTF_8);
        } catch (IOException e) {
            VulkanPostFX.LOGGER.warn("[{}] Failed to save VPFX pack parameter config: {}", VulkanPostFX.MOD_ID, e.getMessage());
        }
    }

    private static Path configPath() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.gameDirectory == null) {
            return null;
        }
        return minecraft.gameDirectory.toPath().resolve("config").resolve("vulkanpostfx_pack_parameters.json");
    }
}
