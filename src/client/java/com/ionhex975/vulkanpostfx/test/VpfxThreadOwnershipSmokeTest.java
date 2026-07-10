package com.ionhex975.vulkanpostfx.test;

import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.framegraph.VpfxNativeTargetResourceSession;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.pipeline.RenderTarget;

import java.util.ArrayList;
import java.util.List;

/**
 * NR-3.4 thread ownership regression test.
 *
 * VPFX's single client/render thread contract requires every GPU-touching entry point on
 * {@link VpfxNativeTargetResourceSession} (the seam where pure-Java decision logic meets
 * real GPU calls) to run on that one thread. Production wires the check to
 * {@code RenderSystem::isOnRenderThread}; these tests inject a fake {@code BooleanSupplier}
 * instead, calling the exact production {@code requireOwnerThread} gating (there is no
 * separate pseudo-logic here — the injected supplier only stands in for the real thread
 * probe, the decision method itself is untouched).
 *
 * Run with: ./gradlew validateThreadOwnership
 */
public final class VpfxThreadOwnershipSmokeTest {

	private static int passed;
	private static int failed;
	private static final List<String> failures = new ArrayList<>();

	private static final class FakeRenderTarget extends RenderTarget {
		int destroyCount;

		FakeRenderTarget(String label) {
			super(label, false, GpuFormat.RGBA8_UNORM);
		}

		@Override
		public void destroyBuffers() {
			destroyCount++;
		}
	}

	private static final class FakeSessionHarness {
		final List<FakeRenderTarget> created = new ArrayList<>();
		boolean onOwnerThread = true;
		final VpfxNativeTargetResourceSession session;

		FakeSessionHarness(String label) {
			session = new VpfxNativeTargetResourceSession(
					label,
					"vpfx_test_ns",
					descriptor -> {
						FakeRenderTarget target = new FakeRenderTarget(descriptor.logicalTargetId());
						created.add(target);
						return target;
					},
					(targetId, target) -> target.destroyBuffers(),
					(target, useDepth, initColor) -> { },
					() -> onOwnerThread
			);
		}
	}

	public static void main(String[] args) {
		System.out.println("=== VPFX Thread Ownership Smoke Test (NR-3.4) ===");
		System.out.println();

		testCorrectThreadCreationSucceeds();
		testWrongThreadCreationFailsClearlyAndCreatesNothing();
		testWrongThreadCacheHitDoesNotRequireThread();
		testWrongThreadReleaseWithResourcesFailsClearly();
		testWrongThreadReleaseOnEmptySessionSucceeds();
		testWrongThreadDisposeWithResourcesFailsClearly();
		testWrongThreadPersistentAcquireFailsClearly();

		System.out.println();
		System.out.println("=== Results: " + passed + " passed, " + failed + " failed ===");
		for (String failure : failures) {
			System.out.println("FAILED: " + failure);
		}
		if (failed > 0) {
			System.exit(1);
		}
	}

	private static void testCorrectThreadCreationSucceeds() {
		FakeSessionHarness h = new FakeSessionHarness("owner-thread-ok");
		RenderTarget target = h.session.acquireOwnedTarget("vpfx:a", 640, 360, false);
		check("correct thread: creation succeeds", target != null && h.created.size() == 1);
	}

	// Transient creation failures (of any cause) are reported the same way as every other
	// VpfxNativeTargetSlotCache creation failure: acquire() returns null and the diagnostic
	// description is recorded, rather than throwing directly — the production caller
	// (VpfxNativeTargetPool) is the one that turns a null transient target into a thrown
	// IllegalStateException. This test follows that existing, established convention.
	private static void testWrongThreadCreationFailsClearlyAndCreatesNothing() {
		FakeSessionHarness h = new FakeSessionHarness("wrong-thread-create");
		h.onOwnerThread = false;
		RenderTarget result = h.session.acquireOwnedTarget("vpfx:a", 640, 360, false);
		check("wrong thread: creation fails clearly (null + diagnostic) and creates nothing",
				result == null
						&& h.created.isEmpty()
						&& h.session.lastCreateFailureDescription().contains("render thread"));
	}

	private static void testWrongThreadCacheHitDoesNotRequireThread() {
		FakeSessionHarness h = new FakeSessionHarness("wrong-thread-reuse");
		RenderTarget first = h.session.acquireOwnedTarget("vpfx:a", 640, 360, false);
		h.onOwnerThread = false;
		RenderTarget second = h.session.acquireOwnedTarget("vpfx:a", 640, 360, false);
		check("wrong thread: reusing an already-cached target does not require the render thread",
				first != null && second == first && h.created.size() == 1);
	}

	private static void testWrongThreadReleaseWithResourcesFailsClearly() {
		FakeSessionHarness h = new FakeSessionHarness("wrong-thread-release");
		h.session.acquireOwnedTarget("vpfx:a", 640, 360, false);
		h.onOwnerThread = false;
		boolean threw = false;
		try {
			h.session.release("test release off-thread");
		} catch (IllegalStateException e) {
			threw = true;
		}
		check("wrong thread: releasing real resources fails clearly instead of destroying off-thread",
				threw && h.created.get(0).destroyCount == 0);
	}

	private static void testWrongThreadReleaseOnEmptySessionSucceeds() {
		FakeSessionHarness h = new FakeSessionHarness("wrong-thread-empty-release");
		h.onOwnerThread = false;
		boolean threw = false;
		try {
			h.session.release("nothing to destroy");
		} catch (IllegalStateException e) {
			threw = true;
		}
		check("wrong thread: releasing a session with nothing to destroy does not require the render thread",
				!threw);
	}

	private static void testWrongThreadDisposeWithResourcesFailsClearly() {
		FakeSessionHarness h = new FakeSessionHarness("wrong-thread-dispose");
		h.session.acquireOwnedTarget("vpfx:a", 640, 360, false);
		h.onOwnerThread = false;
		boolean threw = false;
		try {
			h.session.dispose("test dispose off-thread");
		} catch (IllegalStateException e) {
			threw = true;
		}
		check("wrong thread: disposing real resources fails clearly instead of destroying off-thread",
				threw && !h.session.disposed() && h.created.get(0).destroyCount == 0);
	}

	private static void testWrongThreadPersistentAcquireFailsClearly() {
		FakeSessionHarness h = new FakeSessionHarness("wrong-thread-persistent");
		h.onOwnerThread = false;
		boolean threw = false;
		try {
			h.session.acquirePersistent("vpfx:hist", 640, 360, false, true, false, null);
		} catch (IllegalStateException e) {
			threw = true;
		} catch (Exception e) {
			// acquirePersistent declares a checked Exception; any other type is a real failure.
		}
		check("wrong thread: creating a persistent target fails clearly",
				threw && h.created.isEmpty());
	}

	private static void check(String name, boolean condition) {
		if (condition) {
			passed++;
			System.out.println("PASS  " + name);
		} else {
			failed++;
			failures.add(name);
			System.out.println("FAIL  " + name);
		}
	}

	private VpfxThreadOwnershipSmokeTest() {
	}
}
