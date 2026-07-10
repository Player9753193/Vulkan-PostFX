package com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.framegraph;

/**
 * Pure clear/load policy for native VPFX render targets (NR-3.2).
 *
 * Clear behavior is initialization / render-pass operation policy and is deliberately NOT
 * part of {@link VpfxNativeTargetDescriptor} — changing a clear color never reallocates a
 * GPU resource.
 *
 * Policy table:
 * - transient target, first write of the frame: CLEAR color — declared clear_color if
 *   present, otherwise {@link #DEFAULT_TRANSIENT_CLEAR_COLOR} (transparent black); when
 *   useDepth=true the depth attachment is cleared to {@link #DEPTH_CLEAR_VALUE} (1.0);
 * - transient target, subsequent writes in the same frame: LOAD (preserve);
 * - persistent / history / ping-pong targets: LOAD every frame (clearing would erase the
 *   history). Deterministic initialization happens once at creation/recreation with the
 *   declared clear_color, or {@link #DEFAULT_PERSISTENT_INIT_COLOR} when absent, and
 *   depth = 1.0;
 * - minecraft:main: never cleared by VPFX.
 *
 * Default color rationale: transparent black (0,0,0,0), not opaque black. Vanilla
 * PostChain intermediate targets start empty/transparent; alpha = 0 keeps an untouched
 * target from contributing opaque black when composited, and matches what a pack author
 * expects from a "fresh" buffer. Opaque black would silently force alpha = 1 on packs
 * that blend against target alpha.
 *
 * All arrays crossing this class's public boundary (defaults in, declared colors in,
 * clear colors out) are defensively copied: neither a caller mutating an array it handed
 * in, nor a caller mutating an array it got back, may affect this class's static defaults
 * or any other caller's clear policy.
 */
public final class VpfxNativeClearPolicy {
    private static final float[] DEFAULT_TRANSIENT_CLEAR_COLOR = {0.0F, 0.0F, 0.0F, 0.0F};
    private static final float[] DEFAULT_PERSISTENT_INIT_COLOR = {0.0F, 0.0F, 0.0F, 0.0F};
    public static final double DEPTH_CLEAR_VALUE = 1.0D;

    /** Render-pass load/clear decision. clearColor == null means LOAD (preserve). */
    public record RenderPassClear(float[] clearColor, boolean clearDepth) {
        public static final RenderPassClear LOAD = new RenderPassClear(null, false);

        /** Defensive copy on construction: the stored array is never the caller's instance. */
        public RenderPassClear {
            clearColor = clearColor == null ? null : clearColor.clone();
        }

        /** Defensive copy on read: callers may never mutate this policy's internal array. */
        @Override
        public float[] clearColor() {
            return clearColor == null ? null : clearColor.clone();
        }

        public boolean clearsColor() {
            return clearColor != null;
        }
    }

    private VpfxNativeClearPolicy() {
    }

    /** Defensive copy of the default transparent-black transient clear color. */
    public static float[] defaultTransientClearColor() {
        return DEFAULT_TRANSIENT_CLEAR_COLOR.clone();
    }

    /** Defensive copy of the default transparent-black persistent init color. */
    public static float[] defaultPersistentInitColor() {
        return DEFAULT_PERSISTENT_INIT_COLOR.clone();
    }

    /** First write into a transient target this frame. */
    public static RenderPassClear transientFirstWrite(float[] declaredClearColor, boolean useDepth) {
        float[] color = declaredClearColor != null && declaredClearColor.length >= 3
                ? declaredClearColor
                : DEFAULT_TRANSIENT_CLEAR_COLOR;
        // RenderPassClear's compact constructor clones this before storing it.
        return new RenderPassClear(color, useDepth);
    }

    /** Any later write into the same transient target this frame. */
    public static RenderPassClear transientSubsequentWrite() {
        return RenderPassClear.LOAD;
    }

    /** Persistent/history/ping-pong targets always load; history must survive the frame. */
    public static RenderPassClear persistentWrite() {
        return RenderPassClear.LOAD;
    }

    /** minecraft:main is never cleared by VPFX. */
    public static RenderPassClear mainWrite() {
        return RenderPassClear.LOAD;
    }

    /** Initialization color for freshly created persistent/history buffers. */
    public static float[] persistentInitColor(float[] declaredClearColor) {
        return declaredClearColor != null && declaredClearColor.length >= 3
                ? declaredClearColor.clone()
                : defaultPersistentInitColor();
    }
}
