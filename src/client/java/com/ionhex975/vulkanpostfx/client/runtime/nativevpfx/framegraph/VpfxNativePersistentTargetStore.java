package com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.framegraph;

import com.mojang.blaze3d.GpuFormat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Session-owned persistent / history / ping-pong native target store (NR-3.2).
 *
 * This is an INSTANCE class held by exactly one {@link VpfxNativeTargetResourceSession};
 * there is no global static entry map anymore. Two sessions that happen to share the same
 * runtime namespace own fully separate stores, so an old session's delayed release or
 * dispose can never destroy a newer session's history targets.
 *
 * Lifecycle rules mirror the transient slot cache:
 * - matching (width/height/useDepth/format/doubleBuffered) entry: reuse across frames;
 * - changed identity: create-first (all buffers, all-or-nothing via
 *   {@link VpfxNativeResourceBatch}), initialize deterministically, swap the entry,
 *   destroy the old buffers last. Creation failure keeps the old entry fully valid;
 * - clear(): destroys every owned buffer; the store stays usable (lazy rebuild);
 * - all counters are PHYSICAL: a double-buffered history pair counts as two resources.
 *
 * The initial clear color is an initialization policy, not part of resource identity —
 * entries are never recreated just because the declared clear_color changed.
 *
 * ping_pong remains CROSS-FRAME double buffering only (history:<id> samples the previous
 * frame); same-frame multi-pass rotation is not supported.
 *
 * {@code acquire}/{@code clear} are {@code synchronized} (NR-3.4) for the same reason as
 * {@link VpfxNativeTargetSlotCache}: protecting this store's own bookkeeping (the entries
 * map, counters) from being observed half-updated, not to make the underlying GPU
 * create/destroy calls (invoked through the injected factory/destroyer/initializer) safe to
 * call from more than one thread. VPFX's single client/render thread contract for those GPU
 * calls is enforced at the actual call boundary in {@link VpfxNativeTargetResourceSession}.
 */
public final class VpfxNativePersistentTargetStore<R> {

    /** Deterministic initialization of a freshly created buffer (clear color + depth). */
    @FunctionalInterface
    public interface Initializer<R> {
        void initialize(R resource, boolean useDepth, float[] initColor) throws Exception;
    }

    @FunctionalInterface
    public interface DestroyFailureHandler {
        void onDestroyFailure(String storeLabel, String targetId, String reason, Exception exception);
    }

    public static final class Binding<R> {
        private final String targetId;
        private final R writeTarget;
        private final R readTarget;
        private final Entry<R> owner;

        private Binding(String targetId, R writeTarget, R readTarget, Entry<R> owner) {
            this.targetId = targetId;
            this.writeTarget = writeTarget;
            this.readTarget = readTarget;
            this.owner = owner;
        }

        public String targetId() {
            return targetId;
        }

        public R writeTarget() {
            return writeTarget;
        }

        public R readTarget() {
            return readTarget;
        }

        public boolean doubleBuffered() {
            return owner.state.doubleBuffered();
        }

        public boolean hasHistoryInput() {
            return doubleBuffered() && readTarget != null;
        }

        /** True only after at least one complete native frame committed since (re)creation. */
        public boolean historyValid() {
            return owner.state.historyValid();
        }

        public void commit() {
            owner.state.commitSuccessfulFrame();
        }
    }

    private static final class Entry<R> {
        final int width;
        final int height;
        final boolean useDepth;
        final GpuFormat format;
        final Object[] buffers;
        final VpfxNativeHistoryEntryState state;

        Entry(int width, int height, boolean useDepth, GpuFormat format, boolean doubleBuffered, Object[] buffers) {
            this.width = width;
            this.height = height;
            this.useDepth = useDepth;
            this.format = format;
            this.buffers = buffers;
            this.state = new VpfxNativeHistoryEntryState(doubleBuffered);
        }

        boolean matches(int width, int height, boolean useDepth, GpuFormat format, boolean doubleBuffered) {
            return this.width == width
                    && this.height == height
                    && this.useDepth == useDepth
                    && this.format == format
                    && this.state.doubleBuffered() == doubleBuffered
                    && buffers.length == (doubleBuffered ? 2 : 1);
        }
    }

    private final String storeLabel;
    private final VpfxNativeResourceFactory<R> factory;
    private final VpfxNativeResourceDestroyer<R> destroyer;
    private final Initializer<R> initializer;
    private final DestroyFailureHandler destroyFailureHandler;
    private final Map<String, Entry<R>> entries = new LinkedHashMap<>();

    private long allocationCount;
    private long reuseCount;
    private long recreateCount;
    private long destroyAttemptCount;
    private long destroySuccessCount;
    private long destroyFailureCount;
    private long createFailureCount;
    private int resourceGeneration;

    public VpfxNativePersistentTargetStore(
            String storeLabel,
            VpfxNativeResourceFactory<R> factory,
            VpfxNativeResourceDestroyer<R> destroyer,
            Initializer<R> initializer,
            DestroyFailureHandler destroyFailureHandler
    ) {
        this.storeLabel = storeLabel == null || storeLabel.isBlank() ? "unknown" : storeLabel;
        this.factory = factory;
        this.destroyer = destroyer;
        this.initializer = initializer == null ? (resource, useDepth, initColor) -> { } : initializer;
        this.destroyFailureHandler = destroyFailureHandler == null
                ? (label, targetId, reason, exception) -> { }
                : destroyFailureHandler;
    }

    /**
     * Acquires the per-frame binding for a persistent target, reusing matching buffers or
     * recreating them (create-first, swap-second, destroy-old-last). Creation failure
     * propagates as an exception and keeps any previous entry fully valid.
     */
    @SuppressWarnings("unchecked")
    public synchronized Binding<R> acquire(
            String targetId,
            int width,
            int height,
            boolean useDepth,
            GpuFormat format,
            boolean history,
            boolean pingPong,
            float[] initColor
    ) throws Exception {
        boolean doubleBuffered = history || pingPong;
        Entry<R> existing = entries.get(targetId);
        if (existing != null && existing.matches(width, height, useDepth, format, doubleBuffered)) {
            reuseCount++;
            return createBinding(targetId, existing);
        }

        int count = doubleBuffered ? 2 : 1;
        Object[] buffers;
        try {
            buffers = VpfxNativeResourceBatch.createAllOrDestroy(
                    count,
                    index -> factory.create(new VpfxNativeTargetDescriptor(
                            targetId + "#" + index,
                            width,
                            height,
                            format,
                            useDepth,
                            VpfxNativeTargetDescriptor.Kind.PERSISTENT
                    )),
                    (index, resource) -> destroyer.destroy(targetId + "#" + index, (R) resource),
                    Object[]::new
            );
            try {
                for (Object buffer : buffers) {
                    initializer.initialize((R) buffer, useDepth, initColor);
                }
            } catch (Exception initFailure) {
                for (int i = 0; i < buffers.length; i++) {
                    destroySafely(targetId + "#" + i, (R) buffers[i], "initialization rollback");
                }
                throw initFailure;
            }
        } catch (Exception e) {
            createFailureCount++;
            throw e;
        }

        Entry<R> fresh = new Entry<>(width, height, useDepth, format, doubleBuffered, buffers);
        entries.put(targetId, fresh);
        resourceGeneration++;
        if (existing == null) {
            allocationCount += count;
        } else {
            recreateCount += count;
            destroyEntry(targetId, existing, "recreated: size/depth/format/buffering changed");
        }
        return createBinding(targetId, fresh);
    }

    /** Destroys every owned buffer; the store stays usable and rebuilds lazily. */
    public synchronized int clear(String reason) {
        List<Map.Entry<String, Entry<R>>> snapshot = new ArrayList<>(entries.entrySet());
        entries.clear();
        int destroyed = 0;
        for (Map.Entry<String, Entry<R>> entry : snapshot) {
            destroyed += destroyEntry(entry.getKey(), entry.getValue(), reason);
        }
        if (destroyed > 0) {
            resourceGeneration++;
        }
        return destroyed;
    }

    public synchronized int activePhysicalResourceCount() {
        int count = 0;
        for (Entry<R> entry : entries.values()) {
            count += entry.buffers.length;
        }
        return count;
    }

    public synchronized long allocationCount() {
        return allocationCount;
    }

    public synchronized long reuseCount() {
        return reuseCount;
    }

    public synchronized long recreateCount() {
        return recreateCount;
    }

    public synchronized long destroyAttemptCount() {
        return destroyAttemptCount;
    }

    public synchronized long destroySuccessCount() {
        return destroySuccessCount;
    }

    public synchronized long destroyFailureCount() {
        return destroyFailureCount;
    }

    public synchronized long createFailureCount() {
        return createFailureCount;
    }

    public synchronized int resourceGeneration() {
        return resourceGeneration;
    }

    public static String historyAlias(String targetId) {
        return "history:" + targetId;
    }

    @SuppressWarnings("unchecked")
    private Binding<R> createBinding(String targetId, Entry<R> entry) {
        R write = (R) entry.buffers[entry.state.writeIndex()];
        R read = (R) entry.buffers[entry.state.readIndex()];
        return new Binding<>(targetId, write, read, entry);
    }

    @SuppressWarnings("unchecked")
    private int destroyEntry(String targetId, Entry<R> entry, String reason) {
        entry.state.invalidate();
        int destroyed = 0;
        for (int i = 0; i < entry.buffers.length; i++) {
            destroySafely(targetId + "#" + i, (R) entry.buffers[i], reason);
            destroyed++;
        }
        return destroyed;
    }

    private void destroySafely(String bufferId, R resource, String reason) {
        if (resource == null) {
            return;
        }
        destroyAttemptCount++;
        try {
            destroyer.destroy(bufferId, resource);
            destroySuccessCount++;
        } catch (Exception e) {
            destroyFailureCount++;
            destroyFailureHandler.onDestroyFailure(storeLabel, bufferId, reason, e);
        }
    }
}
