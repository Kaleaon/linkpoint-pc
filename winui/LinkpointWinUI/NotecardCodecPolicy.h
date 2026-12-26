// NotecardCodecPolicy.h — Windows mirror of BC-1 canonical notecard
// codec, linkpoint-base ecf69357d190d94d24cbc16c231bab4e18df9759
// (src/commonMain/kotlin/app/linkpoint/core/inventory/
// NotecardParser.kt + commonTest NotecardParserTest.kt), mirror
// cycle 425.
//
// Pure C++ header/logic only: no WinRT, no UI, no file I/O. Bodies
// are UTF-8 byte strings (std::string); Text length is a UTF-8 BYTE
// count, never UTF-16 code units (WinUI TextBox text must be
// converted to UTF-8 before it reaches this contract / the base
// mingwX64 C ABI, and the byte count taken after conversion).
//
// Windows-parameter rule (the point of this mirror): a desktop
// editor surface habitually presents CRLF, but the shell must NOT
// pre-normalize the body before encode — BC-1 pins encode as
// CR-preserving (the live Android upload behaviour; the dead
// CR-normalizing NotecardEncoder twin is superseded). Any CRLF
// presentation for display is view-only and must not feed back
// into the saved bytes. Decode normalizes CRLF to LF; a lone CR
// survives. When the base C ABI exposes NotecardParser, this
// header is deleted and the shell consumes it — no second encoder.
//
// UNVERIFIED-ON-WINDOWS: authored and host-compiled on Linux only;
// no MSVC/WinUI compile has run. Invalid-UTF-8 replacement
// (Kotlin decodeToString) is not reproduced: byte strings pass
// through, identical for every valid-UTF-8 asset.
#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace linkpoint::notecard_codec {

inline constexpr int kAssetTypeNotecard = 7; // AT_NOTECARD

namespace detail {

inline bool startsWithAt(const std::string& bytes, std::size_t offset,
                         const char* prefix, std::size_t limit) {
    const std::string p(prefix);
    if (offset + p.size() > limit || offset + p.size() > bytes.size())
        return false;
    return bytes.compare(offset, p.size(), p) == 0;
}

inline std::size_t skipHorizontalWhitespace(const std::string& bytes,
                                            std::size_t from,
                                            std::size_t to) {
    std::size_t i = from;
    while (i < to && (bytes[i] == ' ' || bytes[i] == '\t')) ++i;
    return i;
}

inline std::size_t skipUtf8Bom(const std::string& bytes) {
    if (bytes.size() >= 3 &&
        static_cast<unsigned char>(bytes[0]) == 0xEF &&
        static_cast<unsigned char>(bytes[1]) == 0xBB &&
        static_cast<unsigned char>(bytes[2]) == 0xBF)
        return 3;
    return 0;
}

// Strip trailing NULs, normalize CRLF -> LF (lone CR survives).
inline std::string decodeCleanUtf8(const std::string& bytes,
                                   std::size_t offset, std::size_t length) {
    if (length == 0) return "";
    std::size_t actual = length;
    while (actual > 0 && bytes[offset + actual - 1] == '\0') --actual;
    std::string out;
    out.reserve(actual);
    for (std::size_t i = 0; i < actual; ++i) {
        const char c = bytes[offset + i];
        if (c == '\r' && i + 1 < actual && bytes[offset + i + 1] == '\n')
            continue; // drop CR of CRLF; LF emitted next iteration
        out.push_back(c);
    }
    return out;
}

inline bool parseInt(const std::string& raw, long long& value) {
    std::size_t b = 0, e = raw.size();
    while (b < e && (raw[b] == ' ' || raw[b] == '\t' || raw[b] == '\r' ||
                     raw[b] == '\n'))
        ++b;
    while (e > b && (raw[e - 1] == ' ' || raw[e - 1] == '\t' ||
                     raw[e - 1] == '\r' || raw[e - 1] == '\n'))
        --e;
    if (b == e) return false;
    bool neg = false;
    if (raw[b] == '+' || raw[b] == '-') {
        neg = raw[b] == '-';
        ++b;
    }
    if (b == e) return false;
    long long v = 0;
    for (std::size_t i = b; i < e; ++i) {
        if (raw[i] < '0' || raw[i] > '9') return false;
        v = v * 10 + (raw[i] - '0');
    }
    value = neg ? -v : v;
    return true;
}

} // namespace detail

// extractBodyText: Linden-header assets yield the Text-length body;
// raw UTF-8 (no header) returns whole, BOM skipped.
inline std::string extractBodyText(const std::string& assetBytes) {
    if (assetBytes.empty()) return "";
    const std::size_t startOffset = detail::skipUtf8Bom(assetBytes);
    const std::size_t headerStart = detail::skipHorizontalWhitespace(
        assetBytes, startOffset, assetBytes.size());
    if (!detail::startsWithAt(assetBytes, headerStart,
                              "Linden text version ", assetBytes.size()))
        return detail::decodeCleanUtf8(assetBytes, startOffset,
                                       assetBytes.size() - startOffset);

    std::size_t cursor = startOffset;
    int braceDepth = 0;
    while (cursor < assetBytes.size()) {
        const std::size_t lineEnd = assetBytes.find('\n', cursor);
        const bool hasLineEnd = lineEnd != std::string::npos;
        std::size_t contentEnd = hasLineEnd ? lineEnd : assetBytes.size();
        if (hasLineEnd && lineEnd > cursor && assetBytes[lineEnd - 1] == '\r')
            contentEnd = lineEnd - 1;
        const std::size_t trimmedStart =
            detail::skipHorizontalWhitespace(assetBytes, cursor, contentEnd);
        // Outer block is braceDepth <= 1; embedded items sit deeper,
        // so their descriptions never masquerade as Text length.
        if (braceDepth <= 1 &&
            detail::startsWithAt(assetBytes, trimmedStart, "Text length ",
                                 contentEnd)) {
            long long byteLength = 0;
            const std::string lengthStr = assetBytes.substr(
                trimmedStart + 12, contentEnd - (trimmedStart + 12));
            if (detail::parseInt(lengthStr, byteLength) && hasLineEnd) {
                const std::size_t bodyStart = lineEnd + 1;
                long long safe = byteLength < 0 ? 0 : byteLength;
                const long long avail =
                    static_cast<long long>(assetBytes.size() - bodyStart);
                if (safe > avail) safe = avail;
                return detail::decodeCleanUtf8(
                    assetBytes, bodyStart, static_cast<std::size_t>(safe));
            }
        }
        for (std::size_t i = trimmedStart; i < contentEnd; ++i) {
            if (assetBytes[i] == '{') ++braceDepth;
            else if (assetBytes[i] == '}' && braceDepth > 0) --braceDepth;
        }
        if (!hasLineEnd) break;
        cursor = lineEnd + 1;
    }
    return detail::decodeCleanUtf8(assetBytes, startOffset,
                                   assetBytes.size() - startOffset);
}

// encodeLindenNotecard: version-2 payload, count 0, byte-length
// header, body AS GIVEN (CR/CRLF preserved), "\n}\n" trailer.
inline std::string encodeLindenNotecard(const std::string& bodyUtf8) {
    std::string out = "Linden text version 2\n{\n"
                      "LLEmbeddedItems version 1\n{\ncount 0\n}\n"
                      "Text length " +
                      std::to_string(bodyUtf8.size()) + "\n";
    out += bodyUtf8;
    out += "\n}\n";
    return out;
}

inline int runNotecardCodecPolicySelfTest() {
    int failures = 0;
    auto check = [&](bool ok) { if (!ok) ++failures; };

    // Multi-byte UTF-8 round-trip, braces inside body (base vector 1;
    // bytes spelled out so source encoding cannot skew them).
    const std::string multi =
        "Caf\xC3\xA9 na\xC3\xAFve \xE2\x80\x94 "
        "\xE6\x9D\xB1\xE4\xBA\xAC\xE3\x82\xBF\xE3\x83\xAF\xE3\x83\xBC "
        "\xE2\x80\x94 \xF0\x9F\x9A\x80\xE2\x9C\xA8\n"
        "Second line with } braces { inside body!";
    check(extractBodyText(encodeLindenNotecard(multi)) == multi);
    check(encodeLindenNotecard(multi).find(
              "Text length " + std::to_string(multi.size()) + "\n") !=
          std::string::npos);

    // Embedded-items block, nested braces before outer Text length.
    const std::string body = "Rules of the region:\n1. Be kind.\n2. Have fun!";
    const std::string wire =
        "Linden text version 2\n{\nLLEmbeddedItems version 1\n{\n"
        "count 1\n{\next char index 0\ninv_item\t0\n\t{\n"
        "\titem_id\t11111111-2222-3333-4444-555555555555\n"
        "\tname\tEmbedded Landmark|\n\t}\n}\n}\nText length " +
        std::to_string(body.size()) + "\n" + body + "\n}\n";
    check(extractBodyText(wire) == body);

    // CRLF wire + empty notecard; decode CRLF -> LF.
    check(extractBodyText(
              "Linden text version 1\r\n{\r\nText length 0\r\n}\r\n") == "");
    const std::string crlfBody = "Line A\r\nLine B";
    const std::string crlfWire =
        "Linden text version 2\r\n{\r\nLLEmbeddedItems version 1\r\n"
        "{\r\ncount 0\r\n}\r\nText length " +
        std::to_string(crlfBody.size()) + "\r\n" + crlfBody + "\r\n}\r\n";
    check(extractBodyText(crlfWire) == "Line A\nLine B");

    // Plain UTF-8 fallback, BOM skipped.
    check(extractBodyText(std::string("\xEF\xBB\xBF") +
                          "Plain OpenSim text asset \xE2\x80\x94 "
                          "\xD0\xBF\xD1\x80\xD0\xB8\xD0\xB2\xD0\xB5\xD1\x82!") ==
          "Plain OpenSim text asset \xE2\x80\x94 "
          "\xD0\xBF\xD1\x80\xD0\xB8\xD0\xB2\xD0\xB5\xD1\x82!");

    // CR pin: encode does NOT normalize; length counts bytes as
    // given; decode CRLF -> LF, lone CR survives.
    const std::string crBody = "Line A\r\nLine B\rLine C";
    const std::string encoded = encodeLindenNotecard(crBody);
    check(encoded.find("Text length " + std::to_string(crBody.size()) +
                       "\n") != std::string::npos);
    check(encoded.find(crBody) != std::string::npos);
    check(extractBodyText(encoded) == "Line A\nLine B\rLine C");

    // Byte-shape pins: exact header/trailer, empty body, NUL strip,
    // oversized/negative length clamping, no-header CRLF decode.
    check(encodeLindenNotecard("") ==
          "Linden text version 2\n{\nLLEmbeddedItems version 1\n{\n"
          "count 0\n}\nText length 0\n\n}\n");
    check(extractBodyText(encodeLindenNotecard("")) == "");
    check(extractBodyText(std::string("hi\0\0", 4)) == "hi");
    check(extractBodyText("Linden text version 2\n{\nText length 999\nab") ==
          "ab");
    check(extractBodyText("Linden text version 2\n{\nText length -3\nab") ==
          "");
    check(extractBodyText("a\r\nb\rc") == "a\nb\rc");
    check(extractBodyText("") == "");
    check(kAssetTypeNotecard == 7);

    return failures;
}

} // namespace linkpoint::notecard_codec
