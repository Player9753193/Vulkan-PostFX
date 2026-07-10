package com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.framegraph;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-Java resource cache decision layer for session-scoped native targets.
 *
 * Lifecycle rules (NR-3.1):
 * - equal descriptor: reuse the cached resource, no GPU work;
 * - changed descriptor: create-first, swap-second, destroy-old-last. If creation fails the
 *   old resource and old descriptor stay fully valid and acquire returns null;
 * - first creation failure never leaves a half-initialized slot in the cache;
 * - releaseAll(): destroys everything but keeps the cache usable (lazy rebuild);
 * - dispose(): terminal; subsequent acquires return null without invoking the factory;
 * - a destroy failure is reported and never aborts cleanup of the remaining resources.
 *
 * No Minecraft/GPU types appear here so the full decision surface is testable with fakes.
 *
 * Every public method is {@code synchronized} (NR-3.4). This is NOT a claim that concurrent
 * multi-threaded GPU access is supported — the factory/destroyer closures given to this
 * class always touch real GPU objects and VPFX's single client/render thread contract still
 * requires them to only ever run on that one thread (enforced at the actual call boundary in
 * {@link VpfxNativeTargetResourceSession}, not here). {@code synchronized} exists purely so
 * this class's own bookkeeping (the slot map, counters) can never be observed half-updated —
 * e.g. a diagnostic/HUD read of {@link #activeOwnedTargetCount()} or the counters racing a
 * render-thread acquire()/dispose() — without pretending the GPU calls themselves are safe
 * from any thread.
 */
public final class VpfxNativeTargetSlotCache<R> {

    /** Receives destroy failures; production logs a warning, tests record invocations. */
    @FunctionalInterface
    public interface DestroyFailureHandler {
        void onDestroyFailure(String cacheLabel, String logicalTargetId, String reason, Exception exception);
    }

    /**
     * Receives creation failures with the complete descriptor and exception so upstream
     * native-failure reporting can show the real cause instead of "target unavailable".
     * The failure contract is unchanged: the old resource/descriptor stay valid and
     * acquire returns null.
     */
    @FunctionalInterface
    public interface CreateFailureHandler {
        void onCreateFailure(String cacheLabel, VpfxNativeTargetDescriptor descriptor, Exception exception);
    }

    private static final class Slot<R> {
        VpfxNativeTargetDescriptor descriptor;
        R resource;

        Slot(VpfxNativeTargetDescriptor descriptor, R resource) {
            this.descriptor = descriptor;
            this.resource = resource;
        }
    }

    private final String label;
    private final VpfxNativeResourceFactory<R> factory;
    private final VpfxNativeResourceDestroyer<R> destroyer;
    private final DestroyFailureHandler destroyFailureHandler;
    private final CreateFailureHandler createFailureHandler;
    private final Map<String, Slot<R>> slots = new LinkedHashMap<>();

    private long allocationCount;
    private long reuseCount;
    private long recreateCount;
    private long destroyAttemptCount;
    private long destroySuccessCount;
    private long destroyFailureCount;
    private long createFailureCount;
    private int resourceGeneration;
    private boolean disposed;
    private String lastCreateFailureDescription = "none";

    public VpfxNativeTargetSlotCache(
            String label,
            VpfxNativeResourceFactory<R> factory,
            VpfxNativeResourceDestroyer<R> destroyer,
            DestroyFailureHandler destroyFailureHandler
    ) {
        this(label, factory, destroyer, destroyFailureHandler, null);
    }

    public VpfxNativeTargetSlotCache(
            String label,
            VpfxNativeResourceFactory<R> factory,
            VpfxNativeResourceDestroyer<R> destroyer,
            DestroyFailureHandler destroyFailureHandler,
            CreateFailureHandler createFailureHandler
    ) {
        this.label = label == null || label.isBlank() ? "unknown" : label;
        this.factory = factory;
        this.destroyer = destroyer;
        this.destroyFailureHandler = destroyFailureHandler == null
                ? (cacheLabel, targetId, reason, exception) -> { }
                : destroyFailureHandler;
        this.createFailureHandler = createFailureHandler == null
                ? (cacheLabel, descriptor, exception) -> { }
                : createFailureHandler;
    }

    /**
     * Returns the cached resource for an equal descriptor, or creates a new one.
     * Returns null when disposed or when creation fails; in the failure case any
     * previously cached resource for the same id remains fully valid.
     */
    public synchronized R acquire(VpfxNativeTargetDescriptor descriptor) {
        if (disposed || descriptor == null) {
            return null;
        }

        Slot<R> slot = slots.get(descriptor.logicalTargetId());
        if (slot != null && descriptor.equals(slot.descriptor)) {
            reuseCount++;
            return slot.resource;
        }

        R created;
        try {
            created = factory.create(descriptor);
        } catch (Exception e) {
            recordCreateFailure(descriptor, e);
            return null;
        }
        if (created == null) {
            recordCreateFailure(descriptor, new IllegalStateException("factory returned null"));
            return null;
        }

        // resourceGeneration increments on EVERY change of the active GPU resource set:
        // initial allocation, recreation, and any release/dispose that destroyed something.
        if (slot == null) {
            slots.put(descriptor.logicalTargetId(), new Slot<>(descriptor, created));
            allocationCount++;
            resourceGeneration++;
        } else {
            R old = slot.resource;
            slot.descriptor = descriptor;
            slot.resource = created;
            recreateCount++;
            resourceGeneration++;
            destroySafely(descriptor.logicalTargetId(), old, "descriptor changed");
        }
        return created;
    }

    /** Destroys all cached resources but keeps the cache usable. Returns destroyed count. */
    public synchronized int releaseAll(String reason) {
        int destroyed = destroyAllSlots(reason);
        if (destroyed > 0) {
            resourceGeneration++;
        }
        return destroyed;
    }

    /** Terminal dispose. Returns destroyed count, or -1 if already disposed (no-op). */
    public synchronized int dispose(String reason) {
        if (disposed) {
            return -1;
        }
        disposed = true;
        int destroyed = destroyAllSlots(reason);
        if (destroyed > 0) {
            resourceGeneration++;
        }
        return destroyed;
    }

    public synchronized String lastCreateFailureDescription() {
        return lastCreateFailureDescription;
    }

    private void recordCreateFailure(VpfxNativeTargetDescriptor descriptor, Exception e) {
        createFailureCount++;
        lastCreateFailureDescription = descriptor.shortDescribe()
                + " -> " + e.getClass().getSimpleName()
                + ": " + (e.getMessage() == null ? "no message" : e.getMessage());
        createFailureHandler.onCreateFailure(label, descriptor, e);
    }

    public synchronized boolean disposed() {
        return disposed;
    }

    public synchronized int activeOwnedTargetCount() {
        return slots.size();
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

    private int destroyAllSlots(String reason) {
        List<Map.Entry<String, Slot<R>>> snapshot = new ArrayList<>(slots.entrySet());
        slots.clear();
        int destroyed = 0;
        for (Map.Entry<String, Slot<R>> entry : snapshot) {
            destroySafely(entry.getKey(), entry.getValue().resource, reason);
            destroyed++;
        }
        return destroyed;
    }

    private void destroySafely(String logicalTargetId, R resource, String reason) {
        if (resource == null) {
            return;
        }
        destroyAttemptCount++;
        try {
            destroyer.destroy(logicalTargetId, resource);
            destroySuccessCount++;
        } catch (Exception e) {
            destroyFailureCount++;
            destroyFailureHandler.onDestroyFailure(label, logicalTargetId, reason, e);
        }
    }
}
