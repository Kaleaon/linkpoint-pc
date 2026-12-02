# Mirror cycle 69 — Phase 5 voice signaling (U-10) + moderation/processing (U-62): WinUI 3 follow-up

Translation spec only — no native code. The bridge piece landed in
Kaleaon/linkpoint-pc (mirror cycle 69); this document is the WinUI 3
shell's build order for the same voice-signaling surface, in the
shell's own parameters (mouse + keyboard, multi-window resizable
desktop UI, menu bar, Windows entitlements/sandbox and file-access
conventions). UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.

Trunk pins (Kaleaon/Linkpoint-Android remote main `af0f1b4a`,
sessions 270/271, local `b17335c`): `core/voice/` — `VoiceSignaling`
(the only voice file that touches the wire: HTTPS LLSD POSTs to the
per-region caps `provision` / `parcelVoiceInfo` / `trickle` /
`logout` / `moderate` / `simulatorFeatures`), `VoiceChannelSession`
(mandatory order: parcel check → peer connection → SLData BEFORE
`createOffer()` → munged offer → provision POST → answer → ICE
trickle only after the answer; 100 ms spatial ticker; leave sends
the leave frame + logout POST, 404 benign), `VoiceController`
(app-facing surface on `ViewerSession.voice`: gate state, join
local/multiagent, leave, mic/peer controls, moderation verbs),
`VoiceEngine` (platform boundary; no WebRTC native code in the core —
U-32), `VoiceTypes`, `SdpMunger` (Opus 48 kHz stereo,
`SL_OPUS_FMTP`), `SlData` (join/leave/spatial/mute/gain frames,
mixer-level curve, inbound parse), `VoiceProcessingSettings` (U-62
model: echo/AGC/NS 0–4, `linkpoint-voice-processing-settings v1` file
format), `VoiceModeration` (U-62 signaling half: four operands,
parcel flags/powers, `isNearbyChatModerator` eligibility),
`VoiceApmConfig` (U-32 APM plan: settings → libwebrtc
`AudioProcessing::Config` by the viewer mapping). `ViewerSession`
wiring: `voice.localAgentId` + `voice.voiceProcessingSettings` set at
`connect()`, `voice.onRegionEntered(seed)` per region entry (leaves
the old session, resets the gate), `voice.onDisconnected()` in
`teardown()`; `updateVoiceProcessingSettings()` hands settings to the
engine at join. `Caps.WANTED` gains `VoiceSignalingRequest` +
`SpatialVoiceModerationRequest`. Gate (viewer 26.5.1): any fetched
features map → WebRTC; only a region that never answers stays
Unknown; the parcel check vetoes a non-WebRTC `voice_server_type` or
an empty `channel_uri` before any engine work. Pailistia case
(parcel offers a channel, region advertises no type → voice opens)
is a test vector. Base-seed `9ab9dd4` / remote `f251ca87` already
carries this whole surface in `core/voice/` — the bridge compiles it
directly, so the bridge piece is the engine half + the panel, not a
re-port of the core.

## What the bridge landed (mirror cycle 69, Kaleaon/linkpoint-pc)

- `VoiceApmConfig.kt` (new, `app/linkpoint/pc`): the APM plan
  mirrored from the trunk + `VoiceApmTranslation.toEngineConfig`
  (plan → webrtc-java `AudioProcessingConfig` POJO). The plan lives
  in the bridge because base carries no APM plan yet; when base lands
  one, this copy is deleted, not carried forward.
- `WebRtcEngine.kt`: `applyVoiceProcessing` override — stages the
  plan immediately, pushes it into the live `AudioProcessing` when
  one exists, applies it at factory creation otherwise. All native
  touches guarded: a machine where the WebRTC natives cannot load
  gets a call without APM, never a broken join. The factory now
  builds `PeerConnectionFactory(module, audioProcessing)` when APM
  is available and falls back to the module-only constructor.
  `lastAppliedApmPlan` exposes the staged plan for --selftest.
- `VoicePanel.kt`: the cycle-6 readiness stage
  `SIGNALING_NOT_IN_CORE` is gone — it claimed the core could not
  open a voice channel, which stopped being true when the core
  signaling landed Nov 28, 2026. The stage is now
  `SIGNALING_READY`: caps granted means the signaling is present,
  and joinability is decided by the gate + engine in `evaluateJoin`.
- `--selftest` (+~50 checks): gate vectors, STUN defaults, SDP
  munging, SLData frames + inbound parse, the signaling POST shapes
  (parcel / provision + ICE servers / trickle xor + sentinel /
  logout 404 / SimulatorFeatures nested + flat / moderate operands),
  the APM plan vectors, the engine-translation vectors, and the
  no-native staging check.

## Binding limits the shell inherits (webrtc-java 1.0.2)

- `AudioProcessingConfig.Pipeline` fields (`multiChannelRender`,
  `multiChannelCapture`) are package-private in the binding — the
  plan's always-multi-channel pipeline cannot be set through it; the
  native defaults apply. The plan still carries the values.
- No `transient_suppression` member on `AudioProcessingConfig`;
  `EchoCanceller` has no `mobile_mode` member (the viewer never
  enables it — nothing lost).
- At NS None the translation leaves `noiseSuppression.level` at the
  fresh POJO default and only disables the component.

## WinUI shell build order (spec-only; no code in this cycle)

1. Voice panel: Join/Leave + participants + mic/peer controls on the
   `ViewerSession.voice` surface the bridge already exposes through
   the C-ABI (same surface the bridge's Swing `VoicePanel` uses —
   gate state, join local/multiagent, leave, mic/peer controls,
   moderation verbs). The panel must show the gate honestly: Unknown
   region type still tries (the parcel decides); a non-WebRTC parcel
   refuses with the parcel's reason; no engine installed refuses
   with the engine reason, never a faked connection.
2. Moderation menu: the four verbs (mute / unmute / mute-all /
   unmute-all) gated on `moderationContext()` +
   `isNearbyChatModerator`, built fresh on every open; a non-moderator
   gets no menu at all. The bridge's `VoiceModerationMenu.kt`
   (pure model + status lines) is the parity reference.
3. Voice-processing settings: echo / AGC / NS level (0–4) controls
   writing the per-account
   `linkpoint-voice-processing-settings v1` file next to the app and
   calling `updateVoiceProcessingSettings()`; the engine applies
   them at the next join and mid-session where it allows. The shell
   must not invent a fourth setting — the model is exactly these
   three, viewer defaults echo on / AGC on / NS VeryHigh (4).
4. Self-muted notification: on `VoiceEvent.SelfModeratorMuted` the
   shell shows the viewer's `NearbyVoiceMutedByModerator` /
   `NearbyVoiceUnmutedByModerator` wording and cuts the mic on mute;
   it NEVER re-enables the mic on unmute — the user presses
   push-to-talk again.
5. Windows Voice Clarity (U-32 engine half, not this cycle): the
   viewer engages it by opening communications devices + toggling
   Deep Noise Suppression — the bridge engine does not do this yet;
   the APM plan here is the software-APM half only.

## Not in this cycle (stays pending)

- No WebRTC engine in the core (U-32): joins fail cleanly until a
  platform engine is installed — the WinUI shell installs none yet.
- No voice UI in the WinUI shell (this note is the spec).
- No live voice leg: no join against local OpenSim (its region
  advertises no VoiceServerType, so the gate stays Unknown and the
  parcel check decides) and no Agni leg.
- `ParcelFlags` decode still absent in the trunk
  (`ParcelView.fromFlags` follow-up); `TrustRank` not ported.
- The pipeline multi-channel + transient-suppression values cannot
  be applied through webrtc-java 1.0.2 (see binding limits above);
  verify on a real PC whether the native defaults already match
  the viewer plan.
