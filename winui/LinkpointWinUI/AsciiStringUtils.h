// AsciiStringUtils.h -- Shared ASCII string helpers for WinUI policy headers.
// Pure C++20, locale-independent (no <cctype>), leaves non-ASCII UTF-8 bytes
// unchanged.

#pragma once

#include <cstddef>
#include <string>
#include <string_view>

namespace linkpoint::ascii {

inline constexpr std::string_view kAsciiWhitespace = " \t\r\n";
inline constexpr std::string_view kExtendedAsciiWhitespace = " \t\r\n\f\v";

inline bool isBlank(std::string_view s,
                    std::string_view whitespace = kAsciiWhitespace) {
    return s.find_first_not_of(whitespace) == std::string_view::npos;
}

inline std::string trim(std::string_view s,
                        std::string_view whitespace = kAsciiWhitespace) {
    const std::size_t b = s.find_first_not_of(whitespace);
    if (b == std::string_view::npos) return {};
    const std::size_t e = s.find_last_not_of(whitespace);
    return std::string(s.substr(b, e - b + 1));
}

inline std::string lowerAscii(std::string_view s) {
    std::string out(s);
    for (char& c : out) {
        if (c >= 'A' && c <= 'Z') {
            c = static_cast<char>(c - 'A' + 'a');
        }
    }
    return out;
}

inline bool equalsIgnoreCase(std::string_view a, std::string_view b) {
    if (a.size() != b.size()) return false;
    for (std::size_t i = 0; i < a.size(); ++i) {
        char ca = a[i];
        char cb = b[i];
        if (ca >= 'A' && ca <= 'Z') ca = static_cast<char>(ca - 'A' + 'a');
        if (cb >= 'A' && cb <= 'Z') cb = static_cast<char>(cb - 'A' + 'a');
        if (ca != cb) return false;
    }
    return true;
}

inline bool containsIgnoreCase(std::string_view hay, std::string_view needle) {
    if (needle.empty()) return true;
    return lowerAscii(hay).find(lowerAscii(needle)) != std::string::npos;
}

}  // namespace linkpoint::ascii
