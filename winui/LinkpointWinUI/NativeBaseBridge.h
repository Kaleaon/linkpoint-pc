// NativeBaseBridge.h — Network-rate C-ABI bridge to the linkpoint-base
// mingwX64 shared library (linkpoint_base.dll) for LinkpointWinUI.
//
// Architectural invariants (README.md):
//  - Every call across the linkpoint-base C ABI runs at network rate
//    (login, logout, chat/IM send, capability refresh, event poll),
//    NEVER per rendered frame.
//  - Dynamically loads linkpoint_base.dll beside LinkpointWinUI.exe on
//    Windows via LoadLibraryW/GetProcAddress so the shell stays unpackaged
//    and self-contained without requiring a JRE or Visual Studio runtime.
//  - Wires LoginMfaPolicy.h, CapsGonePolicy.h, and SeedCapsHandoverPolicy.h
//    directly into login, capability-gone 404, and seed-cap handover paths.
#pragma once

#include <cstdint>
#include <functional>
#include <optional>
#include <string>
#include <utility>
#include <vector>

#include "CapsGonePolicy.h"
#include "LoginMfaPolicy.h"
#include "SeedCapsHandoverPolicy.h"

#ifdef _WIN32
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#endif

namespace linkpoint::native_bridge {

inline constexpr std::uint32_t kLinkpointBaseAbiVersion = 1u;

// C-ABI exported function pointer signatures matching the linkpoint-base
// mingwX64 DLL boundary. Strings are UTF-8 null-terminated; callers own
// output buffers and pass their byte capacities.
extern "C" {
using LpAbiVersionFn = std::uint32_t (*)();
using LpLoginFn = std::int32_t (*)(
    const char* gridUriUtf8,
    const char* usernameUtf8,
    const char* passwordUtf8,
    const char* mfaTokenUtf8,
    const char* mfaHashUtf8,
    const char* startLocationUtf8,
    char* outErrorReasonUtf8,
    std::size_t outErrorReasonCap,
    char* outErrorCodeUtf8,
    std::size_t outErrorCodeCap,
    char* outMfaHashUtf8,
    std::size_t outMfaHashCap,
    char* outRegionNameUtf8,
    std::size_t outRegionNameCap);
using LpLogoutFn = std::int32_t (*)();
using LpSendLocalChatFn = std::int32_t (*)(std::int32_t channel, const char* messageUtf8);
using LpSendImFn = std::int32_t (*)(const char* peerIdUtf8, const char* messageUtf8);
using LpPollEventsFn = std::int32_t (*)(char* outJsonUtf8, std::size_t outJsonCap);
}

struct BaseCAbiTable {
    LpAbiVersionFn abiVersion = nullptr;
    LpLoginFn login = nullptr;
    LpLogoutFn logout = nullptr;
    LpSendLocalChatFn sendLocalChat = nullptr;
    LpSendImFn sendIm = nullptr;
    LpPollEventsFn pollEvents = nullptr;

    bool isComplete() const {
        return abiVersion != nullptr && login != nullptr && logout != nullptr &&
               sendLocalChat != nullptr && sendIm != nullptr && pollEvents != nullptr;
    }
};

struct LoginRequest {
    std::string gridName;
    std::string gridUri;
    std::string username;
    std::string password;
    std::u16string rawMfaToken;
    std::optional<std::u16string> storedMfaHash;
    std::string startLocation = "last";
    bool rememberMfaDevice = true;
};

struct LoginOutcome {
    bool succeeded = false;
    bool needsMfaChallenge = false;
    bool rejectedMfaCode = false;
    std::string regionName;
    std::u16string resolvedReason;
    std::u16string errorCode;
    std::optional<std::u16string> updatedMfaHash;
};

struct ChatMessageEvent {
    std::string senderName;
    std::string text;
    std::int32_t channel = 0;
    bool isSystem = false;
};

struct InstantMessageEvent {
    std::string peerId;
    std::string peerName;
    std::string text;
    bool outgoing = false;
};

struct FriendPresenceEntry {
    std::string avatarId;
    std::string displayName;
    bool online = false;
};

struct CapabilityStatus {
    bool seedConsumed = false;
    bool seedActive = false;
    int goneProbes = 0;
    std::string lastNotice;
};

// UTF-8 / UTF-16 BMP conversion helpers (ASCII + BMP code points).
inline std::string u16ToUtf8(const std::u16string& input) {
    std::string out;
    out.reserve(input.size());
    for (char16_t ch : input) {
        if (ch < 0x80u) {
            out.push_back(static_cast<char>(ch));
        } else if (ch < 0x800u) {
            out.push_back(static_cast<char>(0xC0u | (ch >> 6)));
            out.push_back(static_cast<char>(0x80u | (ch & 0x3Fu)));
        } else {
            out.push_back(static_cast<char>(0xE0u | (ch >> 12)));
            out.push_back(static_cast<char>(0x80u | ((ch >> 6) & 0x3Fu)));
            out.push_back(static_cast<char>(0x80u | (ch & 0x3Fu)));
        }
    }
    return out;
}

inline std::u16string utf8ToU16(const std::string& input) {
    std::u16string out;
    out.reserve(input.size());
    std::size_t i = 0;
    while (i < input.size()) {
        const auto c = static_cast<unsigned char>(input[i]);
        if (c < 0x80u) {
            out.push_back(static_cast<char16_t>(c));
            ++i;
        } else if ((c & 0xE0u) == 0xC0u && i + 1 < input.size()) {
            const auto c1 = static_cast<unsigned char>(input[i + 1]);
            out.push_back(static_cast<char16_t>(((c & 0x1Fu) << 6) | (c1 & 0x3Fu)));
            i += 2;
        } else if ((c & 0xF0u) == 0xE0u && i + 2 < input.size()) {
            const auto c1 = static_cast<unsigned char>(input[i + 1]);
            const auto c2 = static_cast<unsigned char>(input[i + 2]);
            out.push_back(static_cast<char16_t>(
                ((c & 0x0Fu) << 12) | ((c1 & 0x3Fu) << 6) | (c2 & 0x3Fu)));
            i += 3;
        } else {
            out.push_back(u'?');
            ++i;
        }
    }
    return out;
}

class NativeBaseBridge {
  public:
    NativeBaseBridge() = default;
    ~NativeBaseBridge() { unloadDll(); }

    NativeBaseBridge(const NativeBaseBridge&) = delete;
    NativeBaseBridge& operator=(const NativeBaseBridge&) = delete;

    // Bind an explicit C-ABI table (used by automated tests or static linkage).
    bool bindTable(const BaseCAbiTable& table) {
        if (!table.isComplete()) {
            return false;
        }
        if (table.abiVersion() != kLinkpointBaseAbiVersion) {
            return false;
        }
        abi_ = table;
        bound_ = true;
        return true;
    }

    // Attempt dynamic loading of linkpoint_base.dll beside LinkpointWinUI.exe.
    // Returns false cleanly when the DLL is not yet staged, allowing the shell
    // to stay runnable and report honest bridge status.
    bool loadDll(const std::wstring& dllPath = L"linkpoint_base.dll") {
#ifdef _WIN32
        unloadDll();
        HMODULE mod = ::LoadLibraryW(dllPath.c_str());
        if (!mod) {
            return false;
        }
        BaseCAbiTable table;
        table.abiVersion = reinterpret_cast<LpAbiVersionFn>(
            ::GetProcAddress(mod, "linkpoint_base_abi_version"));
        table.login = reinterpret_cast<LpLoginFn>(
            ::GetProcAddress(mod, "linkpoint_base_login"));
        table.logout = reinterpret_cast<LpLogoutFn>(
            ::GetProcAddress(mod, "linkpoint_base_logout"));
        table.sendLocalChat = reinterpret_cast<LpSendLocalChatFn>(
            ::GetProcAddress(mod, "linkpoint_base_send_local_chat"));
        table.sendIm = reinterpret_cast<LpSendImFn>(
            ::GetProcAddress(mod, "linkpoint_base_send_im"));
        table.pollEvents = reinterpret_cast<LpPollEventsFn>(
            ::GetProcAddress(mod, "linkpoint_base_poll_events"));
        if (!bindTable(table)) {
            ::FreeLibrary(mod);
            return false;
        }
        dllHandle_ = mod;
        return true;
#else
        (void)dllPath;
        return false;
#endif
    }

    void unloadDll() {
        bound_ = false;
        abi_ = {};
#ifdef _WIN32
        if (dllHandle_ != nullptr) {
            ::FreeLibrary(dllHandle_);
            dllHandle_ = nullptr;
        }
#endif
    }

    bool isLoaded() const { return bound_; }
    std::uint64_t networkCallCount() const { return networkCalls_; }
    const CapabilityStatus& capabilityStatus() const { return capsStatus_; }

    // Network-rate login invocation enforcing LoginMfaPolicy.h sanitization,
    // failure-reason resolution, rejected-code detection, and remember-me hash.
    LoginOutcome login(const LoginRequest& req,
                       const std::vector<std::u16string>& knownReasons = {
                           u"key", u"presence", u"mfa_failure", u"update", u"tos"}) {
        LoginOutcome outcome;
        const std::u16string sanitizedToken =
            linkpoint::login_mfa::sanitizeMfaToken(req.rawMfaToken);
        const std::optional<std::u16string> effectiveHash =
            linkpoint::login_mfa::normalizeMfaHash(req.storedMfaHash);

        if (!bound_) {
            outcome.succeeded = false;
            outcome.errorCode = u"bridge_not_loaded";
            outcome.resolvedReason = linkpoint::login_mfa::resolveFailureReason(
                u"bridge_not_loaded", outcome.errorCode, knownReasons);
            return outcome;
        }

        ++networkCalls_;
        char reasonBuf[256] = {};
        char codeBuf[128] = {};
        char hashBuf[256] = {};
        char regionBuf[256] = {};

        const std::string tokenUtf8 = u16ToUtf8(sanitizedToken);
        const std::string hashUtf8 = effectiveHash ? u16ToUtf8(*effectiveHash) : std::string{};
        const std::int32_t rc = abi_.login(
            req.gridUri.c_str(),
            req.username.c_str(),
            req.password.c_str(),
            tokenUtf8.c_str(),
            hashUtf8.c_str(),
            req.startLocation.c_str(),
            reasonBuf, sizeof(reasonBuf),
            codeBuf, sizeof(codeBuf),
            hashBuf, sizeof(hashBuf),
            regionBuf, sizeof(regionBuf));

        const std::u16string rawReason = utf8ToU16(reasonBuf);
        const std::u16string rawCode = utf8ToU16(codeBuf);
        const std::optional<std::u16string> returnedHash =
            hashBuf[0] != '\0' ? std::optional<std::u16string>(utf8ToU16(hashBuf))
                               : std::nullopt;

        if (rc == 0) {
            outcome.succeeded = true;
            outcome.regionName = regionBuf[0] != '\0' ? std::string(regionBuf) : req.gridName;
            outcome.updatedMfaHash = linkpoint::login_mfa::resolveStoredMfaHash(
                req.rememberMfaDevice, returnedHash);
            capsStatus_.seedConsumed = false;
            capsStatus_.seedActive = true;
            capsStatus_.goneProbes = 0;
            capsStatus_.lastNotice.clear();
            return outcome;
        }

        outcome.succeeded = false;
        outcome.errorCode = rawCode;
        outcome.resolvedReason = linkpoint::login_mfa::resolveFailureReason(
            rawReason, rawCode, knownReasons);
        outcome.rejectedMfaCode = linkpoint::login_mfa::isRejectedMfaCode(
            rawCode, outcome.resolvedReason, req.rawMfaToken);
        outcome.needsMfaChallenge =
            outcome.resolvedReason == u"mfa_failure" || rawCode == u"mfa_required" ||
            rawCode == u"mfa_failed";
        return outcome;
    }

    bool logout() {
        if (!bound_) {
            return false;
        }
        ++networkCalls_;
        const auto teardown = linkpoint::caps_gone::teardownCaps();
        if (teardown.clearCapabilities) {
            capsStatus_.seedActive = false;
            capsStatus_.seedConsumed = false;
        }
        return abi_.logout() == 0;
    }

    bool sendLocalChat(std::int32_t channel, const std::string& message) {
        if (!bound_ || message.empty()) {
            return false;
        }
        ++networkCalls_;
        return abi_.sendLocalChat(channel, message.c_str()) == 0;
    }

    bool sendInstantMessage(const std::string& peerId, const std::string& message) {
        if (!bound_ || peerId.empty() || message.empty()) {
            return false;
        }
        ++networkCalls_;
        return abi_.sendIm(peerId.c_str(), message.c_str()) == 0;
    }

    // Applies SeedCapsHandoverPolicy.h so a consumed seed capability is never
    // re-POSTed on network handover, reusing existing caps instead.
    linkpoint::seed_handover::RebindCapsAction onNetworkHandover(
        bool hasCachedCaps,
        bool hasEventQueueGet = true,
        bool capsJobActive = false) {
        const auto action = linkpoint::seed_handover::rebindCapsAction(
            hasCachedCaps, hasEventQueueGet, capsJobActive,
            capsStatus_.seedActive, capsStatus_.seedConsumed);
        if (action == linkpoint::seed_handover::RebindCapsAction::FetchSeed) {
            capsStatus_.seedConsumed = true;
        }
        return action;
    }

    // Applies CapsGonePolicy.h on HTTP 404/410 from a seed or capability fetch.
    linkpoint::caps_gone::CapFetchOutcome onCapabilityHttpStatus(int httpStatus) {
        const auto outcome = linkpoint::caps_gone::classifyCapFetch(httpStatus);
        if (outcome == linkpoint::caps_gone::CapFetchOutcome::CapabilityGone) {
            ++capsStatus_.goneProbes;
            capsStatus_.seedConsumed = true;
            capsStatus_.lastNotice =
                capsStatus_.goneProbes >= linkpoint::caps_gone::kMaxSeedGoneProbes
                    ? linkpoint::caps_gone::kSeedGoneDisconnectedNotice
                    : linkpoint::caps_gone::kSeedGoneRestoringNotice;
        }
        return outcome;
    }

  private:
    BaseCAbiTable abi_{};
    bool bound_ = false;
    std::uint64_t networkCalls_ = 0;
    CapabilityStatus capsStatus_{};
#ifdef _WIN32
    HMODULE dllHandle_ = nullptr;
#endif
};

// Self-test exercising C-ABI binding, network-rate accounting, MFA policy wiring,
// capability-gone 404 handling, and seed-cap handover guard.
inline int runNativeBaseBridgeSelfTest() {
    int failures = 0;
    auto check = [&](bool cond) {
        if (!cond) ++failures;
    };

    NativeBaseBridge bridge;
    check(!bridge.isLoaded());

    // Unbound login returns honest bridge_not_loaded failure.
    LoginRequest req;
    req.gridName = "Second Life";
    req.gridUri = "https://login.agni.lindenlab.com/cgi-bin/login.cgi";
    req.username = "Ruth Resident";
    req.password = "secret";
    req.rawMfaToken = u" 123-456 ";
    const auto unbound = bridge.login(req);
    check(!unbound.succeeded);
    check(unbound.errorCode == u"bridge_not_loaded");
    check(bridge.networkCallCount() == 0);

    // Bind a mock C-ABI table and verify MFA token sanitization + hash retention.
    static std::string lastTokenSeen;
    static int nextLoginRc = 0;
    BaseCAbiTable mock{};
    mock.abiVersion = []() -> std::uint32_t { return kLinkpointBaseAbiVersion; };
    mock.login = [](const char*, const char*, const char*, const char* mfaToken,
                    const char*, const char*, char* outReason, std::size_t reasonCap,
                    char* outCode, std::size_t codeCap, char* outHash, std::size_t hashCap,
                    char* outRegion, std::size_t regionCap) -> std::int32_t {
        lastTokenSeen = mfaToken ? mfaToken : "";
        if (nextLoginRc != 0) {
            const std::string r = "mfa_failure";
            const std::string c = "mfa_failed";
            if (reasonCap > r.size()) std::copy(r.begin(), r.end(), outReason);
            if (codeCap > c.size()) std::copy(c.begin(), c.end(), outCode);
            return nextLoginRc;
        }
        const std::string h = "hash-abc-123";
        const std::string reg = "Ahern";
        if (hashCap > h.size()) std::copy(h.begin(), h.end(), outHash);
        if (regionCap > reg.size()) std::copy(reg.begin(), reg.end(), outRegion);
        return 0;
    };
    mock.logout = []() -> std::int32_t { return 0; };
    mock.sendLocalChat = [](std::int32_t, const char*) -> std::int32_t { return 0; };
    mock.sendIm = [](const char*, const char*) -> std::int32_t { return 0; };
    mock.pollEvents = [](char*, std::size_t) -> std::int32_t { return 0; };

    check(bridge.bindTable(mock));
    check(bridge.isLoaded());

    nextLoginRc = 0;
    const auto ok = bridge.login(req);
    check(ok.succeeded);
    check(lastTokenSeen == "123456");
    check(ok.regionName == "Ahern");
    check(ok.updatedMfaHash.has_value() && *ok.updatedMfaHash == u"hash-abc-123");
    check(bridge.networkCallCount() == 1);

    // Rejected MFA code path.
    nextLoginRc = -1;
    const auto rejected = bridge.login(req);
    check(!rejected.succeeded);
    check(rejected.needsMfaChallenge);
    check(rejected.rejectedMfaCode);
    check(rejected.resolvedReason == u"mfa_failure");

    // Seed-cap handover reuses existing caps without re-POSTing consumed seed.
    check(bridge.onCapabilityHttpStatus(404) ==
          linkpoint::caps_gone::CapFetchOutcome::CapabilityGone);
    check(bridge.onNetworkHandover(true) ==
          linkpoint::seed_handover::RebindCapsAction::RestartEventQueueOnly);

    // Chat and IM send increment network call counter.
    check(bridge.sendLocalChat(0, "hello world"));
    check(bridge.sendInstantMessage("uuid-1", "hi"));
    check(!bridge.sendLocalChat(0, ""));
    check(bridge.logout());

    return failures;
}

}  // namespace linkpoint::native_bridge
