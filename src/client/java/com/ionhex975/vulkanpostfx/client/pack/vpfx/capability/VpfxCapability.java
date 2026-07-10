package com.ionhex975.vulkanpostfx.client.pack.vpfx.capability;

import java.util.HashMap;
import java.util.Map;

/**
 * Strongly typed VPFX capability vocabulary (1.16.0 Pack Capability Model).
 *
 * A capability names something a pack may REQUIRE and a backend may PROVIDE.
 * Maturity is metadata for diagnostics only — it never substitutes for the
 * backend compatibility decision (an EXPERIMENTAL capability that a backend
 * profile does not list is simply missing).
 *
 * Enum constants exist for capabilities the schema can already express today
 * plus known future ones (formats other than RGBA8). Constants NOT provided by
 * any backend profile are effectively unsupported; declaring them as required
 * fails the pack at load (see loader semantic validation) instead of being
 * silently ignored.
 */
public enum VpfxCapability {
    // Basics
    BASIC_POST_PROCESS("basic_post_process", Maturity.STABLE),
    MULTI_PASS("multi_pass", Maturity.STABLE),
    PARAMETERS("parameters", Maturity.STABLE),
    BUILTIN_UNIFORMS("builtin_uniforms", Maturity.STABLE),
    TARGET_INPUT("target_input", Maturity.STABLE),
    EXTERNAL_TEXTURE_INPUT("external_texture_input", Maturity.STABLE),

    // Scene inputs
    SCENE_COLOR("scene_color", Maturity.STABLE),
    SCENE_DEPTH("scene_depth", Maturity.STABLE),
    SHADOW_DEPTH("shadow_depth", Maturity.STABLE),

    // Target resources
    TRANSIENT_TARGET("transient_target", Maturity.STABLE),
    PERSISTENT_TARGET("persistent_target", Maturity.STABLE),
    HISTORY_TARGET("history_target", Maturity.STABLE),
    /** Cross-frame double buffering ONLY; same-frame rotation is not a VPFX capability yet. */
    CROSS_FRAME_PING_PONG("cross_frame_ping_pong", Maturity.STABLE),

    // Backend execution models
    NATIVE_FRAMEGRAPH("native_framegraph", Maturity.STABLE),
    MINECRAFT_POSTCHAIN("minecraft_postchain", Maturity.STABLE),

    // Formats. Only RGBA8 is expressible by the current schema (targets have no
    // format field; native pool/store hardcode RGBA8_UNORM). The others exist for
    // forward compatibility and are NOT in any backend profile.
    TARGET_FORMAT_RGBA8("target_format_rgba8", Maturity.STABLE),
    TARGET_FORMAT_RGBA16F("target_format_rgba16f", Maturity.EXPERIMENTAL),
    TARGET_FORMAT_R8("target_format_r8", Maturity.EXPERIMENTAL),
    TARGET_FORMAT_R16F("target_format_r16f", Maturity.EXPERIMENTAL),
    DEPTH_TARGET("depth_target", Maturity.STABLE),

    // Runtime extensions
    NATIVE_TEXTURE_BUS("native_texture_bus", Maturity.BETA),
    COLORED_LIGHT_VOLUME("colored_light_volume", Maturity.BETA);

    public enum Maturity {
        STABLE,
        BETA,
        EXPERIMENTAL
    }

    private static final Map<String, VpfxCapability> BY_JSON_NAME = new HashMap<>();

    static {
        for (VpfxCapability capability : values()) {
            BY_JSON_NAME.put(capability.jsonName, capability);
        }
    }

    private final String jsonName;
    private final Maturity maturity;

    VpfxCapability(String jsonName, Maturity maturity) {
        this.jsonName = jsonName;
        this.maturity = maturity;
    }

    public String jsonName() {
        return jsonName;
    }

    public Maturity maturity() {
        return maturity;
    }

    /** Returns null for unknown names; the caller decides between parse failure and warning. */
    public static VpfxCapability fromJsonName(String name) {
        return name == null ? null : BY_JSON_NAME.get(name.trim().toLowerCase(java.util.Locale.ROOT));
    }
}
