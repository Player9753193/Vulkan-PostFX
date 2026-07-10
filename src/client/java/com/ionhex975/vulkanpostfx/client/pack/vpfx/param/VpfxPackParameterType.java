package com.ionhex975.vulkanpostfx.client.pack.vpfx.param;

public enum VpfxPackParameterType {
    FLOAT("float"),
    INT("int"),
    BOOL("bool"),
    COLOR("color");

    private final String jsonName;

    VpfxPackParameterType(String jsonName) {
        this.jsonName = jsonName;
    }

    public String jsonName() {
        return jsonName;
    }

    public static VpfxPackParameterType fromJson(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("parameter type must not be blank");
        }
        String normalized = value.trim().toLowerCase(java.util.Locale.ROOT);
        for (VpfxPackParameterType type : values()) {
            if (type.jsonName.equals(normalized)) {
                return type;
            }
        }
        throw new IllegalArgumentException("unsupported parameter type: " + value);
    }
}
