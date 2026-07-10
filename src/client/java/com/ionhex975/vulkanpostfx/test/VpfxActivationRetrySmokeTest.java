package com.ionhex975.vulkanpostfx.test;

import com.ionhex975.vulkanpostfx.client.pack.vpfx.VpfxNativePackDefinition;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.VpfxNativeZipPackLoader;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.VpfxPackLoadResult;
import com.ionhex975.vulkanpostfx.client.runtime.ActivePostEffectBridge;
import com.ionhex975.vulkanpostfx.client.runtime.VpfxActiveEffectSession;
import com.ionhex975.vulkanpostfx.client.runtime.VpfxActiveEffectSessionManager;
import com.ionhex975.vulkanpostfx.client.runtime.VpfxFrameExecutionResult;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.VpfxBackendSelectionResult;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.VpfxNativeRuntimeSupport;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.VpfxRuntimeIdentity;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.VpfxRuntimeIdentityValidator;
import com.ionhex975.vulkanpostfx.client.state.PostFxRuntimeState;
import net.minecraft.resources.Identifier;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * NR-3.3 activation/backend retry regression test.
 *
 * Exercises the PRODUCTION pieces of the re-selection chain — real fixture packs loaded
 * through VpfxNativeZipPackLoader, the real VpfxNativeRuntimeSupport.selectBackendResult
 * selector, real VpfxActiveEffectSession creation wired exactly like ActivePostEffectBridge,
 * the real per-frame entry executeNativeBeforePostChain, and the real activation-start
 * cleanup ActivePostEffectBridge.beginNewActivation — with no duplicated pseudo-logic.
 *
 * Headless boundary (documented, not hidden): zip materialization and the GPU draw itself
 * need a running client, so activation-1 "native failure" is produced by driving the real
 * executeNativeBeforePostChain off the render thread, which takes the production failure
 * path (session fallback + PostFxRuntimeState mirror write) exactly like an in-game frame
 * failure. Run with: ./gradlew validateActivationRetry
 */
public final class VpfxActivationRetrySmokeTest {

	private static final String TEST_PACKS_PATH = "src/test/resources/vpfx_test_packs";
	private static final Path TEMP_DIR = Paths.get("build/tmp/vpfx_activation_retry_test");
	// Same stable external id across activations — deliberately mirrors the production
	// stable runtime namespace, which is exactly the hard case for retry semantics.
	private static final Identifier EXTERNAL_ID =
			Identifier.fromNamespaceAndPath("vpfxzip_active", "post_effect/main");
	private static final String RUNTIME_NAMESPACE = "vpfxzip_active";

	private static int passed;
	private static int failed;
	private static final List<String> failures = new ArrayList<>();

	private record Activation(VpfxBackendSelectionResult selection, VpfxActiveEffectSession session) {
	}

	public static void main(String[] args) {
		System.out.println("=== VPFX Activation Retry Regression Test (NR-3.3) ===");
		System.out.println();

		VpfxNativePackDefinition packA = loadFixture("positive_minimal");
		VpfxNativePackDefinition packB = loadFixture("positive_showcase");
		if (packA == null || packB == null) {
			System.err.println("fixture packs could not be loaded; aborting");
			System.exit(1);
		}

		testFirstActivationFailureIsSessionScoped(packA);
		testReselectSamePackRetriesNative(packA);
		testAThenBThenARetriesNative(packA, packB);
		testSelectorIgnoresDirtyMirror(packA);
		testSuccessfulRetryGateIsOpen(packA);
		testSharedParsedPackStillRecomputesDecision(packA);
		testDirtyMirrorDoesNotBlockNewSessionNativeAttempt(packA);

		// NR-3.4 runtime identity validation
		testIdentityValidatorAllowsFullMatch(packA);
		testIdentityValidatorCatchesPackIdMismatch(packA);
		testIdentityValidatorCatchesNamespaceMismatch(packA);
		testIdentityValidatorCatchesExternalPostEffectIdMismatch(packA);
		testIdentityValidatorCatchesRuntimeGraphMismatch(packA, packB);
		testIdentityValidatorCatchesStaleSessionGeneration(packA);

		// cleanup so no state leaks out of this JVM run
		ActivePostEffectBridge.beginNewActivation("activation retry test cleanup");
		PostFxRuntimeState.clearActiveExternalPostEffectId();

		System.out.println();
		System.out.println("=== Results: " + passed + " passed, " + failed + " failed ===");
		for (String failure : failures) {
			System.out.println("FAILED: " + failure);
		}
		if (failed > 0) {
			System.exit(1);
		}
	}

	/**
	 * Creates an activation exactly like ActivePostEffectBridge.refreshFromActivePack:
	 * production selector on the real manifest/RuntimeGraph, session wired from the
	 * selection result, session installed as the active session.
	 */
	private static Activation activate(VpfxNativePackDefinition def) {
		VpfxBackendSelectionResult selection = def.hasRuntimeGraph()
				? VpfxNativeRuntimeSupport.selectBackendResult(def.getManifest(), def.getRuntimeGraph())
				: VpfxNativeRuntimeSupport.selectBackendResult(def.getManifest(), def.getGraph());
		VpfxActiveEffectSession session = VpfxActiveEffectSession.create(
				def.getManifest().getPackId(),
				def.getManifest().getName(),
				EXTERNAL_ID,
				RUNTIME_NAMESPACE,
				def.hasRuntimeGraph() ? def.getRuntimeGraph() : null,
				selection.backend(),
				selection,
				selection.fallbackUsed() ? selection.fallbackStage() : null,
				selection.fallbackUsed() ? selection.fallbackReason() : null
		);
		VpfxActiveEffectSessionManager.setActiveSession(session);
		return new Activation(selection, session);
	}

	/** Drives the production per-frame native entry; headless => production failure path. */
	private static VpfxFrameExecutionResult driveNativeFrame(VpfxActiveEffectSession session) {
		return session.executeNativeBeforePostChain(null, EXTERNAL_ID);
	}

	// 1. First activation: native attempted once, failure is session-scoped, no per-frame retry.
	private static void testFirstActivationFailureIsSessionScoped(VpfxNativePackDefinition packA) {
		ActivePostEffectBridge.beginNewActivation("test:first-activation");
		Activation a1 = activate(packA);

		boolean selectedNative = a1.selection().nativeAttempted() && !a1.selection().fallbackUsed();
		boolean gateOpen = a1.session().shouldAttemptNative(EXTERNAL_ID);

		driveNativeFrame(a1.session());
		boolean failedIntoPostChain = a1.session().nativeFallbackActive()
				&& a1.session().nativeAttemptCount() == 1
				&& PostFxRuntimeState.isNativeRuntimeFallbackActive();

		driveNativeFrame(a1.session());
		boolean noPerFrameRetry = a1.session().nativeAttemptCount() == 1
				&& !a1.session().shouldAttemptNative(EXTERNAL_ID);

		check("first activation: native tried once, session fallback, no per-frame retry",
				selectedNative && gateOpen && failedIntoPostChain && noPerFrameRetry);
	}

	// 2. Re-selecting the same pack creates a new activation that retries native.
	private static void testReselectSamePackRetriesNative(VpfxNativePackDefinition packA) {
		ActivePostEffectBridge.beginNewActivation("test:pre-activation-1");
		Activation a1 = activate(packA);
		driveNativeFrame(a1.session());
		long generation1 = a1.session().activationGeneration();

		// Production activation-start cleanup (same method refreshFromActivePack uses).
		ActivePostEffectBridge.beginNewActivation("test:reselect-same-pack");
		boolean mirrorCleared = !PostFxRuntimeState.isNativeRuntimeFallbackActive()
				&& !VpfxActiveEffectSessionManager.getActiveSession().active();

		Activation a2 = activate(packA);
		boolean freshDecision = a2.selection().nativeAttempted() && !a2.selection().fallbackUsed();
		boolean newGeneration = a2.session().activationGeneration() > generation1;
		boolean samePackId = a2.session().packId().equals(a1.session().packId());
		boolean fallbackNotInherited = !a2.session().nativeFallbackActive();
		boolean retryGateOpen = a2.session().shouldAttemptNative(EXTERNAL_ID);

		driveNativeFrame(a2.session());
		boolean retried = a2.session().nativeAttemptCount() == 1;

		check("re-select same pack: new generation retries native (no inherited PostChain decision)",
				mirrorCleared && freshDecision && newGeneration && samePackId
						&& fallbackNotInherited && retryGateOpen && retried);
	}

	// 3. A (fail) -> B -> A: A's second activation retries native.
	private static void testAThenBThenARetriesNative(VpfxNativePackDefinition packA, VpfxNativePackDefinition packB) {
		ActivePostEffectBridge.beginNewActivation("test:a1");
		Activation a1 = activate(packA);
		driveNativeFrame(a1.session());

		ActivePostEffectBridge.beginNewActivation("test:switch-to-b");
		Activation b = activate(packB);

		ActivePostEffectBridge.beginNewActivation("test:back-to-a");
		Activation a2 = activate(packA);
		boolean retryGateOpen = a2.session().shouldAttemptNative(EXTERNAL_ID);
		driveNativeFrame(a2.session());

		check("A→B→A: returning to A retries native",
				a1.session().nativeFallbackActive()
						&& b.session().activationGeneration() > a1.session().activationGeneration()
						&& a2.session().activationGeneration() > b.session().activationGeneration()
						&& retryGateOpen
						&& a2.session().nativeAttemptCount() == 1);
	}

	// 5. The backend selector never reads the PostFxRuntimeState mirror.
	private static void testSelectorIgnoresDirtyMirror(VpfxNativePackDefinition packA) {
		ActivePostEffectBridge.beginNewActivation("test:pre-dirty-mirror");
		// Dirty mirror exactly as a production frame failure writes it.
		PostFxRuntimeState.fallbackActiveRuntimeBackendToPostChain(
				EXTERNAL_ID, "FRAME_EXECUTION", "stale mirror from a previous activation");

		VpfxBackendSelectionResult selection = packA.hasRuntimeGraph()
				? VpfxNativeRuntimeSupport.selectBackendResult(packA.getManifest(), packA.getRuntimeGraph())
				: VpfxNativeRuntimeSupport.selectBackendResult(packA.getManifest(), packA.getGraph());

		check("backend selector ignores dirty PostFxRuntimeState mirror",
				selection.nativeAttempted() && !selection.fallbackUsed());

		ActivePostEffectBridge.beginNewActivation("test:post-dirty-mirror");
	}

	// 6. After a failed activation, the next activation's native gate is fully open
	// (would use native if the GPU frame succeeds; real GPU success needs runClient).
	private static void testSuccessfulRetryGateIsOpen(VpfxNativePackDefinition packA) {
		ActivePostEffectBridge.beginNewActivation("test:success-retry-1");
		Activation a1 = activate(packA);
		driveNativeFrame(a1.session());

		ActivePostEffectBridge.beginNewActivation("test:success-retry-2");
		Activation a2 = activate(packA);

		boolean backendIsNative = a2.session().activeBackend() != null
				&& a2.session().activeBackend().capabilities() != null
				&& a2.session().activeBackend().capabilities().nativeRuntime();

		check("retry activation is fully unlocked for native before any new failure",
				backendIsNative
						&& VpfxNativeRuntimeSupport.isExecutionAllowedForSession(a2.session())
						&& a2.session().shouldAttemptNative(EXTERNAL_ID)
						&& !a2.session().nativeFallbackActive());
	}

	// 7. Reusing the same parsed pack / RuntimeGraph still recomputes the backend decision.
	private static void testSharedParsedPackStillRecomputesDecision(VpfxNativePackDefinition packA) {
		ActivePostEffectBridge.beginNewActivation("test:shared-def-1");
		Activation first = activate(packA);
		ActivePostEffectBridge.beginNewActivation("test:shared-def-2");
		Activation second = activate(packA);

		check("shared parsed pack/RuntimeGraph: backend decision recomputed per activation",
				first.selection() != second.selection()
						&& second.selection().nativeAttempted()
						&& first.session().activeBackend() != second.session().activeBackend()
						&& second.session().activationGeneration() > first.session().activationGeneration());
	}

	// 8. The session-level native attempt gate never reads the PostFxRuntimeState mirror
	// either, even when it is dirtied after the session was created (NR-3.3/NR-3.4).
	private static void testDirtyMirrorDoesNotBlockNewSessionNativeAttempt(VpfxNativePackDefinition packA) {
		ActivePostEffectBridge.beginNewActivation("test:pre-dirty-mirror-2");
		Activation a = activate(packA);

		// Dirty the mirror exactly as a production frame failure would, WITHOUT going
		// through beginNewActivation's cleanup — proves the session-level gate never
		// consults it, regardless of how or when the mirror got polluted.
		PostFxRuntimeState.fallbackActiveRuntimeBackendToPostChain(
				EXTERNAL_ID, "FRAME_EXECUTION", "mirror polluted for this test");

		check("dirty PostFxRuntimeState mirror does not block this session's native attempt",
				VpfxNativeRuntimeSupport.isExecutionAllowedForSession(a.session())
						&& a.session().shouldAttemptNative(EXTERNAL_ID)
						&& !a.session().nativeFallbackActive());

		ActivePostEffectBridge.beginNewActivation("test:post-dirty-mirror-2");
	}

	// NR-3.4 runtime identity validation: VpfxRuntimeIdentityValidator is exercised directly
	// (the production decision method), never re-implemented here.

	private static void testIdentityValidatorAllowsFullMatch(VpfxNativePackDefinition packA) {
		ActivePostEffectBridge.beginNewActivation("test:identity-full-match");
		Activation a = activate(packA);

		VpfxRuntimeIdentity expected = VpfxRuntimeIdentity.fromSession(a.session());
		VpfxRuntimeIdentity actual = VpfxRuntimeIdentity.fromGlobalState(
				a.session().packId(),
				a.session().externalPostEffectId(),
				a.session().runtimeNamespace(),
				a.session().runtimeGraph(),
				a.session().activationGeneration()
		);

		VpfxRuntimeIdentityValidator.Result result = VpfxRuntimeIdentityValidator.validate(expected, actual);
		check("identity validator: full match allows execution",
				result.consistent() && result.mismatchedFields().isEmpty());
	}

	private static void testIdentityValidatorCatchesPackIdMismatch(VpfxNativePackDefinition packA) {
		ActivePostEffectBridge.beginNewActivation("test:identity-packid-mismatch");
		Activation a = activate(packA);

		VpfxRuntimeIdentity expected = VpfxRuntimeIdentity.fromSession(a.session());
		VpfxRuntimeIdentity actual = VpfxRuntimeIdentity.fromGlobalState(
				"some_other_pack_id",
				a.session().externalPostEffectId(),
				a.session().runtimeNamespace(),
				a.session().runtimeGraph(),
				a.session().activationGeneration()
		);

		VpfxRuntimeIdentityValidator.Result result = VpfxRuntimeIdentityValidator.validate(expected, actual);
		check("identity validator: packId mismatch is rejected",
				!result.consistent()
						&& result.mismatchedFields().equals(List.of("packId")));
	}

	private static void testIdentityValidatorCatchesNamespaceMismatch(VpfxNativePackDefinition packA) {
		ActivePostEffectBridge.beginNewActivation("test:identity-namespace-mismatch");
		Activation a = activate(packA);

		VpfxRuntimeIdentity expected = VpfxRuntimeIdentity.fromSession(a.session());
		VpfxRuntimeIdentity actual = VpfxRuntimeIdentity.fromGlobalState(
				a.session().packId(),
				a.session().externalPostEffectId(),
				"vpfxzip_some_other_namespace",
				a.session().runtimeGraph(),
				a.session().activationGeneration()
		);

		VpfxRuntimeIdentityValidator.Result result = VpfxRuntimeIdentityValidator.validate(expected, actual);
		check("identity validator: runtimeNamespace mismatch is rejected",
				!result.consistent()
						&& result.mismatchedFields().equals(List.of("runtimeNamespace")));
	}

	private static void testIdentityValidatorCatchesExternalPostEffectIdMismatch(VpfxNativePackDefinition packA) {
		ActivePostEffectBridge.beginNewActivation("test:identity-externalid-mismatch");
		Activation a = activate(packA);

		Identifier otherExternalId = Identifier.fromNamespaceAndPath("vpfxzip_other", "post_effect/main");
		VpfxRuntimeIdentity expected = VpfxRuntimeIdentity.fromSession(a.session());
		VpfxRuntimeIdentity actual = VpfxRuntimeIdentity.fromGlobalState(
				a.session().packId(),
				otherExternalId,
				a.session().runtimeNamespace(),
				a.session().runtimeGraph(),
				a.session().activationGeneration()
		);

		VpfxRuntimeIdentityValidator.Result result = VpfxRuntimeIdentityValidator.validate(expected, actual);
		check("identity validator: externalPostEffectId mismatch is rejected",
				!result.consistent()
						&& result.mismatchedFields().equals(List.of("externalPostEffectId")));
	}

	private static void testIdentityValidatorCatchesRuntimeGraphMismatch(
			VpfxNativePackDefinition packA,
			VpfxNativePackDefinition packB
	) {
		ActivePostEffectBridge.beginNewActivation("test:identity-graph-mismatch");
		Activation a = activate(packA);

		// Same packId/namespace/externalId (the session's own), but the graph reference is
		// pack B's — this cannot happen through normal activation, which is exactly why it
		// must be caught explicitly rather than assumed impossible.
		VpfxRuntimeIdentity expected = VpfxRuntimeIdentity.fromSession(a.session());
		VpfxRuntimeIdentity actual = VpfxRuntimeIdentity.fromGlobalState(
				a.session().packId(),
				a.session().externalPostEffectId(),
				a.session().runtimeNamespace(),
				packB.getRuntimeGraph(),
				a.session().activationGeneration()
		);

		VpfxRuntimeIdentityValidator.Result result = VpfxRuntimeIdentityValidator.validate(expected, actual);
		check("identity validator: runtimeGraph reference mismatch is rejected",
				!result.consistent()
						&& result.mismatchedFields().equals(List.of("runtimeGraph")));
	}

	// A stale (superseded) session must never be treated as consistent with "what is
	// currently active", even when pack/namespace/externalId/graph all coincidentally match
	// (re-selecting the same pack is exactly this case) — only activationGeneration differs.
	private static void testIdentityValidatorCatchesStaleSessionGeneration(VpfxNativePackDefinition packA) {
		ActivePostEffectBridge.beginNewActivation("test:identity-stale-gen-1");
		Activation a1 = activate(packA);

		ActivePostEffectBridge.beginNewActivation("test:identity-stale-gen-2");
		Activation a2 = activate(packA);

		VpfxRuntimeIdentity staleExpected = VpfxRuntimeIdentity.fromSession(a1.session());
		long currentlyActiveGeneration = VpfxActiveEffectSessionManager.getActiveSession().activationGeneration();
		VpfxRuntimeIdentity actualNow = VpfxRuntimeIdentity.fromGlobalState(
				a2.session().packId(),
				a2.session().externalPostEffectId(),
				a2.session().runtimeNamespace(),
				a2.session().runtimeGraph(),
				currentlyActiveGeneration
		);

		VpfxRuntimeIdentityValidator.Result result = VpfxRuntimeIdentityValidator.validate(staleExpected, actualNow);
		check("identity validator: stale session generation rejected despite matching pack/namespace/externalId/graph",
				!result.consistent()
						&& result.mismatchedFields().equals(List.of("activationGeneration"))
						&& a2.session().activationGeneration() > a1.session().activationGeneration());
	}

	private static VpfxNativePackDefinition loadFixture(String fixtureName) {
		Path packsRoot = Paths.get(TEST_PACKS_PATH);
		if (!Files.isDirectory(packsRoot)) {
			packsRoot = Paths.get(System.getProperty("user.dir")).resolve(TEST_PACKS_PATH);
		}
		Path dir = packsRoot.resolve(fixtureName);
		Path zip = createZip(dir);
		if (zip == null) {
			return null;
		}
		VpfxPackLoadResult result = new VpfxNativeZipPackLoader().loadDetailed(zip);
		if (result.status() != VpfxPackLoadResult.Status.SUCCESS || result.definition() == null) {
			System.err.println("fixture load failed: " + fixtureName + " → " + result.status());
			return null;
		}
		return result.definition();
	}

	private static Path createZip(Path dir) {
		try {
			Files.createDirectories(TEMP_DIR);
			Path zipPath = TEMP_DIR.resolve(dir.getFileName() + ".zip");
			Files.deleteIfExists(zipPath);
			try (OutputStream fos = Files.newOutputStream(zipPath);
				 ZipOutputStream zos = new ZipOutputStream(fos)) {
				try (Stream<Path> walk = Files.walk(dir)) {
					walk.filter(Files::isRegularFile).forEach(file -> {
						try {
							String entryName = dir.relativize(file).toString().replace('\\', '/');
							zos.putNextEntry(new ZipEntry(entryName));
							Files.copy(file, zos);
							zos.closeEntry();
						} catch (IOException e) {
							throw new RuntimeException(e);
						}
					});
				}
			}
			return zipPath;
		} catch (IOException | RuntimeException e) {
			System.err.println("failed to zip fixture " + dir.getFileName() + ": " + e.getMessage());
			return null;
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

	private VpfxActivationRetrySmokeTest() {
	}
}
