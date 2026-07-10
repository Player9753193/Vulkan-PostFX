# VPFX 1.16.0 — Pack Capability Model

Source-audited as of 1.16.0. Every "Yes" below is backed by code cited in
`VpfxBackendCapabilityProfile`'s javadoc; nothing is marked supported "because
PostChain could theoretically do it".

## Capability matrix

| Capability | Native | PostChain | Notes |
|---|---|---|---|
| BASIC_POST_PROCESS | Yes | Yes | |
| MULTI_PASS | Yes | Yes | |
| PARAMETERS | Yes | Yes | PostChain via PostPassBuiltinUniformMixin + rewriter-injected VpfxParams |
| BUILTIN_UNIFORMS | Yes | Yes | same mechanism, VpfxBuiltins UBO |
| TARGET_INPUT | Yes | Yes | PostChain incl. scaled intermediates (PostChainAddToFrameMixin) |
| EXTERNAL_TEXTURE_INPUT | Yes | Yes | runtime texture manifest locations |
| SCENE_COLOR | Yes | Yes | |
| SCENE_DEPTH | Conditional | Conditional | depth capture provider must be active; selection is optimistic, frame-time providers gate (unchanged 1.15.x) |
| SHADOW_DEPTH | Conditional | Conditional | shadow provider must be active; same conditional rule |
| TRANSIENT_TARGET | Yes | Yes | |
| PERSISTENT_TARGET | Yes | **No** | vanilla PostChain targets do not survive frames |
| HISTORY_TARGET | Yes | **No** | `history:` alias cannot resolve in PostChain |
| CROSS_FRAME_PING_PONG | Yes | **No** | cross-frame double buffering only (no same-frame rotation anywhere) |
| NATIVE_FRAMEGRAPH | Yes | No | |
| MINECRAFT_POSTCHAIN | No | Yes | |
| TARGET_FORMAT_RGBA8 | Yes | Yes | only format the schema can express; pool/store hardcode RGBA8_UNORM |
| TARGET_FORMAT_RGBA16F / R8 / R16F | **No** | **No** | EXPERIMENTAL enum constants; declaring them required fails the load (C001) |
| DEPTH_TARGET | Yes | Yes | `use_depth=true` targets |
| NATIVE_TEXTURE_BUS | Yes (BETA) | **No** | VpfxRuntimeTextureBus (scene/shadow depth, material mask, …) |
| COLORED_LIGHT_VOLUME | Yes (BETA) | **No** | rides on the texture bus atlas |

## Manifest fields (additive, format_version 1 unchanged)

```json
{
  "backend":  { "preferred": "native|postchain|auto", "fallback": "postchain|none|auto" },
  "features": { "required": ["scene_depth", "history_target"], "optional": ["shadow_depth"] }
}
```

- Unknown capability name → load failure **F021**; malformed shapes → F020/F022;
  illegal preferred/fallback → F023/F024.
- Required capability supported by NO backend → load failure **C001** (with evidence).
- Resolver conflict warnings → **C002**; `fallback=postchain` + PostChain-never
  capability → warning **C003** (pack loads, fallback marked unavailable).

## Old packs (no backend/features fields)

preferred=native, fallback=postchain — but ALWAYS after automatic inference from the
validated RuntimeGraph (`VpfxPackCapabilityResolver`, the single inference source).
A basic old pack keeps native-first + PostChain fallback; an old history pack keeps
native-first but has its PostChain fallback rejected by the capability gate with a
full report. Explicit declarations never weaken inference; declared optionals that
the graph hard-requires are promoted to required with a warning.

## Inference rules (resolver)

passes>1→MULTI_PASS · parameters→PARAMETERS · uniform bindings→BUILTIN_UNIFORMS ·
target inputs→TARGET_INPUT · scene_color/main→SCENE_COLOR (+use_depth_buffer→SCENE_DEPTH) ·
scene/shadow depth ids→SCENE_DEPTH/SHADOW_DEPTH · `history:`→HISTORY_TARGET ·
bus textures→NATIVE_TEXTURE_BUS (+COLORED_LIGHT_VOLUME) · other textures→EXTERNAL_TEXTURE_INPUT ·
declared targets→TRANSIENT/PERSISTENT/HISTORY/CROSS_FRAME_PING_PONG + TARGET_FORMAT_RGBA8 +
DEPTH_TARGET(use_depth) · legacy `capabilities` booleans remain explicit declarations.

## Backend selection state machine (VpfxNativeRuntimeSupport.selectBackendResult)

```
resolveRequirements → nativeCompat (profile + structural graph check)
                    → postChainCompat → apply policy:
preferred native/auto:  native usable → NATIVE (fallbackAllowed = policy allows ∧ postCompat ok)
                        else postchain usable ∧ policy allows → POSTCHAIN (compat selection, not a failure)
                        else → PACK REJECTED (no materialization, full report)
preferred postchain:    postchain usable → POSTCHAIN (no native attempt)
                        else fallback=auto ∧ native usable → NATIVE
                        else → PACK REJECTED
```

## Runtime fallback capability gate

`VpfxActiveEffectSession.executeNativeBeforePostChain` failure path: fallback to
PostChain only if `selection.fallbackAllowed()`. Otherwise the effect is disabled for
THIS activation (failed-external marker → vanilla rendering, no half-initialized native
session, full diagnostic incl. missing capabilities); the next activation clears the
marker and retries native as usual — never a permanent blacklist. The same gate applies
at the PREPARE stage in ActivePostEffectBridge, and rejected packs never materialize.

Diagnostic codes/stages: CAPABILITY_RESOLUTION, BACKEND_COMPATIBILITY,
FALLBACK_COMPATIBILITY, BACKEND_POLICY_REJECTED, C001–C003, F020–F024.
