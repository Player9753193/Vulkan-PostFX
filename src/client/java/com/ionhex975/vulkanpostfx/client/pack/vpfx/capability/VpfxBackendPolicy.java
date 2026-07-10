package com.ionhex975.vulkanpostfx.client.pack.vpfx.capability;

/**
 * Pack-declared backend policy (manifest "backend" object). Absent fields keep the
 * historical default: preferred=native, fallback=postchain — but always AFTER the
 * capability compatibility check; old packs never bypass capability safety.
 */
public record VpfxBackendPolicy(Preferred preferred, Fallback fallback) {

    public enum Preferred {
        NATIVE("native"),
        POSTCHAIN("postchain"),
        AUTO("auto");

        private final String jsonName;

        Preferred(String jsonName) {
            this.jsonName = jsonName;
        }

        public String jsonName() {
            return jsonName;
        }

        public static Preferred fromJsonName(String name) {
            for (Preferred value : values()) {
                if (value.jsonName.equalsIgnoreCase(name)) {
                    return value;
                }
            }
            return null;
        }
    }

    public enum Fallback {
        POSTCHAIN("postchain"),
        NONE("none"),
        AUTO("auto");

        private final String jsonName;

        Fallback(String jsonName) {
            this.jsonName = jsonName;
        }

        public String jsonName() {
            return jsonName;
        }

        public static Fallback fromJsonName(String name) {
            for (Fallback value : values()) {
                if (value.jsonName.equalsIgnoreCase(name)) {
                    return value;
                }
            }
            return null;
        }
    }

    public static final VpfxBackendPolicy DEFAULT = new VpfxBackendPolicy(Preferred.NATIVE, Fallback.POSTCHAIN);

    public boolean fallbackAllowsPostChain() {
        return fallback == Fallback.POSTCHAIN || fallback == Fallback.AUTO;
    }
}
