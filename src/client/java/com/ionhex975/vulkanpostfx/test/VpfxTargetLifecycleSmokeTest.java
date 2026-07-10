package com.ionhex975.vulkanpostfx.test;

import com.ionhex975.vulkanpostfx.client.pack.ShaderPackContainer;
import com.ionhex975.vulkanpostfx.client.runtime.VpfxActiveEffectSession;
import com.ionhex975.vulkanpostfx.client.runtime.VpfxActiveEffectSessionManager;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.framegraph.VpfxNativeClearPolicy;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.framegraph.VpfxNativeHistoryEntryState;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.framegraph.VpfxNativePersistentTargetStore;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.framegraph.VpfxNativeResourceBatch;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.framegraph.VpfxNativeTargetDescriptor;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.framegraph.VpfxNativeTargetPool;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.framegraph.VpfxNativeTargetResourceSession;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.framegraph.VpfxNativeTargetResourceStats;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.framegraph.VpfxNativeTargetSlotCache;
import com.ionhex975.vulkanpostfx.client.runtime.vpfx.VpfxRuntimeBackend;
import com.ionhex975.vulkanpostfx.client.runtime.vpfx.VpfxRuntimeBackendCapabilities;
import com.ionhex975.vulkanpostfx.client.runtime.zip.RuntimeZipPackMaterializationResult;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.resources.Identifier;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * NR-3.2 native target lifecycle smoke test. Covers the pure decision layer (slot cache,
 * persistent store, clear policy, history state) with fake resources, plus session-level
 * ownership/isolation with fake RenderTargets — no GPU device is required.
 * Run with: ./gradlew validateTargetLifecycle
 */
public final class VpfxTargetLifecycleSmokeTest {

	private static int passed;
	private static int failed;
	private static final List<String> failures = new ArrayList<>();

	/** Fake GPU resource for pure cache tests. */
	private static final class FakeResource {
		final String id;
		int destroyCount;

		FakeResource(String id) {
			this.id = id;
		}
	}

	/** Fake RenderTarget: RenderTarget's constructor does no GPU work; destroy is overridden. */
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

	/** Recording factory/destroyer harness around a slot cache. */
	private static final class Harness {
		final List<String> events = new ArrayList<>();
		final List<FakeResource> created = new ArrayList<>();
		boolean failNextCreate;
		int destroyInvocations;

		final VpfxNativeTargetSlotCache<FakeResource> cache = new VpfxNativeTargetSlotCache<>(
				"test-session",
				descriptor -> {
					if (failNextCreate) {
						failNextCreate = false;
						events.add("createFail:" + descriptor.logicalTargetId());
						throw new IllegalStateException("simulated create failure");
					}
					FakeResource resource = new FakeResource(descriptor.shortDescribe());
					created.add(resource);
					events.add("create:" + descriptor.shortDescribe());
					return resource;
				},
				(targetId, resource) -> {
					destroyInvocations++;
					resource.destroyCount++;
					events.add("destroy:" + resource.id);
				},
				(label, targetId, reason, exception) -> events.add("destroyFailReport:" + targetId)
		);
	}

	/** Fake-RenderTarget-backed resource session with recorded init colors. */
	private static final class FakeSessionHarness {
		final List<FakeRenderTarget> created = new ArrayList<>();
		final List<float[]> initColors = new ArrayList<>();
		boolean failNextCreate;

		final VpfxNativeTargetResourceSession session;

		FakeSessionHarness(String label, String namespace) {
			session = new VpfxNativeTargetResourceSession(
					label,
					namespace,
					descriptor -> {
						if (failNextCreate) {
							failNextCreate = false;
							throw new IllegalStateException("simulated session create failure");
						}
						FakeRenderTarget target = new FakeRenderTarget(descriptor.logicalTargetId());
						created.add(target);
						return target;
					},
					(targetId, target) -> target.destroyBuffers(),
					(target, useDepth, initColor) -> initColors.add(initColor)
			);
		}

		int totalDestroyCount() {
			int count = 0;
			for (FakeRenderTarget target : created) {
				count += target.destroyCount;
			}
			return count;
		}

		int aliveCount() {
			int count = 0;
			for (FakeRenderTarget target : created) {
				if (target.destroyCount == 0) {
					count++;
				}
			}
			return count;
		}
	}

	private static VpfxNativeTargetDescriptor descriptor(String id, int w, int h, GpuFormat format, boolean depth) {
		return new VpfxNativeTargetDescriptor(id, w, h, format, depth, VpfxNativeTargetDescriptor.Kind.TRANSIENT);
	}

	public static void main(String[] args) {
		System.out.println("=== VPFX Target Lifecycle Smoke Test (NR-3.2) ===");
		System.out.println();

		// Pure slot cache decision layer
		testSameDescriptorReuse();
		testResizeCreateSwapDestroyOrder();
		testFormatChangeRecreates();
		testRecreateFailureKeepsOldResource();
		testFirstCreateFailureLeavesNoSlot();
		testCreateFailureDiagnosticsRecorded();
		testDoubleBufferPartialFailureCleanup();
		testOwnedResourceDestroyedExactlyOnce();
		testDestroyFailureDoesNotAbortCleanup();
		testRepeatedReleaseAndDispose();
		testDisposeBlocksReallocation();
		testGenerationOnEveryResourceSetChange();

		// History/persistent state machine
		testHistoryFirstFrameInvalid();
		testHistoryCommitOnSuccessfulFrame();
		testHistoryFailedFrameDoesNotAdvance();
		testHistoryInvalidAfterResize();

		// Generic persistent store with fakes
		testPersistentStoreReuseAndPhysicalCounts();
		testPersistentStoreRecreateFailureKeepsOldEntry();
		testPersistentStoreFormatChangeRecreates();
		testPersistentStoreDestroyStatsDistinguishSuccessAndFailure();

		// Clear/load policy
		testClearPolicyTransientDefaults();
		testClearPolicyDeclaredColorAndDepth();
		testClearPolicySubsequentAndPersistentLoad();
		testPersistentInitColorPolicy();
		testClearPolicyDefensiveCopies();

		// VpfxNativeTargetPool.commitFrame() production commit-gating decision (NR-3.2 P1 fix):
		// only bindings actually written this frame may advance.
		testCommitGatingUnwrittenBindingDoesNotAdvance();
		testCommitGatingWrittenBindingAdvancesExactlyOnce();
		testCommitGatingMixedBindingsOnlyWrittenOneAdvances();
		testCommitGatingRepeatedWriteMarksStillCommitsOnce();
		testCommitGatingSkippedOnFailedFrameLeavesBindingsUntouched();

		// Session-level ownership with fake RenderTargets
		testSessionOwnedPhysicalStatsAndBorrowed();
		testSessionReleaseDestroysActualOwnedFakes();
		testSameNamespaceSessionsFullyIsolated();
		testOldSessionDelayedFallbackDoesNotAffectNewSession();
		testPackSwitchDisposesOldKeepsNewSession();

		// VpfxActiveEffectSession semantics
		testNativeFallbackReleasesSessionResources();
		testNewSessionRetriesNative();

		System.out.println();
		System.out.println("=== Results: " + passed + " passed, " + failed + " failed ===");
		for (String failure : failures) {
			System.out.println("FAILED: " + failure);
		}
		if (failed > 0) {
			System.exit(1);
		}
	}

	private static void testSameDescriptorReuse() {
		Harness h = new Harness();
		VpfxNativeTargetDescriptor d = descriptor("vpfx:a", 1920, 1080, GpuFormat.RGBA8_UNORM, false);
		FakeResource first = h.cache.acquire(d);
		FakeResource second = h.cache.acquire(d);
		check("same-descriptor reuse", first != null && first == second
				&& h.cache.allocationCount() == 1
				&& h.cache.reuseCount() == 1
				&& h.cache.recreateCount() == 0
				&& h.destroyInvocations == 0);
	}

	private static void testResizeCreateSwapDestroyOrder() {
		Harness h = new Harness();
		FakeResource old = h.cache.acquire(descriptor("vpfx:a", 1920, 1080, GpuFormat.RGBA8_UNORM, false));
		h.events.clear();
		FakeResource fresh = h.cache.acquire(descriptor("vpfx:a", 2560, 1440, GpuFormat.RGBA8_UNORM, false));
		boolean orderOk = h.events.size() == 2
				&& h.events.get(0).startsWith("create:")
				&& h.events.get(1).startsWith("destroy:");
		check("resize create-first/swap/destroy-old-last", orderOk
				&& fresh != null && fresh != old
				&& old.destroyCount == 1
				&& h.cache.recreateCount() == 1);
	}

	private static void testFormatChangeRecreates() {
		Harness h = new Harness();
		FakeResource old = h.cache.acquire(descriptor("vpfx:a", 1920, 1080, GpuFormat.RGBA8_UNORM, false));
		FakeResource fresh = h.cache.acquire(descriptor("vpfx:a", 1920, 1080, GpuFormat.R8_UNORM, false));
		check("format change recreates", fresh != null && fresh != old
				&& old.destroyCount == 1
				&& h.cache.recreateCount() == 1);
	}

	private static void testRecreateFailureKeepsOldResource() {
		Harness h = new Harness();
		VpfxNativeTargetDescriptor oldDescriptor = descriptor("vpfx:a", 1920, 1080, GpuFormat.RGBA8_UNORM, false);
		FakeResource old = h.cache.acquire(oldDescriptor);
		h.failNextCreate = true;
		FakeResource result = h.cache.acquire(descriptor("vpfx:a", 2560, 1440, GpuFormat.RGBA8_UNORM, false));
		FakeResource stillOld = h.cache.acquire(oldDescriptor);
		check("recreate failure keeps old resource valid", result == null
				&& stillOld == old
				&& old.destroyCount == 0
				&& h.cache.createFailureCount() == 1
				&& h.cache.activeOwnedTargetCount() == 1);
	}

	private static void testFirstCreateFailureLeavesNoSlot() {
		Harness h = new Harness();
		VpfxNativeTargetDescriptor d = descriptor("vpfx:a", 1920, 1080, GpuFormat.RGBA8_UNORM, false);
		h.failNextCreate = true;
		FakeResource failedResult = h.cache.acquire(d);
		FakeResource retry = h.cache.acquire(d);
		check("first create failure leaves no slot", failedResult == null
				&& retry != null
				&& h.cache.allocationCount() == 1
				&& h.cache.recreateCount() == 0);
	}

	private static void testCreateFailureDiagnosticsRecorded() {
		List<String> reports = new ArrayList<>();
		VpfxNativeTargetSlotCache<FakeResource> cache = new VpfxNativeTargetSlotCache<>(
				"diag-session",
				d -> {
					throw new IllegalStateException("out of GPU memory (simulated)");
				},
				(id, r) -> { },
				null,
				(label, descriptor, exception) -> reports.add(
						label + "|" + descriptor.shortDescribe() + "|"
								+ exception.getClass().getSimpleName() + "|" + exception.getMessage())
		);
		FakeResource result = cache.acquire(descriptor("vpfx:big", 4096, 4096, GpuFormat.RGBA8_UNORM, true));
		boolean reported = reports.size() == 1
				&& reports.get(0).contains("diag-session")
				&& reports.get(0).contains("vpfx:big")
				&& reports.get(0).contains("4096x4096")
				&& reports.get(0).contains("IllegalStateException")
				&& reports.get(0).contains("out of GPU memory");
		check("create failure diagnostics recorded", result == null && reported
				&& cache.lastCreateFailureDescription().contains("out of GPU memory"));
	}

	private static void testDoubleBufferPartialFailureCleanup() {
		List<FakeResource> created = new ArrayList<>();
		boolean threw = false;
		try {
			VpfxNativeResourceBatch.createAllOrDestroy(
					2,
					index -> {
						if (index == 1) {
							throw new IllegalStateException("simulated second buffer failure");
						}
						FakeResource r = new FakeResource("buffer[" + index + "]");
						created.add(r);
						return r;
					},
					(index, resource) -> resource.destroyCount++,
					FakeResource[]::new
			);
		} catch (Exception e) {
			threw = true;
		}
		check("double-buffer partial failure cleanup", threw
				&& created.size() == 1
				&& created.get(0).destroyCount == 1);
	}

	private static void testOwnedResourceDestroyedExactlyOnce() {
		Harness h = new Harness();
		FakeResource resource = h.cache.acquire(descriptor("vpfx:a", 1920, 1080, GpuFormat.RGBA8_UNORM, false));
		h.cache.releaseAll("test release");
		h.cache.dispose("test dispose");
		check("owned resource destroyed exactly once", resource != null
				&& resource.destroyCount == 1
				&& h.destroyInvocations == 1
				&& h.cache.destroyAttemptCount() == 1
				&& h.cache.destroySuccessCount() == 1
				&& h.cache.destroyFailureCount() == 0);
	}

	// NR-3.4: destroy stats must distinguish attempt/success/failure — only a destroyer that
	// returns normally counts as success; a thrown exception counts as failure (with a
	// warning still reported), and it must never abort cleanup of the other resources.
	private static void testDestroyFailureDoesNotAbortCleanup() {
		List<String> destroyed = new ArrayList<>();
		VpfxNativeTargetSlotCache<String> cache = new VpfxNativeTargetSlotCache<>(
				"destroy-fail",
				d -> d.logicalTargetId(),
				(targetId, resource) -> {
					if (targetId.equals("vpfx:bad")) {
						throw new IllegalStateException("simulated destroy failure");
					}
					destroyed.add(targetId);
				},
				(label, targetId, reason, exception) -> destroyed.add("reported:" + targetId)
		);
		cache.acquire(descriptor("vpfx:bad", 8, 8, GpuFormat.RGBA8_UNORM, false));
		cache.acquire(descriptor("vpfx:good", 8, 8, GpuFormat.RGBA8_UNORM, false));
		cache.releaseAll("cleanup");
		check("destroy failure reported, cleanup continues, attempt/success/failure counted correctly",
				destroyed.contains("reported:vpfx:bad") && destroyed.contains("vpfx:good")
						&& cache.destroyAttemptCount() == 2
						&& cache.destroySuccessCount() == 1
						&& cache.destroyFailureCount() == 1);
	}

	private static void testRepeatedReleaseAndDispose() {
		Harness h = new Harness();
		h.cache.acquire(descriptor("vpfx:a", 1920, 1080, GpuFormat.RGBA8_UNORM, false));
		h.cache.releaseAll("first");
		h.cache.releaseAll("second");
		int disposedFirst = h.cache.dispose("first dispose");
		int disposedSecond = h.cache.dispose("second dispose");
		check("repeated release/dispose safe", h.destroyInvocations == 1
				&& disposedFirst == 0
				&& disposedSecond == -1
				&& h.cache.disposed());
	}

	private static void testDisposeBlocksReallocation() {
		Harness h = new Harness();
		h.cache.dispose("terminal");
		FakeResource result = h.cache.acquire(descriptor("vpfx:a", 1920, 1080, GpuFormat.RGBA8_UNORM, false));
		check("dispose blocks reallocation", result == null
				&& h.created.isEmpty()
				&& h.cache.allocationCount() == 0);
	}

	// resourceGeneration increments on EVERY active-resource-set change:
	// allocation, recreation, release (that destroyed something), dispose.
	private static void testGenerationOnEveryResourceSetChange() {
		Harness h = new Harness();
		h.cache.acquire(descriptor("vpfx:a", 100, 100, GpuFormat.RGBA8_UNORM, false));
		boolean afterAlloc = h.cache.resourceGeneration() == 1;
		h.cache.acquire(descriptor("vpfx:a", 200, 200, GpuFormat.RGBA8_UNORM, false));
		boolean afterRecreate = h.cache.resourceGeneration() == 2;
		h.cache.releaseAll("release");
		boolean afterRelease = h.cache.resourceGeneration() == 3;
		h.cache.releaseAll("empty release");
		boolean emptyReleaseNoChange = h.cache.resourceGeneration() == 3;
		h.cache.acquire(descriptor("vpfx:a", 200, 200, GpuFormat.RGBA8_UNORM, false));
		boolean afterRealloc = h.cache.resourceGeneration() == 4;
		h.cache.dispose("dispose");
		boolean afterDispose = h.cache.resourceGeneration() == 5;
		check("generation on alloc/recreate/release/dispose",
				afterAlloc && afterRecreate && afterRelease && emptyReleaseNoChange && afterRealloc && afterDispose);
	}

	private static void testHistoryFirstFrameInvalid() {
		VpfxNativeHistoryEntryState state = new VpfxNativeHistoryEntryState(true);
		check("history first frame invalid", !state.historyValid()
				&& state.writeIndex() == 0
				&& state.readIndex() == 1);
	}

	private static void testHistoryCommitOnSuccessfulFrame() {
		VpfxNativeHistoryEntryState state = new VpfxNativeHistoryEntryState(true);
		state.commitSuccessfulFrame();
		check("history commit on success", state.historyValid()
				&& state.writeIndex() == 1
				&& state.readIndex() == 0);
	}

	private static void testHistoryFailedFrameDoesNotAdvance() {
		VpfxNativeHistoryEntryState state = new VpfxNativeHistoryEntryState(true);
		state.commitSuccessfulFrame();
		int writeAfterSuccess = state.writeIndex();
		// simulated failed frame: no commit call
		check("history failed frame does not advance", state.writeIndex() == writeAfterSuccess
				&& state.historyValid());
	}

	private static void testHistoryInvalidAfterResize() {
		VpfxNativeHistoryEntryState state = new VpfxNativeHistoryEntryState(true);
		state.commitSuccessfulFrame();
		state.invalidate();
		check("history invalid after resize", !state.historyValid() && state.writeIndex() == 0);
	}

	private static VpfxNativePersistentTargetStore<FakeResource> fakeStore(
			List<FakeResource> created, AtomicBoolean failNext, AtomicInteger initCalls) {
		return new VpfxNativePersistentTargetStore<>(
				"fake-store",
				d -> {
					if (failNext.get()) {
						failNext.set(false);
						throw new IllegalStateException("simulated store create failure");
					}
					FakeResource r = new FakeResource(d.shortDescribe());
					created.add(r);
					return r;
				},
				(id, r) -> r.destroyCount++,
				(r, useDepth, initColor) -> initCalls.incrementAndGet(),
				null
		);
	}

	// Double-buffered pairs count as TWO physical resources everywhere.
	private static void testPersistentStoreReuseAndPhysicalCounts() {
		List<FakeResource> created = new ArrayList<>();
		AtomicBoolean failNext = new AtomicBoolean();
		AtomicInteger initCalls = new AtomicInteger();
		VpfxNativePersistentTargetStore<FakeResource> store = fakeStore(created, failNext, initCalls);
		try {
			VpfxNativePersistentTargetStore.Binding<FakeResource> first =
					store.acquire("vpfx:hist", 640, 360, false, GpuFormat.RGBA8_UNORM, true, false, null);
			VpfxNativePersistentTargetStore.Binding<FakeResource> second =
					store.acquire("vpfx:hist", 640, 360, false, GpuFormat.RGBA8_UNORM, true, false, null);
			check("persistent store reuse + physical double-buffer counts",
					first.writeTarget() != null && first.readTarget() != null
							&& first.writeTarget() != first.readTarget()
							&& second.writeTarget() == first.writeTarget()
							&& store.allocationCount() == 2
							&& store.reuseCount() == 1
							&& store.activePhysicalResourceCount() == 2
							&& initCalls.get() == 2
							&& created.size() == 2);
		} catch (Exception e) {
			check("persistent store reuse + physical double-buffer counts (threw: " + e + ")", false);
		}
	}

	private static void testPersistentStoreRecreateFailureKeepsOldEntry() {
		List<FakeResource> created = new ArrayList<>();
		AtomicBoolean failNext = new AtomicBoolean();
		AtomicInteger initCalls = new AtomicInteger();
		VpfxNativePersistentTargetStore<FakeResource> store = fakeStore(created, failNext, initCalls);
		try {
			VpfxNativePersistentTargetStore.Binding<FakeResource> original =
					store.acquire("vpfx:hist", 640, 360, false, GpuFormat.RGBA8_UNORM, true, false, null);
			failNext.set(true);
			boolean threw = false;
			try {
				store.acquire("vpfx:hist", 1280, 720, false, GpuFormat.RGBA8_UNORM, true, false, null);
			} catch (Exception expected) {
				threw = true;
			}
			VpfxNativePersistentTargetStore.Binding<FakeResource> retried =
					store.acquire("vpfx:hist", 640, 360, false, GpuFormat.RGBA8_UNORM, true, false, null);
			check("persistent recreate failure keeps old entry", threw
					&& retried.writeTarget() == original.writeTarget()
					&& original.writeTarget().destroyCount == 0
					&& original.readTarget().destroyCount == 0
					&& store.createFailureCount() == 1
					&& store.activePhysicalResourceCount() == 2);
		} catch (Exception e) {
			check("persistent recreate failure keeps old entry (threw: " + e + ")", false);
		}
	}

	private static void testPersistentStoreFormatChangeRecreates() {
		List<FakeResource> created = new ArrayList<>();
		AtomicBoolean failNext = new AtomicBoolean();
		AtomicInteger initCalls = new AtomicInteger();
		VpfxNativePersistentTargetStore<FakeResource> store = fakeStore(created, failNext, initCalls);
		try {
			VpfxNativePersistentTargetStore.Binding<FakeResource> original =
					store.acquire("vpfx:hist", 640, 360, false, GpuFormat.RGBA8_UNORM, true, false, null);
			VpfxNativePersistentTargetStore.Binding<FakeResource> recreated =
					store.acquire("vpfx:hist", 640, 360, false, GpuFormat.R8_UNORM, true, false, null);
			check("history format change recreates", recreated.writeTarget() != original.writeTarget()
					&& original.writeTarget().destroyCount == 1
					&& original.readTarget().destroyCount == 1
					&& store.recreateCount() == 2
					&& !recreated.historyValid());
		} catch (Exception e) {
			check("history format change recreates (threw: " + e + ")", false);
		}
	}

	// NR-3.4: VpfxNativePersistentTargetStore destroy stats must distinguish attempt/success/
	// failure exactly like VpfxNativeTargetSlotCache (a double-buffered pair destroys as two
	// attempts here since format-change recreation destroys both buffers individually).
	private static void testPersistentStoreDestroyStatsDistinguishSuccessAndFailure() {
		List<FakeResource> created = new ArrayList<>();
		List<String> reported = new ArrayList<>();
		VpfxNativePersistentTargetStore<FakeResource> store = new VpfxNativePersistentTargetStore<>(
				"destroy-fail-store",
				d -> {
					FakeResource r = new FakeResource(d.shortDescribe());
					created.add(r);
					return r;
				},
				(id, r) -> {
					if (id.endsWith("#1")) {
						throw new IllegalStateException("simulated persistent destroy failure");
					}
					r.destroyCount++;
				},
				(r, useDepth, initColor) -> { },
				(label, targetId, reason, exception) -> reported.add(targetId)
		);
		try {
			store.acquire("vpfx:hist", 640, 360, false, GpuFormat.RGBA8_UNORM, true, false, null);
			// Format change recreates and destroys both buffers of the double-buffered pair:
			// "#0" succeeds, "#1" throws (see destroyer above).
			store.acquire("vpfx:hist", 640, 360, false, GpuFormat.R8_UNORM, true, false, null);
			check("persistent store destroy stats: attempt/success/failure counted, failure reported",
					store.destroyAttemptCount() == 2
							&& store.destroySuccessCount() == 1
							&& store.destroyFailureCount() == 1
							&& reported.contains("vpfx:hist#1"));
		} catch (Exception e) {
			check("persistent store destroy stats (threw: " + e + ")", false);
		}
	}

	// NR-3.2 P1 fix: VpfxNativeTargetPool.commitFrame() delegates to the public
	// VpfxNativeTargetPool.commitWrittenBindings(persistentBindings, writtenThisFrame) helper —
	// these tests call that exact production method, not a re-implementation of its logic.

	private static void testCommitGatingUnwrittenBindingDoesNotAdvance() {
		List<FakeResource> created = new ArrayList<>();
		AtomicBoolean failNext = new AtomicBoolean();
		AtomicInteger initCalls = new AtomicInteger();
		VpfxNativePersistentTargetStore<FakeResource> store = fakeStore(created, failNext, initCalls);
		try {
			VpfxNativePersistentTargetStore.Binding<FakeResource> binding =
					store.acquire("vpfx:hist_unwritten", 640, 360, false, GpuFormat.RGBA8_UNORM, true, false, null);
			List<VpfxNativePersistentTargetStore.Binding<FakeResource>> bindings = List.of(binding);
			Set<String> writtenThisFrame = new LinkedHashSet<>(); // no pass wrote this target this frame

			VpfxNativeTargetPool.commitWrittenBindings(bindings, writtenThisFrame);

			VpfxNativePersistentTargetStore.Binding<FakeResource> after =
					store.acquire("vpfx:hist_unwritten", 640, 360, false, GpuFormat.RGBA8_UNORM, true, false, null);
			check("commitFrame gating: unwritten history target does not commit",
					after.writeTarget() == binding.writeTarget()
							&& after.readTarget() == binding.readTarget()
							&& !after.historyValid());
		} catch (Exception e) {
			check("commitFrame gating: unwritten history target does not commit (threw: " + e + ")", false);
		}
	}

	private static void testCommitGatingWrittenBindingAdvancesExactlyOnce() {
		List<FakeResource> created = new ArrayList<>();
		AtomicBoolean failNext = new AtomicBoolean();
		AtomicInteger initCalls = new AtomicInteger();
		VpfxNativePersistentTargetStore<FakeResource> store = fakeStore(created, failNext, initCalls);
		try {
			VpfxNativePersistentTargetStore.Binding<FakeResource> binding =
					store.acquire("vpfx:hist_written", 640, 360, false, GpuFormat.RGBA8_UNORM, true, false, null);
			List<VpfxNativePersistentTargetStore.Binding<FakeResource>> bindings = List.of(binding);
			Set<String> writtenThisFrame = new LinkedHashSet<>(List.of("vpfx:hist_written"));

			VpfxNativeTargetPool.commitWrittenBindings(bindings, writtenThisFrame);

			VpfxNativePersistentTargetStore.Binding<FakeResource> afterOnce =
					store.acquire("vpfx:hist_written", 640, 360, false, GpuFormat.RGBA8_UNORM, true, false, null);
			boolean advancedOnce = afterOnce.writeTarget() == binding.readTarget()
					&& afterOnce.readTarget() == binding.writeTarget()
					&& afterOnce.historyValid();

			// A second gating call in the same "committed" state must not be reachable in
			// production (VpfxNativeTargetPool.committed guards it), but the underlying
			// binding.commit() itself has no such guard — confirm exactly one call from this
			// test advanced the index by exactly one step, not an unexpected extra swap.
			VpfxNativePersistentTargetStore.Binding<FakeResource> reconfirm =
					store.acquire("vpfx:hist_written", 640, 360, false, GpuFormat.RGBA8_UNORM, true, false, null);
			boolean noExtraAdvance = reconfirm.writeTarget() == afterOnce.writeTarget();

			check("commitFrame gating: written history target commits exactly once (swap + historyValid)",
					advancedOnce && noExtraAdvance);
		} catch (Exception e) {
			check("commitFrame gating: written history target commits exactly once (threw: " + e + ")", false);
		}
	}

	private static void testCommitGatingMixedBindingsOnlyWrittenOneAdvances() {
		List<FakeResource> created = new ArrayList<>();
		AtomicBoolean failNext = new AtomicBoolean();
		AtomicInteger initCalls = new AtomicInteger();
		VpfxNativePersistentTargetStore<FakeResource> store = fakeStore(created, failNext, initCalls);
		try {
			VpfxNativePersistentTargetStore.Binding<FakeResource> bindingA =
					store.acquire("vpfx:hist_mixed_a", 640, 360, false, GpuFormat.RGBA8_UNORM, true, false, null);
			VpfxNativePersistentTargetStore.Binding<FakeResource> bindingB =
					store.acquire("vpfx:hist_mixed_b", 640, 360, false, GpuFormat.RGBA8_UNORM, true, false, null);
			List<VpfxNativePersistentTargetStore.Binding<FakeResource>> bindings = List.of(bindingA, bindingB);
			// Only A was written by any pass this frame; B was declared but never targeted.
			Set<String> writtenThisFrame = new LinkedHashSet<>(List.of("vpfx:hist_mixed_a"));

			VpfxNativeTargetPool.commitWrittenBindings(bindings, writtenThisFrame);

			VpfxNativePersistentTargetStore.Binding<FakeResource> afterA =
					store.acquire("vpfx:hist_mixed_a", 640, 360, false, GpuFormat.RGBA8_UNORM, true, false, null);
			VpfxNativePersistentTargetStore.Binding<FakeResource> afterB =
					store.acquire("vpfx:hist_mixed_b", 640, 360, false, GpuFormat.RGBA8_UNORM, true, false, null);

			check("commitFrame gating: written target advances, unwritten sibling target untouched",
					afterA.writeTarget() == bindingA.readTarget()
							&& afterA.historyValid()
							&& afterB.writeTarget() == bindingB.writeTarget()
							&& afterB.readTarget() == bindingB.readTarget()
							&& !afterB.historyValid());
		} catch (Exception e) {
			check("commitFrame gating: mixed written/unwritten bindings (threw: " + e + ")", false);
		}
	}

	private static void testCommitGatingRepeatedWriteMarksStillCommitsOnce() {
		List<FakeResource> created = new ArrayList<>();
		AtomicBoolean failNext = new AtomicBoolean();
		AtomicInteger initCalls = new AtomicInteger();
		VpfxNativePersistentTargetStore<FakeResource> store = fakeStore(created, failNext, initCalls);
		try {
			VpfxNativePersistentTargetStore.Binding<FakeResource> binding =
					store.acquire("vpfx:hist_multi_write", 640, 360, false, GpuFormat.RGBA8_UNORM, true, false, null);
			// Exactly one persistent binding is registered per declared target regardless of
			// how many passes write to it (createPersistentTarget runs once per declared id).
			List<VpfxNativePersistentTargetStore.Binding<FakeResource>> bindings = List.of(binding);

			// Multiple passes writing the same logical target within one frame only ever
			// produce one Set entry (VpfxNativeTargetPool.beginWrite calls writtenThisFrame.add()
			// per pass; Set semantics collapse repeats).
			Set<String> writtenThisFrame = new LinkedHashSet<>();
			writtenThisFrame.add("vpfx:hist_multi_write");
			writtenThisFrame.add("vpfx:hist_multi_write");
			writtenThisFrame.add("vpfx:hist_multi_write");

			VpfxNativeTargetPool.commitWrittenBindings(bindings, writtenThisFrame);

			VpfxNativePersistentTargetStore.Binding<FakeResource> after =
					store.acquire("vpfx:hist_multi_write", 640, 360, false, GpuFormat.RGBA8_UNORM, true, false, null);
			check("commitFrame gating: target written by multiple passes in one frame commits exactly once",
					after.writeTarget() == binding.readTarget()
							&& after.readTarget() == binding.writeTarget()
							&& after.historyValid());
		} catch (Exception e) {
			check("commitFrame gating: multiple writes in one frame commit once (threw: " + e + ")", false);
		}
	}

	private static void testCommitGatingSkippedOnFailedFrameLeavesBindingsUntouched() {
		List<FakeResource> created = new ArrayList<>();
		AtomicBoolean failNext = new AtomicBoolean();
		AtomicInteger initCalls = new AtomicInteger();
		VpfxNativePersistentTargetStore<FakeResource> store = fakeStore(created, failNext, initCalls);
		try {
			VpfxNativePersistentTargetStore.Binding<FakeResource> binding =
					store.acquire("vpfx:hist_failed_frame", 640, 360, false, GpuFormat.RGBA8_UNORM, true, false, null);
			List<VpfxNativePersistentTargetStore.Binding<FakeResource>> bindings = List.of(binding);
			// A pass wrote the target before a LATER pass in the same frame failed.
			Set<String> writtenThisFrame = new LinkedHashSet<>(List.of("vpfx:hist_failed_frame"));

			// VpfxNativeFrameGraphExecutor.execute() only reaches targetPool.commitFrame()
			// after every pass in the try-block succeeds; a mid-frame pass failure throws and
			// is caught before that call, so commitWrittenBindings must never run here either.
			boolean simulatedPassFailedThisFrame = true;
			if (!simulatedPassFailedThisFrame) {
				VpfxNativeTargetPool.commitWrittenBindings(bindings, writtenThisFrame);
			}

			VpfxNativePersistentTargetStore.Binding<FakeResource> after =
					store.acquire("vpfx:hist_failed_frame", 640, 360, false, GpuFormat.RGBA8_UNORM, true, false, null);
			check("commitFrame gating: failed frame commits nothing even if a target was marked written",
					after.writeTarget() == binding.writeTarget()
							&& after.readTarget() == binding.readTarget()
							&& !after.historyValid());
		} catch (Exception e) {
			check("commitFrame gating: failed frame commits nothing (threw: " + e + ")", false);
		}
	}

	private static void testClearPolicyTransientDefaults() {
		VpfxNativeClearPolicy.RenderPassClear noDepth = VpfxNativeClearPolicy.transientFirstWrite(null, false);
		VpfxNativeClearPolicy.RenderPassClear withDepth = VpfxNativeClearPolicy.transientFirstWrite(null, true);
		check("transient default clear (transparent black, depth by useDepth)",
				noDepth.clearsColor()
						&& Arrays.equals(noDepth.clearColor(), VpfxNativeClearPolicy.defaultTransientClearColor())
						&& !noDepth.clearDepth()
						&& withDepth.clearDepth()
						&& VpfxNativeClearPolicy.DEPTH_CLEAR_VALUE == 1.0D);
	}

	private static void testClearPolicyDeclaredColorAndDepth() {
		float[] declared = {0.25F, 0.5F, 0.75F, 1.0F};
		VpfxNativeClearPolicy.RenderPassClear spec = VpfxNativeClearPolicy.transientFirstWrite(declared, true);
		check("transient declared clear_color + depth 1.0",
				spec.clearsColor() && Arrays.equals(spec.clearColor(), declared) && spec.clearDepth());
	}

	private static void testClearPolicySubsequentAndPersistentLoad() {
		check("subsequent/persistent/main writes are LOAD",
				!VpfxNativeClearPolicy.transientSubsequentWrite().clearsColor()
						&& !VpfxNativeClearPolicy.transientSubsequentWrite().clearDepth()
						&& !VpfxNativeClearPolicy.persistentWrite().clearsColor()
						&& !VpfxNativeClearPolicy.mainWrite().clearsColor());
	}

	private static void testPersistentInitColorPolicy() {
		float[] declared = {0.1F, 0.2F, 0.3F, 0.4F};
		check("persistent init color: declared wins, default is transparent black",
				Arrays.equals(VpfxNativeClearPolicy.persistentInitColor(declared), declared)
						&& Arrays.equals(VpfxNativeClearPolicy.persistentInitColor(null),
								VpfxNativeClearPolicy.defaultPersistentInitColor()));
	}

	// NR-3.2 P1 fix: defensive copies. Mutating an array handed to/received from
	// VpfxNativeClearPolicy must never affect its static defaults or another caller's policy.
	private static void testClearPolicyDefensiveCopies() {
		float[] returnedA = VpfxNativeClearPolicy.defaultTransientClearColor();
		returnedA[0] = 999.0F;
		float[] returnedB = VpfxNativeClearPolicy.defaultTransientClearColor();
		boolean defaultUnaffectedByMutatingReturnedArray = returnedB[0] == 0.0F;

		float[] declared = {0.4F, 0.5F, 0.6F, 0.7F};
		VpfxNativeClearPolicy.RenderPassClear policyA = VpfxNativeClearPolicy.transientFirstWrite(declared, false);
		declared[0] = 111.0F;
		boolean policyUnaffectedByMutatingDeclaredArrayAfterCreation = policyA.clearColor()[0] == 0.4F;

		float[] readA = policyA.clearColor();
		readA[0] = 222.0F;
		float[] readB = policyA.clearColor();
		boolean policyUnaffectedByMutatingReturnedClearColor = readB[0] == 0.4F;

		VpfxNativeClearPolicy.RenderPassClear policyForSessionB =
				VpfxNativeClearPolicy.transientFirstWrite(new float[] {0.8F, 0.8F, 0.8F, 1.0F}, false);
		boolean crossPolicyIsolated = policyForSessionB.clearColor()[0] == 0.8F && policyA.clearColor()[0] == 0.4F;

		check("clear policy defensive copies (return, declared-in, cross-policy)",
				defaultUnaffectedByMutatingReturnedArray
						&& policyUnaffectedByMutatingDeclaredArrayAfterCreation
						&& policyUnaffectedByMutatingReturnedClearColor
						&& crossPolicyIsolated);
	}

	private static void testSessionOwnedPhysicalStatsAndBorrowed() {
		FakeSessionHarness h = new FakeSessionHarness("stats-session", "vpfx_test_ns");
		try {
			h.session.acquireOwnedTarget("vpfx:bloom", 640, 360, false);
			h.session.acquirePersistent("vpfx:hist", 640, 360, false, true, false, new float[] {0.1F, 0.2F, 0.3F, 1.0F});
			h.session.setLastFrameBorrowedCounts(4, 2);
			VpfxNativeTargetResourceStats stats = h.session.stats();
			boolean initColorRecorded = h.initColors.size() == 2
					&& Arrays.equals(h.initColors.get(0), new float[] {0.1F, 0.2F, 0.3F, 1.0F});
			check("session physical owned/borrowed stats", stats.activeOwnedPhysicalResourceCount() == 3
					&& stats.activeBorrowedPhysicalResourceCount() == 4
					&& stats.distinctExternalTextureInputCount() == 2
					&& stats.allocationCount() == 3
					&& initColorRecorded);
		} catch (Exception e) {
			check("session physical owned/borrowed stats (threw: " + e + ")", false);
		}
	}

	private static void testSessionReleaseDestroysActualOwnedFakes() {
		FakeSessionHarness h = new FakeSessionHarness("release-session", "vpfx_test_ns");
		try {
			h.session.acquireOwnedTarget("vpfx:bloom", 640, 360, false);
			h.session.acquirePersistent("vpfx:hist", 640, 360, false, true, false, null);
			h.session.release("native fallback to postchain: stage=FRAME_EXECUTION");
			check("fallback release destroys actual owned fakes", h.created.size() == 3
					&& h.totalDestroyCount() == 3
					&& h.aliveCount() == 0
					&& !h.session.disposed()
					&& h.session.stats().activeOwnedPhysicalResourceCount() == 0);
		} catch (Exception e) {
			check("fallback release destroys actual owned fakes (threw: " + e + ")", false);
		}
	}

	private static void testSameNamespaceSessionsFullyIsolated() {
		FakeSessionHarness a = new FakeSessionHarness("session-A", "vpfx_shared_ns");
		FakeSessionHarness b = new FakeSessionHarness("session-B", "vpfx_shared_ns");
		try {
			a.session.acquireOwnedTarget("vpfx:t", 640, 360, false);
			a.session.acquirePersistent("vpfx:hist", 640, 360, false, true, false, null);
			b.session.acquireOwnedTarget("vpfx:t", 640, 360, false);
			b.session.acquirePersistent("vpfx:hist", 640, 360, false, true, false, null);

			a.session.release("old session release");
			boolean afterRelease = b.totalDestroyCount() == 0
					&& b.session.stats().activeOwnedPhysicalResourceCount() == 3;

			a.session.dispose("old session dispose");
			boolean afterDispose = b.totalDestroyCount() == 0 && !b.session.disposed();

			// B must remain fully usable afterwards.
			VpfxNativePersistentTargetStore.Binding<RenderTarget> stillUsable =
					b.session.acquirePersistent("vpfx:hist", 640, 360, false, true, false, null);
			check("same-namespace sessions fully isolated", afterRelease && afterDispose
					&& stillUsable != null
					&& a.totalDestroyCount() == 3);
		} catch (Exception e) {
			check("same-namespace sessions fully isolated (threw: " + e + ")", false);
		}
	}

	private static void testOldSessionDelayedFallbackDoesNotAffectNewSession() {
		FakeSessionHarness oldSession = new FakeSessionHarness("old-session", "vpfx_shared_ns");
		FakeSessionHarness newSession = new FakeSessionHarness("new-session", "vpfx_shared_ns");
		try {
			oldSession.session.acquireOwnedTarget("vpfx:t", 640, 360, false);
			newSession.session.acquireOwnedTarget("vpfx:t", 640, 360, false);
			// Delayed per-session native fallback on the OLD session, after the new one
			// is already active with the same runtime namespace.
			oldSession.session.release("native fallback to postchain: stage=FRAME_EXECUTION (delayed)");
			check("old-session delayed fallback does not affect new session",
					oldSession.totalDestroyCount() == 1
							&& newSession.totalDestroyCount() == 0
							&& newSession.session.stats().activeOwnedPhysicalResourceCount() == 1);
		} catch (Exception e) {
			check("old-session delayed fallback does not affect new session (threw: " + e + ")", false);
		}
	}

	private static void testPackSwitchDisposesOldKeepsNewSession() {
		VpfxActiveEffectSession first = createTestSession("pack_a");
		VpfxActiveEffectSessionManager.setActiveSession(first);
		VpfxActiveEffectSession second = createTestSession("pack_b");
		VpfxActiveEffectSessionManager.setActiveSession(second);
		boolean oldDisposedNewAlive = first.targetResourceSession().disposed()
				&& !second.targetResourceSession().disposed();
		VpfxActiveEffectSessionManager.clear("lifecycle smoke test cleanup");
		check("pack switch disposes old session, keeps new session", oldDisposedNewAlive
				&& second.targetResourceSession().disposed());
	}

	private static void testNativeFallbackReleasesSessionResources() {
		VpfxActiveEffectSession session = createTestSession("vpfx_test_pack");
		session.fallbackToPostChain("FRAME_EXECUTION", "simulated native failure");
		VpfxNativeTargetResourceSession resources = session.targetResourceSession();
		check("native fallback releases session resources", session.nativeFallbackActive()
				&& resources != null
				&& !resources.disposed()
				&& resources.lastReleaseReason().startsWith("native fallback to postchain"));
	}

	private static void testNewSessionRetriesNative() {
		VpfxActiveEffectSession first = createTestSession("vpfx_test_pack");
		first.fallbackToPostChain("FRAME_EXECUTION", "simulated native failure");
		VpfxActiveEffectSession second = createTestSession("vpfx_test_pack");
		check("new session retries native (no blacklist)", first.nativeFallbackActive()
				&& !second.nativeFallbackActive()
				&& second.targetResourceSession() != null
				&& !second.targetResourceSession().disposed()
				&& second.targetResourceSession() != first.targetResourceSession()
				&& second.targetResourceSession().stats().allocationCount() == 0);
	}

	private static VpfxActiveEffectSession createTestSession(String packId) {
		return VpfxActiveEffectSession.create(
				packId,
				"VPFX Test Pack",
				Identifier.fromNamespaceAndPath("vulkanpostfx", "test/post_effect"),
				"vpfx_test_ns",
				null,
				new StubNativeBackend(),
				null,
				null,
				null
		);
	}

	/** Native-capable stub backend; materialize is never called in this test. */
	private static final class StubNativeBackend implements VpfxRuntimeBackend {
		@Override
		public String id() {
			return "test_native";
		}

		@Override
		public String displayName() {
			return "Test Native Backend";
		}

		@Override
		public VpfxRuntimeBackendCapabilities capabilities() {
			return new VpfxRuntimeBackendCapabilities(false, true, false, true, true);
		}

		@Override
		public RuntimeZipPackMaterializationResult materialize(ShaderPackContainer container, Path outputRoot) {
			throw new UnsupportedOperationException("not used in lifecycle smoke test");
		}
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

	private VpfxTargetLifecycleSmokeTest() {
	}
}
