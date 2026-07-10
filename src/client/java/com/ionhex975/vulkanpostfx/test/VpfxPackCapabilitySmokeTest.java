package com.ionhex975.vulkanpostfx.test;

import com.ionhex975.vulkanpostfx.client.pack.vpfx.VpfxNativePackDefinition;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.VpfxNativeZipPackLoader;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.VpfxPackLoadResult;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.VpfxPackManifest;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxBackendCapabilityProfile;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxBackendCompatibilityResult;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxBackendPolicy;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxCapability;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxCapabilityRequirements;
import com.ionhex975.vulkanpostfx.client.pack.vpfx.capability.VpfxPackCapabilityResolver;
import com.ionhex975.vulkanpostfx.client.runtime.ActivePostEffectBridge;
import com.ionhex975.vulkanpostfx.client.runtime.VpfxActiveEffectSession;
import com.ionhex975.vulkanpostfx.client.runtime.VpfxActiveEffectSessionManager;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.VpfxBackendSelectionResult;
import com.ionhex975.vulkanpostfx.client.runtime.nativevpfx.VpfxNativeRuntimeSupport;
import com.ionhex975.vulkanpostfx.client.state.PostFxRuntimeState;
import net.minecraft.resources.Identifier;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 1.16.0 Pack Capability Model regression test. Uses the PRODUCTION resolver, backend
 * profiles, selector and session fallback gate on real fixture packs loaded through the
 * production loader — no duplicated pseudo-logic. Headless boundary: native frame failure
 * is produced through the real executeNativeBeforePostChain off the render thread, exactly
 * like the activation-retry test. Run with: ./gradlew validatePackCapabilities
 */
public final class VpfxPackCapabilitySmokeTest {

	private static final String TEST_PACKS_PATH = "src/test/resources/vpfx_test_packs";
	private static final Path TEMP_DIR = Paths.get("build/tmp/vpfx_capability_test");
	private static final Identifier EXTERNAL_ID =
			Identifier.fromNamespaceAndPath("vpfxzip_active", "post_effect/main");

	private static final VpfxBackendCapabilityProfile.RuntimeEnvironment PESSIMISTIC =
			new VpfxBackendCapabilityProfile.RuntimeEnvironment() {
				@Override
				public boolean sceneDepthAvailable() {
					return false;
				}

				@Override
				public boolean shadowDepthAvailable() {
					return false;
				}
			};

	private static int passed;
	private static int failed;
	private static final List<String> failures = new ArrayList<>();

	public static void main(String[] args) {
		System.out.println("=== VPFX Pack Capability Model Test (1.16.0) ===");
		System.out.println();

		VpfxNativePackDefinition basic = loadFixture("positive_basic_fallback");
		VpfxNativePackDefinition history = loadFixture("positive_native_history");
		VpfxNativePackDefinition optionalShadow = loadFixture("positive_optional_shadow");
		VpfxNativePackDefinition historyFbWarn = loadFixture("positive_history_fallback_warning");
		if (basic == null || history == null || optionalShadow == null || historyFbWarn == null) {
			System.err.println("fixture packs could not be loaded; aborting");
			System.exit(1);
		}

		// A. inference (production resolver)
		VpfxCapabilityRequirements basicReq = resolve(basic);
		check("A1 basic pack: BASIC_POST_PROCESS + SCENE_COLOR + TARGET_INPUT inferred, no MULTI_PASS/HISTORY",
				basicReq.required().containsAll(Set.of(
						VpfxCapability.BASIC_POST_PROCESS, VpfxCapability.SCENE_COLOR, VpfxCapability.TARGET_INPUT))
						&& !basicReq.required().contains(VpfxCapability.MULTI_PASS)
						&& !basicReq.required().contains(VpfxCapability.HISTORY_TARGET));

		VpfxCapabilityRequirements historyReq = resolve(history);
		check("A2 history pack: MULTI_PASS + HISTORY_TARGET + PERSISTENT_TARGET + RGBA8 inferred",
				historyReq.required().containsAll(Set.of(
						VpfxCapability.MULTI_PASS, VpfxCapability.HISTORY_TARGET,
						VpfxCapability.PERSISTENT_TARGET, VpfxCapability.TARGET_FORMAT_RGBA8)));

		check("A3 evidence names the declaring target",
				historyReq.evidenceFor(VpfxCapability.HISTORY_TARGET).stream()
						.anyMatch(line -> line.contains("taa_history")));

		VpfxCapabilityRequirements optionalReq = resolve(optionalShadow);
		check("B1 declared optional stays optional when the graph does not depend on it",
				optionalReq.optional().contains(VpfxCapability.SHADOW_DEPTH)
						&& !optionalReq.required().contains(VpfxCapability.SHADOW_DEPTH));

		// B. declared/inferred merging on production resolver with synthetic manifests
		VpfxPackManifest conflicted = withFeatures(basic.getManifest(),
				Set.of(VpfxCapability.SHADOW_DEPTH), Set.of(VpfxCapability.SHADOW_DEPTH), VpfxBackendPolicy.DEFAULT);
		VpfxCapabilityRequirements conflictedReq =
				VpfxPackCapabilityResolver.resolve(conflicted, basic.getRuntimeGraph());
		check("B2 required+optional conflict: required wins with warning",
				conflictedReq.required().contains(VpfxCapability.SHADOW_DEPTH)
						&& !conflictedReq.optional().contains(VpfxCapability.SHADOW_DEPTH)
						&& conflictedReq.warnings().stream().anyMatch(w -> w.contains("required wins")));

		VpfxPackManifest optionalHistory = withFeatures(history.getManifest(),
				Set.of(), Set.of(VpfxCapability.HISTORY_TARGET), VpfxBackendPolicy.DEFAULT);
		VpfxCapabilityRequirements promotedReq =
				VpfxPackCapabilityResolver.resolve(optionalHistory, history.getRuntimeGraph());
		check("B3 optional hard-required by graph is promoted to required with warning",
				promotedReq.required().contains(VpfxCapability.HISTORY_TARGET)
						&& promotedReq.warnings().stream().anyMatch(w -> w.contains("promoted to required")));

		check("B4 old pack without features still gets inferred requirements",
				!resolve(history).required().isEmpty() && history.getManifest().getDeclaredRequiredFeatures().isEmpty());

		// C. backend compatibility (production profiles)
		VpfxBackendCapabilityProfile nativeProfile = VpfxBackendCapabilityProfile.nativeProfile();
		VpfxBackendCapabilityProfile postProfile = VpfxBackendCapabilityProfile.postChainProfile();

		check("C1 native satisfies history requirements",
				nativeProfile.evaluate(historyReq, VpfxBackendCapabilityProfile.OPTIMISTIC).compatible());

		VpfxBackendCompatibilityResult postVsHistory =
				postProfile.evaluate(historyReq, VpfxBackendCapabilityProfile.OPTIMISTIC);
		check("C2 postchain misses history/persistent (stable enum order)",
				!postVsHistory.compatible()
						&& List.copyOf(postVsHistory.missingRequiredCapabilities()).equals(
								List.of(VpfxCapability.PERSISTENT_TARGET, VpfxCapability.HISTORY_TARGET)));

		check("C3 postchain satisfies basic requirements",
				postProfile.evaluate(basicReq, VpfxBackendCapabilityProfile.OPTIMISTIC).compatible());

		VpfxBackendCompatibilityResult optionalPessimistic = postProfile.evaluate(optionalReq, PESSIMISTIC);
		check("C4 missing OPTIONAL capability does not block compatibility (warning only)",
				optionalPessimistic.compatible()
						&& optionalPessimistic.missingOptionalCapabilities().contains(VpfxCapability.SHADOW_DEPTH));

		VpfxPackManifest sceneDepthManifest = withFeatures(basic.getManifest(),
				Set.of(VpfxCapability.SCENE_DEPTH), Set.of(), VpfxBackendPolicy.DEFAULT);
		VpfxCapabilityRequirements sceneDepthReq =
				VpfxPackCapabilityResolver.resolve(sceneDepthManifest, basic.getRuntimeGraph());
		check("C5 conditional runtime capability unavailable => incompatible",
				!nativeProfile.evaluate(sceneDepthReq, PESSIMISTIC).compatible()
						&& nativeProfile.evaluate(sceneDepthReq, VpfxBackendCapabilityProfile.OPTIMISTIC).compatible());

		// D. production selector state machine
		VpfxBackendSelectionResult basicSel = select(basic.getManifest(), basic);
		check("D1 native preferred + compatible => native, fallback allowed",
				basicSel.nativeAttempted() && !basicSel.fallbackUsed() && basicSel.fallbackAllowed()
						&& basicSel.backend().capabilities().nativeRuntime());

		VpfxBackendSelectionResult historySel = select(history.getManifest(), history);
		check("D2 history pack: native selected, PostChain fallback NOT allowed",
				historySel.backend().capabilities().nativeRuntime()
						&& !historySel.fallbackAllowed()
						&& !historySel.packRejected());

		VpfxPackManifest postPreferred = withFeatures(basic.getManifest(), Set.of(), Set.of(),
				new VpfxBackendPolicy(VpfxBackendPolicy.Preferred.POSTCHAIN, VpfxBackendPolicy.Fallback.POSTCHAIN));
		VpfxBackendSelectionResult postSel = select(postPreferred, basic);
		check("D3 preferred=postchain: postchain selected without native attempt",
				!postSel.nativeAttempted() && postSel.backend().capabilities().usesPostChain()
						&& !postSel.packRejected());

		VpfxPackManifest fallbackNone = withFeatures(basic.getManifest(), Set.of(), Set.of(),
				new VpfxBackendPolicy(VpfxBackendPolicy.Preferred.NATIVE, VpfxBackendPolicy.Fallback.NONE));
		VpfxBackendSelectionResult noneSel = select(fallbackNone, basic);
		check("D4 fallback=none: native selected but runtime fallback forbidden",
				noneSel.backend().capabilities().nativeRuntime()
						&& !noneSel.fallbackAllowed()
						&& noneSel.fallbackRejectionReason().contains("none"));

		String previous = System.getProperty("vulkanpostfx.vpfx.nativeRuntime");
		System.setProperty("vulkanpostfx.vpfx.nativeRuntime", "false");
		try {
			VpfxBackendSelectionResult rejected = select(history.getManifest(), history);
			check("D5 both backends unusable => pack rejected with report",
					rejected.packRejected()
							&& rejected.compatibilityReport().contains("history_target"));
		} finally {
			if (previous == null) {
				System.clearProperty("vulkanpostfx.vpfx.nativeRuntime");
			} else {
				System.setProperty("vulkanpostfx.vpfx.nativeRuntime", previous);
			}
		}

		check("D6 selector never selects an incompatible PostChain backend",
				!(historySel.backend().capabilities().usesPostChain()));

		// E. runtime failure fallback gate (production session + frame entry)
		ActivePostEffectBridge.beginNewActivation("captest:basic");
		VpfxActiveEffectSession basicSession = activate(basic, basicSel);
		basicSession.executeNativeBeforePostChain(null, EXTERNAL_ID);
		check("E1 native failure + PostChain compatible => fallback allowed, effect stays active",
				basicSession.nativeFallbackActive()
						&& !PostFxRuntimeState.isExternalPackMarkedFailed()
						&& basicSession.activeBackend().capabilities().usesPostChain());

		ActivePostEffectBridge.beginNewActivation("captest:history");
		VpfxBackendSelectionResult historySel2 = select(history.getManifest(), history);
		VpfxActiveEffectSession historySession = activate(history, historySel2);
		historySession.executeNativeBeforePostChain(null, EXTERNAL_ID);
		check("E2 native failure + PostChain incompatible => fallback REJECTED, effect disabled",
				historySession.nativeFallbackActive()
						&& VpfxBackendSelectionResult.STAGE_FALLBACK_COMPATIBILITY.equals(historySession.nativeFallbackStage())
						&& PostFxRuntimeState.isExternalPackMarkedFailed());

		ActivePostEffectBridge.beginNewActivation("captest:history-retry");
		boolean markerCleared = !PostFxRuntimeState.isExternalPackMarkedFailed();
		VpfxBackendSelectionResult historySel3 = select(history.getManifest(), history);
		VpfxActiveEffectSession historySession2 = activate(history, historySel3);
		check("E3 rejected fallback does not block the next activation's native retry",
				markerCleared
						&& historySession2.shouldAttemptNative(EXTERNAL_ID)
						&& !historySession2.nativeFallbackActive()
						&& historySession2.activationGeneration() > historySession.activationGeneration());

		PostFxRuntimeState.fallbackActiveRuntimeBackendToPostChain(EXTERNAL_ID, "FRAME_EXECUTION", "dirty mirror");
		VpfxBackendSelectionResult mirrorSel = select(history.getManifest(), history);
		check("E4 dirty PostFxRuntimeState mirror does not influence capability selection",
				mirrorSel.backend().capabilities().nativeRuntime() && !mirrorSel.fallbackAllowed());
		ActivePostEffectBridge.beginNewActivation("captest:mirror-cleanup");

		// F/G. materialization guard surface + diagnostics
		check("F1 selection recomputed per activation from the same parsed pack",
				select(history.getManifest(), history) != historySel2);
		check("G1 history fallback warning fixture carries C003 validation warning",
				historyFbWarn.getValidationMessages().stream()
						.anyMatch(m -> "C003".equals(m.getCode())));
		check("G2 compatibility report contains requirement evidence",
				historySel2.compatibilityReport().contains("taa_history"));

		ActivePostEffectBridge.beginNewActivation("captest:cleanup");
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

	private static VpfxCapabilityRequirements resolve(VpfxNativePackDefinition def) {
		return VpfxPackCapabilityResolver.resolve(def.getManifest(), def.getRuntimeGraph());
	}

	private static VpfxBackendSelectionResult select(VpfxPackManifest manifest, VpfxNativePackDefinition def) {
		return VpfxNativeRuntimeSupport.selectBackendResult(manifest, def.getRuntimeGraph());
	}

	private static VpfxActiveEffectSession activate(VpfxNativePackDefinition def, VpfxBackendSelectionResult selection) {
		VpfxActiveEffectSession session = VpfxActiveEffectSession.create(
				def.getManifest().getPackId(),
				def.getManifest().getName(),
				EXTERNAL_ID,
				"vpfxzip_active",
				def.getRuntimeGraph(),
				selection.backend(),
				selection,
				selection.fallbackUsed() ? selection.fallbackStage() : null,
				selection.fallbackUsed() ? selection.fallbackReason() : null
		);
		VpfxActiveEffectSessionManager.setActiveSession(session);
		return session;
	}

	private static VpfxPackManifest withFeatures(
			VpfxPackManifest base,
			Set<VpfxCapability> required,
			Set<VpfxCapability> optional,
			VpfxBackendPolicy policy
	) {
		return new VpfxPackManifest(
				base.getFormatVersion(), base.getPackId(), base.getName(), base.getVersion(),
				base.getAuthor(), base.getDescription(), base.getEntryPostEffect(),
				base.getCapabilities(), base.getTargets(), base.getTextures(), base.getMetadata(),
				base.getParameters(), required, optional, policy);
	}

	private static VpfxNativePackDefinition loadFixture(String fixtureName) {
		Path packsRoot = Paths.get(TEST_PACKS_PATH);
		if (!Files.isDirectory(packsRoot)) {
			packsRoot = Paths.get(System.getProperty("user.dir")).resolve(TEST_PACKS_PATH);
		}
		Path zip = createZip(packsRoot.resolve(fixtureName));
		if (zip == null) {
			return null;
		}
		VpfxPackLoadResult result = new VpfxNativeZipPackLoader().loadDetailed(zip);
		if (result.status() != VpfxPackLoadResult.Status.SUCCESS || result.definition() == null) {
			System.err.println("fixture load failed: " + fixtureName + " → " + result.status()
					+ " " + result.code() + " " + result.message());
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
							zos.putNextEntry(new ZipEntry(dir.relativize(file).toString().replace('\\', '/')));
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

	private VpfxPackCapabilitySmokeTest() {
	}
}
