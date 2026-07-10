package com.ionhex975.vulkanpostfx.client.pack.vpfx.capability;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Resolved capability requirements of one pack: not just a set, but an explainable
 * decision record. Every required capability carries evidence of WHY it is required
 * (explicit manifest declaration and/or inference from the validated RuntimeGraph).
 */
public final class VpfxCapabilityRequirements {
    private final Set<VpfxCapability> required;
    private final Set<VpfxCapability> optional;
    private final Set<VpfxCapability> explicitlyDeclared;
    private final Set<VpfxCapability> inferred;
    private final List<VpfxCapabilityEvidence> evidence;
    private final List<String> warnings;

    private VpfxCapabilityRequirements(Builder builder) {
        this.required = Collections.unmodifiableSet(EnumSet.copyOf(nonEmpty(builder.required)));
        this.optional = Collections.unmodifiableSet(EnumSet.copyOf(nonEmpty(builder.optional)));
        this.explicitlyDeclared = Collections.unmodifiableSet(EnumSet.copyOf(nonEmpty(builder.explicitlyDeclared)));
        this.inferred = Collections.unmodifiableSet(EnumSet.copyOf(nonEmpty(builder.inferred)));
        this.evidence = List.copyOf(builder.evidence);
        this.warnings = List.copyOf(builder.warnings);
    }

    private static Set<VpfxCapability> nonEmpty(Set<VpfxCapability> set) {
        return set.isEmpty() ? EnumSet.noneOf(VpfxCapability.class) : set;
    }

    public Set<VpfxCapability> required() {
        return required;
    }

    public Set<VpfxCapability> optional() {
        return optional;
    }

    public Set<VpfxCapability> explicitlyDeclared() {
        return explicitlyDeclared;
    }

    public Set<VpfxCapability> inferred() {
        return inferred;
    }

    public List<VpfxCapabilityEvidence> evidence() {
        return evidence;
    }

    public List<String> warnings() {
        return warnings;
    }

    /** Evidence lines for one capability, for author-facing diagnostics. */
    public List<String> evidenceFor(VpfxCapability capability) {
        List<String> lines = new ArrayList<>();
        for (VpfxCapabilityEvidence entry : evidence) {
            if (entry.capability() == capability) {
                lines.add(entry.source() + " " + entry.detail());
            }
        }
        return lines;
    }

    public String describe() {
        return "requirements{required=" + names(required)
                + ", optional=" + names(optional)
                + ", explicit=" + names(explicitlyDeclared)
                + ", inferred=" + names(inferred)
                + (warnings.isEmpty() ? "" : ", warnings=" + warnings.size())
                + '}';
    }

    private static List<String> names(Set<VpfxCapability> set) {
        List<String> names = new ArrayList<>();
        for (VpfxCapability capability : set) {
            names.add(capability.jsonName());
        }
        Collections.sort(names);
        return names;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private final Set<VpfxCapability> required = EnumSet.noneOf(VpfxCapability.class);
        private final Set<VpfxCapability> optional = EnumSet.noneOf(VpfxCapability.class);
        private final Set<VpfxCapability> explicitlyDeclared = EnumSet.noneOf(VpfxCapability.class);
        private final Set<VpfxCapability> inferred = EnumSet.noneOf(VpfxCapability.class);
        private final List<VpfxCapabilityEvidence> evidence = new ArrayList<>();
        private final List<String> warnings = new ArrayList<>();

        public Builder requireExplicit(VpfxCapability capability, String source, String detail) {
            required.add(capability);
            explicitlyDeclared.add(capability);
            evidence.add(new VpfxCapabilityEvidence(capability, source, detail));
            return this;
        }

        public Builder requireInferred(VpfxCapability capability, String source, String detail) {
            required.add(capability);
            inferred.add(capability);
            evidence.add(new VpfxCapabilityEvidence(capability, source, detail));
            return this;
        }

        public Builder optionalExplicit(VpfxCapability capability, String source, String detail) {
            optional.add(capability);
            explicitlyDeclared.add(capability);
            evidence.add(new VpfxCapabilityEvidence(capability, source, detail));
            return this;
        }

        public Builder warning(String warning) {
            warnings.add(warning);
            return this;
        }

        public boolean isRequired(VpfxCapability capability) {
            return required.contains(capability);
        }

        public boolean isOptional(VpfxCapability capability) {
            return optional.contains(capability);
        }

        /** optional declared but graph hard-depends on it → promote to required. */
        public Builder promoteOptionalToRequired(VpfxCapability capability, String source, String detail) {
            optional.remove(capability);
            required.add(capability);
            inferred.add(capability);
            evidence.add(new VpfxCapabilityEvidence(capability, source, detail));
            warnings.add("optional capability '" + capability.jsonName()
                    + "' is hard-required by the graph and was promoted to required (" + source + " " + detail + ")");
            return this;
        }

        public VpfxCapabilityRequirements build() {
            // Optional entries that are also required collapse into required.
            optional.removeAll(required);
            return new VpfxCapabilityRequirements(this);
        }
    }
}
