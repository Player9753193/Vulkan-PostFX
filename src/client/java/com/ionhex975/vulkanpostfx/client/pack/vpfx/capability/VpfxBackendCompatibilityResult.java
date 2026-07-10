package com.ionhex975.vulkanpostfx.client.pack.vpfx.capability;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Structured backend-vs-requirements compatibility decision. Missing capabilities are
 * reported in stable (enum declaration) order, each with the requirement's evidence.
 */
public final class VpfxBackendCompatibilityResult {
    private final String backendId;
    private final boolean compatible;
    private final Set<VpfxCapability> requiredCapabilities;
    private final Set<VpfxCapability> supportedCapabilities;
    private final Set<VpfxCapability> missingRequiredCapabilities;
    private final Set<VpfxCapability> availableOptionalCapabilities;
    private final Set<VpfxCapability> missingOptionalCapabilities;
    private final Map<VpfxCapability, String> conditionalFailures;
    private final List<String> reasons;

    private VpfxBackendCompatibilityResult(Builder builder) {
        this.backendId = builder.backendId;
        this.requiredCapabilities = frozen(builder.requiredCapabilities);
        this.supportedCapabilities = frozen(builder.supportedCapabilities);
        this.missingRequiredCapabilities = frozen(builder.missingRequired);
        this.availableOptionalCapabilities = frozen(builder.availableOptional);
        this.missingOptionalCapabilities = frozen(builder.missingOptional);
        this.conditionalFailures = Collections.unmodifiableMap(new LinkedHashMap<>(builder.conditionalFailures));
        this.reasons = List.copyOf(builder.reasons);
        this.compatible = missingRequiredCapabilities.isEmpty() && conditionalFailures.isEmpty();
    }

    private static Set<VpfxCapability> frozen(Set<VpfxCapability> set) {
        return Collections.unmodifiableSet(
                set.isEmpty() ? EnumSet.noneOf(VpfxCapability.class) : EnumSet.copyOf(set));
    }

    public String backendId() {
        return backendId;
    }

    public boolean compatible() {
        return compatible;
    }

    public Set<VpfxCapability> requiredCapabilities() {
        return requiredCapabilities;
    }

    public Set<VpfxCapability> supportedCapabilities() {
        return supportedCapabilities;
    }

    public Set<VpfxCapability> missingRequiredCapabilities() {
        return missingRequiredCapabilities;
    }

    public Set<VpfxCapability> availableOptionalCapabilities() {
        return availableOptionalCapabilities;
    }

    public Set<VpfxCapability> missingOptionalCapabilities() {
        return missingOptionalCapabilities;
    }

    public Map<VpfxCapability, String> conditionalFailures() {
        return conditionalFailures;
    }

    public List<String> reasons() {
        return reasons;
    }

    public String recommendation() {
        if (compatible) {
            return missingOptionalCapabilities.isEmpty()
                    ? "compatible"
                    : "compatible; optional capabilities missing: " + names(missingOptionalCapabilities);
        }
        return "incompatible; missing required: " + names(missingRequiredCapabilities)
                + (conditionalFailures.isEmpty() ? "" : "; conditional failures: " + conditionalFailures.values());
    }

    /** Multi-line author-facing report (missing capabilities in stable enum order). */
    public String report() {
        StringBuilder sb = new StringBuilder();
        sb.append(backendId).append(": ").append(compatible ? "compatible" : "incompatible");
        if (!missingRequiredCapabilities.isEmpty()) {
            sb.append("\n  missing required:");
            for (VpfxCapability capability : missingRequiredCapabilities) {
                sb.append("\n    - ").append(capability.jsonName());
            }
        }
        for (Map.Entry<VpfxCapability, String> entry : conditionalFailures.entrySet()) {
            sb.append("\n  conditional failure: ").append(entry.getKey().jsonName())
                    .append(" (").append(entry.getValue()).append(')');
        }
        if (!missingOptionalCapabilities.isEmpty()) {
            sb.append("\n  missing optional (warning only): ").append(names(missingOptionalCapabilities));
        }
        for (String reason : reasons) {
            sb.append("\n  ").append(reason);
        }
        return sb.toString();
    }

    private static List<String> names(Set<VpfxCapability> set) {
        List<String> names = new ArrayList<>();
        for (VpfxCapability capability : set) {
            names.add(capability.jsonName());
        }
        return names;
    }

    @Override
    public String toString() {
        return "VpfxBackendCompatibilityResult{" + backendId + ", " + recommendation() + '}';
    }

    public static Builder builder(String backendId) {
        return new Builder(backendId);
    }

    public static final class Builder {
        private final String backendId;
        private Set<VpfxCapability> requiredCapabilities = EnumSet.noneOf(VpfxCapability.class);
        private Set<VpfxCapability> supportedCapabilities = EnumSet.noneOf(VpfxCapability.class);
        private final Set<VpfxCapability> missingRequired = EnumSet.noneOf(VpfxCapability.class);
        private final Set<VpfxCapability> availableOptional = EnumSet.noneOf(VpfxCapability.class);
        private final Set<VpfxCapability> missingOptional = EnumSet.noneOf(VpfxCapability.class);
        private final Map<VpfxCapability, String> conditionalFailures = new LinkedHashMap<>();
        private final List<String> reasons = new ArrayList<>();

        private Builder(String backendId) {
            this.backendId = backendId;
        }

        public Builder requiredCapabilities(Set<VpfxCapability> capabilities) {
            this.requiredCapabilities = capabilities.isEmpty()
                    ? EnumSet.noneOf(VpfxCapability.class)
                    : EnumSet.copyOf(capabilities);
            return this;
        }

        public Builder supportedCapabilities(Set<VpfxCapability> capabilities) {
            this.supportedCapabilities = capabilities.isEmpty()
                    ? EnumSet.noneOf(VpfxCapability.class)
                    : EnumSet.copyOf(capabilities);
            return this;
        }

        public Builder missingRequired(VpfxCapability capability, List<String> evidence) {
            missingRequired.add(capability);
            for (String line : evidence) {
                reasons.add(capability.jsonName() + " required because: " + line);
            }
            return this;
        }

        public Builder conditionalFailure(VpfxCapability capability, String reason) {
            conditionalFailures.put(capability, reason);
            return this;
        }

        public Builder availableOptional(VpfxCapability capability) {
            availableOptional.add(capability);
            return this;
        }

        public Builder missingOptional(VpfxCapability capability) {
            missingOptional.add(capability);
            return this;
        }

        public Builder reason(String reason) {
            reasons.add(reason);
            return this;
        }

        public VpfxBackendCompatibilityResult build() {
            return new VpfxBackendCompatibilityResult(this);
        }
    }
}
