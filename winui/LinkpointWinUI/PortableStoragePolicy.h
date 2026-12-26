// PortableStoragePolicy.h — Strict executable-relative portable storage
// contract for the native WinUI 3 shell (Cutover Gate G7).
//
// Pure C++20 header (no <windows.h> or WinRT runtime calls) so it compiles
// cleanly under MSVC /W4 /std:c++20 /DNOMINMAX and Linux g++ / clang++.
//
// Contract (see docs/WINUI-TRANSITION-CONTRACT.md):
//   - The sole WinUI 3 state root is the parent directory of
//     LinkpointWinUI.exe (resolved at runtime via GetModuleFileNameW).
//   - All persistent settings, logs, caches, and per-feature stores live
//     strictly inside that executable directory.
//   - OS-global roots (user profile AppData/LocalAppData, Temp, WinRT
//     ApplicationData local folders) and parent-directory traversals (..)
//     are rejected.
//   - Moving or copying the application directory to another drive or path
//     preserves every canonical store relative to the executable root.
#pragma once

#include <array>
#include <cstddef>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

#include "AsciiStringUtils.h"
#include "PolicyCommon.h"

namespace linkpoint::portable_storage {

using linkpoint::policy::SelfTestResult;

// Canonical relative subpaths inside the executable directory.
inline constexpr std::string_view kConfigFile = "linkpoint-pc.properties";
inline constexpr std::string_view kCacheDir = "Cache";
inline constexpr std::string_view kChatLogsDir = "chat_logs";
inline constexpr std::string_view kBugReportsDir = "bug-reports";
inline constexpr std::string_view kControlsDir = "Controls";
inline constexpr std::string_view kAccessibilityDir = "Accessibility";
inline constexpr std::string_view kDirectorDir = "director";
inline constexpr std::string_view kLogFile = "linkpoint-pc.log";
inline constexpr std::string_view kLogRotationFile = "linkpoint-pc.log.1";

inline constexpr std::array<std::string_view, 9> kCanonicalSubpaths = {
    kConfigFile,
    kCacheDir,
    kChatLogsDir,
    kBugReportsDir,
    kControlsDir,
    kAccessibilityDir,
    kDirectorDir,
    kLogFile,
    kLogRotationFile,
};

inline bool isPathSeparator(char c) {
    return c == '\\' || c == '/';
}

inline bool containsNul(std::string_view s) {
    return s.find('\0') != std::string_view::npos;
}

// Rejects environment-expanded or OS-global storage roots that violate
// strict executable-relative portability.
inline bool containsForbiddenOsGlobalRoot(std::string_view path) {
    if (path.empty()) return false;
    const std::string lower = linkpoint::ascii::lowerAscii(path);
    std::string normalized = lower;
    for (char& c : normalized) {
        if (c == '\\') c = '/';
    }

    constexpr std::array<std::string_view, 12> kForbiddenTokens = {
        "%localappdata%",
        "%appdata%",
        "%temp%",
        "%tmp%",
        "%userprofile%",
        "%programdata%",
        "applicationdata",
        "localfolder",
        "/appdata/local",
        "/appdata/roaming",
        "/windows/temp",
        "/local settings/temp",
    };

    for (std::string_view token : kForbiddenTokens) {
        if (normalized.find(token) != std::string::npos) {
            return true;
        }
    }

    if (normalized == "/tmp" || normalized.rfind("/tmp/", 0) == 0) {
        return true;
    }

    return false;
}

// Splits a path into non-empty components on '/' and '\\'.
inline std::vector<std::string> splitPathSegments(std::string_view path) {
    std::vector<std::string> segments;
    std::size_t i = 0;
    while (i < path.size()) {
        while (i < path.size() && isPathSeparator(path[i])) {
            ++i;
        }
        const std::size_t start = i;
        while (i < path.size() && !isPathSeparator(path[i])) {
            ++i;
        }
        if (i > start) {
            segments.emplace_back(path.substr(start, i - start));
        }
    }
    return segments;
}

inline bool hasTraversalSegment(std::string_view path) {
    for (const std::string& seg : splitPathSegments(path)) {
        if (seg == "..") {
            return true;
        }
    }
    return false;
}

inline bool isAbsolutePath(std::string_view path) {
    if (path.empty()) return false;
    if (isPathSeparator(path[0])) return true;
    if (path.size() >= 2 &&
        ((path[0] >= 'A' && path[0] <= 'Z') || (path[0] >= 'a' && path[0] <= 'z')) &&
        path[1] == ':') {
        return true;
    }
    return false;
}

// Resolves the executable directory from the full module path returned by
// GetModuleFileNameW (converted to UTF-8). Returns std::nullopt when the
// module path is blank, lacks a parent directory, contains traversal, or
// points into a forbidden OS-global storage root.
inline std::optional<std::string> resolveExecutableRoot(std::string_view modulePath) {
    if (containsNul(modulePath) || linkpoint::ascii::isBlank(modulePath)) {
        return std::nullopt;
    }
    const std::string trimmed = linkpoint::ascii::trim(modulePath);
    if (trimmed.empty() || isPathSeparator(trimmed.back())) {
        return std::nullopt;
    }
    if (hasTraversalSegment(trimmed) || containsForbiddenOsGlobalRoot(trimmed)) {
        return std::nullopt;
    }

    const std::size_t lastSep = trimmed.find_last_of("\\/");
    if (lastSep == std::string::npos || lastSep == 0) {
        return std::nullopt;
    }

    std::string dir = trimmed.substr(0, lastSep);
    // Preserve drive root separator (e.g. "D:\\") while trimming redundant
    // trailing separators from deeper paths.
    while (dir.size() > 1 && isPathSeparator(dir.back())) {
        if (dir.size() == 3 && dir[1] == ':') {
            break;
        }
        dir.pop_back();
    }
    if (dir.size() == 2 && dir[1] == ':') {
        dir.push_back(trimmed[lastSep]);
    }

    if (dir.empty() || containsForbiddenOsGlobalRoot(dir)) {
        return std::nullopt;
    }
    return dir;
}

// Validates that a subpath is strictly relative, free of traversal (..),
// free of environment expansion or drive prefixes, and not an OS-global root.
inline bool isValidRelativeSubpath(std::string_view relativeSubpath) {
    if (containsNul(relativeSubpath) || linkpoint::ascii::isBlank(relativeSubpath)) {
        return false;
    }
    const std::string trimmed = linkpoint::ascii::trim(relativeSubpath);
    if (trimmed.empty() || isAbsolutePath(trimmed)) {
        return false;
    }
    if (trimmed.find('%') != std::string::npos || trimmed.find(':') != std::string::npos) {
        return false;
    }
    if (containsForbiddenOsGlobalRoot(trimmed)) {
        return false;
    }

    const std::vector<std::string> segments = splitPathSegments(trimmed);
    if (segments.empty()) {
        return false;
    }
    std::size_t meaningfulSegments = 0;
    for (const std::string& seg : segments) {
        if (seg == "..") {
            return false;
        }
        if (seg != ".") {
            ++meaningfulSegments;
        }
    }
    return meaningfulSegments > 0;
}

// Checks whether candidatePath is strictly contained within executableRoot
// using case-insensitive segment prefix matching (matching Windows NTFS
// semantics) while rejecting traversal and OS-global roots.
inline bool isPathContainedInRoot(std::string_view executableRoot,
                                  std::string_view candidatePath) {
    if (containsNul(executableRoot) || containsNul(candidatePath)) {
        return false;
    }
    if (linkpoint::ascii::isBlank(executableRoot) || linkpoint::ascii::isBlank(candidatePath)) {
        return false;
    }
    if (hasTraversalSegment(executableRoot) || hasTraversalSegment(candidatePath)) {
        return false;
    }
    if (containsForbiddenOsGlobalRoot(executableRoot) || containsForbiddenOsGlobalRoot(candidatePath)) {
        return false;
    }

    const std::vector<std::string> rootSegs = splitPathSegments(executableRoot);
    const std::vector<std::string> candSegs = splitPathSegments(candidatePath);
    if (rootSegs.empty() || candSegs.size() < rootSegs.size()) {
        return false;
    }

    for (std::size_t i = 0; i < rootSegs.size(); ++i) {
        if (!linkpoint::ascii::equalsIgnoreCase(rootSegs[i], candSegs[i])) {
            return false;
        }
    }
    return true;
}

// Resolves a canonical relative store path inside executableRoot.
// Returns std::nullopt if the root or relative subpath violates policy.
inline std::optional<std::string> resolvePortablePath(std::string_view executableRoot,
                                                      std::string_view relativeSubpath) {
    if (containsNul(executableRoot) || linkpoint::ascii::isBlank(executableRoot)) {
        return std::nullopt;
    }
    const std::string trimmedRoot = linkpoint::ascii::trim(executableRoot);
    if (hasTraversalSegment(trimmedRoot) || containsForbiddenOsGlobalRoot(trimmedRoot)) {
        return std::nullopt;
    }
    if (!isValidRelativeSubpath(relativeSubpath)) {
        return std::nullopt;
    }

    const char sep = (trimmedRoot.find('\\') != std::string::npos) ? '\\' : '/';
    std::string out = trimmedRoot;
    while (out.size() > 1 && isPathSeparator(out.back())) {
        if (out.size() == 3 && out[1] == ':') {
            break;
        }
        out.pop_back();
    }

    const std::vector<std::string> relSegs = splitPathSegments(relativeSubpath);
    for (const std::string& seg : relSegs) {
        if (seg == ".") continue;
        if (!out.empty() && !isPathSeparator(out.back())) {
            out.push_back(sep);
        }
        out += seg;
    }

    if (!isPathContainedInRoot(trimmedRoot, out)) {
        return std::nullopt;
    }
    return out;
}

// Verifies directory-move invariance: moving LinkpointWinUI.exe from
// oldExePath to newExePath resolves relativeSubpath inside the new root with
// an identical relative suffix and keeps it disjoint from the old root.
inline bool isDirectoryMoveInvariant(std::string_view oldExePath,
                                     std::string_view newExePath,
                                     std::string_view relativeSubpath) {
    const auto oldRoot = resolveExecutableRoot(oldExePath);
    const auto newRoot = resolveExecutableRoot(newExePath);
    if (!oldRoot.has_value() || !newRoot.has_value()) {
        return false;
    }
    const auto oldTarget = resolvePortablePath(*oldRoot, relativeSubpath);
    const auto newTarget = resolvePortablePath(*newRoot, relativeSubpath);
    if (!oldTarget.has_value() || !newTarget.has_value()) {
        return false;
    }
    if (!isPathContainedInRoot(*oldRoot, *oldTarget) || !isPathContainedInRoot(*newRoot, *newTarget)) {
        return false;
    }

    const auto oldRootSegs = splitPathSegments(*oldRoot);
    const auto newRootSegs = splitPathSegments(*newRoot);
    const auto oldTargetSegs = splitPathSegments(*oldTarget);
    const auto newTargetSegs = splitPathSegments(*newTarget);
    if (oldTargetSegs.size() - oldRootSegs.size() != newTargetSegs.size() - newRootSegs.size()) {
        return false;
    }
    const std::size_t relCount = oldTargetSegs.size() - oldRootSegs.size();
    for (std::size_t i = 0; i < relCount; ++i) {
        if (!linkpoint::ascii::equalsIgnoreCase(oldTargetSegs[oldRootSegs.size() + i],
                                                newTargetSegs[newRootSegs.size() + i])) {
            return false;
        }
    }
    return true;
}

inline SelfTestResult runPortableStoragePolicySelfTest() {
    SelfTestResult r;
    auto check = [&r](bool cond) {
        ++r.checks;
        if (!cond) ++r.failures;
    };

    // 1. Executable-relative root resolution.
    const auto winRoot = resolveExecutableRoot("D:\\Portable\\Linkpoint\\LinkpointWinUI.exe");
    check(winRoot.has_value() && *winRoot == "D:\\Portable\\Linkpoint");

    const auto driveRoot = resolveExecutableRoot("E:\\LinkpointWinUI.exe");
    check(driveRoot.has_value() && *driveRoot == "E:\\");

    const auto slashRoot = resolveExecutableRoot("C:/Games/Linkpoint/LinkpointWinUI.exe");
    check(slashRoot.has_value() && *slashRoot == "C:/Games/Linkpoint");

    check(!resolveExecutableRoot("").has_value());
    check(!resolveExecutableRoot("   ").has_value());
    check(!resolveExecutableRoot("LinkpointWinUI.exe").has_value());
    check(!resolveExecutableRoot("D:\\Portable\\Linkpoint\\").has_value());
    check(!resolveExecutableRoot("D:\\Portable\\..\\Linkpoint\\LinkpointWinUI.exe").has_value());

    // 2. Canonical subpaths resolve cleanly inside the executable root.
    for (std::string_view sub : kCanonicalSubpaths) {
        const auto resolved = resolvePortablePath(*winRoot, sub);
        check(resolved.has_value());
        check(resolved.has_value() && isPathContainedInRoot(*winRoot, *resolved));
    }

    const auto propsPath = resolvePortablePath(*winRoot, kConfigFile);
    check(propsPath.has_value() && *propsPath == "D:\\Portable\\Linkpoint\\linkpoint-pc.properties");

    const auto cachePath = resolvePortablePath(*winRoot, kCacheDir);
    check(cachePath.has_value() && *cachePath == "D:\\Portable\\Linkpoint\\Cache");

    const auto nestedControls = resolvePortablePath(*winRoot, "Controls/agni-alice.txt");
    check(nestedControls.has_value() &&
          *nestedControls == "D:\\Portable\\Linkpoint\\Controls\\agni-alice.txt");

    // 3. Rejection of OS-global roots (%LOCALAPPDATA%, %APPDATA%, %TEMP%, ApplicationData).
    check(containsForbiddenOsGlobalRoot("%LOCALAPPDATA%\\Linkpoint"));
    check(containsForbiddenOsGlobalRoot("%APPDATA%\\Linkpoint"));
    check(containsForbiddenOsGlobalRoot("%TEMP%\\linkpoint-cache"));
    check(containsForbiddenOsGlobalRoot("%TMP%\\linkpoint"));
    check(containsForbiddenOsGlobalRoot("ApplicationData\\LocalFolder\\Linkpoint"));
    check(containsForbiddenOsGlobalRoot("C:\\Users\\Alice\\AppData\\Local\\Linkpoint"));
    check(containsForbiddenOsGlobalRoot("C:\\Users\\Alice\\AppData\\Roaming\\Linkpoint"));
    check(containsForbiddenOsGlobalRoot("/tmp/linkpoint"));

    check(!resolveExecutableRoot("%LOCALAPPDATA%\\Linkpoint\\LinkpointWinUI.exe").has_value());
    check(!resolveExecutableRoot("C:\\Users\\Alice\\AppData\\Local\\Linkpoint\\LinkpointWinUI.exe").has_value());
    check(!resolvePortablePath("%LOCALAPPDATA%\\Linkpoint", kConfigFile).has_value());
    check(!resolvePortablePath("%TEMP%\\Linkpoint", kCacheDir).has_value());
    check(!resolvePortablePath(*winRoot, "%LOCALAPPDATA%\\Linkpoint\\linkpoint-pc.properties").has_value());
    check(!resolvePortablePath(*winRoot, "%APPDATA%\\Linkpoint\\Controls").has_value());
    check(!resolvePortablePath(*winRoot, "%TEMP%\\Cache").has_value());
    check(!resolvePortablePath(*winRoot, "ApplicationData\\LocalFolder").has_value());

    // 4. Rejection of '..' path traversal and absolute subpaths.
    check(!isValidRelativeSubpath(".."));
    check(!isValidRelativeSubpath("../linkpoint-pc.properties"));
    check(!isValidRelativeSubpath("Cache/../../outside"));
    check(!isValidRelativeSubpath("Cache\\..\\..\\outside"));
    check(!isValidRelativeSubpath("C:\\Other\\linkpoint-pc.properties"));
    check(!isValidRelativeSubpath("\\rooted\\Cache"));
    check(!isValidRelativeSubpath("/etc/passwd"));
    check(!isValidRelativeSubpath("."));
    check(!resolvePortablePath(*winRoot, "..\\escape.txt").has_value());
    check(!resolvePortablePath(*winRoot, "Cache\\..\\..\\escape.txt").has_value());

    // 5. Containment checks reject sibling prefix spoofing and traversal.
    check(isPathContainedInRoot("D:\\Portable\\Linkpoint", "D:\\Portable\\Linkpoint\\Cache\\00.bin"));
    check(isPathContainedInRoot("D:\\Portable\\Linkpoint", "d:/portable/linkpoint/linkpoint-pc.properties"));
    check(!isPathContainedInRoot("D:\\Portable\\Linkpoint", "D:\\Portable\\Linkpoint2\\Cache"));
    check(!isPathContainedInRoot("D:\\Portable\\Linkpoint", "D:\\Portable\\Linkpoint\\..\\Other"));
    check(!isPathContainedInRoot("D:\\Portable\\Linkpoint", "C:\\Users\\Alice\\AppData\\Local\\Linkpoint"));

    // 6. Directory-move invariance across drives/directories.
    constexpr std::string_view kOldExe = "C:\\Games\\Linkpoint\\LinkpointWinUI.exe";
    constexpr std::string_view kNewExe = "F:\\USB\\LinkpointMoved\\LinkpointWinUI.exe";
    for (std::string_view sub : kCanonicalSubpaths) {
        check(isDirectoryMoveInvariant(kOldExe, kNewExe, sub));
    }
    const auto oldRoot = resolveExecutableRoot(kOldExe);
    const auto newRoot = resolveExecutableRoot(kNewExe);
    const auto movedConfig = resolvePortablePath(*newRoot, kConfigFile);
    check(oldRoot.has_value() && newRoot.has_value() && movedConfig.has_value());
    check(isPathContainedInRoot(*newRoot, *movedConfig));
    check(!isPathContainedInRoot(*oldRoot, *movedConfig));

    return r;
}

} // namespace linkpoint::portable_storage
