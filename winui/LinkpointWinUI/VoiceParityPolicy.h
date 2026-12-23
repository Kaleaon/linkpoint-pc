// VoiceParityPolicy.h — Windows mirror of the Android WebRTC voice
// parity contract (Android PR62 facb66d0, in Android main 5959400e),
// mirror cycle 419.
//
// Pure C++ header/logic only: no WinRT, no UI, no WebRTC engine, no
// sockets. The WinUI shell has no live voice surface yet, so this
// pins the shared contract for the desktop voice engine/UI to
// express in its own mouse/keyboard parameters when that surface
// lands:
//   1. TURN/ICE config — cached provisioned servers win over grid
//      STUN defaults; provisioned servers are applied to the live
//      peer (before the remote answer) and cached for later joins;
//      one ICE-failure retry, only when the join started without
//      cached servers and provisioning supplied some.
//   2. 10 Hz spatial poses — 100 ms ticker, latest-wins single
//      slot, unchanged poses are not re-sent, exact wire frame.
//   3. Spatial auto-rejoin — join intent survives region crossings
//      and parcel-voice-disabled spells; Multiagent calls are
//      preserved across crossings; explicit leave/disconnect clears
//      intent. PR62 has NO backoff timer: rejoin is driven by
//      SimulatorFeatures + ParcelProperties arrival, and the only
//      cap is the single ICE retry above. None is invented here.
//   4. Reactive mute — one muted flag is the source of truth for
//      UI and mic; an inbound moderator mute sets it, a moderator
//      unmute NEVER unmutes the local mic.
//
// UNVERIFIED-ON-WINDOWS: authored and host-compiled on Linux only;
// no MSVC/WinUI compile has run. No live wiring is claimed.
#pragma once

#include <array>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <optional>
#include <string>
#include <vector>

namespace linkpoint::voice_parity {

// Kotlin Float/Double.roundToInt(): round half up (toward +inf on .5).
inline std::int32_t roundToInt(double v) {
    return static_cast<std::int32_t>(std::floor(v + 0.5));
}

// --- (1) TURN / ICE configuration ----------------------------------------

inline constexpr const char* kWebRtcVoiceServerType = "webrtc";

struct IceServerConfig {
    std::vector<std::string> urls;
    std::optional<std::string> username;
    std::optional<std::string> credential;
    bool operator==(const IceServerConfig& o) const {
        return urls == o.urls && username == o.username &&
               credential == o.credential;
    }
};

// Grid-default STUN when provisioning returns no ice_servers: Agni
// has three hosts, every other grid two; null/blank grid -> none.
inline std::vector<IceServerConfig> defaultStunServers(
    const std::optional<std::string>& gridKey) {
    if (!gridKey) return {};
    // Android: trim, then lowercase, empty -> no defaults.
    std::size_t begin = 0, end = gridKey->size();
    auto isSpace = [](char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r' ||
               c == '\v' || c == '\f';
    };
    while (begin < end && isSpace((*gridKey)[begin])) ++begin;
    while (end > begin && isSpace((*gridKey)[end - 1])) --end;
    std::string grid;
    for (std::size_t i = begin; i < end; ++i) {
        const char c = (*gridKey)[i];
        grid.push_back(
            (c >= 'A' && c <= 'Z') ? static_cast<char>(c - 'A' + 'a') : c);
    }
    if (grid.empty()) return {};
    const int hosts = grid == "agni" ? 3 : 2;
    std::vector<IceServerConfig> out;
    for (int i = 1; i <= hosts; ++i) {
        out.push_back(IceServerConfig{
            {"stun:stun" + std::to_string(i) + "." + grid +
             ".secondlife.io:3478"},
            std::nullopt,
            std::nullopt});
    }
    return out;
}

// A join starts from cached provisioned (TURN) servers when present,
// else the grid STUN defaults.
inline std::vector<IceServerConfig> chooseInitialIceServers(
    const std::vector<IceServerConfig>& cached,
    const std::optional<std::string>& gridKey) {
    if (!cached.empty()) return cached;
    return defaultStunServers(gridKey);
}

// Provisioning answer handling: a non-empty ice_servers list is
// cached for subsequent joins AND applied to the live peer via
// setConfiguration before the remote answer (continual gathering
// can then allocate relay candidates). Empty changes nothing.
inline std::vector<IceServerConfig> cacheProvisionedIceServers(
    const std::vector<IceServerConfig>& cached,
    const std::vector<IceServerConfig>& provisioned) {
    return provisioned.empty() ? cached : provisioned;
}
inline bool shouldApplyProvisionedToPeer(
    const std::vector<IceServerConfig>& provisioned, bool peerClosed) {
    return !peerClosed && !provisioned.empty();
}

// Peer-connection configuration policy (engine contract): Unified
// Plan SDP, max-bundle, require RTCP mux, continual ICE gathering
// (PR62 changed GATHER_ONCE -> GATHER_CONTINUALLY so TURN servers
// applied after creation still gather relay candidates).
enum class SdpSemantics { UnifiedPlan };
enum class BundlePolicy { MaxBundle };
enum class RtcpMuxPolicy { Require };
enum class ContinualGatheringPolicy { GatherContinually };
struct RtcConfigPolicy {
    SdpSemantics sdpSemantics = SdpSemantics::UnifiedPlan;
    BundlePolicy bundlePolicy = BundlePolicy::MaxBundle;
    RtcpMuxPolicy rtcpMuxPolicy = RtcpMuxPolicy::Require;
    ContinualGatheringPolicy continualGatheringPolicy =
        ContinualGatheringPolicy::GatherContinually;
};

// One engine ICE server: username/password are set only when
// non-empty (a TURN entry carries both; STUN carries neither).
struct RtcIceServer {
    std::vector<std::string> urls;
    std::optional<std::string> username;
    std::optional<std::string> password;
};
inline RtcIceServer toRtcIceServer(const IceServerConfig& cfg) {
    RtcIceServer out;
    out.urls = cfg.urls;
    if (cfg.username && !cfg.username->empty()) out.username = cfg.username;
    if (cfg.credential && !cfg.credential->empty())
        out.password = cfg.credential;
    return out;
}

// Single automatic ICE retry: only on IceConnectionFailed, only
// when this join is not itself the retry, started WITHOUT cached
// servers, provisioning has since supplied some, the failing
// session is still current, and no retry was already triggered.
// A second failure ends FAILED — never a retry loop.
inline bool shouldRetryIceOnce(bool isIceRetry,
                               bool startedWithCachedIceServers,
                               bool cachedIceServersNonEmpty,
                               bool sessionIsCurrent,
                               bool retryAlreadyTriggered) {
    return !isIceRetry && !startedWithCachedIceServers &&
           cachedIceServersNonEmpty && sessionIsCurrent &&
           !retryAlreadyTriggered;
}

// --- (2) 10 Hz spatial poses ----------------------------------------------

inline constexpr std::int64_t kPositionUpdateIntervalMs = 100; // 10 Hz
inline constexpr std::int64_t kSoundTickMs = 100;

// Global position, centimetres, as sent on the wire.
struct GlobalPos {
    std::int32_t x = 0, y = 0, z = 0;
    bool operator==(const GlobalPos& o) const {
        return x == o.x && y == o.y && z == o.z;
    }
};

// Region handle (origin metres packed x<<32|y) + local metres ->
// global centimetres, in double (origins reach ~256000 m).
inline GlobalPos globalPosFromRegionHandle(std::uint64_t regionHandle,
                                           float localX, float localY,
                                           float localZ) {
    const double originXM =
        static_cast<double>(regionHandle >> 32);
    const double originYM =
        static_cast<double>(regionHandle & 0xFFFFFFFFull);
    return GlobalPos{roundToInt((originXM + localX) * 100.0),
                     roundToInt((originYM + localY) * 100.0),
                     roundToInt(static_cast<double>(localZ * 100.0f))};
}

// Unit quaternion scaled by 100, as sent on the wire.
struct Heading {
    std::int32_t x = 0, y = 0, z = 0, w = 100;
    bool operator==(const Heading& o) const {
        return x == o.x && y == o.y && z == o.z && w == o.w;
    }
};
inline constexpr Heading kHeadingIdentity{0, 0, 0, 100};

inline Heading headingFromQuaternion(float qx, float qy, float qz, float qw) {
    return Heading{roundToInt(qx * 100.0f), roundToInt(qy * 100.0f),
                   roundToInt(qz * 100.0f), roundToInt(qw * 100.0f)};
}

// Z-up yaw quaternion (0 faces +X east, +PI/2 faces +Y north).
inline Heading headingFromYaw(float yawRadians) {
    const float half = yawRadians * 0.5f;
    return Heading{0, 0, roundToInt(std::sin(half) * 100.0f),
                   roundToInt(std::cos(half) * 100.0f)};
}

// Z-up quaternion facing (fx,fy,fz), world up +Z (yaw around +Z then
// pitch around local +Y). Degenerate vector -> IDENTITY.
inline Heading headingFromForward(float fx, float fy, float fz) {
    const float len = std::sqrt(fx * fx + fy * fy + fz * fz);
    if (len <= 1e-5f) return kHeadingIdentity;
    const float nx = fx / len;
    const float ny = fy / len;
    float nz = fz / len;
    nz = nz < -1.0f ? -1.0f : (nz > 1.0f ? 1.0f : nz);
    const float halfYaw = std::atan2(ny, nx) * 0.5f;
    const float halfPitch = -std::asin(nz) * 0.5f;
    const float sz = std::sin(halfYaw), cz = std::cos(halfYaw);
    const float sy = std::sin(halfPitch), cy = std::cos(halfPitch);
    return Heading{roundToInt(-sz * sy * 100.0f),
                   roundToInt(cz * sy * 100.0f),
                   roundToInt(sz * cy * 100.0f),
                   roundToInt(cz * cy * 100.0f)};
}

struct SpatialUpdate {
    GlobalPos speakerPos;
    Heading speakerHeading;
    GlobalPos listenerPos;
    Heading listenerHeading;
    bool operator==(const SpatialUpdate& o) const {
        return speakerPos == o.speakerPos &&
               speakerHeading == o.speakerHeading &&
               listenerPos == o.listenerPos &&
               listenerHeading == o.listenerHeading;
    }
};

// Exact wire frame: {"sp":{...},"sh":{...},"lp":{...},"lh":{...}}
inline std::string spatialFrame(const SpatialUpdate& u) {
    auto pos = [](const GlobalPos& p) {
        return "{\"x\":" + std::to_string(p.x) +
               ",\"y\":" + std::to_string(p.y) +
               ",\"z\":" + std::to_string(p.z) + "}";
    };
    auto head = [](const Heading& h) {
        return "{\"x\":" + std::to_string(h.x) +
               ",\"y\":" + std::to_string(h.y) +
               ",\"z\":" + std::to_string(h.z) +
               ",\"w\":" + std::to_string(h.w) + "}";
    };
    return "{\"sp\":" + pos(u.speakerPos) +
           ",\"sh\":" + head(u.speakerHeading) +
           ",\"lp\":" + pos(u.listenerPos) +
           ",\"lh\":" + head(u.listenerHeading) + "}";
}

// Latest-wins single slot + 100 ms ticker gate. offer() is cheap at
// render cadence; poll() at ticker cadence returns the frame to
// send only when a pose is pending and differs from the last sent;
// the caller marks it sent only on a successful data-channel send
// (a failed send leaves lastSent untouched, so it retries next tick).
class SpatialPoseGate {
  public:
    void offer(const SpatialUpdate& update) { pending_ = update; }
    std::optional<SpatialUpdate> poll() const {
        if (!pending_) return std::nullopt;
        if (lastSent_ && *pending_ == *lastSent_) return std::nullopt;
        return pending_;
    }
    void markSent(const SpatialUpdate& update) { lastSent_ = update; }

  private:
    std::optional<SpatialUpdate> pending_;
    std::optional<SpatialUpdate> lastSent_;
};

// Speaker position fallback: avatar position when known, else the
// region-reported agent position; neither -> no spatial push.
inline std::optional<GlobalPos> resolveSpeakerPos(
    std::uint64_t regionHandle,
    const std::optional<std::array<float, 3>>& avatarPos,
    const std::optional<std::array<float, 3>>& regionPos) {
    const auto& chosen = avatarPos ? avatarPos : regionPos;
    if (!chosen) return std::nullopt;
    return globalPosFromRegionHandle(regionHandle, (*chosen)[0],
                                     (*chosen)[1], (*chosen)[2]);
}

// Listener pose: ears-at-camera uses the camera eye/forward when
// both are known; otherwise the listener is the speaker pose.
inline SpatialUpdate resolveSpatialUpdate(
    const GlobalPos& speakerPos, const Heading& speakerHeading,
    bool earsAtCamera, const std::optional<GlobalPos>& cameraPos,
    const std::optional<Heading>& cameraHeading) {
    if (earsAtCamera && cameraPos && cameraHeading) {
        return SpatialUpdate{speakerPos, speakerHeading, *cameraPos,
                             *cameraHeading};
    }
    return SpatialUpdate{speakerPos, speakerHeading, speakerPos,
                         speakerHeading};
}

// --- (3) Spatial auto-rejoin ----------------------------------------------

enum class VoiceAvailability { Unknown,
                               WebRtc,
                               Unavailable };
enum class ChannelKind { None,
                         Local,
                         Multiagent };

// Join intent: joining Local sets spatialJoinDesired; joining
// Multiagent clears it. Explicit leave and disconnect clear it;
// region entry and parcel-voice-disabled do NOT.
inline bool spatialJoinDesiredAfterJoin(ChannelKind spec) {
    return spec == ChannelKind::Local;
}

// Region entry: a Multiagent call is preserved across the crossing;
// a spatial session disconnects cleanly, intent kept for rejoin.
enum class RegionEntryAction { PreserveMultiagent,
                               LeaveSpatialKeepIntent };
inline RegionEntryAction onRegionEnteredAction(ChannelKind activeSpec) {
    return activeSpec == ChannelKind::Multiagent
               ? RegionEntryAction::PreserveMultiagent
               : RegionEntryAction::LeaveSpatialKeepIntent;
}

// Parcel voice info arriving (refreshParcelVoice / pending info
// after SimulatorFeatures): what the controller does with it.
enum class ParcelVoiceAction {
    Ignore,                // multiagent active, no intent, or stale gen
    StashPending,          // availability Unknown: wait for features
    ApplyForSpatial,       // WebRtc: join/switch/leave per parcel info
    LeaveSpatialKeepIntent // Unavailable while Local is active
};
inline ParcelVoiceAction onParcelVoiceAction(bool generationCurrent,
                                             ChannelKind activeSpec,
                                             bool spatialJoinDesired,
                                             VoiceAvailability availability) {
    if (!generationCurrent) return ParcelVoiceAction::Ignore;
    if (activeSpec == ChannelKind::Multiagent || !spatialJoinDesired)
        return ParcelVoiceAction::Ignore;
    switch (availability) {
    case VoiceAvailability::Unknown:
        return ParcelVoiceAction::StashPending;
    case VoiceAvailability::WebRtc:
        return ParcelVoiceAction::ApplyForSpatial;
    case VoiceAvailability::Unavailable:
        return activeSpec == ChannelKind::Local
                   ? ParcelVoiceAction::LeaveSpatialKeepIntent
                   : ParcelVoiceAction::Ignore;
    }
    return ParcelVoiceAction::Ignore;
}

// Applying parcel info to spatial voice. Voice is disabled when the
// channel URI is empty, or a non-empty server type is not "webrtc".
inline bool parcelVoiceDisabled(const std::string& channelUri,
                                const std::string& voiceServerType) {
    return channelUri.empty() ||
           (!voiceServerType.empty() &&
            voiceServerType != kWebRtcVoiceServerType);
}

enum class ApplyParcelAction {
    Ignore,           // stale gen / no intent / multiagent active
    LeaveKeepIntent,  // parcel voice disabled while Local active
    NoOpDisabled,     // disabled and nothing to leave
    AlreadyOnChannel, // connected Local on the same channelUri
    JoinLocal         // (re)join; parcelLocalId 0 -> nullopt
};
struct ApplyParcelDecision {
    ApplyParcelAction action;
    std::optional<std::int32_t> parcelLocalId;
};
inline ApplyParcelDecision applyParcelVoiceForSpatial(
    bool generationCurrent, bool spatialJoinDesired,
    ChannelKind activeSpec, bool sessionConnected,
    const std::optional<std::string>& activeChannelUri,
    const std::string& channelUri, const std::string& voiceServerType,
    std::int32_t parcelLocalId) {
    if (!generationCurrent || !spatialJoinDesired ||
        activeSpec == ChannelKind::Multiagent)
        return {ApplyParcelAction::Ignore, std::nullopt};
    if (parcelVoiceDisabled(channelUri, voiceServerType)) {
        return {activeSpec == ChannelKind::Local
                    ? ApplyParcelAction::LeaveKeepIntent
                    : ApplyParcelAction::NoOpDisabled,
                std::nullopt};
    }
    if (activeSpec == ChannelKind::Local && sessionConnected &&
        activeChannelUri && *activeChannelUri == channelUri)
        return {ApplyParcelAction::AlreadyOnChannel, std::nullopt};
    return {ApplyParcelAction::JoinLocal,
            parcelLocalId != 0
                ? std::optional<std::int32_t>(parcelLocalId)
                : std::nullopt};
}

// --- (4) Reactive mute ------------------------------------------------------

// One muted flag drives both the UI and the mic. User toggles set
// it either way; an inbound self moderator-mute sets it true; a
// moderator unmute NEVER clears it (only the user unmutes).
struct MuteState {
    bool muted = false;
    bool micEnabled() const { return !muted; }
    void setUserMuted(bool m) { muted = m; }
    void onSelfModeratorMuted(bool moderatorMuted) {
        if (moderatorMuted) muted = true;
    }
};

// A newly created/swapped audio track inherits the current mic
// enabled state (PR62: track.setEnabled(microphoneEnabled), and a
// voice-processing swap preserves it across the sender track swap;
// listen-only peers with no sender are skipped).
inline bool trackEnabledOnCreate(bool microphoneEnabled) {
    return microphoneEnabled;
}
enum class ProcessingSwapAction {
    SkipClosedOrListenOnly, // closed peer, or no audio sender yet
    SwapTrackPreserveMute   // new source/track, same enabled state
};
inline ProcessingSwapAction applyVoiceProcessingAction(bool peerClosed,
                                                       bool hasAudioSender) {
    return (peerClosed || !hasAudioSender)
               ? ProcessingSwapAction::SkipClosedOrListenOnly
               : ProcessingSwapAction::SwapTrackPreserveMute;
}

// --- Self-test (authored checks; not wired into the app) -------------------

inline int runVoiceParityPolicySelfTest() {
    int failures = 0;
    auto check = [&failures](bool ok) {
        if (!ok) ++failures;
    };

    // (1) TURN/ICE.
    check(defaultStunServers(std::string("agni")).size() == 3);
    check(defaultStunServers(std::string("agni"))[0].urls[0] ==
          "stun:stun1.agni.secondlife.io:3478");
    check(defaultStunServers(std::string(" ADITI ")).size() == 2);
    check(defaultStunServers(std::nullopt).empty());
    check(defaultStunServers(std::string("  ")).empty());
    const IceServerConfig turn{{"turn:relay.secondlife.io:3478?transport=udp"},
                               std::string("turn-user"),
                               std::string("turn-pass")};
    check(chooseInitialIceServers({turn}, std::string("agni")).size() == 1);
    check(chooseInitialIceServers({}, std::string("agni")).size() == 3);
    check(cacheProvisionedIceServers({}, {turn}).size() == 1);
    check(cacheProvisionedIceServers({turn}, {}).size() == 1);
    check(shouldApplyProvisionedToPeer({turn}, false));
    check(!shouldApplyProvisionedToPeer({}, false));
    check(!shouldApplyProvisionedToPeer({turn}, true));
    const RtcIceServer rtcTurn = toRtcIceServer(turn);
    check(rtcTurn.username && *rtcTurn.username == "turn-user");
    check(rtcTurn.password && *rtcTurn.password == "turn-pass");
    const RtcIceServer rtcStun =
        toRtcIceServer(defaultStunServers(std::string("agni"))[0]);
    check(!rtcStun.username && !rtcStun.password);
    const RtcConfigPolicy policy;
    check(policy.continualGatheringPolicy ==
          ContinualGatheringPolicy::GatherContinually);
    check(policy.bundlePolicy == BundlePolicy::MaxBundle);
    check(policy.rtcpMuxPolicy == RtcpMuxPolicy::Require);
    check(shouldRetryIceOnce(false, false, true, true, false));
    check(!shouldRetryIceOnce(true, false, true, true, false));
    check(!shouldRetryIceOnce(false, true, true, true, false));
    check(!shouldRetryIceOnce(false, false, false, true, false));
    check(!shouldRetryIceOnce(false, false, true, false, false));
    check(!shouldRetryIceOnce(false, false, true, true, true));

    // (2) Spatial poses (PR62 test vectors).
    check(kPositionUpdateIntervalMs == 100);
    const std::uint64_t handle = (256000ull << 32) | 512000ull;
    const GlobalPos gp =
        globalPosFromRegionHandle(handle, 128.5f, 64.25f, 22.0f);
    check(gp == GlobalPos{25612850, 51206425, 2200});
    check(headingFromYaw(0.0f) == Heading{0, 0, 0, 100});
    check(headingFromYaw(1.57079632679f) == Heading{0, 0, 71, 71});
    check(headingFromForward(1.0f, 0.0f, 0.0f) == Heading{0, 0, 0, 100});
    check(headingFromForward(0.0f, 0.0f, 0.0f) == kHeadingIdentity);
    check(headingFromForward(0.0f, 1.0f, 0.0f) == Heading{0, 0, 71, 71});
    check(headingFromQuaternion(0.0f, 0.0f, 0.7071f, 0.7071f) ==
          Heading{0, 0, 71, 71});
    const SpatialUpdate upd{gp, kHeadingIdentity, gp, kHeadingIdentity};
    check(spatialFrame(upd) ==
          "{\"sp\":{\"x\":25612850,\"y\":51206425,\"z\":2200},"
          "\"sh\":{\"x\":0,\"y\":0,\"z\":0,\"w\":100},"
          "\"lp\":{\"x\":25612850,\"y\":51206425,\"z\":2200},"
          "\"lh\":{\"x\":0,\"y\":0,\"z\":0,\"w\":100}}");
    SpatialPoseGate gate;
    check(!gate.poll().has_value());
    gate.offer(upd);
    check(gate.poll().has_value());
    gate.markSent(upd);
    gate.offer(upd); // unchanged: no duplicate frame
    check(!gate.poll().has_value());
    SpatialUpdate moved = upd;
    moved.listenerPos = globalPosFromRegionHandle(handle, 130.0f, 64.25f,
                                                  24.0f);
    gate.offer(moved);
    check(gate.poll().has_value());
    check(resolveSpeakerPos(handle, std::array<float, 3>{128.5f, 64.25f, 22.0f},
                            std::nullopt) == gp);
    check(!resolveSpeakerPos(handle, std::nullopt, std::nullopt).has_value());
    const SpatialUpdate ears = resolveSpatialUpdate(
        gp, kHeadingIdentity, true, moved.listenerPos, kHeadingIdentity);
    check(ears.listenerPos == moved.listenerPos);
    const SpatialUpdate noCam = resolveSpatialUpdate(
        gp, kHeadingIdentity, true, std::nullopt, std::nullopt);
    check(noCam.listenerPos == gp);

    // (3) Auto-rejoin.
    check(spatialJoinDesiredAfterJoin(ChannelKind::Local));
    check(!spatialJoinDesiredAfterJoin(ChannelKind::Multiagent));
    check(onRegionEnteredAction(ChannelKind::Multiagent) ==
          RegionEntryAction::PreserveMultiagent);
    check(onRegionEnteredAction(ChannelKind::Local) ==
          RegionEntryAction::LeaveSpatialKeepIntent);
    check(onParcelVoiceAction(true, ChannelKind::None, true,
                              VoiceAvailability::Unknown) ==
          ParcelVoiceAction::StashPending);
    check(onParcelVoiceAction(true, ChannelKind::None, true,
                              VoiceAvailability::WebRtc) ==
          ParcelVoiceAction::ApplyForSpatial);
    check(onParcelVoiceAction(true, ChannelKind::Local, true,
                              VoiceAvailability::Unavailable) ==
          ParcelVoiceAction::LeaveSpatialKeepIntent);
    check(onParcelVoiceAction(true, ChannelKind::Multiagent, true,
                              VoiceAvailability::WebRtc) ==
          ParcelVoiceAction::Ignore);
    check(onParcelVoiceAction(false, ChannelKind::None, true,
                              VoiceAvailability::WebRtc) ==
          ParcelVoiceAction::Ignore);
    check(parcelVoiceDisabled("", "webrtc"));
    check(parcelVoiceDisabled("sip:x", "vivox"));
    check(!parcelVoiceDisabled("sip:x", ""));
    check(!parcelVoiceDisabled("sip:x", "webrtc"));
    check(applyParcelVoiceForSpatial(true, true, ChannelKind::None, false,
                                     std::nullopt, "sip:b", "webrtc", 10)
              .action == ApplyParcelAction::JoinLocal);
    check(applyParcelVoiceForSpatial(true, true, ChannelKind::None, false,
                                     std::nullopt, "sip:b", "webrtc", 0)
              .parcelLocalId == std::nullopt);
    check(applyParcelVoiceForSpatial(true, true, ChannelKind::Local, true,
                                     std::string("sip:b"), "sip:b",
                                     "webrtc", 10)
              .action == ApplyParcelAction::AlreadyOnChannel);
    check(applyParcelVoiceForSpatial(true, true, ChannelKind::Local, true,
                                     std::string("sip:a"), "", "webrtc", 10)
              .action == ApplyParcelAction::LeaveKeepIntent);
    check(applyParcelVoiceForSpatial(true, true, ChannelKind::None, false,
                                     std::nullopt, "", "webrtc", 10)
              .action == ApplyParcelAction::NoOpDisabled);
    check(applyParcelVoiceForSpatial(true, false, ChannelKind::None, false,
                                     std::nullopt, "sip:b", "webrtc", 10)
              .action == ApplyParcelAction::Ignore);

    // (4) Reactive mute.
    MuteState mute;
    check(!mute.muted && mute.micEnabled());
    mute.setUserMuted(true);
    check(mute.muted && !mute.micEnabled());
    mute.setUserMuted(false);
    check(!mute.muted && mute.micEnabled());
    mute.onSelfModeratorMuted(true);
    check(mute.muted && !mute.micEnabled());
    mute.onSelfModeratorMuted(false); // never unmutes the local mic
    check(mute.muted && !mute.micEnabled());
    check(trackEnabledOnCreate(false) == false);
    check(applyVoiceProcessingAction(false, true) ==
          ProcessingSwapAction::SwapTrackPreserveMute);
    check(applyVoiceProcessingAction(false, false) ==
          ProcessingSwapAction::SkipClosedOrListenOnly);
    check(applyVoiceProcessingAction(true, true) ==
          ProcessingSwapAction::SkipClosedOrListenOnly);

    return failures;
}

} // namespace linkpoint::voice_parity
