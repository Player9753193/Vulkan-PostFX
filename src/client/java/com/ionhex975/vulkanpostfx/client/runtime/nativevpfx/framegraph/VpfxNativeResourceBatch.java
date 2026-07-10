package com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.framegraph;

import java.util.function.IntFunction;

/**
 * All-or-nothing creation of a fixed-size resource batch (e.g. the two buffers of a
 * double-buffered history/ping-pong target). If any element fails to create, every
 * already-created element is destroyed before the original exception propagates —
 * no partially created batch ever leaks. Destroy failures during rollback are added
 * as suppressed exceptions and never abort the rest of the rollback.
 */
public final class VpfxNativeResourceBatch {

    @FunctionalInterface
    public interface ItemFactory<R> {
        R create(int index) throws Exception;
    }

    @FunctionalInterface
    public interface ItemDestroyer<R> {
        void destroy(int index, R resource) throws Exception;
    }

    private VpfxNativeResourceBatch() {
    }

    public static <R> R[] createAllOrDestroy(
            int count,
            ItemFactory<R> factory,
            ItemDestroyer<R> destroyer,
            IntFunction<R[]> arrayAllocator
    ) throws Exception {
        R[] items = arrayAllocator.apply(count);
        try {
            for (int i = 0; i < count; i++) {
                items[i] = factory.create(i);
            }
            return items;
        } catch (Exception e) {
            for (int i = 0; i < count; i++) {
                if (items[i] == null) {
                    continue;
                }
                try {
                    destroyer.destroy(i, items[i]);
                } catch (Exception suppressed) {
                    e.addSuppressed(suppressed);
                }
            }
            throw e;
        }
    }
}
