package com.ionhex975.vulkanpostfx.client.pack.vpfx;

/**
 * VPFX logical uniform binding source.
 *
 * This does not upload values by itself. It records how a pack-level graph wants
 * a shader-visible uniform to be resolved by a backend/compiler later.
 */
public enum VpfxUniformBindingType {
    BUILTIN("$builtin:"),
    PARAMETER("$param:"),
    TARGET("$target:");

    private final String prefix;

    VpfxUniformBindingType(String prefix) {
        this.prefix = prefix;
    }

    public String prefix() {
        return prefix;
    }

    public static VpfxUniformBindingType fromExpression(String expression) {
        if (expression == null) {
            throw new IllegalArgumentException("uniform binding expression must not be null");
        }
        for (VpfxUniformBindingType type : values()) {
            if (expression.startsWith(type.prefix)) {
                return type;
            }
        }
        throw new IllegalArgumentException(
                "unsupported uniform binding expression. Expected one of: $builtin:, $param:, $target:"
        );
    }
}
