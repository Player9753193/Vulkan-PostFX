package com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.framegraph;

import com.mojang.blaze3d.GpuFormat;

/**
 * Immutable identity descriptor for a session-scoped native render target.
 *
 * The descriptor is the single source of truth for GPU resource identity: two acquisitions
 * with equal descriptors must reuse the same GPU resource; any field change means the old
 * resource is incompatible and must be recreated (create-first, swap-second, destroy-old-last).
 *
 * Deliberately NOT part of identity: clear color and load/store behavior. Those are per-frame
 * render pass policy (see the native clear policy notes on {@link VpfxNativeTargetPool}) and
 * changing them never requires reallocating the underlying texture.
 */
public record VpfxNativeTargetDescriptor(
        String logicalTargetId,
        int width,
        int height,
        GpuFormat format,
        boolean useDepth,
        Kind kind
) {
    /** Usage class of the target inside the native framegraph. */
    public enum Kind {
        /** Per-session copy of minecraft:main color, refreshed by copy each frame. */
        SCENE_COLOR_SNAPSHOT,
        /** Graph-declared non-persistent intermediate target. */
        TRANSIENT,
        /** Reusable transient used by the legacy fullscreen diagnostic path. */
        DIAGNOSTIC_TRANSIENT,
        /** Persistent / history / ping-pong buffer (lives in VpfxNativePersistentTargetStore). */
        PERSISTENT
    }

    public VpfxNativeTargetDescriptor {
        if (logicalTargetId == null || logicalTargetId.isBlank()) {
            throw new IllegalArgumentException("logicalTargetId must not be blank");
        }
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException(
                    "descriptor dimensions must be positive: " + logicalTargetId + " " + width + "x" + height);
        }
        if (format == null) {
            throw new IllegalArgumentException("format must not be null: " + logicalTargetId);
        }
        if (kind == null) {
            throw new IllegalArgumentException("kind must not be null: " + logicalTargetId);
        }
    }

    public String shortDescribe() {
        return logicalTargetId + " " + width + "x" + height + " " + format + (useDepth ? "+depth" : "") + " " + kind;
    }
}
