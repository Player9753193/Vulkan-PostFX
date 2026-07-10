package com.ionhex975.vulkanpostfx.client.pack.vpfx;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Logical binding from a shader uniform name to a VPFX runtime source.
 *
 * Examples:
 * - Exposure      -> $param:exposure
 * - Time          -> $builtin:time
 * - PreviousFrame -> $target:history:pack:accum
 */
public final class VpfxUniformBinding {
    private static final Pattern UNIFORM_NAME_PATTERN = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*$");

    private final String uniformName;
    private final VpfxUniformBindingType type;
    private final String reference;
    private final String expression;

    public VpfxUniformBinding(String uniformName, VpfxUniformBindingType type, String reference) {
        if (uniformName == null || !UNIFORM_NAME_PATTERN.matcher(uniformName).matches()) {
            throw new IllegalArgumentException("invalid GLSL uniform name: " + uniformName);
        }
        if (type == null) {
            throw new IllegalArgumentException("uniform binding type must not be null");
        }
        if (reference == null || reference.isBlank()) {
            throw new IllegalArgumentException("uniform binding reference must not be blank");
        }
        String normalizedReference = reference.trim();
        if (normalizedReference.contains("..") || normalizedReference.contains("\\") || normalizedReference.startsWith("/")) {
            throw new IllegalArgumentException("uniform binding reference must not escape pack/runtime namespace: " + reference);
        }

        this.uniformName = uniformName;
        this.type = type;
        this.reference = normalizedReference;
        this.expression = type.prefix() + normalizedReference;
    }

    public static VpfxUniformBinding parse(String uniformName, String expression) {
        VpfxUniformBindingType type = VpfxUniformBindingType.fromExpression(expression);
        String reference = expression.substring(type.prefix().length());
        return new VpfxUniformBinding(uniformName, type, reference);
    }

    public String uniformName() {
        return uniformName;
    }

    public VpfxUniformBindingType type() {
        return type;
    }

    public String reference() {
        return reference;
    }

    public String expression() {
        return expression;
    }

    public boolean isBuiltin() {
        return type == VpfxUniformBindingType.BUILTIN;
    }

    public boolean isParameter() {
        return type == VpfxUniformBindingType.PARAMETER;
    }

    public boolean isTarget() {
        return type == VpfxUniformBindingType.TARGET;
    }

    @Override
    public String toString() {
        return uniformName + "=" + expression;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof VpfxUniformBinding that)) {
            return false;
        }
        return uniformName.equals(that.uniformName)
                && type == that.type
                && reference.equals(that.reference);
    }

    @Override
    public int hashCode() {
        return Objects.hash(uniformName, type, reference);
    }
}
