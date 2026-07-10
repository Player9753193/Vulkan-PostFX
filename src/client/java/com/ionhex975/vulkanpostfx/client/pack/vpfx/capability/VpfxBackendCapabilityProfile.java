package com.ionhex975.vulkanpostfx.client.pack.vpfx.capability;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/**
 * What one backend actually provides (1.16.0), audited against the source:
 *
 * Native framegraph backend (VpfxNativeFrameGraphExecutor + planner + session stores):
 * fullscreen multi-pass, VpfxParams/VpfxBuiltins UBOs, target and external texture
 * inputs, scene color snapshot, captured scene depth, shadow depth, transient/
 * persistent/history targets, cross-frame ping-pong, runtime texture bus (incl.
 * colored light volume atlas), RGBA8 targets, depth targets. No compute/MRT/other
 * formats — the schema cannot express them and the pool/store hardcode RGBA8.
 *
 * PostChain backend (ZipPackMaterializer + rewriter + mixins + PostFxExternalTargetRunner):
 * fullscreen multi-pass PostChain, VpfxBuiltins/VpfxParams via PostPassBuiltinUniformMixin,
 * target inputs incl. scaled intermediates, external targets scene_color/scene_depth/
 * shadow_depth, transient targets, RGBA8. It does NOT provide persistent/history/
 * cross-frame ping-pong (vanilla PostChain targets do not survive frames and the
 * history: alias cannot resolve), the native texture bus, or the colored light volume.
 *
 * SCENE_DEPTH / SHADOW_DEPTH are conditional at runtime (capture/shadow providers);
 * selection-time evaluation is optimistic by default (providers gate at frame time,
 * unchanged 1.15.x behavior) and pessimistic environments are injectable for tests.
 */
public final class VpfxBackendCapabilityProfile {

    /** Runtime environment probe for conditional capabilities. */
    public interface RuntimeEnvironment {
        boolean sceneDepthAvailable();

        boolean shadowDepthAvailable();
    }

    /** Production default: optimistic; frame-time providers keep gating as in 1.15.x. */
    public static final RuntimeEnvironment OPTIMISTIC = new RuntimeEnvironment() {
        @Override
        public boolean sceneDepthAvailable() {
            return true;
        }

        @Override
        public boolean shadowDepthAvailable() {
            return true;
        }
    };

    public static final String NATIVE_ID = "vpfx_native_direct_v1";
    public static final String POSTCHAIN_ID = "minecraft_postchain";

    private final String backendId;
    private final Set<VpfxCapability> staticCapabilities;
    private final Set<VpfxCapability> conditionalCapabilities;

    private VpfxBackendCapabilityProfile(
            String backendId,
            Set<VpfxCapability> staticCapabilities,
            Set<VpfxCapability> conditionalCapabilities
    ) {
        this.backendId = backendId;
        this.staticCapabilities = Collections.unmodifiableSet(staticCapabilities);
        this.conditionalCapabilities = Collections.unmodifiableSet(conditionalCapabilities);
    }

    public static VpfxBackendCapabilityProfile nativeProfile() {
        return new VpfxBackendCapabilityProfile(
                NATIVE_ID,
                EnumSet.of(
                        VpfxCapability.BASIC_POST_PROCESS,
                        VpfxCapability.MULTI_PASS,
                        VpfxCapability.PARAMETERS,
                        VpfxCapability.BUILTIN_UNIFORMS,
                        VpfxCapability.TARGET_INPUT,
                        VpfxCapability.EXTERNAL_TEXTURE_INPUT,
                        VpfxCapability.SCENE_COLOR,
                        VpfxCapability.TRANSIENT_TARGET,
                        VpfxCapability.PERSISTENT_TARGET,
                        VpfxCapability.HISTORY_TARGET,
                        VpfxCapability.CROSS_FRAME_PING_PONG,
                        VpfxCapability.NATIVE_FRAMEGRAPH,
                        VpfxCapability.TARGET_FORMAT_RGBA8,
                        VpfxCapability.DEPTH_TARGET,
                        VpfxCapability.NATIVE_TEXTURE_BUS,
                        VpfxCapability.COLORED_LIGHT_VOLUME
                ),
                EnumSet.of(VpfxCapability.SCENE_DEPTH, VpfxCapability.SHADOW_DEPTH)
        );
    }

    public static VpfxBackendCapabilityProfile postChainProfile() {
        return new VpfxBackendCapabilityProfile(
                POSTCHAIN_ID,
                EnumSet.of(
                        VpfxCapability.BASIC_POST_PROCESS,
                        VpfxCapability.MULTI_PASS,
                        VpfxCapability.PARAMETERS,
                        VpfxCapability.BUILTIN_UNIFORMS,
                        VpfxCapability.TARGET_INPUT,
                        VpfxCapability.EXTERNAL_TEXTURE_INPUT,
                        VpfxCapability.SCENE_COLOR,
                        VpfxCapability.TRANSIENT_TARGET,
                        VpfxCapability.MINECRAFT_POSTCHAIN,
                        VpfxCapability.TARGET_FORMAT_RGBA8,
                        VpfxCapability.DEPTH_TARGET
                ),
                EnumSet.of(VpfxCapability.SCENE_DEPTH, VpfxCapability.SHADOW_DEPTH)
        );
    }

    public String backendId() {
        return backendId;
    }

    public Set<VpfxCapability> staticCapabilities() {
        return staticCapabilities;
    }

    public Set<VpfxCapability> conditionalCapabilities() {
        return conditionalCapabilities;
    }

    public boolean providesUnconditionally(VpfxCapability capability) {
        return staticCapabilities.contains(capability);
    }

    public boolean providesConditionally(VpfxCapability capability) {
        return conditionalCapabilities.contains(capability);
    }

    private boolean conditionSatisfied(VpfxCapability capability, RuntimeEnvironment environment) {
        return switch (capability) {
            case SCENE_DEPTH -> environment.sceneDepthAvailable();
            case SHADOW_DEPTH -> environment.shadowDepthAvailable();
            default -> true;
        };
    }

    /** Full compatibility evaluation of resolved requirements against this profile. */
    public VpfxBackendCompatibilityResult evaluate(
            VpfxCapabilityRequirements requirements,
            RuntimeEnvironment environment
    ) {
        VpfxBackendCompatibilityResult.Builder result = VpfxBackendCompatibilityResult.builder(backendId)
                .requiredCapabilities(requirements.required())
                .supportedCapabilities(union(staticCapabilities, conditionalCapabilities));

        for (VpfxCapability capability : requirements.required()) {
            if (providesUnconditionally(capability)) {
                continue;
            }
            if (providesConditionally(capability)) {
                if (!conditionSatisfied(capability, environment)) {
                    result.conditionalFailure(capability, "runtime environment reports '"
                            + capability.jsonName() + "' unavailable");
                }
                continue;
            }
            result.missingRequired(capability, requirements.evidenceFor(capability));
        }

        for (VpfxCapability capability : requirements.optional()) {
            boolean available = providesUnconditionally(capability)
                    || (providesConditionally(capability) && conditionSatisfied(capability, environment));
            if (available) {
                result.availableOptional(capability);
            } else {
                result.missingOptional(capability);
            }
        }

        return result.build();
    }

    private static Set<VpfxCapability> union(Set<VpfxCapability> a, Set<VpfxCapability> b) {
        EnumSet<VpfxCapability> union = EnumSet.noneOf(VpfxCapability.class);
        union.addAll(a);
        union.addAll(b);
        return union;
    }
}
