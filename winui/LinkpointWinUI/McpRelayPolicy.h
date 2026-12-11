// McpRelayPolicy.h -- Windows mirror cycle 445, sub-chunk A ONLY of
// Android commit 5959400e1f409846bf418f3b11eb1c38b9743f84
// "feat(mcp): add MCP relay client, test runner, and session bridge
// enhancements" (parent e3118eced080e630a28cb6dcabab593f97370035).
// Pinned via PAT route (gh.py GET, GH_LIMIT=1000000). In scope:
// core McpRelayProtocol.kt (new, +268), McpProtocol.kt (+316/-106),
// McpLocalServer.kt (+123/-22), McpPolicyController.kt (+37/-2),
// tests McpServerAndPolicyTest (+155) / McpInternetAndBridgeTest
// (+117, catalog half only; Prefs migration is sub-chunk B+).
// NOT sub-chunks B-E (relay client, test runner, session bridge,
// UI, prefs); PR80 McpBridgeService lifecycle already mirrored in
// cycle 436 (McpBridgeLifecyclePolicy.h) and not re-mirrored.
// Core is a base candidate only (U-67); base untouched. Pure C++
// contract: no WinRT/UI/sockets/HTTP/JSON parser here -- the shell
// supplies parsed frame fields and owns transport (WinHTTP /
// WebSocket); decisions, constants and wire strings live here.
// UNVERIFIED-ON-WINDOWS (no MSVC/WinUI compile in this sandbox).
//
// Windows translation, not a copy: scope summaries name this PC
// (Android: "this Android device or ADB USB forwarding" /
// "passwords never leave Android Keystore" -> Windows Credential
// Manager at wiring time); labels, reason strings, error codes
// and thresholds are exact. Default bind stays 127.0.0.1; LAN /
// REMOTE_PUBLIC / INTERNET_RELAY are explicit opt-ins, matching
// Android. Audit redaction: cycle 451 supersession --
// Android ffc5db73 harmonized McpPolicyController.
// summarizeArguments and its E test to the house form
// "password=[REDACTED]" / "token=[REDACTED]" (BugReportModels
// sanitizer, ErrorRecoveryManager), replacing the 5959400e
// star-mask both sides originally carried. Windows aligns to
// [REDACTED]; neither the star-mask nor <redacted> is used.

#pragma once

#include <cstdint>
#include <map>
#include <string>
#include <utility>
#include <vector>

namespace linkpoint::mcp_relay {

inline constexpr const char* kServerVersion = "1.1.0";  // was 1.0.0
inline constexpr const char* kDefaultLoopbackHost = "127.0.0.1";
inline constexpr int kDefaultPort = 8765;
inline constexpr int kMaxBodyBytes = 64 * 1024;
inline constexpr int kMaxAuthFailures = 5;
inline constexpr std::int64_t kAuthLockoutMs = 60000;
inline constexpr int kMaxWorkers = 8;
inline constexpr int kSocketTimeoutMs = 55000;
inline constexpr std::size_t kClientNameMaxChars = 48;
inline constexpr std::size_t kAuditValueMaxChars = 48;
inline constexpr std::size_t kAuditSummaryMaxChars = 160;

enum class AccessScope { Loopback, Lan, RemotePublic, InternetRelay };
enum class PermissionProfile { SafeDefault, InteractiveAsk, FullAppTest };
enum class ToolCategory {
    ReadOnly, AppControl, Testing, Navigation, Social, WorldBuild, Other
};
enum class ToolPermission { Allow, Ask, Off };

inline const char* accessScopeName(AccessScope s) {
    switch (s) {
        case AccessScope::Loopback: return "LOOPBACK";
        case AccessScope::Lan: return "LAN";
        case AccessScope::RemotePublic: return "REMOTE_PUBLIC";
        case AccessScope::InternetRelay: return "INTERNET_RELAY";
    }
    return "LOOPBACK";
}
inline const char* accessScopeLabel(AccessScope s) {
    switch (s) {
        case AccessScope::Loopback: return "Device Only (127.0.0.1)";
        case AccessScope::Lan: return "Private Wi-Fi / LAN";
        case AccessScope::RemotePublic: return "Public / Tunnel Direct";
        case AccessScope::InternetRelay: return "Internet WSS Relay";
    }
    return "";
}
inline const char* accessScopeSummary(AccessScope s) {
    switch (s) {
        case AccessScope::Loopback:
            return "Reachable only on this PC.";
        case AccessScope::Lan:
            return "Reachable by laptops & MCP clients on your local "
                   "Wi-Fi using Bearer token authentication.";
        case AccessScope::RemotePublic:
            return "Accepts internet requests forwarded via an HTTPS "
                   "tunnel, VPN, or reverse proxy to your configured "
                   "public URL.";
        case AccessScope::InternetRelay:
            return "Connects outbound over encrypted TLS WebSocket "
                   "(wss://) so remote MCP clients work behind "
                   "cellular CGNAT or firewalls.";
    }
    return "";
}
inline const char* permissionProfileName(PermissionProfile p) {
    switch (p) {
        case PermissionProfile::SafeDefault: return "SAFE_DEFAULT";
        case PermissionProfile::InteractiveAsk: return "INTERACTIVE_ASK";
        case PermissionProfile::FullAppTest: return "FULL_APP_TEST";
    }
    return "";
}
inline const char* permissionProfileLabel(PermissionProfile p) {
    switch (p) {
        case PermissionProfile::SafeDefault: return "Safe Default";
        case PermissionProfile::InteractiveAsk: return "Guided (Ask)";
        case PermissionProfile::FullAppTest:
            return "Full App & Test Mode";
    }
    return "";
}
inline const char* permissionProfileDescription(PermissionProfile p) {
    switch (p) {
        case PermissionProfile::SafeDefault:
            return "Read-only inspection allowed; movement, social, "
                   "app control, and tests ask first; world-building "
                   "off.";
        case PermissionProfile::InteractiveAsk:
            return "Read-only & diagnostics allowed; all mutating and "
                   "navigation tools require live tap confirmation.";
        case PermissionProfile::FullAppTest:
            return "Allows MCP to drive UI navigation, "
                   "graphics/settings, avatar controls, and full "
                   "in-app test suites; world-building still asks.";
    }
    return "";
}
inline const char* toolCategoryLabel(ToolCategory c) {
    switch (c) {
        case ToolCategory::ReadOnly: return "Read Only";
        case ToolCategory::AppControl:
            return "App Control & Navigation";
        case ToolCategory::Testing: return "App Testing & QA";
        case ToolCategory::Navigation: return "Navigation & Camera";
        case ToolCategory::Social: return "Social";
        case ToolCategory::WorldBuild: return "World Building";
        case ToolCategory::Other: return "Other";
    }
    return "";
}

// ---- IP classification (exact Android octet semantics) ----
// Kotlin: host.split('.').mapNotNull { it.toIntOrNull() } --
// non-numeric parts are DROPPED before the size check.
inline std::vector<long> numericOctets(const std::string& host) {
    std::vector<long> out;
    std::size_t start = 0;
    while (true) {
        const std::size_t dot = host.find('.', start);
        const std::string part = host.substr(
            start, dot == std::string::npos ? std::string::npos
                                            : dot - start);
        bool ok = !part.empty();
        long value = 0;
        std::size_t i = 0;
        bool negative = false;
        if (ok && (part[0] == '-' || part[0] == '+')) {
            negative = part[0] == '-';
            i = 1;
            ok = part.size() > 1;
        }
        for (; ok && i < part.size(); ++i) {
            if (part[i] < '0' || part[i] > '9') { ok = false; break; }
            value = value * 10 + (part[i] - '0');
            if (value > 1000000000L) { ok = false; break; }
        }
        if (ok) out.push_back(negative ? -value : value);
        if (dot == std::string::npos) break;
        start = dot + 1;
    }
    return out;
}
inline bool isLinkLocalIpv4(const std::string& host) {
    const std::vector<long> o = numericOctets(host);
    return o.size() == 4 && o[0] == 169 && o[1] == 254;
}
inline bool isPrivateLanIpv4(const std::string& host) {
    const std::vector<long> o = numericOctets(host);
    if (o.size() != 4) return false;
    for (long v : o) if (v < 0 || v > 255) return false;
    return o[0] == 10 || (o[0] == 172 && o[1] >= 16 && o[1] <= 31) ||
           (o[0] == 192 && o[1] == 168);
}
inline bool isBlockedMetadataHost(const std::string& host) {
    return host == "169.254.169.254" ||
           host == "metadata.google.internal" ||
           host == "metadata.goog" || host == "100.100.100.200" ||
           host == "fd00:ec2::254";
}
inline bool isLoopbackHost(const std::string& host) {
    return host == "127.0.0.1" || host == "localhost" || host == "::1";
}

// ---- URL validation ----
struct UrlValidation {
    bool valid = false;
    std::string normalizedUrl;
    std::string host;
    int port = 0;
    bool isTls = false;
    std::string reason;  // when !valid, exact Android string
};

inline std::string trim(const std::string& s) {
    const std::size_t b = s.find_first_not_of(" \t\r\n");
    if (b == std::string::npos) return "";
    const std::size_t e = s.find_last_not_of(" \t\r\n");
    return s.substr(b, e - b + 1);
}
inline std::string lowerAscii(std::string s) {
    for (char& c : s)
        if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
    return s;
}
inline bool containsIgnoreCase(const std::string& hay,
                               const std::string& needle) {
    return lowerAscii(hay).find(lowerAscii(needle)) !=
           std::string::npos;
}

struct ParsedUrl {
    bool malformed = false;
    std::string scheme;
    bool hasUserInfo = false;
    std::string host;  // lowercased, brackets stripped
    int port = -1;     // -1 absent (Kotlin URI.port)
    std::string path;
};
inline ParsedUrl parseUrl(const std::string& raw) {
    ParsedUrl p;
    const std::size_t colon = raw.find(':');
    if (colon == std::string::npos || colon == 0) {
        p.malformed = true;
        return p;
    }
    p.scheme = lowerAscii(raw.substr(0, colon));
    for (char c : p.scheme) {
        const bool ok = (c >= 'a' && c <= 'z') ||
                        (c >= '0' && c <= '9') || c == '+' || c == '-' ||
                        c == '.';
        if (!ok) { p.malformed = true; return p; }
    }
    std::string rest = raw.substr(colon + 1);
    if (rest.rfind("//", 0) != 0) return p;  // no authority: host empty
    rest = rest.substr(2);
    const std::size_t slash = rest.find_first_of("/?#");
    std::string authority = rest.substr(0, slash);
    if (slash != std::string::npos && rest[slash] == '/') {
        const std::size_t q = rest.find_first_of("?#", slash);
        p.path = rest.substr(slash, q == std::string::npos
                                         ? std::string::npos
                                         : q - slash);
    }
    const std::size_t at = authority.rfind('@');
    if (at != std::string::npos) {
        p.hasUserInfo = at > 0;
        authority = authority.substr(at + 1);
    }
    if (!authority.empty() && authority[0] == '[') {
        const std::size_t close = authority.find(']');
        if (close == std::string::npos) { p.malformed = true; return p; }
        p.host = lowerAscii(authority.substr(1, close - 1));
        if (close + 1 < authority.size() && authority[close + 1] == ':') {
            const std::string ps = authority.substr(close + 2);
            if (!ps.empty()) {
                long v = 0;
                for (char c : ps) {
                    if (c < '0' || c > '9') { p.malformed = true; return p; }
                    v = v * 10 + (c - '0');
                }
                p.port = static_cast<int>(v);
            }
        }
        return p;
    }
    const std::size_t pc = authority.rfind(':');
    std::string hostPart = authority;
    if (pc != std::string::npos) {
        const std::string ps = authority.substr(pc + 1);
        hostPart = authority.substr(0, pc);
        if (!ps.empty()) {
            long v = 0;
            for (char c : ps) {
                if (c < '0' || c > '9') { p.malformed = true; return p; }
                v = v * 10 + (c - '0');
                if (v > 1000000L) { p.malformed = true; return p; }
            }
            p.port = static_cast<int>(v);
        }
    }
    // Kotlin URI.host is null for registry-based authorities
    // (underscores etc.) -> host empty -> "missing hostname".
    for (char c : hostPart) {
        const bool ok = (c >= 'a' && c <= 'z') ||
                        (c >= 'A' && c <= 'Z') ||
                        (c >= '0' && c <= '9') || c == '-' || c == '.';
        if (!ok) return p;
    }
    p.host = lowerAscii(hostPart);
    return p;
}

inline UrlValidation invalidUrl(const char* reason) {
    UrlValidation v;
    v.valid = false;
    v.reason = reason;
    return v;
}

inline UrlValidation validateRelayUrl(const std::string& rawUrl) {
    const std::string trimmed = trim(rawUrl);
    if (trimmed.empty())
        return invalidUrl("Enter a wss:// WebSocket relay URL.");
    const ParsedUrl uri = parseUrl(trimmed);
    if (uri.malformed) return invalidUrl("Malformed relay URL.");
    if (uri.scheme != "wss" && uri.scheme != "ws")
        return invalidUrl(
            "Relay URL must start with wss:// (or ws:// on localhost "
            "for testing).");
    if (uri.hasUserInfo)
        return invalidUrl("Relay URL must not embed credentials.");
    if (uri.host.empty())
        return invalidUrl("Relay URL is missing a valid hostname.");
    if (isBlockedMetadataHost(uri.host) || isLinkLocalIpv4(uri.host))
        return invalidUrl("Blocked link-local or cloud metadata host.");
    if (uri.scheme == "ws" && !isLoopbackHost(uri.host))
        return invalidUrl(
            "Plain ws:// is allowed only on loopback; use encrypted "
            "wss:// for internet relays.");
    UrlValidation v;
    v.valid = true;
    v.normalizedUrl = trimmed;
    v.host = uri.host;
    v.port = uri.port > 0 ? uri.port : (uri.scheme == "wss" ? 443 : 80);
    v.isTls = uri.scheme == "wss";
    return v;
}

inline UrlValidation validatePublicEndpointUrl(
    const std::string& rawUrl) {
    const std::string trimmed = trim(rawUrl);
    if (trimmed.empty())
        return invalidUrl(
            "Enter your public https:// tunnel or reverse-proxy URL "
            "(ending with /mcp or domain).");
    const ParsedUrl uri = parseUrl(trimmed);
    if (uri.malformed) return invalidUrl("Malformed public endpoint URL.");
    if (uri.scheme != "https" && uri.scheme != "http")
        return invalidUrl(
            "Public URL must start with https:// (or http:// on "
            "local LAN).");
    if (uri.hasUserInfo)
        return invalidUrl("Public URL must not embed credentials.");
    if (uri.host.empty())
        return invalidUrl("Public URL is missing a hostname.");
    if (isBlockedMetadataHost(uri.host) || isLinkLocalIpv4(uri.host))
        return invalidUrl("Blocked link-local or cloud metadata host.");
    const bool isLocal =
        isLoopbackHost(uri.host) || isPrivateLanIpv4(uri.host);
    if (uri.scheme == "http" && !isLocal)
        return invalidUrl(
            "Use https:// for public internet access to protect "
            "Bearer tokens in transit.");
    UrlValidation v;
    v.valid = true;
    if (uri.path.empty() || uri.path == "/") {
        std::string base = trimmed;
        while (!base.empty() && base.back() == '/') base.pop_back();
        v.normalizedUrl = base + "/mcp";
    } else {
        v.normalizedUrl = trimmed;
    }
    v.host = uri.host;
    v.port =
        uri.port > 0 ? uri.port : (uri.scheme == "https" ? 443 : 80);
    v.isTls = uri.scheme == "https";
    return v;
}

// ---- Token verification (constant-time, exact gates) ----
inline bool verifyRawToken(const std::string& expected,
                           const std::string* rawToken) {
    if (rawToken == nullptr) return false;
    const std::string provided = trim(*rawToken);
    if (provided.empty()) return false;  // isNullOrBlank on raw
    if (provided.size() != expected.size()) return false;
    unsigned diff = 0;
    for (std::size_t i = 0; i < provided.size(); ++i)
        diff |= static_cast<unsigned>(
            static_cast<unsigned char>(provided[i]) ^
            static_cast<unsigned char>(expected[i]));
    return diff == 0;
}
inline bool verifyBearerToken(const std::string& expected,
                              const std::string* authHeader) {
    if (authHeader == nullptr || trim(*authHeader).empty()) return false;
    if (authHeader->rfind("Bearer ", 0) != 0) return false;
    const std::string raw = authHeader->substr(7);
    return verifyRawToken(expected, &raw);
}

// ---- Per-source-IP auth rate limiter ----
// Android: bucket count persists until a post-lockout check clears
// it or a success removes it; blockedUntil=0 buckets never expire.
struct AuthFailureBucket {
    int failures = 0;
    std::int64_t blockedUntilMs = 0;
};
struct AuthRateLimiter {
    std::map<std::string, AuthFailureBucket> buckets;
    bool isRateLimited(const std::string& ip, std::int64_t nowMs) {
        const auto it = buckets.find(ip);
        if (it == buckets.end()) return false;
        if (it->second.blockedUntilMs > nowMs) return true;
        if (it->second.blockedUntilMs >= 1 &&
            it->second.blockedUntilMs <= nowMs)
            buckets.erase(it);
        return false;
    }
    void recordAuthFailure(const std::string& ip, std::int64_t nowMs) {
        AuthFailureBucket& b = buckets[ip];
        b.failures += 1;
        b.blockedUntilMs =
            b.failures >= kMaxAuthFailures ? nowMs + kAuthLockoutMs : 0;
    }
    void recordAuthSuccess(const std::string& ip) { buckets.erase(ip); }
};

// ---- Host / Origin allowlists ----
inline std::string stripPort(const std::string& authority) {
    if (!authority.empty() && authority[0] == '[') {
        const std::size_t close = authority.find(']');
        return authority.substr(
            1, close == std::string::npos ? std::string::npos
                                          : close - 1);
    }
    return authority.substr(0, authority.find(':'));
}
inline bool isAllowedHostHeader(
    const std::string* hostHeader, const std::string& advertisedHost,
    const std::string& bindAddress, AccessScope scope,
    const std::vector<std::string>& allowedPublicHosts) {
    if (hostHeader == nullptr || trim(*hostHeader).empty()) return false;
    const std::string hostOnly =
        stripPort(trim(lowerAscii(*hostHeader)));
    std::vector<std::string> allowed = {"127.0.0.1", "localhost", "::1",
                                        lowerAscii(advertisedHost)};
    if (bindAddress != "0.0.0.0")
        allowed.push_back(lowerAscii(bindAddress));
    if (scope == AccessScope::RemotePublic)
        for (const std::string& h : allowedPublicHosts)
            allowed.push_back(lowerAscii(h));
    for (const std::string& a : allowed)
        if (hostOnly == a) return true;
    return (scope == AccessScope::Lan ||
            scope == AccessScope::RemotePublic) &&
           bindAddress == "0.0.0.0" && isPrivateLanIpv4(hostOnly);
}
inline AccessScope defaultScopeForBind(const std::string& bindAddress) {
    return bindAddress == "0.0.0.0" ? AccessScope::Lan
                                    : AccessScope::Loopback;
}
inline bool isAllowedOriginHeader(
    const std::string& originHeader, const std::string& advertisedHost,
    const std::vector<std::string>& allowedPublicHosts) {
    const std::string cleaned = trim(lowerAscii(originHeader));
    if (cleaned == "null") return false;
    std::string afterScheme = cleaned;
    const std::size_t schemeEnd = cleaned.find("://");
    if (schemeEnd != std::string::npos)
        afterScheme = cleaned.substr(schemeEnd + 3);
    const std::string authority =
        afterScheme.substr(0, afterScheme.find('/'));
    const std::string host = stripPort(authority);
    if (host == "127.0.0.1" || host == "localhost" || host == "::1" ||
        host == lowerAscii(advertisedHost))
        return true;
    for (const std::string& h : allowedPublicHosts)
        if (lowerAscii(h) == host) return true;
    return false;
}

// ---- Endpoint / HTTP gate order ----
struct ServerEndpoint {
    std::string bindAddress;
    std::string advertisedHost;
    int port = kDefaultPort;
    AccessScope scope = AccessScope::Loopback;
    std::string publicEndpointUrl;  // empty = none
    std::string mcpUrl() const {
        if (scope == AccessScope::RemotePublic &&
            !trim(publicEndpointUrl).empty())
            return publicEndpointUrl;
        return "http://" + advertisedHost + ":" +
               std::to_string(port) + "/mcp";
    }
};
enum class HttpGate {
    HostForbidden,     // 403 {"error":"Invalid Host header"}
    OriginForbidden,   // 403 cross-origin
    RateLimited,       // 429 + Retry-After: 60
    Unauthorized,      // 401
    Health,            // GET /health -> 200 (authenticated)
    Mcp,               // POST /mcp
    NotFound           // 404 use POST /mcp
};
inline int httpGateStatus(HttpGate g) {
    switch (g) {
        case HttpGate::HostForbidden: return 403;
        case HttpGate::OriginForbidden: return 403;
        case HttpGate::RateLimited: return 429;
        case HttpGate::Unauthorized: return 401;
        case HttpGate::Health: return 200;
        case HttpGate::Mcp: return 200;
        case HttpGate::NotFound: return 404;
    }
    return 500;
}
inline const char* httpGateBody(HttpGate g) {
    switch (g) {
        case HttpGate::HostForbidden:
            return "{\"error\":\"Invalid Host header\"}";
        case HttpGate::OriginForbidden:
            return "{\"error\":\"Cross-origin access is not "
                   "permitted\"}";
        case HttpGate::RateLimited:
            return "{\"error\":\"Too many failed authentication "
                   "attempts. Retry after cooldown.\"}";
        case HttpGate::Unauthorized:
            return "{\"error\":\"Missing or invalid Bearer token\"}";
        case HttpGate::NotFound:
            return "{\"error\":\"Use POST /mcp for MCP JSON-RPC 2.0 "
                   "requests\"}";
        case HttpGate::Health: return "";
        case HttpGate::Mcp: return "";
    }
    return "";
}
// Order is load-bearing: host -> origin -> rate limit -> auth ->
// route. Health is behind auth like everything else.
inline HttpGate evaluateHttpGate(bool hostAllowed, bool originPresent,
                                 bool originAllowed, bool rateLimited,
                                 bool authOk, const std::string& method,
                                 const std::string& pathWithQuery) {
    if (!hostAllowed) return HttpGate::HostForbidden;
    if (originPresent && !originAllowed)
        return HttpGate::OriginForbidden;
    if (rateLimited) return HttpGate::RateLimited;
    if (!authOk) return HttpGate::Unauthorized;
    const std::string path =
        pathWithQuery.substr(0, pathWithQuery.find('?'));
    if (path == "/health" && method == "GET") return HttpGate::Health;
    if (path != "/mcp") return HttpGate::NotFound;
    return HttpGate::Mcp;
}
inline std::string healthJson(const std::string& serverName,
                              const std::string& protocolVersion,
                              AccessScope scope, bool killSwitch) {
    return std::string("{\"status\":\"ok\",\"server\":\"") + serverName +
           "\",\"version\":\"" + kServerVersion +
           "\",\"protocolVersion\":\"" + protocolVersion +
           "\",\"scope\":\"" + accessScopeName(scope) +
           "\",\"killSwitchEngaged\":" + (killSwitch ? "true" : "false") +
           "}";
}
inline std::string initializeInstructions(AccessScope scope) {
    return std::string("Linkpoint Windows MCP server (") +
           accessScopeLabel(scope) +
           "). Supports full app control, diagnostics, and automated "
           "QA testing. Guarded tools obey user policy, RLVa locks, "
           "and the Emergency Kill Switch.";
}

// ---- Relay frame routing (parsed fields in, decision out) ----
enum class RelayFrameKind {
    MalformedJson, Ping, Pong, RelayAck, Envelope, DirectRpc
};
enum class RelayOutcome { ReplyText, Rejected, NoReply, Dispatch };
struct RelayFrameInput {
    RelayFrameKind kind = RelayFrameKind::DirectRpc;
    bool hasToken = false;
    std::string bearerToken;
    std::string clientName;        // empty = absent
    bool hasCorrelationId = false;
    std::string correlationIdJson; // raw JSON of the id value
    bool hasRpcId = false;
    std::string rpcIdJson;
    bool allowUnenvelopedOnAuthenticatedSocket = false;
    std::string defaultClientName = "Internet Relay Client";
};
struct RelayDecision {
    RelayOutcome outcome = RelayOutcome::NoReply;
    std::string replyText;    // for ReplyText / Rejected-with-error
    std::string reason;       // for Rejected
    std::string clientName;   // for Dispatch
    bool wrapWithCorrelation = false;
    bool stripTokenAndClientName = false;  // direct-frame body rule
};
inline std::string resolveClientName(const std::string& raw,
                                     const std::string& fallback) {
    std::string name = trim(raw);
    if (name.size() > kClientNameMaxChars)
        name = name.substr(0, kClientNameMaxChars);
    return name.empty() ? fallback : name;
}
inline std::string envelopeErrorJson(bool hasCorrelation,
                                     const std::string& correlationJson,
                                     bool hasRpcId,
                                     const std::string& rpcIdJson,
                                     int code, const std::string& msg) {
    const std::string rpcErr =
        std::string("{\"jsonrpc\":\"2.0\",\"id\":") +
        (hasRpcId ? rpcIdJson : std::string("null")) +
        ",\"error\":{\"code\":" + std::to_string(code) +
        ",\"message\":\"" + msg + "\"}}";
    if (!hasCorrelation) return rpcErr;
    return "{\"type\":\"mcp_response\",\"correlationId\":" +
           correlationJson + ",\"payload\":" + rpcErr + "}";
}
inline std::string wrapRelayResponse(const std::string& correlationJson,
                                     const std::string& responseJson) {
    return "{\"type\":\"mcp_response\",\"correlationId\":" +
           correlationJson + ",\"payload\":" + responseJson + "}";
}
// Dispatch means: call processJsonRpc(body, clientName); a null
// result (notification) maps to NoReply, else ReplyText (wrapped
// when wrapWithCorrelation). processJsonRpc is public in this
// commit precisely so the relay can call it.
inline RelayDecision decideRelayFrame(const RelayFrameInput& in,
                                      const std::string& expectedToken) {
    RelayDecision d;
    const std::string* tokenPtr = in.hasToken ? &in.bearerToken : nullptr;
    switch (in.kind) {
        case RelayFrameKind::MalformedJson:
            d.outcome = RelayOutcome::Rejected;
            d.reason = "Malformed JSON frame";
            d.replyText =
                "{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":"
                "-32700,\"message\":\"Parse error: invalid JSON\"}}";
            return d;
        case RelayFrameKind::Ping:
            d.outcome = RelayOutcome::ReplyText;
            d.replyText = "{\"type\":\"pong\"}";
            return d;
        case RelayFrameKind::Pong:
        case RelayFrameKind::RelayAck:
            d.outcome = RelayOutcome::NoReply;
            return d;
        case RelayFrameKind::Envelope:
            if (!verifyRawToken(expectedToken, tokenPtr)) {
                d.outcome = RelayOutcome::Rejected;
                d.reason =
                    "Invalid or missing bearerToken in relay envelope";
                d.replyText = envelopeErrorJson(
                    in.hasCorrelationId, in.correlationIdJson,
                    in.hasRpcId, in.rpcIdJson, -32001,
                    "Unauthorized: missing or invalid bearerToken");
                return d;
            }
            d.outcome = RelayOutcome::Dispatch;
            d.clientName =
                resolveClientName(in.clientName, in.defaultClientName);
            d.wrapWithCorrelation = in.hasCorrelationId;
            return d;
        case RelayFrameKind::DirectRpc:
            if (!in.allowUnenvelopedOnAuthenticatedSocket) {
                if (!verifyRawToken(expectedToken, tokenPtr)) {
                    d.outcome = RelayOutcome::Rejected;
                    d.reason = "Unauthenticated relay frame rejected";
                    d.replyText =
                        "{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":"
                        "{\"code\":-32001,\"message\":\"Unauthorized: "
                        "relay envelope with bearerToken required\"}}";
                    return d;
                }
            } else if (in.hasToken &&
                       !verifyRawToken(expectedToken, tokenPtr)) {
                d.outcome = RelayOutcome::Rejected;
                d.reason = "Invalid bearerToken on frame";
                d.replyText =
                    "{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":"
                    "{\"code\":-32001,\"message\":\"Unauthorized: "
                    "invalid bearerToken\"}}";
                return d;
            }
            d.outcome = RelayOutcome::Dispatch;
            d.clientName =
                resolveClientName(in.clientName, in.defaultClientName);
            d.stripTokenAndClientName = true;
            return d;
    }
    return d;
}

// ---- Permission profiles + audit redaction ----
struct ToolPolicyRow {
    std::string name;
    ToolCategory category = ToolCategory::Other;
    ToolPermission defaultPermission = ToolPermission::Ask;
    bool requireConfirmationFloor = false;
};
inline ToolPermission profilePermission(PermissionProfile profile,
                                        const ToolPolicyRow& tool) {
    switch (profile) {
        case PermissionProfile::SafeDefault:
            return tool.defaultPermission;
        case PermissionProfile::InteractiveAsk:
            if (tool.category == ToolCategory::ReadOnly ||
                tool.name == "stop_movement")
                return ToolPermission::Allow;
            if (tool.requireConfirmationFloor) return ToolPermission::Off;
            return ToolPermission::Ask;
        case PermissionProfile::FullAppTest:
            return tool.requireConfirmationFloor ? ToolPermission::Ask
                                                 : ToolPermission::Allow;
    }
    return ToolPermission::Off;
}
struct ProfileAudit {
    std::string clientName = "User";
    std::string action;   // PROFILE_<NAME>
    std::string summary;  // Applied permission profile: <label>
    bool allowed = true;
    bool clearsSessionApprovedTools = true;
};
inline ProfileAudit profileAudit(PermissionProfile p) {
    ProfileAudit a;
    a.action = std::string("PROFILE_") + permissionProfileName(p);
    a.summary =
        std::string("Applied permission profile: ") +
        permissionProfileLabel(p);
    return a;
}
// args: ordered (key, rawJsonValue) pairs. password/token keys
// (case-insensitive substring) redact to "[REDACTED]" (house
// form, Android ffc5db73); other values take 48 chars; joined
// ", "; whole summary capped at 160 chars.
inline std::string summarizeArguments(
    const std::vector<std::pair<std::string, std::string>>& args) {
    if (args.empty()) return "(no arguments)";
    std::string out;
    for (std::size_t i = 0; i < args.size(); ++i) {
        if (i > 0) out += ", ";
        const std::string& k = args[i].first;
        std::string value;
        if (containsIgnoreCase(k, "password") ||
            containsIgnoreCase(k, "token")) {
            value = "[REDACTED]";
        } else {
            value = args[i].second.substr(0, kAuditValueMaxChars);
        }
        out += k + "=" + value;
    }
    return out.substr(0, kAuditSummaryMaxChars);
}

// ---- Schema helpers + new catalog rows ----
inline std::string propSchema(const std::string& type) {
    return "{\"type\":\"" + type + "\"}";
}
inline std::string objectSchema(
    const std::vector<std::pair<std::string, std::string>>& props,
    const std::vector<std::string>& required = {}) {
    std::string out = "{\"type\":\"object\",\"properties\":{";
    for (std::size_t i = 0; i < props.size(); ++i) {
        if (i > 0) out += ",";
        out += "\"" + props[i].first + "\":" + propSchema(props[i].second);
    }
    out += "}";
    if (!required.empty()) {
        out += ",\"required\":[";
        for (std::size_t i = 0; i < required.size(); ++i) {
            if (i > 0) out += ",";
            out += "\"" + required[i] + "\"";
        }
        out += "]";
    }
    out += "}";
    return out;
}
inline std::string emptyObjectSchema() { return objectSchema({}); }

struct CatalogTool {
    const char* name;
    ToolCategory category;
    ToolPermission defaultPermission;
    std::vector<std::pair<std::string, std::string>> props;
    std::vector<std::string> required;
};
// The 13 tools added by this commit (exact names/categories/
// defaults/property names+types/required lists).
inline std::vector<CatalogTool> newCatalogTools() {
    using C = ToolCategory;
    using P = ToolPermission;
    return {
        {"get_app_state", C::ReadOnly, P::Allow, {}, {}},
        {"get_app_diagnostics", C::ReadOnly, P::Allow,
         {{"includeBreadcrumbs", "boolean"},
          {"includeMeshScan", "boolean"}}, {}},
        {"list_saved_accounts", C::ReadOnly, P::Allow, {}, {}},
        {"navigate_app", C::AppControl, P::Ask,
         {{"tab", "string"}, {"moreScreen", "string"},
          {"worldTool", "string"}, {"zenMode", "boolean"},
          {"startupOverlay", "string"}}, {}},
        {"manage_session", C::AppControl, P::Ask,
         {{"action", "string"}, {"gridKey", "string"},
          {"residentName", "string"}, {"password", "string"},
          {"startLocation", "string"}, {"shareable", "boolean"}},
         {"action"}},
        {"configure_viewer_settings", C::AppControl, P::Ask,
         {{"renderBackend", "string"}, {"graphicsPreset", "string"},
          {"showRenderStats", "boolean"}, {"developerMode", "boolean"},
          {"performanceMonitor", "boolean"},
          {"drawDistanceMeters", "number"}, {"palette", "string"},
          {"layout", "string"}, {"rlvaEnabled", "boolean"},
          {"miniMapVisible", "boolean"}, {"aoEnabled", "boolean"},
          {"localHoverHeight", "number"}}, {}},
        {"capture_viewport_and_scene", C::Testing, P::Allow,
         {{"includeScene", "boolean"}, {"includeSnapshot", "boolean"},
          {"resolveMissingNames", "boolean"}}, {}},
        {"run_app_test_suite", C::Testing, P::Ask,
         {{"suite", "string"}, {"includeNetworkProbe", "boolean"},
          {"restoreOriginalRoute", "boolean"}}, {}},
        {"assert_app_state", C::Testing, P::Allow,
         {{"expectedConnectionState", "string"},
          {"expectedTab", "string"}, {"expectedMoreScreen", "string"},
          {"expectedRegionContains", "string"},
          {"expectedRenderBackend", "string"},
          {"requireZeroShaderErrors", "boolean"},
          {"requireNoActiveRecoveryError", "boolean"}}, {}},
        {"control_movement", C::Navigation, P::Ask,
         {{"action", "string"}, {"durationMs", "integer"},
          {"fly", "boolean"}, {"hoverHeightMeters", "number"}},
         {"action"}},
        {"teleport_history_action", C::Navigation, P::Ask,
         {{"action", "string"}, {"query", "string"},
          {"regionName", "string"}, {"index", "integer"}}, {"action"}},
        {"send_social_message", C::Social, P::Ask,
         {{"mode", "string"}, {"targetUuid", "string"},
          {"recipientName", "string"}, {"message", "string"},
          {"presence", "string"}}, {"mode"}},
        {"wear_or_detach_inventory", C::Social, P::Ask,
         {{"action", "string"}, {"itemUuid", "string"},
          {"folderUuid", "string"}, {"query", "string"},
          {"replaceOutfit", "boolean"}}, {"action"}},
    };
}
inline std::vector<const char*> newCatalogResources() {
    return {"linkpoint://app/state", "linkpoint://app/diagnostics",
            "linkpoint://app/render-stats"};
}
inline constexpr const char* kRunFullAppQaPromptName = "run_full_app_qa";

// ---- Execution-result image content block ----
struct ExecutionResult {
    std::string text;
    std::string imageBase64;  // empty = none
    std::string imageMimeType;  // empty = default image/jpeg
};
// Content array: text block always first; image block appended
// only when imageBase64 is non-blank.
inline int contentBlockCount(const ExecutionResult& r) {
    return trim(r.imageBase64).empty() ? 1 : 2;
}
inline std::string imageMimeTypeOrDefault(const ExecutionResult& r) {
    return r.imageMimeType.empty() ? "image/jpeg" : r.imageMimeType;
}

// ---- Self-test ----
struct SelfTestResult { int checks = 0; int failures = 0; };
inline SelfTestResult runMcpRelayPolicySelfTest() {
    SelfTestResult r;
    const auto check = [&r](bool ok) {
        ++r.checks;
        if (!ok) ++r.failures;
    };
    check(std::string(kServerVersion) == "1.1.0");
    check(kMaxAuthFailures == 5 && kAuthLockoutMs == 60000);
    check(kDefaultPort == 8765 && kMaxBodyBytes == 65536);

    // Relay URL validation.
    UrlValidation v = validateRelayUrl("wss://relay.example.com/ws");
    check(v.valid && v.host == "relay.example.com" && v.port == 443 &&
          v.isTls);
    v = validateRelayUrl("  wss://relay.example.com:8443/ws ");
    check(v.valid && v.port == 8443 &&
          v.normalizedUrl == "wss://relay.example.com:8443/ws");
    check(!validateRelayUrl("").valid);
    check(validateRelayUrl("").reason ==
          "Enter a wss:// WebSocket relay URL.");
    check(!validateRelayUrl("ws://relay.example.com/mcp").valid);
    check(validateRelayUrl("ws://relay.example.com/mcp").reason ==
          "Plain ws:// is allowed only on loopback; use encrypted "
          "wss:// for internet relays.");
    v = validateRelayUrl("ws://127.0.0.1:8765/ws");
    check(v.valid && v.port == 8765 && !v.isTls);
    check(validateRelayUrl("ws://localhost/ws").valid);
    check(validateRelayUrl("ws://[::1]/ws").valid);
    check(validateRelayUrl("ws://localhost/ws").port == 80);
    check(!validateRelayUrl("wss://user:pass@relay.example.com/ws")
               .valid);
    check(validateRelayUrl("wss://user:pass@relay.example.com/ws")
              .reason == "Relay URL must not embed credentials.");
    check(!validateRelayUrl("https://relay.example.com/ws").valid);
    check(!validateRelayUrl("relay.example.com").valid);
    check(!validateRelayUrl("wss:///ws").valid);
    for (const char* h : {"169.254.169.254", "metadata.google.internal",
                          "metadata.goog", "100.100.100.200",
                          "169.254.1.1", "169.254.255.255"}) {
        check(!validateRelayUrl(std::string("wss://") + h + "/ws")
                   .valid);
        check(!validatePublicEndpointUrl(std::string("https://") + h +
                                         "/latest")
                   .valid);
    }
    check(!validateRelayUrl("wss://[fd00:ec2::254]/ws").valid);
    check(validateRelayUrl("wss://169.253.1.1/ws").valid);
    check(validateRelayUrl("WSS://RELAY.EXAMPLE.COM/ws").valid);
    check(validateRelayUrl("WSS://RELAY.EXAMPLE.COM/ws").host ==
          "relay.example.com");

    // Public endpoint validation.
    v = validatePublicEndpointUrl("https://my-phone.example.org");
    check(v.valid && v.normalizedUrl == "https://my-phone.example.org/mcp");
    v = validatePublicEndpointUrl("https://my-phone.example.org/");
    check(v.valid && v.normalizedUrl == "https://my-phone.example.org/mcp");
    v = validatePublicEndpointUrl("https://mcp.linkpoint.example/mcp");
    check(v.valid &&
          v.normalizedUrl == "https://mcp.linkpoint.example/mcp");
    v = validatePublicEndpointUrl("https://x.example/custom/path");
    check(v.valid && v.normalizedUrl == "https://x.example/custom/path");
    check(!validatePublicEndpointUrl("http://example.com/mcp").valid);
    check(validatePublicEndpointUrl("http://192.168.1.5:8765").valid);
    check(validatePublicEndpointUrl("http://10.0.0.9/mcp").valid);
    check(validatePublicEndpointUrl("http://172.16.0.9/mcp").valid);
    check(validatePublicEndpointUrl("http://172.31.255.1/mcp").valid);
    check(!validatePublicEndpointUrl("http://172.32.0.9/mcp").valid);
    check(!validatePublicEndpointUrl("http://172.15.0.9/mcp").valid);
    check(!validatePublicEndpointUrl("http://192.167.1.5/mcp").valid);
    check(validatePublicEndpointUrl("http://127.0.0.1:8765/mcp").valid);
    check(!validatePublicEndpointUrl("https://user@x.example/mcp")
               .valid);
    check(validatePublicEndpointUrl("").reason ==
          "Enter your public https:// tunnel or reverse-proxy URL "
          "(ending with /mcp or domain).");
    check(isPrivateLanIpv4("10.255.255.255"));
    check(!isPrivateLanIpv4("10.0.0.256"));
    check(!isPrivateLanIpv4("10.0.0"));
    check(isLinkLocalIpv4("169.254.0.1"));
    check(!isLinkLocalIpv4("169.254.1"));

    // Token verification.
    const std::string tok = "secret-token-123";
    check(verifyRawToken(tok, &tok));
    const std::string padded = "  secret-token-123  ";
    check(verifyRawToken(tok, &padded));
    const std::string wrong = "secret-token-124";
    check(!verifyRawToken(tok, &wrong));
    const std::string shortTok = "secret";
    check(!verifyRawToken(tok, &shortTok));
    check(!verifyRawToken(tok, nullptr));
    const std::string blank = "   ";
    check(!verifyRawToken(tok, &blank));
    const std::string bearer = "Bearer secret-token-123";
    check(verifyBearerToken(tok, &bearer));
    const std::string lowerBearer = "bearer secret-token-123";
    check(!verifyBearerToken(tok, &lowerBearer));
    check(!verifyBearerToken(tok, nullptr));

    // Rate limiter: 5 failures -> 60 s lockout; success clears.
    AuthRateLimiter lim;
    for (int i = 0; i < 4; ++i) lim.recordAuthFailure("1.2.3.4", 1000);
    check(!lim.isRateLimited("1.2.3.4", 1000));
    lim.recordAuthFailure("1.2.3.4", 1000);
    check(lim.isRateLimited("1.2.3.4", 1000));
    check(lim.isRateLimited("1.2.3.4", 60999));
    check(!lim.isRateLimited("1.2.3.4", 61000));
    check(lim.buckets.empty());  // expired bucket cleared on check
    check(!lim.isRateLimited("5.6.7.8", 1000));
    lim.recordAuthFailure("5.6.7.8", 1000);
    lim.recordAuthSuccess("5.6.7.8");
    check(lim.buckets.empty());
    // Sub-threshold failures never expire on their own.
    lim.recordAuthFailure("9.9.9.9", 0);
    check(!lim.isRateLimited("9.9.9.9", 100000000));
    check(lim.buckets.size() == 1);

    // Host / origin allowlists.
    const std::string loop = "127.0.0.1";
    check(isAllowedHostHeader(&loop, "127.0.0.1", "127.0.0.1",
                              AccessScope::Loopback, {}));
    const std::string loopPort = "127.0.0.1:8765";
    check(isAllowedHostHeader(&loopPort, "127.0.0.1", "127.0.0.1",
                              AccessScope::Loopback, {}));
    const std::string evil = "evil.example.com";
    check(!isAllowedHostHeader(&evil, "127.0.0.1", "127.0.0.1",
                               AccessScope::Loopback, {}));
    check(!isAllowedHostHeader(nullptr, "127.0.0.1", "127.0.0.1",
                               AccessScope::Loopback, {}));
    const std::string tunnel = "mcp.linkpoint.example";
    check(isAllowedHostHeader(&tunnel, "127.0.0.1", "0.0.0.0",
                              AccessScope::RemotePublic,
                              {"mcp.linkpoint.example"}));
    check(!isAllowedHostHeader(&tunnel, "127.0.0.1", "0.0.0.0",
                               AccessScope::Lan,
                               {"mcp.linkpoint.example"}));
    const std::string lanHost = "192.168.1.20:8765";
    check(isAllowedHostHeader(&lanHost, "192.168.1.20", "0.0.0.0",
                              AccessScope::Lan, {}));
    const std::string lanOther = "192.168.1.99";
    check(isAllowedHostHeader(&lanOther, "192.168.1.20", "0.0.0.0",
                              AccessScope::Lan, {}));
    check(!isAllowedHostHeader(&lanOther, "127.0.0.1", "127.0.0.1",
                               AccessScope::Loopback, {}));
    const std::string v6 = "[::1]:8765";
    check(isAllowedHostHeader(&v6, "127.0.0.1", "127.0.0.1",
                              AccessScope::Loopback, {}));
    check(defaultScopeForBind("0.0.0.0") == AccessScope::Lan);
    check(defaultScopeForBind("127.0.0.1") == AccessScope::Loopback);
    check(isAllowedOriginHeader("http://127.0.0.1:8765", "127.0.0.1",
                                {}));
    check(!isAllowedOriginHeader("null", "127.0.0.1", {}));
    check(!isAllowedOriginHeader("https://evil.example", "127.0.0.1",
                                 {}));
    check(isAllowedOriginHeader("https://mcp.linkpoint.example",
                                "127.0.0.1",
                                {"mcp.linkpoint.example"}));

    // Endpoint URL + HTTP gate order.
    ServerEndpoint ep;
    ep.bindAddress = "127.0.0.1";
    ep.advertisedHost = "127.0.0.1";
    ep.port = 8765;
    check(ep.mcpUrl() == "http://127.0.0.1:8765/mcp");
    ep.scope = AccessScope::RemotePublic;
    ep.publicEndpointUrl = "https://mcp.linkpoint.example/mcp";
    check(ep.mcpUrl() == "https://mcp.linkpoint.example/mcp");
    ep.publicEndpointUrl = "  ";
    check(ep.mcpUrl() == "http://127.0.0.1:8765/mcp");
    check(evaluateHttpGate(false, false, false, true, false, "POST",
                           "/mcp") == HttpGate::HostForbidden);
    check(evaluateHttpGate(true, true, false, true, false, "POST",
                           "/mcp") == HttpGate::OriginForbidden);
    check(evaluateHttpGate(true, false, false, true, false, "POST",
                           "/mcp") == HttpGate::RateLimited);
    check(httpGateStatus(HttpGate::RateLimited) == 429);
    check(evaluateHttpGate(true, false, false, false, false, "POST",
                           "/mcp") == HttpGate::Unauthorized);
    check(evaluateHttpGate(true, false, false, false, true, "GET",
                           "/health") == HttpGate::Health);
    check(evaluateHttpGate(true, false, false, false, false, "GET",
                           "/health") == HttpGate::Unauthorized);
    check(evaluateHttpGate(true, false, false, false, true, "POST",
                           "/mcp?x=1") == HttpGate::Mcp);
    check(evaluateHttpGate(true, false, false, false, true, "GET",
                           "/other") == HttpGate::NotFound);
    check(healthJson("linkpoint", "2025-03-26",
                     AccessScope::RemotePublic, false)
              .find("\"scope\":\"REMOTE_PUBLIC\"") !=
          std::string::npos);
    check(initializeInstructions(AccessScope::InternetRelay)
              .find("Internet WSS Relay") != std::string::npos);

    // Relay frame routing.
    RelayFrameInput in;
    in.kind = RelayFrameKind::Ping;
    RelayDecision d = decideRelayFrame(in, tok);
    check(d.outcome == RelayOutcome::ReplyText &&
          d.replyText == "{\"type\":\"pong\"}");
    in.kind = RelayFrameKind::Pong;
    check(decideRelayFrame(in, tok).outcome == RelayOutcome::NoReply);
    in.kind = RelayFrameKind::RelayAck;
    check(decideRelayFrame(in, tok).outcome == RelayOutcome::NoReply);
    in.kind = RelayFrameKind::MalformedJson;
    d = decideRelayFrame(in, tok);
    check(d.outcome == RelayOutcome::Rejected &&
          d.replyText.find("-32700") != std::string::npos);
    in = RelayFrameInput{};
    in.kind = RelayFrameKind::Envelope;
    in.hasCorrelationId = true;
    in.correlationIdJson = "\"c2\"";
    in.hasRpcId = true;
    in.rpcIdJson = "7";
    d = decideRelayFrame(in, tok);  // no token
    check(d.outcome == RelayOutcome::Rejected);
    check(d.replyText.find("-32001") != std::string::npos);
    check(d.replyText.find("\"correlationId\":\"c2\"") !=
          std::string::npos);
    check(d.replyText.find("\"id\":7") != std::string::npos);
    in.hasToken = true;
    in.bearerToken = tok;
    in.clientName = "  Relay Client  ";
    d = decideRelayFrame(in, tok);
    check(d.outcome == RelayOutcome::Dispatch && d.wrapWithCorrelation);
    check(d.clientName == "Relay Client");
    in.clientName = std::string(60, 'x');
    check(decideRelayFrame(in, tok).clientName.size() == 48);
    in.clientName = "";
    check(decideRelayFrame(in, tok).clientName ==
          "Internet Relay Client");
    check(wrapRelayResponse("\"c2\"", "{\"id\":7}") ==
          "{\"type\":\"mcp_response\",\"correlationId\":\"c2\","
          "\"payload\":{\"id\":7}}");
    in = RelayFrameInput{};
    in.kind = RelayFrameKind::DirectRpc;
    check(decideRelayFrame(in, tok).outcome == RelayOutcome::Rejected);
    in.hasToken = true;
    in.bearerToken = tok;
    d = decideRelayFrame(in, tok);
    check(d.outcome == RelayOutcome::Dispatch &&
          d.stripTokenAndClientName && !d.wrapWithCorrelation);
    in = RelayFrameInput{};
    in.kind = RelayFrameKind::DirectRpc;
    in.allowUnenvelopedOnAuthenticatedSocket = true;
    check(decideRelayFrame(in, tok).outcome == RelayOutcome::Dispatch);
    in.hasToken = true;
    in.bearerToken = wrong;
    check(decideRelayFrame(in, tok).outcome == RelayOutcome::Rejected);

    // Permission profiles.
    const ToolPolicyRow readTool{"get_app_state",
                                 ToolCategory::ReadOnly,
                                 ToolPermission::Allow, false};
    const ToolPolicyRow askTool{"navigate_app",
                                ToolCategory::AppControl,
                                ToolPermission::Ask, false};
    const ToolPolicyRow floorTool{"rez_prim", ToolCategory::WorldBuild,
                                  ToolPermission::Off, true};
    const ToolPolicyRow stopTool{"stop_movement",
                                 ToolCategory::Navigation,
                                 ToolPermission::Allow, false};
    check(profilePermission(PermissionProfile::SafeDefault, askTool) ==
          ToolPermission::Ask);
    check(profilePermission(PermissionProfile::SafeDefault, floorTool) ==
          ToolPermission::Off);
    check(profilePermission(PermissionProfile::InteractiveAsk,
                            readTool) == ToolPermission::Allow);
    check(profilePermission(PermissionProfile::InteractiveAsk,
                            stopTool) == ToolPermission::Allow);
    check(profilePermission(PermissionProfile::InteractiveAsk,
                            askTool) == ToolPermission::Ask);
    check(profilePermission(PermissionProfile::InteractiveAsk,
                            floorTool) == ToolPermission::Off);
    check(profilePermission(PermissionProfile::FullAppTest, askTool) ==
          ToolPermission::Allow);
    check(profilePermission(PermissionProfile::FullAppTest,
                            floorTool) == ToolPermission::Ask);
    const ProfileAudit audit =
        profileAudit(PermissionProfile::FullAppTest);
    check(audit.action == "PROFILE_FULL_APP_TEST");
    check(audit.summary ==
          "Applied permission profile: Full App & Test Mode");
    check(audit.clearsSessionApprovedTools && audit.allowed);

    // Audit redaction.
    check(summarizeArguments({}) == "(no arguments)");
    const std::string summary = summarizeArguments(
        {{"action", "\"login_credentials\""},
         {"password", "\"SuperSecretPassword123\""},
         {"bearerToken", "\"abc\""},
         {"residentName", "\"Kal\""}});
    check(summary.find("SuperSecretPassword123") == std::string::npos);
    check(summary.find("password=[REDACTED]") != std::string::npos);
    check(summary.find("bearerToken=[REDACTED]") !=
          std::string::npos);
    check(summary.find("residentName=\"Kal\"") != std::string::npos);
    check(summarizeArguments({{"PASSWORD", "\"x\""}}) ==
          "PASSWORD=[REDACTED]");
    check(summarizeArguments({{"k", std::string(100, 'y')}}).size() ==
          2 + 48);
    check(summarizeArguments({{"a", std::string(200, 'z')},
                              {"b", std::string(200, 'z')},
                              {"c", std::string(200, 'z')},
                              {"d", std::string(200, 'z')}})
              .size() == 160);

    // Schema helpers + catalog.
    check(propSchema("string") == "{\"type\":\"string\"}");
    check(objectSchema({{"query", "string"}, {"limit", "integer"}}) ==
          "{\"type\":\"object\",\"properties\":{\"query\":"
          "{\"type\":\"string\"},\"limit\":{\"type\":\"integer\"}}}");
    check(objectSchema({{"x", "number"}, {"y", "number"}}, {"x", "y"})
              .find("\"required\":[\"x\",\"y\"]") != std::string::npos);
    check(emptyObjectSchema() ==
          "{\"type\":\"object\",\"properties\":{}}");
    const std::vector<CatalogTool> tools = newCatalogTools();
    check(tools.size() == 13);
    const auto findTool = [&tools](const char* name) {
        for (const CatalogTool& t : tools)
            if (std::string(t.name) == name) return &t;
        return static_cast<const CatalogTool*>(nullptr);
    };
    for (const char* n :
         {"get_app_state", "get_app_diagnostics", "list_saved_accounts",
          "navigate_app", "manage_session", "configure_viewer_settings",
          "capture_viewport_and_scene", "run_app_test_suite",
          "assert_app_state", "control_movement",
          "teleport_history_action", "send_social_message",
          "wear_or_detach_inventory"})
        check(findTool(n) != nullptr);
    check(findTool("manage_session")->required.size() == 1);
    check(findTool("capture_viewport_and_scene")->defaultPermission ==
          ToolPermission::Allow);
    check(findTool("run_app_test_suite")->defaultPermission ==
          ToolPermission::Ask);
    check(findTool("navigate_app")->category ==
          ToolCategory::AppControl);
    check(newCatalogResources().size() == 3);
    check(std::string(kRunFullAppQaPromptName) == "run_full_app_qa");

    // Image content block.
    ExecutionResult er;
    er.text = "{}";
    check(contentBlockCount(er) == 1);
    er.imageBase64 = "AQIDBA==";
    er.imageMimeType = "image/jpeg";
    check(contentBlockCount(er) == 2);
    check(imageMimeTypeOrDefault(er) == "image/jpeg");
    er.imageMimeType = "";
    check(imageMimeTypeOrDefault(er) == "image/jpeg");
    er.imageBase64 = "   ";
    check(contentBlockCount(er) == 1);
    return r;
}

}  // namespace linkpoint::mcp_relay
