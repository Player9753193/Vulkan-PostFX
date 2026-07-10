package com.ionhex975.vulkanpostfx.test;

import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.VpfxNativePipelineKey;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.VpfxNativeUserPipelineCache;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.VpfxPassType;
import com.mojang.blaze3d.pipeline.RenderPipeline;

import java.util.ArrayList;
import java.util.List;

/**
 * NR-3.4 pipeline cache invalidation regression test.
 *
 * Exercises the PRODUCTION {@link VpfxNativeUserPipelineCache} static cache directly (no
 * re-implementation of its admission/invalidation logic). {@code VpfxNativeFrameGraphPipelineCache}
 * has the identical two-cache (success/failure) shape and the identical
 * {@code clear()}/{@code clearFailures()} contract, but its {@code getOrCreate} needs a real
 * Minecraft resource manager and GPU device to actually compile a RenderPipeline, so it is
 * not driven end-to-end here; this test instead pins down the cache-admission contract that
 * both caches share and that {@code VpfxHotReloadManager}/{@code ActivePostEffectBridge}
 * rely on (only {@code clearFailures()} on an ordinary activation, full {@code clear()} only
 * when Minecraft's resource reload actually completes or on client shutdown).
 *
 * {@code RenderPipeline} values are never dereferenced by this cache (a plain Map put/get),
 * so {@code null} stands in for "a successfully created pipeline" in these tests.
 *
 * Run with: ./gradlew validatePipelineCacheInvalidation
 */
public final class VpfxPipelineCacheInvalidationSmokeTest {

	private static int passed;
	private static int failed;
	private static final List<String> failures = new ArrayList<>();

	public static void main(String[] args) {
		System.out.println("=== VPFX Pipeline Cache Invalidation Smoke Test (NR-3.4) ===");
		System.out.println();

		testFailureClearedOnNewActivationSuccessKept();
		testSuccessKeptAcrossActivationsWithoutShaderChange();
		testDifferentShaderHashInvalidatesOnlyThatKey();
		testPackAFailureDoesNotAffectPackB();
		testRetryAfterClearFailuresCreatesSuccess();
		testFullClearRemovesBothSuccessAndFailure();

		// cleanup so no state leaks out of this JVM run
		VpfxNativeUserPipelineCache.clear();

		System.out.println();
		System.out.println("=== Results: " + passed + " passed, " + failed + " failed ===");
		for (String failure : failures) {
			System.out.println("FAILED: " + failure);
		}
		if (failed > 0) {
			System.exit(1);
		}
	}

	private static VpfxNativePipelineKey key(String packId, String vsHash, String fsHash) {
		return new VpfxNativePipelineKey(
				packId, "final_composite", VpfxPassType.FULLSCREEN,
				"vpfxzip_test:composite/final", "vpfxzip_test:composite/final",
				"RGBA8_UNORM", vsHash, fsHash, "In"
		);
	}

	// Requirement 1: a new activation only clears FAILURE decisions; a successful pipeline
	// stays cached (must not be forced to recompile just because a new activation started).
	private static void testFailureClearedOnNewActivationSuccessKept() {
		VpfxNativePipelineKey successKey = key("pack_a", "v1", "f1");
		VpfxNativePipelineKey failureKey = key("pack_a", "bad_vs", "bad_fs");
		VpfxNativeUserPipelineCache.putSuccess(successKey, (RenderPipeline) null);
		VpfxNativeUserPipelineCache.putFailure(failureKey, "simulated compile failure");

		VpfxNativeUserPipelineCache.clearFailures(); // what beginNewActivation() calls

		check("new activation: failure cleared, success kept",
				VpfxNativeUserPipelineCache.isSuccessCached(successKey)
						&& !VpfxNativeUserPipelineCache.isFailedCached(failureKey));
	}

	// Requirement: re-selecting a pack whose shader content hasn't changed must reuse the
	// already-compiled pipeline rather than recompiling on every activation.
	private static void testSuccessKeptAcrossActivationsWithoutShaderChange() {
		VpfxNativePipelineKey stableKey = key("pack_stable", "v1", "f1");
		VpfxNativeUserPipelineCache.putSuccess(stableKey, (RenderPipeline) null);

		// Two more activations happen (pack reselected twice); neither is a real Minecraft
		// resource reload, so only clearFailures() runs, exactly like beginNewActivation().
		VpfxNativeUserPipelineCache.clearFailures();
		VpfxNativeUserPipelineCache.clearFailures();

		check("pipeline cache: success survives repeated activations with no shader change",
				VpfxNativeUserPipelineCache.isSuccessCached(stableKey));
	}

	// Requirement 2: a shader hash/generation change must invalidate only the affected key,
	// not every other cached pipeline.
	private static void testDifferentShaderHashInvalidatesOnlyThatKey() {
		VpfxNativePipelineKey v1 = key("pack_gen", "v1", "f1");
		VpfxNativePipelineKey v2 = key("pack_gen", "v2", "f2");
		VpfxNativePipelineKey unrelated = key("pack_other", "vX", "fX");
		VpfxNativeUserPipelineCache.putSuccess(v1, (RenderPipeline) null);
		VpfxNativeUserPipelineCache.putSuccess(unrelated, (RenderPipeline) null);

		// v2 (different shader hash) was never cached; looking it up must not find v1's entry,
		// and admitting v2 must not evict v1 or the unrelated key from the map.
		boolean v2AbsentBeforeCreate = !VpfxNativeUserPipelineCache.hasAnyEntry(v2);
		VpfxNativeUserPipelineCache.putSuccess(v2, (RenderPipeline) null);

		check("shader hash change: only the changed key is affected, others untouched",
				v2AbsentBeforeCreate
						&& VpfxNativeUserPipelineCache.isSuccessCached(v1)
						&& VpfxNativeUserPipelineCache.isSuccessCached(v2)
						&& VpfxNativeUserPipelineCache.isSuccessCached(unrelated));
	}

	// Requirement: pack A's failure must never affect pack B's cache entry.
	private static void testPackAFailureDoesNotAffectPackB() {
		VpfxNativePipelineKey packA = key("pack_a_fail", "v1", "f1");
		VpfxNativePipelineKey packB = key("pack_b_ok", "v1", "f1");
		VpfxNativeUserPipelineCache.putFailure(packA, "simulated pack A failure");
		VpfxNativeUserPipelineCache.putSuccess(packB, (RenderPipeline) null);

		check("pack A failure does not affect pack B",
				VpfxNativeUserPipelineCache.isFailedCached(packA)
						&& !VpfxNativeUserPipelineCache.isFailedCached(packB)
						&& VpfxNativeUserPipelineCache.isSuccessCached(packB));
	}

	// Requirement 4: one pipeline failure must never permanently lock a pack — a later
	// activation (clearFailures()) must be able to create and cache a success for that
	// exact same key.
	private static void testRetryAfterClearFailuresCreatesSuccess() {
		VpfxNativePipelineKey retryKey = key("pack_retry", "v1", "f1");
		VpfxNativeUserPipelineCache.putFailure(retryKey, "simulated transient failure");
		check("retry key is failed before clearFailures", VpfxNativeUserPipelineCache.isFailedCached(retryKey));

		VpfxNativeUserPipelineCache.clearFailures();
		VpfxNativeUserPipelineCache.putSuccess(retryKey, (RenderPipeline) null);

		check("retry after new activation: same key can become a cached success",
				VpfxNativeUserPipelineCache.isSuccessCached(retryKey)
						&& !VpfxNativeUserPipelineCache.isFailedCached(retryKey));
	}

	// Requirement 3: client shutdown / an actual Minecraft resource reload releases
	// everything unconditionally — this is the one point a full clear() is correct.
	private static void testFullClearRemovesBothSuccessAndFailure() {
		VpfxNativePipelineKey successKey = key("pack_shutdown", "v1", "f1");
		VpfxNativePipelineKey failureKey = key("pack_shutdown", "bad", "bad");
		VpfxNativeUserPipelineCache.putSuccess(successKey, (RenderPipeline) null);
		VpfxNativeUserPipelineCache.putFailure(failureKey, "simulated failure");

		VpfxNativeUserPipelineCache.clear();

		check("full clear (shutdown / real resource reload) removes success and failure",
				!VpfxNativeUserPipelineCache.isSuccessCached(successKey)
						&& !VpfxNativeUserPipelineCache.isFailedCached(failureKey)
						&& VpfxNativeUserPipelineCache.successCount() == 0
						&& VpfxNativeUserPipelineCache.failureCount() == 0);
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

	private VpfxPipelineCacheInvalidationSmokeTest() {
	}
}
