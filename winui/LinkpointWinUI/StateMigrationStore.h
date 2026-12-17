// StateMigrationStore.h — Crash-safe linkpoint-pc.properties persistence and
// non-destructive first-launch migration from the Swing bridge (app/) to the
// native WinUI 3 shell, per docs/WINUI-TRANSITION-CONTRACT.md §1–§2.
//
// Invariants enforced:
//  - Writes state_schema_version=1.
//  - Preserves unknown property keys verbatim (forward/rollback safety).
//  - Preserves deviceId and mfaHash byte-for-byte without trimming/folding.
//  - Never persists account passwords (rejects/strips password keys).
//  - Atomic temp-file + flush + replace (MoveFileExW with
//    MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH on Windows,
//    atomic rename on POSIX).
//  - First-launch migration copies (never deletes) legacy properties.
#pragma once

#include <cstdio>
#include <filesystem>
#include <fstream>
#include <map>
#include <optional>
#include <sstream>
#include <string>
#include <utility>
#include <vector>

#ifdef _WIN32
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#endif

namespace linkpoint::state_migration {

inline constexpr const char* kStateSchemaVersionKey = "state_schema_version";
inline constexpr const char* kStateSchemaVersionValue = "1";
inline constexpr const char* kDeviceIdKey = "deviceId";
inline constexpr const char* kMfaHashKey = "mfaHash";
inline constexpr const char* kGridUriKey = "gridUri";
inline constexpr const char* kGridNameKey = "gridName";
inline constexpr const char* kAvatarNameKey = "avatarName";
inline constexpr const char* kLanguageKey = "language";
inline constexpr const char* kStartLocationKey = "startLocation";

inline bool isForbiddenCredentialKey(const std::string& key) {
    return key == "password" || key == "accountPassword" || key == "loginPassword";
}

// Ordered key-value store that preserves unknown keys from app/ verbatim.
struct PropertiesState {
    std::vector<std::string> keyOrder;
    std::map<std::string, std::string> values;

    void set(const std::string& key, const std::string& value) {
        if (key.empty() || isForbiddenCredentialKey(key)) {
            return;
        }
        if (values.find(key) == values.end()) {
            keyOrder.push_back(key);
        }
        values[key] = value;
    }

    void erase(const std::string& key) {
        values.erase(key);
    }

    std::optional<std::string> get(const std::string& key) const {
        const auto it = values.find(key);
        if (it == values.end()) {
            return std::nullopt;
        }
        return it->second;
    }
};

// Parse UTF-8 Java .properties (key=value) without mutating mfaHash/deviceId.
inline PropertiesState parseProperties(const std::string& content) {
    PropertiesState state;
    std::istringstream stream(content);
    std::string line;
    while (std::getline(stream, line)) {
        if (!line.empty() && line.back() == '\r') {
            line.pop_back();
        }
        std::size_t firstNonWs = 0;
        while (firstNonWs < line.size() &&
               (line[firstNonWs] == ' ' || line[firstNonWs] == '\t')) {
            ++firstNonWs;
        }
        if (firstNonWs >= line.size() || line[firstNonWs] == '#' || line[firstNonWs] == '!') {
            continue;
        }
        const std::size_t eq = line.find('=', firstNonWs);
        if (eq == std::string::npos) {
            continue;
        }
        std::string key = line.substr(firstNonWs, eq - firstNonWs);
        while (!key.empty() && (key.back() == ' ' || key.back() == '\t')) {
            key.pop_back();
        }
        // Value is preserved verbatim (never trimmed or case-folded) so
        // deviceId and mfaHash round-trip byte-for-byte.
        const std::string val = line.substr(eq + 1);
        state.set(key, val);
    }
    return state;
}

inline std::string serializeProperties(const PropertiesState& input) {
    PropertiesState copy = input;
    copy.set(kStateSchemaVersionKey, kStateSchemaVersionValue);

    std::ostringstream out;
    out << "# Linkpoint shared state (WINUI-TRANSITION-CONTRACT v1)\n";
    for (const auto& key : copy.keyOrder) {
        const auto it = copy.values.find(key);
        if (it == copy.values.end() || isForbiddenCredentialKey(key)) {
            continue;
        }
        out << key << "=" << it->second << "\n";
    }
    return out.str();
}

// Crash-safe atomic write to targetPath (temp file in same directory -> flush
// -> atomic replace). Leaves zero .tmp files on error.
inline bool atomicWriteTextFile(const std::filesystem::path& targetPath,
                                const std::string& content) {
    std::error_code ec;
    const auto parent = targetPath.parent_path();
    if (!parent.empty()) {
        std::filesystem::create_directories(parent, ec);
        if (ec) {
            return false;
        }
    }

    auto tmpPath = targetPath;
    tmpPath += ".tmp";

    {
        std::ofstream ofs(tmpPath, std::ios::binary | std::ios::trunc);
        if (!ofs.is_open()) {
            return false;
        }
        ofs.write(content.data(), static_cast<std::streamsize>(content.size()));
        ofs.flush();
        if (!ofs.good()) {
            ofs.close();
            std::filesystem::remove(tmpPath, ec);
            return false;
        }
    }

#ifdef _WIN32
    const BOOL moved = ::MoveFileExW(
        tmpPath.c_str(),
        targetPath.c_str(),
        MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH);
    if (!moved) {
        std::filesystem::remove(tmpPath, ec);
        return false;
    }
    return true;
#else
    if (std::rename(tmpPath.c_str(), targetPath.c_str()) != 0) {
        std::filesystem::remove(tmpPath, ec);
        return false;
    }
    return true;
#endif
}

inline std::optional<PropertiesState> loadPropertiesFile(const std::filesystem::path& path) {
    std::ifstream ifs(path, std::ios::binary);
    if (!ifs.is_open()) {
        return std::nullopt;
    }
    std::ostringstream ss;
    ss << ifs.rdbuf();
    return parseProperties(ss.str());
}

struct MigrationResult {
    PropertiesState state;
    bool migratedFromLegacy = false;
    std::filesystem::path sourcePath;
};

// Non-destructive first-launch migration:
// If targetPath (%LOCALAPPDATA%\Linkpoint\linkpoint-pc.properties) does not
// exist, checks legacyCandidates in order (e.g. LinkpointPC properties
// and portable exe dir) and atomically copies the
// parsed state without deleting the legacy file.
inline MigrationResult loadOrMigrateState(
    const std::filesystem::path& targetPath,
    const std::vector<std::filesystem::path>& legacyCandidates) {
    MigrationResult result;
    if (auto existing = loadPropertiesFile(targetPath)) {
        result.state = std::move(*existing);
        result.sourcePath = targetPath;
        return result;
    }

    for (const auto& candidate : legacyCandidates) {
        if (auto legacy = loadPropertiesFile(candidate)) {
            result.state = std::move(*legacy);
            result.migratedFromLegacy = true;
            result.sourcePath = candidate;
            // Persist migrated copy atomically while keeping legacy file intact.
            atomicWriteTextFile(targetPath, serializeProperties(result.state));
            return result;
        }
    }

    result.state.set(kStateSchemaVersionKey, kStateSchemaVersionValue);
    return result;
}

// Self-test exercising verbatim deviceId/mfaHash preservation, unknown-key
// preservation, password rejection, atomic writes, and non-destructive migration.
inline int runStateMigrationStoreSelfTest() {
    int failures = 0;
    auto check = [&](bool cond) {
        if (!cond) ++failures;
    };

    const auto tmpRoot = std::filesystem::temp_directory_path() / "linkpoint_state_migration_test";
    std::error_code ec;
    std::filesystem::remove_all(tmpRoot, ec);
    std::filesystem::create_directories(tmpRoot, ec);

    const auto legacyFile = tmpRoot / "LinkpointPC" / "linkpoint-pc.properties";
    const auto targetFile = tmpRoot / "Linkpoint" / "linkpoint-pc.properties";

    const std::string legacyRaw =
        "# Legacy Swing bridge properties\n"
        "deviceId=550e8400-e29b-41d4-a716-446655440000\n"
        "mfaHash=  AbC-987-Exact-Case  \n"
        "palette=lcars_classic\n"
        "layout=bridge_compact\n"
        "language=en\n"
        "password=must_never_persist\n";

    check(atomicWriteTextFile(legacyFile, legacyRaw));
    check(std::filesystem::exists(legacyFile));

    const auto migrated = loadOrMigrateState(targetFile, {legacyFile});
    check(migrated.migratedFromLegacy);
    check(std::filesystem::exists(targetFile));
    // Non-destructive rollback guarantee: legacy file stays intact.
    check(std::filesystem::exists(legacyFile));

    // Re-read migrated file from disk and verify invariants.
    const auto reloaded = loadPropertiesFile(targetFile);
    check(reloaded.has_value());
    if (reloaded) {
        check(reloaded->get(kStateSchemaVersionKey) == std::optional<std::string>("1"));
        check(reloaded->get(kDeviceIdKey) ==
              std::optional<std::string>("550e8400-e29b-41d4-a716-446655440000"));
        check(reloaded->get(kMfaHashKey) ==
              std::optional<std::string>("  AbC-987-Exact-Case  "));
        check(reloaded->get("palette") == std::optional<std::string>("lcars_classic"));
        check(reloaded->get("layout") == std::optional<std::string>("bridge_compact"));
        check(!reloaded->get("password").has_value());
    }

    // Zero leftover .tmp files.
    auto tmpTarget = targetFile;
    tmpTarget += ".tmp";
    check(!std::filesystem::exists(tmpTarget));

    std::filesystem::remove_all(tmpRoot, ec);
    return failures;
}

}  // namespace linkpoint::state_migration
