package com.ionhex975.vulkanpostfx.client.runtime.nativevpfx;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Cross-checks two {@link VpfxRuntimeIdentity} snapshots — expected (the session that owns
 * this frame's target resources) vs. actual (what is visible right now via the global pack
 * state) — before a native frame is allowed to execute (NR-3.4).
 *
 * Pure Java, no Minecraft/GPU types, so the full decision surface is testable without a
 * render thread or GPU device.
 */
public final class VpfxRuntimeIdentityValidator {

    /** {@code mismatchedFields} is empty iff {@link #consistent()} is true. */
    public record Result(boolean consistent, List<String> mismatchedFields, String detail) {
        public static Result ok(VpfxRuntimeIdentity identity) {
            return new Result(true, List.of(), "identity consistent: " + identity.describe());
        }

        public static Result mismatch(List<String> fields, VpfxRuntimeIdentity expected, VpfxRuntimeIdentity actual) {
            String detail = "mismatched fields=" + fields
                    + "; expected=" + expected.describe()
                    + "; actual=" + actual.describe();
            return new Result(false, List.copyOf(fields), detail);
        }
    }

    private VpfxRuntimeIdentityValidator() {
    }

    public static Result validate(VpfxRuntimeIdentity expected, VpfxRuntimeIdentity actual) {
        if (expected == null || actual == null) {
            List<String> fields = List.of("identity");
            String detail = "identity unavailable: expected=" + expected + ", actual=" + actual;
            return new Result(false, fields, detail);
        }

        List<String> mismatched = new ArrayList<>();
        if (!Objects.equals(expected.packId(), actual.packId())) {
            mismatched.add("packId");
        }
        if (!Objects.equals(expected.externalPostEffectId(), actual.externalPostEffectId())) {
            mismatched.add("externalPostEffectId");
        }
        if (!Objects.equals(expected.runtimeNamespace(), actual.runtimeNamespace())) {
            mismatched.add("runtimeNamespace");
        }
        // Reference comparison: a new activation always builds a fresh RuntimeGraph.
        if (expected.runtimeGraph() != actual.runtimeGraph()) {
            mismatched.add("runtimeGraph");
        }
        if (expected.activationGeneration() != actual.activationGeneration()) {
            mismatched.add("activationGeneration");
        }

        if (mismatched.isEmpty()) {
            return Result.ok(expected);
        }
        return Result.mismatch(mismatched, expected, actual);
    }
}
