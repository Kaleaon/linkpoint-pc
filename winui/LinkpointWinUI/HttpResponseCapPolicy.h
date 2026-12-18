// HttpResponseCapPolicy.h — Windows mirror of Android PR #113
// merge 39c53bfdc4fd095ef1aaadcd881a10877b1933d0 "Enforce
// per-request HTTP response byte caps in OkHttp and
// UrlConnectionHttp" (31 files +883/-114), mirror cycle 455.
// HEAD form pinned at Android 052ce1a27b4e9d402898a8c6ff0587bce2f26a85
// (Http.kt/CachingHttp.kt/OkHttpViewerHttp.kt read at that ref
// via PAT route; includes the 052ce1a2 Http-fake
// maxResponseBytes parameter shape — never stale PR-branch code).
//
// Android semantics pinned:
//  - Http.get/post/put/delete/request all take
//    maxResponseBytes, default DEFAULT_MAX_RESPONSE_BYTES
//    16 MiB; negative rejected ("maxResponseBytes must be
//    non-negative: N"). Default put forwards to post, default
//    delete answers 405 empty, request dispatches GET/POST/
//    PUT/DELETE case-insensitively (body null -> empty,
//    contentType null -> application/octet-stream), anything
//    else UnsupportedOperationException.
//  - effectiveResponseCap: status >= 400 ->
//    min(maxResponseBytes, MAX_ERROR_RESPONSE_BYTES 64 KiB),
//    else maxResponseBytes. MAX_HEADER_BYTES 64 KiB.
//  - readBoundedBytes(stream, declaredLength=-1, maxBytes):
//    declared > max rejected upfront; initial capacity
//    declared>0 ? min(declared,65536) : min(max,8192) (never
//    pre-allocate spoofed Content-Length); 8 KiB chunks;
//    streamed total > max throws IOException
//    "HTTP response body exceeded limit of N bytes";
//    declared message "HTTP response body length D exceeds
//    limit of N bytes". Exactly-at-cap succeeds.
//  - UrlConnectionHttp: negative cap fails before connect;
//    declared > effectiveCap rejected upfront EXCEPT HEAD;
//    error stream for status>=400 else input stream, both
//    bounded; null stream -> empty body.
//  - rawSocketRequest (PATCH/MOVE/COPY fallback): status line
//    + all header lines share ONE 64 KiB budget (each line's
//    bytes incl. newline deducted; exceeding throws "HTTP
//    response header exceeded limit of 65536 bytes"); HEAD /
//    204 / 304 -> empty body unread; chunked -> readChunkedBody;
//    Content-Length malformed/negative rejected, else bounded
//    fixed-length (declared>cap upfront, 0 -> empty, initial
//    min(declared,65536), reads only remaining, short EOF
//    returns partial); no length -> close-delimited bounded.
//  - readChunkedBody: initial min(max,8192); size line strips
//    ';' extension + trims; empty or leading '-' or '+' ->
//    "Invalid HTTP chunk size: 'S'"; non-hex/overflow ->
//    "Invalid or overflowed HTTP chunk size: 'S'"; chunk >
//    max-totalRead -> "Chunked HTTP response exceeded limit
//    of N bytes" BEFORE reading it; EOF mid-chunk ->
//    "Unexpected EOF while reading HTTP chunk"; zero chunk ->
//    trailers under a fresh 64 KiB budget; missing size line
//    (EOF) ends body silently.
//  - OkHttpViewerHttp: same effectiveCap + readBoundedBytes
//    over byteStream with contentLength() as declared; null
//    body -> empty. NOTE divergence kept: OkHttp path has no
//    HEAD declared-length exemption and no 204/304 shortcut.
//  - CachingHttp: forwards cap on every verb; cached GET hit
//    larger than caller's cap throws "Cached HTTP response
//    body (S bytes) exceeds limit of N bytes" (never served,
//    never silently refetched); store only cacheable && ok &&
//    non-empty && size <= maxCacheableEntryBytes (32 MiB).
//  - Domain caps: capability RPCs (Caps seed, EventQueue,
//    ViewerSession env/ObjectMedia/chat-session/notecard/
//    upload/settings, MaterialWriter, VoiceSignaling) 1 MiB;
//    Login XML-RPC + grid-info probe 1 MiB; GridSplashInfo
//    live/status 1 MiB; SoundFetcher maxBytesPerSound
//    (default 4 MiB, post-check kept); TextureData /
//    MeshFetcher / SculptFetcher 32 MiB (CapabilityAssetCache
//    forwards its maxResponseBytes, default 16 MiB).
//
// Windows audit (cycle 455): no live WinUI HTTP surface exists
// yet (no WinHTTP/HttpClient in winui/; HTTP lives in the
// base core behind the C ABI, U-67). This header is the
// CONTRACT the WinUI/base-bridge HTTP layer must consume:
// per-request cap parameter on every verb, streaming bounded
// read (WinHttpReadData loop / IBuffer chunks), never
// WinHttpQueryDataAvailable-sized pre-allocation from an
// untrusted Content-Length. UNVERIFIED-ON-WINDOWS: no MSVC
// compile here; host g++ vectors only.
#pragma once

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

namespace linkpoint::http_response_cap {

inline constexpr std::int64_t kDefaultMaxResponseBytes =
    16LL * 1024 * 1024;
inline constexpr std::int64_t kMaxErrorResponseBytes = 64LL * 1024;
inline constexpr std::int64_t kMaxHeaderBytes = 64LL * 1024;
inline constexpr std::int64_t kMaxCapabilityResponseBytes =
    1LL * 1024 * 1024;
inline constexpr std::int64_t kMaxLoginResponseBytes =
    1LL * 1024 * 1024;
inline constexpr std::int64_t kMaxGridMetadataBytes =
    1LL * 1024 * 1024;
inline constexpr std::int64_t kMaxVoiceSignalingBytes =
    1LL * 1024 * 1024;
inline constexpr std::int64_t kDefaultMaxBytesPerSound =
    4LL * 1024 * 1024;
inline constexpr std::int64_t kMaxTextureResponseBytes =
    32LL * 1024 * 1024;
inline constexpr std::int64_t kMaxMeshResponseBytes =
    32LL * 1024 * 1024;
inline constexpr std::int64_t kMaxSculptResponseBytes =
    32LL * 1024 * 1024;
inline constexpr std::int64_t kMaxCacheableEntryBytes =
    32LL * 1024 * 1024;
inline constexpr std::int64_t kReadChunkBytes = 8LL * 1024;
inline constexpr std::int64_t kMaxInitialCapacityBytes = 65536;
inline constexpr std::int64_t kDefaultTimeoutMs = 30000;

enum class CapError {
    None,
    NegativeCap,
    DeclaredTooLarge,
    StreamedTooLarge,
    CachedTooLarge,
    HeaderTooLarge,
    InvalidChunkSize,
    OverflowedChunkSize,
    ChunkedTooLarge,
    UnexpectedChunkEof,
    MalformedContentLength,
    NegativeContentLength,
    UnsupportedMethod,
};

struct CapResult {
    bool ok = true;
    CapError error = CapError::None;
    std::string message;
};

inline CapResult capFailure(CapError e, std::string msg) {
    return CapResult{false, e, std::move(msg)};
}

// effectiveResponseCap; nullopt == negative-cap rejection.
inline std::optional<std::int64_t> effectiveResponseCap(
    int status, std::int64_t maxResponseBytes) {
    if (maxResponseBytes < 0) return std::nullopt;
    if (status >= 400) {
        return (std::min)(maxResponseBytes, kMaxErrorResponseBytes);
    }
    return maxResponseBytes;
}

inline std::string negativeCapMessage(std::int64_t n) {
    return "maxResponseBytes must be non-negative: " +
           std::to_string(n);
}

// readBoundedBytes initial capacity: never trust declared.
inline std::int64_t initialCapacity(std::int64_t declaredLength,
                                    std::int64_t maxBytes) {
    if (declaredLength > 0) {
        return (std::min)(declaredLength, kMaxInitialCapacityBytes);
    }
    return (std::min)(maxBytes, kReadChunkBytes);
}

// Streaming bounded accumulator (readBoundedBytes / OkHttp /
// UrlConnection body). Feed chunks as they arrive; on failure
// the body must be discarded, exactly as the IOException path.
class BoundedBodyReader {
  public:
    BoundedBodyReader(std::int64_t declaredLength,
                      std::int64_t maxBytes)
        : maxBytes_(maxBytes) {
        if (maxBytes < 0) {
            result_ = capFailure(
                CapError::NegativeCap,
                "maxBytes must be non-negative: " +
                    std::to_string(maxBytes));
        } else if (declaredLength > maxBytes) {
            result_ = capFailure(
                CapError::DeclaredTooLarge,
                "HTTP response body length " +
                    std::to_string(declaredLength) +
                    " exceeds limit of " +
                    std::to_string(maxBytes) + " bytes");
        }
        capacity_ = initialCapacity(declaredLength, maxBytes);
    }
    bool feed(std::string_view chunk) {
        if (!result_.ok) return false;
        total_ += static_cast<std::int64_t>(chunk.size());
        if (total_ > maxBytes_) {
            result_ = capFailure(
                CapError::StreamedTooLarge,
                "HTTP response body exceeded limit of " +
                    std::to_string(maxBytes_) + " bytes");
            body_.clear();
            return false;
        }
        body_.append(chunk);
        return true;
    }
    const CapResult& result() const { return result_; }
    const std::string& body() const { return body_; }
    std::int64_t capacity() const { return capacity_; }
    std::int64_t total() const { return total_; }

  private:
    std::int64_t maxBytes_;
    std::int64_t capacity_ = 0;
    std::int64_t total_ = 0;
    std::string body_;
    CapResult result_;
};

// UrlConnectionHttp upfront declared check (HEAD exempt);
// OkHttp path passes headExempt=false (divergence kept).
inline CapResult checkDeclaredLength(std::string_view method,
                                     std::int64_t declaredLength,
                                     std::int64_t effectiveCap,
                                     bool headExempt) {
    if (headExempt && method == "HEAD") return CapResult{};
    if (declaredLength > effectiveCap) {
        return capFailure(
            CapError::DeclaredTooLarge,
            "HTTP response body length " +
                std::to_string(declaredLength) +
                " exceeds limit of " +
                std::to_string(effectiveCap) + " bytes");
    }
    return CapResult{};
}

// rawSocketRequest body-mode selection.
enum class RawBodyMode { Empty,
                         Chunked,
                         FixedLength,
                         CloseDelimited };
inline RawBodyMode rawBodyMode(std::string_view method, int status,
                               bool chunked, bool hasContentLength) {
    if (method == "HEAD" || status == 204 || status == 304) {
        return RawBodyMode::Empty;
    }
    if (chunked) return RawBodyMode::Chunked;
    if (hasContentLength) return RawBodyMode::FixedLength;
    return RawBodyMode::CloseDelimited;
}

// Content-Length header parse (raw socket path).
struct LengthResult {
    CapResult result;
    std::int64_t length = -1;
};
inline LengthResult parseContentLength(std::string_view header) {
    std::string s(header);
    const std::size_t b = s.find_first_not_of(" \t");
    const std::size_t e = s.find_last_not_of(" \t");
    s = (b == std::string::npos) ? "" : s.substr(b, e - b + 1);
    if (s.empty()) {
        return {capFailure(CapError::MalformedContentLength,
                           "Malformed Content-Length header: " + s),
                -1};
    }
    std::size_t i = (s[0] == '-' || s[0] == '+') ? 1 : 0;
    bool digits = i < s.size();
    for (; i < s.size(); ++i) {
        if (s[i] < '0' || s[i] > '9') digits = false;
    }
    if (!digits) {
        return {capFailure(CapError::MalformedContentLength,
                           "Malformed Content-Length header: " + s),
                -1};
    }
    try {
        const std::int64_t v = std::stoll(s);
        if (v < 0) {
            return {capFailure(
                        CapError::NegativeContentLength,
                        "Negative Content-Length header: " +
                            std::to_string(v)),
                    v};
        }
        return {CapResult{}, v};
    } catch (...) {
        return {capFailure(CapError::MalformedContentLength,
                           "Malformed Content-Length header: " + s),
                -1};
    }
}

// Bounded fixed-length reader: reads only `declared` bytes,
// short EOF yields the partial body (Android break, no throw).
class FixedLengthReader {
  public:
    FixedLengthReader(std::int64_t declaredLength,
                      std::int64_t maxBytes)
        : remaining_(declaredLength) {
        if (declaredLength > maxBytes) {
            result_ = capFailure(
                CapError::DeclaredTooLarge,
                "HTTP response body length " +
                    std::to_string(declaredLength) +
                    " exceeds limit of " +
                    std::to_string(maxBytes) + " bytes");
            remaining_ = 0;
        }
        capacity_ = declaredLength == 0
                        ? 0
                        : (std::min)(declaredLength,
                                     kMaxInitialCapacityBytes);
    }
    void feed(std::string_view chunk) {
        if (!result_.ok || remaining_ <= 0) return;
        const std::size_t take = static_cast<std::size_t>(
            (std::min)(remaining_,
                       static_cast<std::int64_t>(chunk.size())));
        body_.append(chunk.substr(0, take));
        remaining_ -= static_cast<std::int64_t>(take);
    }
    const CapResult& result() const { return result_; }
    const std::string& body() const { return body_; }
    std::int64_t capacity() const { return capacity_; }
    bool complete() const { return remaining_ == 0; }

  private:
    std::int64_t remaining_;
    std::int64_t capacity_ = 0;
    std::string body_;
    CapResult result_;
};

// Shared 64 KiB header budget (status line + headers, or
// chunk trailers under a fresh budget). Line byte counts
// include the newline, as readAsciiLine counts them.
class HeaderBudget {
  public:
    explicit HeaderBudget(std::int64_t budget = kMaxHeaderBytes)
        : remaining_(budget) {}
    CapResult consumeLine(std::int64_t lineBytes) {
        if (lineBytes > remaining_) {
            return capFailure(
                CapError::HeaderTooLarge,
                "HTTP response header exceeded limit of " +
                    std::to_string(kMaxHeaderBytes) + " bytes");
        }
        remaining_ -= lineBytes;
        return CapResult{};
    }
    std::int64_t remaining() const { return remaining_; }

  private:
    std::int64_t remaining_;
};

// Chunk-size line parse: strip ';' extension, trim, reject
// empty/signed, hex with overflow detection.
struct ChunkSizeResult {
    CapResult result;
    std::int64_t size = -1;
};
inline ChunkSizeResult parseChunkSize(std::string_view line) {
    std::string s(line.substr(0, line.find(';')));
    const std::size_t b = s.find_first_not_of(" \t\r");
    const std::size_t e = s.find_last_not_of(" \t\r");
    s = (b == std::string::npos) ? "" : s.substr(b, e - b + 1);
    if (s.empty() || s[0] == '-' || s[0] == '+') {
        return {capFailure(CapError::InvalidChunkSize,
                           "Invalid HTTP chunk size: '" + s + "'"),
                -1};
    }
    std::int64_t v = 0;
    for (char c : s) {
        int d;
        if (c >= '0' && c <= '9') d = c - '0';
        else if (c >= 'a' && c <= 'f') d = c - 'a' + 10;
        else if (c >= 'A' && c <= 'F') d = c - 'A' + 10;
        else {
            return {capFailure(
                        CapError::OverflowedChunkSize,
                        "Invalid or overflowed HTTP chunk size: '" +
                            s + "'"),
                    -1};
        }
        if (v > (INT64_MAX - d) / 16) {
            return {capFailure(
                        CapError::OverflowedChunkSize,
                        "Invalid or overflowed HTTP chunk size: '" +
                            s + "'"),
                    -1};
        }
        v = v * 16 + d;
    }
    return {CapResult{}, v};
}

// Chunk must fit before any of it is read.
inline CapResult checkChunkFits(std::int64_t chunkSize,
                                std::int64_t totalRead,
                                std::int64_t maxBytes) {
    if (chunkSize > maxBytes - totalRead) {
        return capFailure(
            CapError::ChunkedTooLarge,
            "Chunked HTTP response exceeded limit of " +
                std::to_string(maxBytes) + " bytes");
    }
    return CapResult{};
}

inline CapResult chunkEofFailure() {
    return capFailure(CapError::UnexpectedChunkEof,
                      "Unexpected EOF while reading HTTP chunk");
}

// CachingHttp decisions.
inline CapResult checkCachedHit(std::int64_t cachedSize,
                                std::int64_t maxResponseBytes) {
    if (cachedSize > maxResponseBytes) {
        return capFailure(
            CapError::CachedTooLarge,
            "Cached HTTP response body (" +
                std::to_string(cachedSize) +
                " bytes) exceeds limit of " +
                std::to_string(maxResponseBytes) + " bytes");
    }
    return CapResult{};
}
inline bool shouldStoreInCache(bool cacheable, int status,
                               std::int64_t bodySize,
                               std::int64_t maxCacheableEntryBytes =
                                   kMaxCacheableEntryBytes) {
    return cacheable && status >= 200 && status <= 299 &&
           bodySize > 0 && bodySize <= maxCacheableEntryBytes;
}

// Http.request dispatch + defaults.
enum class Verb { Get,
                  Post,
                  Put,
                  Delete,
                  Unsupported };
inline Verb dispatchVerb(std::string_view method) {
    std::string m(method);
    for (char& c : m) {
        if (c >= 'a' && c <= 'z') c = static_cast<char>(c - 'a' + 'A');
    }
    if (m == "GET") return Verb::Get;
    if (m == "POST") return Verb::Post;
    if (m == "PUT") return Verb::Put;
    if (m == "DELETE") return Verb::Delete;
    return Verb::Unsupported;
}
// Default-interface fallbacks: put->post, delete->405 empty.
inline constexpr int kDefaultDeleteStatus = 405;
inline std::string_view defaultContentType(
    std::optional<std::string_view> contentType) {
    return contentType.value_or("application/octet-stream");
}

// Domain cap table (PR #113 call sites).
enum class Domain {
    CapabilityRpc,
    LoginXmlRpc,
    GridInfo,
    GridSplash,
    VoiceSignaling,
    MaterialWriter,
    Sound,
    Texture,
    Mesh,
    Sculpt,
    Generic,
};
inline std::int64_t domainCap(Domain d) {
    switch (d) {
    case Domain::CapabilityRpc:
        return kMaxCapabilityResponseBytes;
    case Domain::LoginXmlRpc:
        return kMaxLoginResponseBytes;
    case Domain::GridInfo:
        return kMaxGridMetadataBytes;
    case Domain::GridSplash:
        return kMaxGridMetadataBytes;
    case Domain::VoiceSignaling:
        return kMaxVoiceSignalingBytes;
    case Domain::MaterialWriter:
        return kMaxCapabilityResponseBytes;
    case Domain::Sound:
        return kDefaultMaxBytesPerSound;
    case Domain::Texture:
        return kMaxTextureResponseBytes;
    case Domain::Mesh:
        return kMaxMeshResponseBytes;
    case Domain::Sculpt:
        return kMaxSculptResponseBytes;
    case Domain::Generic:
        return kDefaultMaxResponseBytes;
    }
    return kDefaultMaxResponseBytes;
}

struct SelfTestResult {
    int checks = 0;
    int failures = 0;
};

inline SelfTestResult httpResponseCapSelfTest() {
    SelfTestResult r;
    auto check = [&r](bool cond) {
        ++r.checks;
        if (!cond) ++r.failures;
    };
    // Constants.
    check(kDefaultMaxResponseBytes == 16777216);
    check(kMaxErrorResponseBytes == 65536);
    check(kMaxHeaderBytes == 65536);
    check(domainCap(Domain::CapabilityRpc) == 1048576);
    check(domainCap(Domain::LoginXmlRpc) == 1048576);
    check(domainCap(Domain::Sound) == 4194304);
    check(domainCap(Domain::Texture) == 33554432);
    check(domainCap(Domain::Mesh) == 33554432);
    check(domainCap(Domain::Sculpt) == 33554432);
    check(domainCap(Domain::Generic) == kDefaultMaxResponseBytes);
    // effectiveResponseCap.
    check(effectiveResponseCap(200, 1048576) == 1048576);
    check(effectiveResponseCap(399, 1048576) == 1048576);
    check(effectiveResponseCap(400, 1048576) == 65536);
    check(effectiveResponseCap(500, 1024) == 1024);
    check(effectiveResponseCap(404, 0) == 0);
    check(!effectiveResponseCap(200, -1));
    check(negativeCapMessage(-5) ==
          "maxResponseBytes must be non-negative: -5");
    // Initial capacity never trusts declared length.
    check(initialCapacity(100000000, 16777216) == 65536);
    check(initialCapacity(100, 16777216) == 100);
    check(initialCapacity(-1, 16777216) == 8192);
    check(initialCapacity(-1, 100) == 100);
    check(initialCapacity(0, 16777216) == 8192);
    // Bounded reader: declared upfront, exact cap, overflow.
    BoundedBodyReader declared(101, 100);
    check(!declared.result().ok &&
          declared.result().error == CapError::DeclaredTooLarge);
    check(declared.result().message ==
          "HTTP response body length 101 exceeds limit of 100 bytes");
    BoundedBodyReader exact(-1, 5);
    check(exact.feed("abc") && exact.feed("de"));
    check(exact.body() == "abcde" && exact.total() == 5);
    check(!exact.feed("f"));
    check(exact.result().error == CapError::StreamedTooLarge);
    check(exact.result().message ==
          "HTTP response body exceeded limit of 5 bytes");
    check(exact.body().empty());
    BoundedBodyReader zeroCap(-1, 0);
    check(zeroCap.feed(""));
    check(!zeroCap.feed("x"));
    BoundedBodyReader negCap(-1, -1);
    check(!negCap.result().ok &&
          negCap.result().error == CapError::NegativeCap);
    // HEAD exemption is UrlConnection-only.
    check(checkDeclaredLength("HEAD", 999999, 100, true).ok);
    check(!checkDeclaredLength("HEAD", 999999, 100, false).ok);
    check(!checkDeclaredLength("GET", 101, 100, true).ok);
    check(checkDeclaredLength("GET", 100, 100, true).ok);
    check(checkDeclaredLength("GET", -1, 100, true).ok);
    // Raw body modes.
    check(rawBodyMode("HEAD", 200, true, true) == RawBodyMode::Empty);
    check(rawBodyMode("GET", 204, false, true) == RawBodyMode::Empty);
    check(rawBodyMode("GET", 304, false, false) == RawBodyMode::Empty);
    check(rawBodyMode("PATCH", 200, true, true) ==
          RawBodyMode::Chunked);
    check(rawBodyMode("PATCH", 200, false, true) ==
          RawBodyMode::FixedLength);
    check(rawBodyMode("PATCH", 200, false, false) ==
          RawBodyMode::CloseDelimited);
    // Content-Length parse.
    check(parseContentLength(" 42 ").length == 42);
    check(parseContentLength("0").result.ok);
    check(parseContentLength("abc").result.error ==
          CapError::MalformedContentLength);
    check(parseContentLength("").result.error ==
          CapError::MalformedContentLength);
    check(parseContentLength("-3").result.error ==
          CapError::NegativeContentLength);
    check(parseContentLength("-3").result.message ==
          "Negative Content-Length header: -3");
    // Fixed-length: partial EOF, extra ignored, zero, upfront.
    FixedLengthReader partial(10, 100);
    partial.feed("abcd");
    check(partial.body() == "abcd" && !partial.complete());
    check(partial.result().ok);
    FixedLengthReader extra(3, 100);
    extra.feed("abcdef");
    check(extra.body() == "abc" && extra.complete());
    FixedLengthReader zeroLen(0, 100);
    check(zeroLen.body().empty() && zeroLen.capacity() == 0);
    FixedLengthReader tooBig(101, 100);
    check(!tooBig.result().ok && tooBig.body().empty());
    check(FixedLengthReader(1000000, 2000000).capacity() == 65536);
    // Header budget shared across lines.
    HeaderBudget hb;
    check(hb.consumeLine(20).ok && hb.remaining() == 65516);
    check(hb.consumeLine(65516).ok && hb.remaining() == 0);
    check(!hb.consumeLine(1).ok);
    check(hb.consumeLine(1).message ==
          "HTTP response header exceeded limit of 65536 bytes");
    HeaderBudget hb2;
    check(!hb2.consumeLine(65537).ok);
    check(HeaderBudget().consumeLine(65536).ok);
    // Chunk sizes.
    check(parseChunkSize("a").size == 10);
    check(parseChunkSize("FF;ext=1").size == 255);
    check(parseChunkSize(" 10 ").size == 16);
    check(parseChunkSize("0").size == 0);
    check(parseChunkSize("").result.error ==
          CapError::InvalidChunkSize);
    check(parseChunkSize("-a").result.error ==
          CapError::InvalidChunkSize);
    check(parseChunkSize("+a").result.message ==
          "Invalid HTTP chunk size: '+a'");
    check(parseChunkSize("zz").result.error ==
          CapError::OverflowedChunkSize);
    check(parseChunkSize("fffffffffffffffff").result.error ==
          CapError::OverflowedChunkSize);
    check(checkChunkFits(100, 0, 100).ok);
    check(checkChunkFits(50, 50, 100).ok);
    check(!checkChunkFits(51, 50, 100).ok);
    check(checkChunkFits(51, 50, 100).message ==
          "Chunked HTTP response exceeded limit of 100 bytes");
    check(chunkEofFailure().message ==
          "Unexpected EOF while reading HTTP chunk");
    // Cache decisions.
    check(checkCachedHit(100, 100).ok);
    check(!checkCachedHit(101, 100).ok);
    check(checkCachedHit(101, 100).message ==
          "Cached HTTP response body (101 bytes) exceeds limit "
          "of 100 bytes");
    check(shouldStoreInCache(true, 200, 10));
    check(!shouldStoreInCache(true, 200, 0));
    check(!shouldStoreInCache(true, 404, 10));
    check(!shouldStoreInCache(false, 200, 10));
    check(shouldStoreInCache(true, 200, kMaxCacheableEntryBytes));
    check(!shouldStoreInCache(true, 200,
                              kMaxCacheableEntryBytes + 1));
    // Dispatch/defaults.
    check(dispatchVerb("get") == Verb::Get);
    check(dispatchVerb("POST") == Verb::Post);
    check(dispatchVerb("Put") == Verb::Put);
    check(dispatchVerb("delete") == Verb::Delete);
    check(dispatchVerb("PATCH") == Verb::Unsupported);
    check(kDefaultDeleteStatus == 405);
    check(defaultContentType(std::nullopt) ==
          "application/octet-stream");
    check(defaultContentType(std::string_view("text/xml")) ==
          "text/xml");
    check(kDefaultTimeoutMs == 30000);
    check(kReadChunkBytes == 8192);
    return r;
}

} // namespace linkpoint::http_response_cap
