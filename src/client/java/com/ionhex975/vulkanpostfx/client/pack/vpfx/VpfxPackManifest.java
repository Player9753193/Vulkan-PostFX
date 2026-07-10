package com.ionhex975.vulkanpostfx.client.pack.vpfx;

import com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxBackendPolicy;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxCapability;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.param.VpfxPackParameterDefinition;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

public final class VpfxPackManifest {
    private final int formatVersion;
    private final String packId;
    private final String name;
    private final String version;
    private final String author;
    private final String description;
    private final String entryPostEffect;
    private final VpfxCapabilitySet capabilities;
    private final Map<String, String> targets;
    private final Map<String, VpfxTextureManifestEntry> textures;
    private final VpfxPackMetadata metadata;
    private final Map<String, VpfxPackParameterDefinition> parameters;
    // 1.16.0 Pack Capability Model (optional, backward compatible: old packs get
    // empty feature declarations and the historical native-first/postchain policy).
    private final Set<VpfxCapability> declaredRequiredFeatures;
    private final Set<VpfxCapability> declaredOptionalFeatures;
    private final VpfxBackendPolicy backendPolicy;

    public VpfxPackManifest(
            int formatVersion,
            String packId,
            String name,
            String version,
            String author,
            String description,
            String entryPostEffect,
            VpfxCapabilitySet capabilities,
            Map<String, String> targets,
            Map<String, VpfxTextureManifestEntry> textures,
            VpfxPackMetadata metadata
    ) {
        this(formatVersion, packId, name, version, author, description, entryPostEffect, capabilities, targets, textures, metadata, Map.of());
    }

    public VpfxPackManifest(
            int formatVersion,
            String packId,
            String name,
            String version,
            String author,
            String description,
            String entryPostEffect,
            VpfxCapabilitySet capabilities,
            Map<String, String> targets,
            Map<String, VpfxTextureManifestEntry> textures,
            VpfxPackMetadata metadata,
            Map<String, VpfxPackParameterDefinition> parameters
    ) {
        this(formatVersion, packId, name, version, author, description, entryPostEffect,
                capabilities, targets, textures, metadata, parameters,
                Set.of(), Set.of(), VpfxBackendPolicy.DEFAULT);
    }

    public VpfxPackManifest(
            int formatVersion,
            String packId,
            String name,
            String version,
            String author,
            String description,
            String entryPostEffect,
            VpfxCapabilitySet capabilities,
            Map<String, String> targets,
            Map<String, VpfxTextureManifestEntry> textures,
            VpfxPackMetadata metadata,
            Map<String, VpfxPackParameterDefinition> parameters,
            Set<VpfxCapability> declaredRequiredFeatures,
            Set<VpfxCapability> declaredOptionalFeatures,
            VpfxBackendPolicy backendPolicy
    ) {
        this.formatVersion = formatVersion;
        this.packId = packId;
        this.name = name;
        this.version = version;
        this.author = author == null ? "" : author;
        this.description = description == null ? "" : description;
        this.entryPostEffect = entryPostEffect;
        this.capabilities = capabilities;
        this.targets = Map.copyOf(targets);
        this.textures = Map.copyOf(textures);
        this.metadata = metadata;
        this.parameters = Map.copyOf(parameters);
        this.declaredRequiredFeatures = freeze(declaredRequiredFeatures);
        this.declaredOptionalFeatures = freeze(declaredOptionalFeatures);
        this.backendPolicy = backendPolicy == null ? VpfxBackendPolicy.DEFAULT : backendPolicy;
    }

    private static Set<VpfxCapability> freeze(Set<VpfxCapability> set) {
        if (set == null || set.isEmpty()) {
            return Set.of();
        }
        return Collections.unmodifiableSet(EnumSet.copyOf(set));
    }

    public int getFormatVersion() {
        return formatVersion;
    }

    public String getPackId() {
        return packId;
    }

    public String getName() {
        return name;
    }

    public String getVersion() {
        return version;
    }

    public String getAuthor() {
        return author;
    }

    public String getDescription() {
        return description;
    }

    public String getEntryPostEffect() {
        return entryPostEffect;
    }

    public VpfxCapabilitySet getCapabilities() {
        return capabilities;
    }

    public Map<String, String> getTargets() {
        return targets;
    }

    public Map<String, VpfxTextureManifestEntry> getTextures() {
        return textures;
    }

    public VpfxPackMetadata getMetadata() {
        return metadata;
    }

    public Map<String, VpfxPackParameterDefinition> getParameters() {
        return parameters;
    }

    public Set<VpfxCapability> getDeclaredRequiredFeatures() {
        return declaredRequiredFeatures;
    }

    public Set<VpfxCapability> getDeclaredOptionalFeatures() {
        return declaredOptionalFeatures;
    }

    public VpfxBackendPolicy getBackendPolicy() {
        return backendPolicy;
    }

    @Override
    public String toString() {
        return "VpfxPackManifest{" +
                "formatVersion=" + formatVersion +
                ", packId='" + packId + '\'' +
                ", name='" + name + '\'' +
                ", version='" + version + '\'' +
                ", entryPostEffect='" + entryPostEffect + '\'' +
                ", capabilities=" + capabilities +
                ", targets=" + targets +
                ", textures=" + textures +
                ", parameters=" + parameters.keySet() +
                ", backendPolicy=" + backendPolicy +
                '}';
    }
}
