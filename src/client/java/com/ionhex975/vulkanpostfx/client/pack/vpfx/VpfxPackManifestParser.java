package com.ionhex975.vulkanpostfx.client.pack.vpfx;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.param.VpfxPackParameterDefinition;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.param.VpfxPackParameterType;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public final class VpfxPackManifestParser {
    private static final Pattern PACK_ID_PATTERN = Pattern.compile("^[a-z0-9_.-]{3,64}$");
    private static final Pattern TARGET_ID_PATTERN = Pattern.compile("^[a-z0-9_.-]+:[a-z0-9_./-]+$");
    private static final Pattern TEXTURE_NAME_PATTERN = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*$");
    private static final Pattern PARAMETER_ID_PATTERN = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*$");
    private static final int MAX_PARAMETER_COUNT = 32;

    public VpfxPackManifest parse(ZipFile zipFile) throws VpfxManifestParseException {
        JsonObject root = readPackJson(zipFile);

        int formatVersion = getRequiredInt(root, "format_version", "format_version");
        if (formatVersion != 1) {
            throw new VpfxManifestParseException(
                    "F002",
                    "format_version",
                    "Unsupported VPFX format_version: " + formatVersion
            );
        }

        String packId = getRequiredString(root, "pack_id", "pack_id");
        if (!PACK_ID_PATTERN.matcher(packId).matches()) {
            throw new VpfxManifestParseException(
                    "F003",
                    "pack_id",
                    "Invalid pack_id. Expected pattern ^[a-z0-9_.-]{3,64}$"
            );
        }

        String name = getRequiredString(root, "name", "name");
        String version = getRequiredString(root, "version", "version");
        String entryPostEffect = getRequiredString(root, "entry_post_effect", "entry_post_effect");

        if (zipFile.getEntry(entryPostEffect) == null) {
            throw new VpfxManifestParseException(
                    "F005",
                    "entry_post_effect",
                    "Entry post effect file not found in zip: " + entryPostEffect
            );
        }

        String author = getOptionalString(root, "author");
        String description = getOptionalString(root, "description");

        VpfxCapabilitySet capabilities = parseCapabilities(root);
        Map<String, String> targets = parseTargets(root, capabilities);
        Map<String, VpfxTextureManifestEntry> textures = parseTextures(root, zipFile);
        VpfxPackMetadata metadata = parseMetadata(root);
        Map<String, VpfxPackParameterDefinition> parameters = parseParameters(root);

        // 1.16.0 Pack Capability Model: optional additive fields; absent fields keep the
        // historical default policy so every existing pack continues to load unchanged.
        java.util.Set<com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxCapability> requiredFeatures =
                parseFeatureList(root, "required");
        java.util.Set<com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxCapability> optionalFeatures =
                parseFeatureList(root, "optional");
        com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxBackendPolicy backendPolicy =
                parseBackendPolicy(root);

        return new VpfxPackManifest(
                formatVersion,
                packId,
                name,
                version,
                author,
                description,
                entryPostEffect,
                capabilities,
                targets,
                textures,
                metadata,
                parameters,
                requiredFeatures,
                optionalFeatures,
                backendPolicy
        );
    }

    /** Syntax only: unknown capability names are a load failure; semantics live in the resolver. */
    private java.util.Set<com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxCapability> parseFeatureList(
            JsonObject root,
            String key
    ) throws VpfxManifestParseException {
        java.util.Set<com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxCapability> result =
                java.util.EnumSet.noneOf(com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxCapability.class);
        if (!root.has("features")) {
            return result;
        }
        JsonElement featuresElement = root.get("features");
        if (!featuresElement.isJsonObject()) {
            throw new VpfxManifestParseException("F020", "features", "features must be a JSON object");
        }
        JsonObject features = featuresElement.getAsJsonObject();
        if (!features.has(key)) {
            return result;
        }
        JsonElement listElement = features.get(key);
        if (!listElement.isJsonArray()) {
            throw new VpfxManifestParseException("F020", "features." + key, "features." + key + " must be an array of strings");
        }
        for (JsonElement element : listElement.getAsJsonArray()) {
            if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
                throw new VpfxManifestParseException("F020", "features." + key, "capability entries must be strings");
            }
            String rawName = element.getAsString();
            com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxCapability capability =
                    com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxCapability.fromJsonName(rawName);
            if (capability == null) {
                throw new VpfxManifestParseException(
                        "F021",
                        "features." + key,
                        "Unknown capability '" + rawName + "'"
                );
            }
            result.add(capability);
        }
        return result;
    }

    private com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxBackendPolicy parseBackendPolicy(JsonObject root)
            throws VpfxManifestParseException {
        if (!root.has("backend")) {
            return com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxBackendPolicy.DEFAULT;
        }
        JsonElement backendElement = root.get("backend");
        if (!backendElement.isJsonObject()) {
            throw new VpfxManifestParseException("F022", "backend", "backend must be a JSON object");
        }
        JsonObject backend = backendElement.getAsJsonObject();

        com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxBackendPolicy.Preferred preferred =
                com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxBackendPolicy.DEFAULT.preferred();
        com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxBackendPolicy.Fallback fallback =
                com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxBackendPolicy.DEFAULT.fallback();

        if (backend.has("preferred")) {
            String raw = backend.get("preferred").getAsString();
            preferred = com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxBackendPolicy.Preferred.fromJsonName(raw);
            if (preferred == null) {
                throw new VpfxManifestParseException("F023", "backend.preferred",
                        "Invalid backend.preferred '" + raw + "'; expected native|postchain|auto");
            }
        }
        if (backend.has("fallback")) {
            String raw = backend.get("fallback").getAsString();
            fallback = com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxBackendPolicy.Fallback.fromJsonName(raw);
            if (fallback == null) {
                throw new VpfxManifestParseException("F024", "backend.fallback",
                        "Invalid backend.fallback '" + raw + "'; expected postchain|none|auto");
            }
        }
        return new com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxBackendPolicy(preferred, fallback);
    }

    private JsonObject readPackJson(ZipFile zipFile) throws VpfxManifestParseException {
        ZipEntry entry = zipFile.getEntry("pack.json");
        if (entry == null) {
            throw new VpfxManifestParseException(
                    "F001",
                    "pack.json",
                    "Missing pack.json in VPFX pack root"
            );
        }

        try (InputStream inputStream = zipFile.getInputStream(entry);
             InputStreamReader reader = new InputStreamReader(inputStream, StandardCharsets.UTF_8)) {

            JsonElement parsed = JsonParser.parseReader(reader);
            if (!parsed.isJsonObject()) {
                throw new VpfxManifestParseException(
                        "F001",
                        "pack.json",
                        "pack.json root must be a JSON object"
                );
            }

            return parsed.getAsJsonObject();
        } catch (IOException e) {
            throw new VpfxManifestParseException(
                    "F001",
                    "pack.json",
                    "Failed to read pack.json: " + e.getMessage()
            );
        } catch (RuntimeException e) {
            throw new VpfxManifestParseException(
                    "F001",
                    "pack.json",
                    "Failed to parse pack.json: " + e.getMessage()
            );
        }
    }

    private VpfxCapabilitySet parseCapabilities(JsonObject root) throws VpfxManifestParseException {
        JsonObject object = getRequiredObject(root, "capabilities", "capabilities");

        boolean sceneColor = getRequiredBoolean(object, "scene_color", "capabilities.scene_color");
        boolean sceneDepth = getRequiredBoolean(object, "scene_depth", "capabilities.scene_depth");
        boolean shadowDepth = getRequiredBoolean(object, "shadow_depth", "capabilities.shadow_depth");
        boolean customTargets = getRequiredBoolean(object, "custom_targets", "capabilities.custom_targets");
        boolean compute = getRequiredBoolean(object, "compute", "capabilities.compute");

        return new VpfxCapabilitySet(sceneColor, sceneDepth, shadowDepth, customTargets, compute);
    }

    private Map<String, String> parseTargets(JsonObject root, VpfxCapabilitySet capabilities)
            throws VpfxManifestParseException {
        Map<String, String> result = new LinkedHashMap<>();

        if (!root.has("targets")) {
            if (capabilities.isShadowDepth()) {
                throw new VpfxManifestParseException(
                        "F007",
                        "targets",
                        "targets is required because shadow_depth capability is enabled"
                );
            }
            return result;
        }

        JsonObject targetsObject = getRequiredObject(root, "targets", "targets");
        for (Map.Entry<String, JsonElement> entry : targetsObject.entrySet()) {
            String key = entry.getKey();
            String path = "targets." + key;

            if (!entry.getValue().isJsonPrimitive() || !entry.getValue().getAsJsonPrimitive().isString()) {
                throw new VpfxManifestParseException(
                        "F006",
                        path,
                        "Target mapping value must be a string identifier"
                );
            }

            String value = entry.getValue().getAsString();
            if (!TARGET_ID_PATTERN.matcher(value).matches()) {
                throw new VpfxManifestParseException(
                        "F006",
                        path,
                        "Invalid target identifier: " + value
                );
            }

            result.put(key, value);
        }

        if (capabilities.isShadowDepth() && !result.containsKey("shadow_depth")) {
            throw new VpfxManifestParseException(
                    "F007",
                    "targets.shadow_depth",
                    "shadow_depth target mapping is required when shadow_depth capability is enabled"
            );
        }

        return result;
    }

    private Map<String, VpfxTextureManifestEntry> parseTextures(JsonObject root, ZipFile zipFile)
            throws VpfxManifestParseException {
        Map<String, VpfxTextureManifestEntry> result = new LinkedHashMap<>();

        if (!root.has("textures")) {
            return result;
        }

        JsonObject texturesObject = getRequiredObject(root, "textures", "textures");
        for (Map.Entry<String, JsonElement> entry : texturesObject.entrySet()) {
            String textureName = entry.getKey();
            String pathBase = "textures." + textureName;

            if (!TEXTURE_NAME_PATTERN.matcher(textureName).matches()) {
                throw new VpfxManifestParseException(
                        "F008",
                        pathBase,
                        "Invalid texture name. Expected GLSL-safe identifier"
                );
            }

            if (!entry.getValue().isJsonObject()) {
                throw new VpfxManifestParseException(
                        "F008",
                        pathBase,
                        "Texture entry must be an object"
                );
            }

            JsonObject object = entry.getValue().getAsJsonObject();
            String texturePath = getRequiredString(object, "path", pathBase + ".path");
            if (texturePath.isBlank()) {
                throw new VpfxManifestParseException(
                        "F008",
                        pathBase + ".path",
                        "Texture path must not be blank"
                );
            }

            if (zipFile.getEntry(texturePath) == null) {
                throw new VpfxManifestParseException(
                        "F008",
                        pathBase + ".path",
                        "Texture file not found in zip: " + texturePath
                );
            }

            String filterRaw = getOptionalString(object, "filter");
            String wrapRaw = getOptionalString(object, "wrap");

            VpfxTextureFilter filter;
            VpfxTextureWrap wrap;
            try {
                filter = VpfxTextureFilter.fromJson(filterRaw.isBlank() ? null : filterRaw);
            } catch (IllegalArgumentException e) {
                throw new VpfxManifestParseException(
                        "F008",
                        pathBase + ".filter",
                        e.getMessage()
                );
            }

            try {
                wrap = VpfxTextureWrap.fromJson(wrapRaw.isBlank() ? null : wrapRaw);
            } catch (IllegalArgumentException e) {
                throw new VpfxManifestParseException(
                        "F008",
                        pathBase + ".wrap",
                        e.getMessage()
                );
            }

            result.put(textureName, new VpfxTextureManifestEntry(
                    textureName,
                    texturePath,
                    filter,
                    wrap
            ));
        }

        return result;
    }


    private Map<String, VpfxPackParameterDefinition> parseParameters(JsonObject root)
            throws VpfxManifestParseException {
        Map<String, VpfxPackParameterDefinition> result = new LinkedHashMap<>();
        if (!root.has("parameters")) {
            return result;
        }

        JsonObject parametersObject = getRequiredObject(root, "parameters", "parameters");
        if (parametersObject.size() > MAX_PARAMETER_COUNT) {
            throw new VpfxManifestParseException(
                    "P001",
                    "parameters",
                    "VPFX supports at most " + MAX_PARAMETER_COUNT + " parameters per pack"
            );
        }

        int slot = 0;
        for (Map.Entry<String, JsonElement> entry : parametersObject.entrySet()) {
            String id = entry.getKey();
            String path = "parameters." + id;
            if (!PARAMETER_ID_PATTERN.matcher(id).matches()) {
                throw new VpfxManifestParseException(
                        "P002",
                        path,
                        "Invalid parameter id. Expected GLSL-safe identifier"
                );
            }
            if (!entry.getValue().isJsonObject()) {
                throw new VpfxManifestParseException(
                        "P003",
                        path,
                        "Parameter entry must be an object"
                );
            }

            JsonObject object = entry.getValue().getAsJsonObject();
            String typeRaw = getRequiredString(object, "type", path + ".type");
            VpfxPackParameterType type;
            try {
                type = VpfxPackParameterType.fromJson(typeRaw);
            } catch (IllegalArgumentException e) {
                throw new VpfxManifestParseException(
                        "P004",
                        path + ".type",
                        e.getMessage()
                );
            }

            String label = getOptionalString(object, "label");
            String description = getOptionalString(object, "description");
            float min = parseOptionalFloat(object, "min", path + ".min", defaultMin(type));
            float max = parseOptionalFloat(object, "max", path + ".max", defaultMax(type));
            if (min > max) {
                throw new VpfxManifestParseException(
                        "P005",
                        path,
                        "Parameter min must be <= max"
                );
            }

            float[] defaultValue = parseParameterDefault(object, type, min, max, path + ".default");
            VpfxPackParameterDefinition definition = new VpfxPackParameterDefinition(
                    id,
                    type,
                    label,
                    description,
                    defaultValue,
                    min,
                    max,
                    slot++
            );
            result.put(id, definition);
        }

        return result;
    }

    private float[] parseParameterDefault(
            JsonObject object,
            VpfxPackParameterType type,
            float min,
            float max,
            String path
    ) throws VpfxManifestParseException {
        if (!object.has("default")) {
            return switch (type) {
                case FLOAT, INT -> new float[]{min, 0.0F, 0.0F, 0.0F};
                case BOOL -> new float[]{0.0F, 0.0F, 0.0F, 0.0F};
                case COLOR -> new float[]{1.0F, 1.0F, 1.0F, 1.0F};
            };
        }

        JsonElement element = object.get("default");
        return switch (type) {
            case FLOAT -> new float[]{parseNumber(element, path), 0.0F, 0.0F, 0.0F};
            case INT -> new float[]{Math.round(parseNumber(element, path)), 0.0F, 0.0F, 0.0F};
            case BOOL -> new float[]{parseBooleanDefault(element, path) ? 1.0F : 0.0F, 0.0F, 0.0F, 0.0F};
            case COLOR -> parseColorDefault(element, path);
        };
    }

    private float parseOptionalFloat(JsonObject object, String key, String path, float fallback)
            throws VpfxManifestParseException {
        if (!object.has(key)) {
            return fallback;
        }
        JsonElement element = object.get(key);
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
            throw new VpfxManifestParseException("P006", path, "Expected numeric field: " + key);
        }
        return element.getAsFloat();
    }

    private float parseNumber(JsonElement element, String path) throws VpfxManifestParseException {
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
            throw new VpfxManifestParseException("P007", path, "Expected numeric default value");
        }
        return element.getAsFloat();
    }

    private boolean parseBooleanDefault(JsonElement element, String path) throws VpfxManifestParseException {
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isBoolean()) {
            throw new VpfxManifestParseException("P008", path, "Expected boolean default value");
        }
        return element.getAsBoolean();
    }

    private float[] parseColorDefault(JsonElement element, String path) throws VpfxManifestParseException {
        if (!element.isJsonArray()) {
            throw new VpfxManifestParseException("P009", path, "Expected color default array [r,g,b] or [r,g,b,a]");
        }
        JsonArray array = element.getAsJsonArray();
        if (array.size() < 3 || array.size() > 4) {
            throw new VpfxManifestParseException("P009", path, "Color default must have 3 or 4 numeric elements");
        }
        float[] out = new float[]{0.0F, 0.0F, 0.0F, 1.0F};
        for (int i = 0; i < array.size(); i++) {
            JsonElement item = array.get(i);
            if (!item.isJsonPrimitive() || !item.getAsJsonPrimitive().isNumber()) {
                throw new VpfxManifestParseException("P009", path + "[" + i + "]", "Color elements must be numeric");
            }
            out[i] = item.getAsFloat();
        }
        return out;
    }

    private float defaultMin(VpfxPackParameterType type) {
        return switch (type) {
            case FLOAT, INT -> 0.0F;
            case BOOL, COLOR -> 0.0F;
        };
    }

    private float defaultMax(VpfxPackParameterType type) {
        return switch (type) {
            case FLOAT -> 1.0F;
            case INT -> 100.0F;
            case BOOL, COLOR -> 1.0F;
        };
    }

    private VpfxPackMetadata parseMetadata(JsonObject root) throws VpfxManifestParseException {
        if (!root.has("metadata")) {
            return new VpfxPackMetadata("", "", List.of());
        }

        JsonObject object = getRequiredObject(root, "metadata", "metadata");
        String homepage = getOptionalString(object, "homepage");
        String license = getOptionalString(object, "license");

        List<String> tags = new ArrayList<>();
        if (object.has("tags")) {
            JsonElement element = object.get("tags");
            if (!element.isJsonArray()) {
                throw new VpfxManifestParseException(
                        "F006",
                        "metadata.tags",
                        "metadata.tags must be an array"
                );
            }

            JsonArray array = element.getAsJsonArray();
            for (int i = 0; i < array.size(); i++) {
                JsonElement tag = array.get(i);
                if (!tag.isJsonPrimitive() || !tag.getAsJsonPrimitive().isString()) {
                    throw new VpfxManifestParseException(
                            "F006",
                            "metadata.tags[" + i + "]",
                            "metadata.tags entries must be strings"
                    );
                }
                tags.add(tag.getAsString());
            }
        }

        return new VpfxPackMetadata(homepage, license, tags);
    }

    private JsonObject getRequiredObject(JsonObject parent, String key, String path)
            throws VpfxManifestParseException {
        if (!parent.has(key) || !parent.get(key).isJsonObject()) {
            throw new VpfxManifestParseException(
                    "F006",
                    path,
                    "Expected object field: " + key
            );
        }
        return parent.getAsJsonObject(key);
    }

    private String getRequiredString(JsonObject parent, String key, String path)
            throws VpfxManifestParseException {
        if (!parent.has(key) || !parent.get(key).isJsonPrimitive()
                || !parent.get(key).getAsJsonPrimitive().isString()) {
            throw new VpfxManifestParseException(
                    "F006",
                    path,
                    "Expected string field: " + key
            );
        }

        String value = parent.get(key).getAsString();
        if (value.isBlank()) {
            throw new VpfxManifestParseException(
                    "F006",
                    path,
                    "String field must not be blank: " + key
            );
        }

        return value;
    }

    private String getOptionalString(JsonObject parent, String key) throws VpfxManifestParseException {
        if (!parent.has(key)) {
            return "";
        }

        JsonElement element = parent.get(key);
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
            throw new VpfxManifestParseException(
                    "F006",
                    key,
                    "Expected optional string field: " + key
            );
        }

        return element.getAsString();
    }

    private int getRequiredInt(JsonObject parent, String key, String path)
            throws VpfxManifestParseException {
        if (!parent.has(key) || !parent.get(key).isJsonPrimitive()
                || !parent.get(key).getAsJsonPrimitive().isNumber()) {
            throw new VpfxManifestParseException(
                    "F006",
                    path,
                    "Expected integer field: " + key
            );
        }
        return parent.get(key).getAsInt();
    }

    private boolean getRequiredBoolean(JsonObject parent, String key, String path)
            throws VpfxManifestParseException {
        if (!parent.has(key) || !parent.get(key).isJsonPrimitive()
                || !parent.get(key).getAsJsonPrimitive().isBoolean()) {
            throw new VpfxManifestParseException(
                    "F006",
                    path,
                    "Expected boolean field: " + key
            );
        }
        return parent.get(key).getAsBoolean();
    }
}