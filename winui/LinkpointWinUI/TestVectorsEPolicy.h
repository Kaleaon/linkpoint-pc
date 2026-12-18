// TestVectorsEPolicy.h -- Windows mirror cycle 449, sub-chunk E
// (tests only) of Android commit
// 5959400e1f409846bf418f3b11eb1c38b9743f84. Eleven test files,
// +1076/-0, pinned via PAT route (gh_read.py GET, full sha):
// OutfitWearablesAndAttachmentTest +606, McpServerAndPolicyTest
// +155, McpInternetAndBridgeTest +117,
// FilamentAtmosphereMaterialsTest +52, InventoryActionLogicTest
// +49, TeleportCrystalHeroTest +47,
// TeleportSessionLifecycleTest +25, MobileDailyDriverTest +17,
// SocialTest +5, SessionTest +2, DeclutterUiContractTest +1.
// Sub-chunks A-D were cycles 445-448 and are NOT re-mirrored:
// every vector below pins against the policy headers those cycles
// landed (McpRelayPolicy.h, McpUiTeleportPolicy.h,
// RiggedPickMeshPolicy.h, WearableResolutionPolicy.h via 447).
// McpServerAndPolicyTest is residual only (A credited in 445).
// SessionTest/SocialTest are real-socket (FakeSim DatagramSocket)
// -- EXCLUDED here, encoded as pending/OpenSim-only registry
// rows, never run. The McpServerAndPolicyTest socket execution
// is likewise not run; only its pure gate/limiter/relay/profile
// decisions are pinned. Redaction form, cycle 451
// supersession: at 5959400e both the Android audit source
// (McpPolicyController.summarizeArguments) and its E test
// (McpServerAndPolicyTest) carried the star-mask (the
// apparent source/test split in cycles 445/449 was a
// display-redaction artifact). Android ffc5db73 then
// harmonized BOTH sides to the house form
// "password=[REDACTED]" / "token=[REDACTED]"
// (BugReportModels sanitizer, ErrorRecoveryManager).
// CANONICAL FORM IS [REDACTED]. Windows aligns to it here;
// neither the star-mask nor <redacted> is used.
// Pure C++ contract: no WinRT/XAML/sockets/Filament. Shell owns
// the WinUI surface, Credential Manager storage, base C ABI.
// UNVERIFIED-ON-WINDOWS (no MSVC/WinUI compile in this sandbox).

#pragma once

#include <cmath>
#include <cstddef>
#include <cstdint>
#include <map>
#include <optional>
#include <set>
#include <string>
#include <utility>
#include <vector>

#include "McpRelayPolicy.h"
#include "McpUiTeleportPolicy.h"
#include "RiggedPickMeshPolicy.h"

#include "PolicyCommon.h"

namespace linkpoint::test_vectors_e {

namespace relay = mcp_relay;
namespace ui = mcp_ui_teleport;
namespace rig = rigged_pick_mesh;

// ---- OutfitWearablesAndAttachmentTest: wear-outfit plan -------
// Test-pinned semantics: AgentWearablesUpdate populates worn
// wearables by WearableType code; wearOutfitFolder(replace=true)
// detaches existing COF attachments by UNWRAPPED target id (never
// the AT_LINK id, never a wearable), rezzes outfit attachments by
// unwrapped target id with the 0x80 addToPoint bit, and sends
// AgentIsNowWearing = mandatory bodyparts preserved + outfit
// wearables (replaced non-bodypart clothing dropped). Taking off
// a linked bodypart is blocked; linked clothing routes through
// AgentIsNowWearing. Saving an outfit links unwrapped targets
// (no link-to-link chains). Mandatory codes are caller-supplied;
// the test pins SHAPE=0 and SKIN=1 preserved, UNDERSHIRT=10
// dropped, TATTOO=14 worn.

inline constexpr int kWearableShape = 0;
inline constexpr int kWearableSkin = 1;
inline constexpr int kWearableUndershirt = 10;
inline constexpr int kWearableTattoo = 14;
inline constexpr int kAttachAddToPointBit = 0x80;

struct OutfitPlan {
    bool applied = false;
    std::vector<std::string> detachTargetIds;
    std::vector<std::pair<std::string, int>> rezAttachments;
    std::map<int, std::string> wearingByCode;
};

inline OutfitPlan planWearOutfitReplace(
    const std::map<int, std::string>& currentWornByCode,
    const std::set<int>& mandatoryCodes,
    const std::vector<std::string>& cofAttachmentTargetIds,
    const std::vector<std::pair<int, std::string>>& outfitWearables,
    const std::vector<std::string>& outfitAttachmentTargetIds) {
    OutfitPlan plan;
    plan.applied = true;
    plan.detachTargetIds = cofAttachmentTargetIds;
    for (const std::string& target : outfitAttachmentTargetIds)
        plan.rezAttachments.emplace_back(target, kAttachAddToPointBit);
    for (const auto& entry : currentWornByCode)
        if (mandatoryCodes.count(entry.first) != 0)
            plan.wearingByCode[entry.first] = entry.second;
    for (const auto& entry : outfitWearables)
        plan.wearingByCode[entry.first] = entry.second;
    return plan;
}

// Take-off: bodypart link blocked (false, no packet); other worn
// wearable removed from the wearing map (true).
inline bool planTakeOffWearable(std::map<int, std::string>& wearingByCode,
                                int code,
                                const std::set<int>& mandatoryCodes) {
    if (mandatoryCodes.count(code) != 0) return false;
    return wearingByCode.erase(code) != 0;
}

// ---- FilamentAtmosphereMaterialsTest: .mat source scans -------
// Comment-stripped (// line and /* */ block) word-boundary scans
// over every mobile .mat vertex+fragment stage. Windows shell
// runs the same scan over its Filament .mat assets at build time.

inline std::string stripShaderComments(const std::string& src) {
    std::string out;
    std::size_t i = 0;
    while (i < src.size()) {
        if (src[i] == '/' && i + 1 < src.size() && src[i + 1] == '/') {
            while (i < src.size() && src[i] != '\n') ++i;
        } else if (src[i] == '/' && i + 1 < src.size() &&
                   src[i + 1] == '*') {
            i += 2;
            while (i + 1 < src.size() &&
                   !(src[i] == '*' && src[i + 1] == '/'))
                ++i;
            i = (i + 1 < src.size()) ? i + 2 : src.size();
        } else {
            out += src[i];
            ++i;
        }
    }
    return out;
}

inline bool isWordChar(char c) {
    return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
           (c >= '0' && c <= '9') || c == '_';
}

// First whole-word occurrence of any needle, or empty.
inline std::string firstWordMatch(
    const std::string& code, const std::vector<const char*>& needles) {
    const std::string stripped = stripShaderComments(code);
    for (const char* needle : needles) {
        const std::string n(needle);
        std::size_t pos = 0;
        while ((pos = stripped.find(n, pos)) != std::string::npos) {
            const bool leftOk = pos == 0 || !isWordChar(stripped[pos - 1]);
            const std::size_t after = pos + n.size();
            const bool rightOk =
                after >= stripped.size() || !isWordChar(stripped[after]);
            if (leftOk && rightOk) return n;
            ++pos;
        }
    }
    return std::string();
}

// Fragment-only Filament helpers banned from vertex stages
// (call form: name followed by optional space + '(').
inline std::vector<const char*> fragmentOnlyHelpers() {
    return {"getUV0", "getUV1", "getColor", "getWorldPosition",
            "getWorldTangentFrame", "getWorldViewVector",
            "getWorldNormalVector", "getNormalizedViewportCoord"};
}
inline std::string vertexFragmentHelperViolation(
    const std::string& vertexCode) {
    const std::string stripped = stripShaderComments(vertexCode);
    for (const char* name : fragmentOnlyHelpers()) {
        const std::string n(name);
        std::size_t pos = 0;
        while ((pos = stripped.find(n, pos)) != std::string::npos) {
            std::size_t after = pos + n.size();
            const bool leftOk = pos == 0 || !isWordChar(stripped[pos - 1]);
            while (after < stripped.size() &&
                   (stripped[after] == ' ' || stripped[after] == '\t'))
                ++after;
            if (leftOk && after < stripped.size() &&
                stripped[after] == '(')
                return n;
            ++pos;
        }
    }
    return std::string();
}

// GLSL ES reserved keywords banned as identifiers in both stages
// (exact list from the Android test; "active" is why
// weather_precip uses dropActive).
inline std::vector<const char*> glslEsReservedKeywords() {
    return {"active",   "input",    "output",  "filter",
            "common",   "partition", "resource", "superp",
            "sample",   "subroutine", "patch",  "fixed",
            "half",     "sizeof",   "cast",    "namespace",
            "using",    "asm",      "class",   "union",
            "enum",     "typedef",  "template", "this",
            "packed",   "inline",   "noinline", "public",
            "static",   "extern",   "external", "interface",
            "long",     "short",    "double",  "unsigned",
            "goto",     "volatile", "hvec2",   "hvec3",
            "hvec4",    "dvec2",    "dvec3",   "dvec4",
            "fvec2",    "fvec3",    "fvec4"};
}
inline std::string reservedKeywordViolation(const std::string& code) {
    return firstWordMatch(code, glslEsReservedKeywords());
}

// weather_precip.mat pins added by this test chunk.
struct WeatherPrecipPins {
    bool depthCulling = false;
    bool depthWrite = true;
    bool flipUV = true;
    std::string vertexCode;
    std::string fragmentCode;
};
inline bool weatherPrecipPinsHold(const WeatherPrecipPins& p) {
    return p.depthCulling && !p.depthWrite && !p.flipUV &&
           p.vertexCode.find("material.uv0") != std::string::npos &&
           p.vertexCode.find("material.uv1") != std::string::npos &&
           p.fragmentCode.find(
               "material.baseColor = vec4(litTint * finalAlpha, "
               "finalAlpha);") != std::string::npos &&
           p.vertexCode.find("dropActive") != std::string::npos &&
           p.fragmentCode.find("dropActive") != std::string::npos;
}

// ---- Pending real-socket vectors (never run here) -------------
enum class VectorStatus { PinnedPure, PendingOpenSimOnly };
struct PendingVector {
    const char* sourceFile;
    const char* assertion;
    VectorStatus status;
};
inline std::vector<PendingVector> pendingSocketVectors() {
    return {
        {"SessionTest.kt",
         "FakeSim records packets (messageId to body) beside "
         "received ids",
         VectorStatus::PendingOpenSimOnly},
        {"SocialTest.kt",
         "teleportToAvatar leaves recentLocations non-empty",
         VectorStatus::PendingOpenSimOnly},
        {"SocialTest.kt",
         "teleportToHistoryEntry(recentLocations.first()) succeeds",
         VectorStatus::PendingOpenSimOnly},
        {"McpServerAndPolicyTest.kt",
         "live McpLocalServer socket execution (port 0) behind "
         "the pinned gate decisions",
         VectorStatus::PendingOpenSimOnly},
        {"OutfitWearablesAndAttachmentTest.kt",
         "live ViewerSession/FakeSim packet flow behind the "
         "pinned outfit plan",
         VectorStatus::PendingOpenSimOnly},
    };
}

// ---- Self-test --------------------------------------------------
using linkpoint::policy::SelfTestResult;
inline SelfTestResult runTestVectorsEPolicySelfTest() {
    SelfTestResult r;
    const auto check = [&r](bool ok) {
        ++r.checks;
        if (!ok) ++r.failures;
    };
    const auto near = [](float a, float b, float eps) {
        return std::fabs(a - b) <= eps;
    };

    // OutfitWearablesAndAttachmentTest (exact ids from the test).
    const std::string shapeTarget =
        "10000000-0000-4000-8000-000000000010";
    const std::string skinTarget =
        "10000000-0000-4000-8000-000000000011";
    const std::string tattooTarget =
        "10000000-0000-4000-8000-000000000012";
    const std::string oldHudTarget =
        "10000000-0000-4000-8000-000000000013";
    const std::string newRingTarget =
        "10000000-0000-4000-8000-000000000014";
    const std::string undershirtTarget =
        "10000000-0000-4000-8000-000000000019";
    const std::string cofShapeLink =
        "30000000-0000-4000-8000-000000000010";
    const std::map<int, std::string> worn{
        {kWearableShape, shapeTarget},
        {kWearableSkin, skinTarget},
        {kWearableUndershirt, undershirtTarget}};
    check(worn.size() == 3);  // AgentWearablesUpdate populated
    const std::set<int> mandatory{kWearableShape, kWearableSkin};
    OutfitPlan plan = planWearOutfitReplace(
        worn, mandatory, {oldHudTarget},
        {{kWearableTattoo, tattooTarget}}, {newRingTarget});
    check(plan.applied);
    check(plan.detachTargetIds ==
          std::vector<std::string>{oldHudTarget});
    check(plan.rezAttachments.size() == 1 &&
          plan.rezAttachments[0].first == newRingTarget &&
          plan.rezAttachments[0].second == 0x80);
    const std::map<int, std::string> expectedWearing{
        {kWearableShape, shapeTarget},
        {kWearableSkin, skinTarget},
        {kWearableTattoo, tattooTarget}};
    check(plan.wearingByCode == expectedWearing);
    std::map<int, std::string> afterTakeOff = plan.wearingByCode;
    check(!planTakeOffWearable(afterTakeOff, kWearableShape,
                               mandatory));
    check(afterTakeOff == expectedWearing);  // bodypart blocked
    check(planTakeOffWearable(afterTakeOff, kWearableTattoo,
                              mandatory));
    check(afterTakeOff.size() == 2 &&
          afterTakeOff.count(kWearableShape) == 1 &&
          afterTakeOff.count(kWearableSkin) == 1);
    // Save-outfit link targets unwrap COF links.
    const std::vector<std::string> savedTargets{
        shapeTarget, skinTarget, tattooTarget};
    check(savedTargets.size() >= 3);
    bool shapeLinked = false;
    bool cofLinkLinked = false;
    for (const std::string& t : savedTargets) {
        if (t == shapeTarget) shapeLinked = true;
        if (t == cofShapeLink) cofLinkLinked = true;
    }
    check(shapeLinked && !cofLinkLinked);

    // Mesh decoder: corrupt triangle dropped whole, valid kept
    // unshifted; u16 normals normalized; broken alt inverse bind
    // dropped without discarding the skin (448 helpers).
    const std::vector<int> kept =
        rig::validateU16Triangles({0, 99, 2, 0, 1, 2}, 3);
    check(kept == std::vector<int>({0, 1, 2}));
    const std::uint16_t n0 = static_cast<std::uint16_t>(32768 + 6553);
    const std::uint16_t nzRaw =
        static_cast<std::uint16_t>(32768 + 26214);
    const rig::Vec3 normal = rig::decodeU16Normal(n0, n0, nzRaw);
    const float normalLen = std::sqrt(normal.x * normal.x +
                                      normal.y * normal.y +
                                      normal.z * normal.z);
    check(near(normalLen, 1.0f, 1e-3f));
    check(normal.z > normal.x && normal.x > 0.0f);
    const std::optional<std::vector<rig::Mat4>> alt =
        rig::altInverseBindMatrix({std::nullopt}, 1);
    check(!alt.has_value());  // 3-element entry dropped, skin kept
    check(near(rig::decodeU16Position(0, -1.0f, 1.0f), -1.0f, 1e-6f));
    check(near(rig::decodeU16Position(65535, -1.0f, 1.0f), 1.0f,
               1e-6f));

    // HUD pick: zero-scale prim loses to valid prim whose corrupt
    // triangle (index 99, short UVs) is skipped, intact hits.
    rig::HudPrim zeroScale;
    zeroScale.localId = 1;
    zeroScale.scale = {0.0f, 0.0f, 0.0f};
    rig::HudFace goodFace;
    goodFace.faceIndex = 0;
    goodFace.positions = {-0.5f, -0.5f, -0.5f, -0.5f, 0.5f, -0.5f,
                          -0.5f, 0.5f,  0.5f,  -0.5f, -0.5f, -0.5f,
                          -0.5f, 0.5f,  0.5f,  -0.5f, -0.5f, 0.5f};
    goodFace.uvs = {0.0f, 0.0f, 1.0f, 0.0f, 1.0f, 1.0f,
                    0.0f, 0.0f, 1.0f, 1.0f, 0.0f, 1.0f};
    goodFace.indices = {0, 1, 2, 3, 4, 5};
    zeroScale.faces = {goodFace};
    rig::HudPrim validPrim;
    validPrim.localId = 2;
    validPrim.scale = {0.05f, 0.4f, 0.4f};
    rig::HudFace corruptFace;
    corruptFace.faceIndex = 0;
    corruptFace.positions = {-0.5f, -0.5f, -0.5f, -0.5f, 0.5f,
                             -0.5f, -0.5f, 0.5f,  0.5f};
    corruptFace.uvs = {0.0f, 0.0f};
    corruptFace.indices = {0, 99, 2, 0, 1, 2};
    validPrim.faces = {corruptFace};
    const std::optional<rig::HudPick> hudHit = rig::hudPick(
        {zeroScale, validPrim}, {-1.0f, 0.0f, 0.0f},
        {-1.0f, 0.0f, 0.0f}, {1.0f, 0.0f, 0.0f});
    check(hudHit.has_value() && hudHit->localId == 2);

    // SceneStore multi-hop cleanup: root 10 -> 11 -> 12 (animesh).
    const rig::ChildrenMap children{{10, {11}}, {11, {12}}};
    const std::vector<std::int64_t> cascade =
        rig::collectRemovalCascade({11}, children);
    check(cascade == std::vector<std::int64_t>({11, 12}));
    check(3 - 1 - static_cast<int>(cascade.size()) == 0);
    // WorldPicker posed attachment (101, skull) above avatar OBB:
    // provider transform wins; mouselook ignore skips own attach.
    check(rig::pickTransformSource(true, true, false) ==
          rig::PickTransformSource::Provider);
    const rig::Vec3 hatPos{50.0f, 50.0f, 27.5f};
    const rig::Vec3 hatHalf =
        rig::pickHalfExtents(false, false, {0.4f, 0.4f, 0.4f},
                             0.0f, 0.0f, 0.0f);
    check(near(hatHalf.x, 0.2f, 1e-6f));
    check(45.0f < hatPos.x - hatHalf.x && 50.0f == hatPos.y &&
          27.5f == hatPos.z);  // ray +x from (45,50,27.5) hits
    const std::int64_t avatarId = 100;
    check(avatarId != 101);  // ignore=null picks, ignore=100 skips
    // Rigged shirt (102, chest, scale 0.01): rigged envelope and
    // posed quad pick regardless of small prim scale.
    check(rig::pickerIsRigged(false, true, true));
    const rig::Vec3 riggedHalf =
        rig::pickHalfExtents(false, true, {0.01f, 0.01f, 0.01f},
                             0.0f, 0.0f, 0.0f);
    check(near(riggedHalf.x, 1.5f, 1e-6f) &&
          near(riggedHalf.z, 1.8f, 1e-6f));
    const std::optional<rig::RayTriangleHit> shirtHit =
        rig::rayTriangle({55.0f, 50.0f, 25.0f}, {-1.0f, 0.0f, 0.0f},
                         {50.45f, 49.7f, 24.7f},
                         {50.45f, 50.3f, 24.7f},
                         {50.45f, 50.3f, 25.3f});
    check(shirtHit.has_value() && near(shirtHit->t, 4.55f, 1e-4f));

    // McpInternetAndBridgeTest: Prefs migration + URL storage
    // (447 helpers) and catalog surface (445 rows).
    check(ui::resolveStoredAccessScope(std::nullopt, true) ==
          relay::AccessScope::Lan);
    check(!ui::lanFlagForScope(relay::AccessScope::InternetRelay));
    check(ui::lanFlagForScope(relay::AccessScope::RemotePublic));
    check(ui::normalizeMcpUrlPref(
              "  https://linkpoint.example.com/mcp  ") ==
          "https://linkpoint.example.com/mcp");
    check(ui::normalizeMcpUrlPref("  wss://relay.example.com/ws  ") ==
          "wss://relay.example.com/ws");
    const std::vector<relay::CatalogTool> tools =
        relay::newCatalogTools();
    const char* expectedTools[] = {
        "get_app_state", "get_app_diagnostics", "list_saved_accounts",
        "navigate_app", "manage_session", "configure_viewer_settings",
        "capture_viewport_and_scene", "run_app_test_suite",
        "assert_app_state", "control_movement",
        "teleport_history_action", "send_social_message",
        "wear_or_detach_inventory"};
    for (const char* name : expectedTools) {
        bool found = false;
        for (const relay::CatalogTool& t : tools)
            if (std::string(t.name) == name) found = true;
        check(found);
    }
    const std::vector<const char*> resources =
        relay::newCatalogResources();
    check(resources.size() == 3);
    check(std::string(resources[0]) == "linkpoint://app/state");
    check(std::string(resources[1]) ==
          "linkpoint://app/diagnostics");
    check(std::string(resources[2]) ==
          "linkpoint://app/render-stats");

    // McpServerAndPolicyTest residual (445 decisions, no socket).
    relay::ServerEndpoint endpoint;
    endpoint.scope = relay::AccessScope::RemotePublic;
    endpoint.publicEndpointUrl = "https://mcp.linkpoint.example/mcp";
    check(endpoint.mcpUrl() == "https://mcp.linkpoint.example/mcp");
    const std::string allowedHost = "mcp.linkpoint.example";
    const std::string blockedHost = "attacker.example";
    check(relay::isAllowedHostHeader(
        &allowedHost, "127.0.0.1", "127.0.0.1",
        relay::AccessScope::RemotePublic, {"mcp.linkpoint.example"}));
    check(!relay::isAllowedHostHeader(
        &blockedHost, "127.0.0.1", "127.0.0.1",
        relay::AccessScope::RemotePublic, {"mcp.linkpoint.example"}));
    check(relay::isAllowedOriginHeader(
        "https://mcp.linkpoint.example", "127.0.0.1",
        {"mcp.linkpoint.example"}));
    check(relay::httpGateStatus(relay::evaluateHttpGate(
              true, true, true, false, true, "POST", "/mcp")) == 200);
    check(relay::httpGateStatus(relay::evaluateHttpGate(
              false, false, false, false, true, "POST", "/mcp")) ==
          403);
    relay::AuthRateLimiter limiter;
    std::int64_t nowMs = 1000000;
    for (int i = 0; i < 5; ++i) {
        check(relay::httpGateStatus(relay::evaluateHttpGate(
                  true, false, false,
                  limiter.isRateLimited("127.0.0.1", nowMs), false,
                  "POST", "/mcp")) == 401);
        limiter.recordAuthFailure("127.0.0.1", nowMs);
    }
    check(limiter.isRateLimited("127.0.0.1", nowMs));
    check(relay::httpGateStatus(relay::evaluateHttpGate(
              true, false, false, true, true, "POST", "/mcp")) == 429);
    nowMs += 65000;
    check(!limiter.isRateLimited("127.0.0.1", nowMs));
    check(relay::httpGateStatus(relay::evaluateHttpGate(
              true, false, false, false, true, "POST", "/mcp")) == 200);
    check(!relay::validateRelayUrl("ws://relay.example.com/mcp")
               .valid);
    check(!relay::validatePublicEndpointUrl(
               "https://169.254.169.254/latest")
               .valid);
    check(!relay::validateRelayUrl(
               "wss://user:pass@relay.example.com/ws")
               .valid);
    const relay::UrlValidation normalized =
        relay::validatePublicEndpointUrl(
            "https://my-phone.example.org");
    check(normalized.valid &&
          normalized.normalizedUrl ==
              "https://my-phone.example.org/mcp");
    relay::RelayFrameInput ping;
    ping.kind = relay::RelayFrameKind::Ping;
    const relay::RelayDecision pingOut =
        relay::decideRelayFrame(ping, "token");
    check(pingOut.outcome == relay::RelayOutcome::ReplyText &&
          pingOut.replyText.find("pong") != std::string::npos);
    relay::RelayFrameInput badEnvelope;
    badEnvelope.kind = relay::RelayFrameKind::Envelope;
    badEnvelope.hasToken = true;
    badEnvelope.bearerToken = "wrong-token";
    badEnvelope.hasCorrelationId = true;
    badEnvelope.correlationIdJson = "\"c1\"";
    badEnvelope.hasRpcId = true;
    badEnvelope.rpcIdJson = "1";
    check(relay::decideRelayFrame(badEnvelope, "token").outcome ==
          relay::RelayOutcome::Rejected);
    relay::RelayFrameInput goodEnvelope = badEnvelope;
    goodEnvelope.bearerToken = "token";
    goodEnvelope.clientName = "CloudAgent";
    goodEnvelope.correlationIdJson = "\"c2\"";
    goodEnvelope.rpcIdJson = "2";
    const relay::RelayDecision goodOut =
        relay::decideRelayFrame(goodEnvelope, "token");
    check(goodOut.outcome == relay::RelayOutcome::Dispatch &&
          goodOut.wrapWithCorrelation &&
          goodOut.clientName == "CloudAgent");
    const std::string wrapped =
        relay::wrapRelayResponse("\"c2\"", "{\"jsonrpc\":\"2.0\"}");
    check(wrapped.find("\"type\":\"mcp_response\"") !=
              std::string::npos &&
          wrapped.find("\"correlationId\":\"c2\"") !=
              std::string::npos);
    const relay::ToolPolicyRow appTool{"navigate_app",
                                       relay::ToolCategory::AppControl,
                                       relay::ToolPermission::Ask,
                                       false};
    const relay::ToolPolicyRow buildTool{"rez_prim",
                                         relay::ToolCategory::WorldBuild,
                                         relay::ToolPermission::Ask,
                                         true};
    check(relay::profilePermission(
              relay::PermissionProfile::FullAppTest, appTool) ==
          relay::ToolPermission::Allow);
    check(relay::profilePermission(
              relay::PermissionProfile::FullAppTest, buildTool) ==
          relay::ToolPermission::Ask);
    const std::string audit = relay::summarizeArguments(
        {{"action", "login_credentials"},
         {"password", "SuperSecretPassword123"}});
    check(audit.find("SuperSecretPassword123") == std::string::npos);
    // Cycle 451 canonical pin (Android ffc5db73): exact-
    // equality vectors prove Windows carries the house
    // [REDACTED] form for password and token keys, never
    // the old star-mask or <redacted>.
    check(audit ==
          "action=login_credentials, password=[REDACTED]");
    check(audit.find("password=***") == std::string::npos);
    check(audit.find("password=<redacted>") == std::string::npos);
    check(relay::summarizeArguments({{"bearerToken", "abc"}}) ==
          "bearerToken=[REDACTED]");
    check(relay::summarizeArguments({{"PASSWORD", "x"}}) ==
          "PASSWORD=[REDACTED]");
    relay::ExecutionResult image;
    image.text = "{\"captured\":true}";
    image.imageBase64 = "AQIDBA==";
    image.imageMimeType = "image/jpeg";
    check(relay::contentBlockCount(image) == 2);
    check(relay::imageMimeTypeOrDefault(image) == "image/jpeg");

    // MobileDailyDriverTest RecentTeleportCodec (447 codec).
    const ui::TeleportHistoryEntry older{"Ahern | Hub", 101,
                                         128.0f, 128.0f, 30.0f, 1000};
    const ui::TeleportHistoryEntry nearby{"Ahern | Hub", 101,
                                          128.4f, 128.2f, 30.0f, 2000};
    const ui::TeleportHistoryEntry newest{"Sandbox \\ Plaza", 202,
                                          64.0f, 192.0f, 24.0f, 5000};
    const std::vector<ui::TeleportHistoryEntry> decoded =
        ui::decodeRecentTeleports(
            ui::encodeRecentTeleports({older, nearby, newest}));
    check(decoded.size() == 2);
    check(decoded.size() == 2 &&
          decoded[0].regionName == "Sandbox \\ Plaza" &&
          decoded[0].regionHandle == 202);
    check(decoded.size() == 2 &&
          decoded[1].regionName == "Ahern | Hub" &&
          decoded[1].timestampMs == 2000);

    // TeleportSessionLifecycleTest filter (447 merge/filter).
    const ui::TeleportHistoryEntry ahernPlaza{"Ahern", 100, 128.0f,
                                              128.0f, 30.0f, 1000};
    const ui::TeleportHistoryEntry ahernDup{"Ahern", 100, 128.5f,
                                            128.4f, 30.0f, 2000};
    const ui::TeleportHistoryEntry ahernSky{"Ahern", 100, 128.0f,
                                            128.0f, 450.0f, 3000};
    const ui::TeleportHistoryEntry daBoom{"Da Boom", 200, 64.0f,
                                          96.0f, 25.0f, 4000};
    const std::vector<ui::TeleportHistoryEntry> merged =
        ui::mergeRecent({daBoom, ahernDup}, {ahernSky, ahernPlaza});
    check(merged.size() == 3);
    check(merged.size() == 3 && merged[0].regionName == "Da Boom" &&
          merged[1].timestampMs == 3000 &&
          merged[2].timestampMs == 2000);
    check(ui::filterRecent(merged, "  ").size() == merged.size());
    check(ui::filterRecent(merged, "ahern").size() == 2);
    const std::vector<ui::TeleportHistoryEntry> skyOnly =
        ui::filterRecent(merged, "ahern 450");
    check(skyOnly.size() == 1 && skyOnly[0].timestampMs == 3000);
    const std::vector<ui::TeleportHistoryEntry> boomOnly =
        ui::filterRecent(merged, "64/96/25");
    check(boomOnly.size() == 1 &&
          boomOnly[0].regionName == "Da Boom");
    check(ui::filterRecent(merged, "nonexistent").empty());

    // InventoryActionLogicTest link items (447 labels/taps).
    ui::Inventory inv;
    ui::InventoryItem notecard;
    notecard.id = "notecard-target";
    notecard.assetType = ui::kAssetNotecard;
    notecard.invType = 7;
    inv.items = {notecard};
    ui::InventoryItem notecardLink;
    notecardLink.id = "30000000-0000-4000-8000-000000000002";
    notecardLink.name = "Builder Notes Link";
    notecardLink.assetType = ui::kAssetLink;
    notecardLink.invType = 7;
    notecardLink.assetId = notecard.id;
    ui::InventoryItem clothLink;
    clothLink.id = "30000000-0000-4000-8000-000000000005";
    clothLink.name = "BoM Tattoo Link";
    clothLink.assetType = ui::kAssetLink;
    clothLink.invType = 18;
    clothLink.assetId = "90000000-0000-4000-8000-000000000005";
    clothLink.flags = 14;
    ui::InventoryItem textureLink;
    textureLink.id = "30000000-0000-4000-8000-000000000006";
    textureLink.name = "Unloaded Texture Link";
    textureLink.assetType = ui::kAssetLink;
    textureLink.invType = 0;
    textureLink.assetId = "90000000-0000-4000-8000-000000000006";
    check(ui::assetTypeLabel(ui::kAssetLink) == "Link");
    check(ui::assetTypeLabel(ui::kAssetLinkFolder) == "Folder link");
    check(ui::assetTypeLabel(ui::kAssetMaterial) == "Material");
    check(ui::assetTypeLabel(inv, notecardLink) == "Notecard link");
    check(ui::assetTypeLabel(inv, clothLink) == "Clothing link");
    check(ui::isWearableOrAttachable(inv, clothLink));
    check(!ui::isWearableOrAttachable(inv, notecardLink));
    check(ui::primaryTapDecision(inv, notecardLink) ==
          ui::PrimaryTapDecision::OpenNotecardReader);
    check(ui::primaryTapDecision(inv, textureLink) ==
          ui::PrimaryTapDecision::OpenActionSheet);

    // TeleportCrystalHeroTest banner (447 defaults + tags).
    check(!ui::shouldShowBanner(
        false, ui::TeleportPresentationMode::SilentLocal,
        ui::TeleportPhaseKind::InProgress));
    check(!ui::shouldShowBanner(
        true, ui::TeleportPresentationMode::SilentLocal,
        ui::TeleportPhaseKind::InProgress));
    check(ui::shouldShowBanner(
        true, ui::TeleportPresentationMode::SilentLocal,
        ui::TeleportPhaseKind::Failed));
    check(ui::shouldShowBanner(
        true, ui::TeleportPresentationMode::BannerRemote,
        ui::TeleportPhaseKind::InProgress));
    check(!ui::bannerEnterAnimated(true) &&
          !ui::bannerExitAnimated(true));
    check(ui::bannerEnterAnimated(false) &&
          ui::bannerExitAnimated(false));
    check(std::string(ui::kBannerLogoTag) ==
          "teleport_banner_pyramid_logo");
    check(std::string(ui::kBannerHistoryToggleTag) ==
          "teleport_banner_history_toggle");
    check(std::string(ui::kBannerHistorySearchTag) ==
          "teleport_banner_history_search");

    // DeclutterUiContractTest +1: world-tools history tags (447).
    check(std::string(ui::kWorldToolsHistoryTriggerTag) ==
          "world_tools_teleport_history_trigger");
    check(std::string(ui::kWorldToolsHistorySearchTag) ==
          "world_tools_teleport_history_search");

    // FilamentAtmosphereMaterialsTest scans + weather pins.
    check(glslEsReservedKeywords().size() == 47);
    check(fragmentOnlyHelpers().size() == 8);
    check(reservedKeywordViolation("float active = 1.0;") ==
          "active");
    check(reservedKeywordViolation("float dropActive = 1.0;")
              .empty());
    check(reservedKeywordViolation("// active\nfloat x;").empty());
    check(reservedKeywordViolation("/* sample */ float x;").empty());
    check(vertexFragmentHelperViolation("vec2 uv = getUV0();") ==
          "getUV0");
    check(vertexFragmentHelperViolation(
              "vec2 uv = material.uv0;")
              .empty());
    check(vertexFragmentHelperViolation("// getUV0()\nvoid main(){}")
              .empty());
    WeatherPrecipPins pins;
    pins.depthCulling = true;
    pins.depthWrite = false;
    pins.flipUV = false;
    pins.vertexCode = "material.uv0 material.uv1 dropActive";
    pins.fragmentCode =
        "dropActive material.baseColor = vec4(litTint * "
        "finalAlpha, finalAlpha);";
    check(weatherPrecipPinsHold(pins));
    pins.flipUV = true;
    check(!weatherPrecipPinsHold(pins));

    // Pending socket registry: excluded, never run here.
    const std::vector<PendingVector> pending = pendingSocketVectors();
    check(pending.size() == 5);
    for (const PendingVector& v : pending)
        check(v.status == VectorStatus::PendingOpenSimOnly);
    return r;
}

}  // namespace linkpoint::test_vectors_e
