// PolicyTests.cpp — Unified native C++20 self-test and microbenchmark
// harness for all 38 pure C++20 WinUI headers (37 *Policy.h +
// CinematicLook.h, plus shared AsciiStringUtils.h).
//
// Built and executed on windows-latest by .github/workflows/winui-ci.yml
// (MSVC /std:c++20 /W4 /utf-8 /DNOMINMAX), and on ubuntu-latest by
// .github/workflows/ci.yml (g++ -std=c++20 -O2 -Wall -Wextra -DNOMINMAX).
//
// Usage:
//   PolicyTests [--benchmark] [--json-out <path>]
//
// Always runs all 38 *SelfTest() suites first and exits non-zero if any
// suite fails. When --benchmark is passed, also runs deterministic
// std::chrono::steady_clock microbenchmarks with warmup and median-of-N
// sampling over compute-critical policy logic.
#include <algorithm>
#include <array>
#include <chrono>
#include <cstddef>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <iomanip>
#include <sstream>
#include <string>
#include <string_view>
#include <vector>

#include "../LinkpointWinUI/AsciiStringUtils.h"
#include "../LinkpointWinUI/AgentWearablesCofSyncPolicy.h"
#include "../LinkpointWinUI/AgentWearablesFoundationPolicy.h"
#include "../LinkpointWinUI/BackgroundSessionPolicy.h"
#include "../LinkpointWinUI/CapsGonePolicy.h"
#include "../LinkpointWinUI/CinematicLook.h"
#include "../LinkpointWinUI/FilamentRendererSafetyPolicy.h"
#include "../LinkpointWinUI/FilamentUploadGradingPolicy.h"
#include "../LinkpointWinUI/GpuSkinningPolicy.h"
#include "../LinkpointWinUI/HttpResponseCapPolicy.h"
#include "../LinkpointWinUI/InventoryRecordPolicy.h"
#include "../LinkpointWinUI/LocalizationCatalogPolicy.h"
#include "../LinkpointWinUI/LoginMfaPolicy.h"
#include "../LinkpointWinUI/MapSearchTeleportPolicy.h"
#include "../LinkpointWinUI/McpAppShellPolicy.h"
#include "../LinkpointWinUI/McpBridgeLifecyclePolicy.h"
#include "../LinkpointWinUI/McpRelayPolicy.h"
#include "../LinkpointWinUI/McpUiTeleportPolicy.h"
#include "../LinkpointWinUI/NarrowRowSurfacePolicy.h"
#include "../LinkpointWinUI/NetworkRecoveryPolicy.h"
#include "../LinkpointWinUI/NotecardCodecPolicy.h"
#include "../LinkpointWinUI/NotificationCenterPolicy.h"
#include "../LinkpointWinUI/PolicyCommon.h"
#include "../LinkpointWinUI/PortableStoragePolicy.h"
#include "../LinkpointWinUI/PoseRiggedUnifyPolicy.h"
#include "../LinkpointWinUI/PredictivePreloadPolicy.h"
#include "../LinkpointWinUI/RendererCrashSafetyPolicy.h"
#include "../LinkpointWinUI/RiggedPickMeshPolicy.h"
#include "../LinkpointWinUI/RlvaPolicy.h"
#include "../LinkpointWinUI/SafeListRowPolicy.h"
#include "../LinkpointWinUI/SceneDirtyMotionPolicy.h"
#include "../LinkpointWinUI/SeedCapsHandoverPolicy.h"
#include "../LinkpointWinUI/SwapChainLifecyclePolicy.h"
#include "../LinkpointWinUI/TestVectorsEPolicy.h"
#include "../LinkpointWinUI/UploadedCpuEvictionPolicy.h"
#include "../LinkpointWinUI/VoiceParityPolicy.h"
#include "../LinkpointWinUI/WaterMaterialDriverPolicy.h"
#include "../LinkpointWinUI/WearableResolutionPolicy.h"
#include "../LinkpointWinUI/WeatherPrecipMaterialPolicy.h"
#include "../LinkpointWinUI/FilamentViewportHost.h"
#include "../LinkpointWinUI/NativeBaseBridge.h"
#include "../LinkpointWinUI/SessionShellController.h"
#include "../LinkpointWinUI/StateMigrationStore.h"
#include "../LinkpointWinUI/XmlXxePolicy.h"

namespace {

struct RunnerStats {
    int suites = 0;
    int totalFailures = 0;
    int totalChecks = 0;

    void recordIntSuite(std::string_view name, int failures) {
        ++suites;
        if (failures == 0) {
            std::printf("PASS  %-38.*s (0 failures)\n",
                        static_cast<int>(name.size()), name.data());
        } else {
            totalFailures += failures;
            std::printf("FAIL  %-38.*s (%d failures)\n",
                        static_cast<int>(name.size()), name.data(), failures);
        }
    }

    void recordResultSuite(std::string_view name,
                           const linkpoint::policy::SelfTestResult& r) {
        ++suites;
        totalChecks += r.checks;
        if (r.checks > 0 && r.failures == 0) {
            std::printf("PASS  %-38.*s (%d/%d checks)\n",
                        static_cast<int>(name.size()), name.data(),
                        r.checks, r.checks);
        } else {
            const int failed = r.failures > 0 ? r.failures : 1;
            totalFailures += failed;
            std::printf("FAIL  %-38.*s (%d checks, %d failures)\n",
                        static_cast<int>(name.size()), name.data(),
                        r.checks, r.failures);
        }
    }
};

struct BenchmarkSample {
    std::string name;
    int iterationsPerSample = 0;
    int warmupSamples = 0;
    int measuredSamples = 0;
    double medianMs = 0.0;
    double minMs = 0.0;
    double maxMs = 0.0;
};

volatile std::uint64_t g_benchmarkSink = 0;

template <typename Fn>
BenchmarkSample runMicrobenchmark(std::string_view name,
                                  int iterationsPerSample,
                                  int warmupSamples,
                                  int measuredSamples,
                                  Fn&& fn) {
    using Clock = std::chrono::steady_clock;
    using DoubleMs = std::chrono::duration<double, std::milli>;

    std::uint64_t acc = 0;
    for (int w = 0; w < warmupSamples; ++w) {
        for (int i = 0; i < iterationsPerSample; ++i) {
            acc += fn(i);
        }
    }

    std::vector<double> samples;
    samples.reserve(static_cast<std::size_t>(measuredSamples));
    for (int s = 0; s < measuredSamples; ++s) {
        const auto t0 = Clock::now();
        for (int i = 0; i < iterationsPerSample; ++i) {
            acc += fn(i);
        }
        const auto t1 = Clock::now();
        samples.push_back(DoubleMs(t1 - t0).count());
    }
    g_benchmarkSink ^= acc;

    std::sort(samples.begin(), samples.end());
    const double median = samples[samples.size() / 2];

    BenchmarkSample out;
    out.name = std::string(name);
    out.iterationsPerSample = iterationsPerSample;
    out.warmupSamples = warmupSamples;
    out.measuredSamples = measuredSamples;
    out.medianMs = median;
    out.minMs = samples.front();
    out.maxMs = samples.back();
    return out;
}

std::vector<BenchmarkSample> runNativeBenchmarks() {
    constexpr int kWarmup = 5;
    constexpr int kSamples = 15;
    std::vector<BenchmarkSample> results;

    // 1. GPU skinning joint compaction + palette flattening (256 vertices, 64 joints).
    {
        constexpr int kVertexCount = 256;
        constexpr int kSkeletonJoints = 64;
        std::vector<int> joints(static_cast<std::size_t>(kVertexCount) * 4, 0);
        std::vector<float> weights(static_cast<std::size_t>(kVertexCount) * 4, 0.0f);
        for (int v = 0; v < kVertexCount; ++v) {
            const std::size_t base = static_cast<std::size_t>(v) * 4;
            joints[base + 0] = (v * 3) % kSkeletonJoints;
            joints[base + 1] = (v * 5 + 1) % kSkeletonJoints;
            joints[base + 2] = (v * 7 + 2) % kSkeletonJoints;
            joints[base + 3] = (v * 11 + 3) % kSkeletonJoints;
            weights[base + 0] = 0.50f;
            weights[base + 1] = 0.25f;
            weights[base + 2] = 0.15f;
            weights[base + 3] = 0.10f;
        }
        std::vector<std::array<float, 16>> fullPalette(static_cast<std::size_t>(kSkeletonJoints));
        for (int j = 0; j < kSkeletonJoints; ++j) {
            fullPalette[static_cast<std::size_t>(j)] = {
                1.0f, 0.0f, 0.0f, 0.0f,
                0.0f, 1.0f, 0.0f, 0.0f,
                0.0f, 0.0f, 1.0f, 0.0f,
                static_cast<float>(j) * 0.1f, 0.0f, 0.0f, 1.0f};
        }

        results.push_back(runMicrobenchmark(
            "gpu_skinning_compact_palette_ms", 200, kWarmup, kSamples,
            [&](int iter) -> std::uint64_t {
                const auto compacted = linkpoint::gpu_skinning::compactFaceJoints(
                    joints, weights, kVertexCount, kSkeletonJoints,
                    linkpoint::gpu_skinning::kMaxBonesFilament);
                if (!compacted.has_value()) return 0;
                const auto flat = linkpoint::gpu_skinning::flattenCompactedPalette(
                    fullPalette, compacted->activeJointIndices);
                return static_cast<std::uint64_t>(flat.size() + static_cast<std::size_t>(iter & 1));
            }));
    }

    // 2. Linden notecard UTF-8 encode + extractBodyText round-trip.
    {
        std::string body =
            "Region Welcome Guide\r\n"
            "1. Explore the plaza and test {braces} inside body.\r\n"
            "2. Multi-byte UTF-8: Caf\xC3\xA9 \xE2\x80\x94 \xE6\x9D\xB1\xE4\xBA\xAC\r\n";
        for (int i = 0; i < 6; ++i) {
            body += "Line " + std::to_string(i) + ": deterministic notecard payload.\r\n";
        }

        results.push_back(runMicrobenchmark(
            "notecard_codec_roundtrip_ms", 400, kWarmup, kSamples,
            [&](int) -> std::uint64_t {
                const std::string encoded =
                    linkpoint::notecard_codec::encodeLindenNotecard(body);
                const std::string decoded =
                    linkpoint::notecard_codec::extractBodyText(encoded);
                return static_cast<std::uint64_t>(decoded.size());
            }));
    }

    // 3. CinematicLook resolve sweep across all filter & backdrop combinations.
    {
        constexpr std::array<linkpoint::cinematic::PhotoLookFilter, 6> kFilters = {
            linkpoint::cinematic::PhotoLookFilter::Neutral,
            linkpoint::cinematic::PhotoLookFilter::GoldenFilm,
            linkpoint::cinematic::PhotoLookFilter::Noir,
            linkpoint::cinematic::PhotoLookFilter::CyberNeon,
            linkpoint::cinematic::PhotoLookFilter::PastelDream,
            linkpoint::cinematic::PhotoLookFilter::ArcticFrost,
        };
        constexpr std::array<linkpoint::cinematic::StudioBackdropMode, 5> kBackdrops = {
            linkpoint::cinematic::StudioBackdropMode::World,
            linkpoint::cinematic::StudioBackdropMode::StudioBlack,
            linkpoint::cinematic::StudioBackdropMode::StudioWhite,
            linkpoint::cinematic::StudioBackdropMode::ChromaGreen,
            linkpoint::cinematic::StudioBackdropMode::SoftSlate,
        };

        results.push_back(runMicrobenchmark(
            "cinematic_look_resolve_ms", 2000, kWarmup, kSamples,
            [&](int iter) -> std::uint64_t {
                std::uint64_t count = 0;
                for (const auto filter : kFilters) {
                    for (const auto backdrop : kBackdrops) {
                        linkpoint::cinematic::CinematicLookSettings s;
                        s.filter = filter;
                        s.backdrop = backdrop;
                        s.exposureEv = static_cast<double>((iter % 7) - 3) * 0.25;
                        s.contrast = 1.05;
                        s.saturation = 1.10;
                        s.depthOfFieldEnabled = (iter & 1) == 0;
                        s.fStop = 2.0 + static_cast<double>(iter % 5);
                        const auto resolved = linkpoint::cinematic::resolveCinematicLook(s);
                        count += resolved.active ? 1U : 0U;
                    }
                }
                return count;
            }));
    }

    // 4. XML XXE DOCTYPE screening + XML escaping on realistic LLSD/Collada strings.
    {
        const std::string xmlPayload =
            "<llsd><map><key>region</key><string>Ahern &amp; Sandbox &lt;test&gt; \"main\" 'slot'</string>"
            "<key>desc</key><string>Avatar &lt;rig&gt; &amp; mesh attributes: a < b && c > d</string></map></llsd>";

        results.push_back(runMicrobenchmark(
            "xml_xxe_escape_screen_ms", 800, kWarmup, kSamples,
            [&](int iter) -> std::uint64_t {
                const bool hasDoctype = linkpoint::xml_xxe::containsDoctypeDecl(xmlPayload);
                const std::string escaped =
                    linkpoint::xml_xxe::escapeXml(xmlPayload, (iter & 1) != 0);
                return static_cast<std::uint64_t>(escaped.size() + (hasDoctype ? 1U : 0U));
            }));
    }

    return results;
}

std::string buildJsonReport(const RunnerStats& stats,
                            double selftestTotalMs,
                            const std::vector<BenchmarkSample>& benchmarks) {
    std::ostringstream oss;
    oss << std::fixed << std::setprecision(4);
    oss << "{\n";
    oss << "  \"schema_version\": 1,\n";
    oss << "  \"suite\": \"native_cpp\",\n";
#if defined(_WIN32)
    oss << "  \"platform\": \"windows\",\n";
#else
    oss << "  \"platform\": \"linux\",\n";
#endif
#if defined(_MSC_VER)
    oss << "  \"compiler\": \"msvc\",\n";
#elif defined(__clang__)
    oss << "  \"compiler\": \"clang\",\n";
#elif defined(__GNUC__)
    oss << "  \"compiler\": \"gcc\",\n";
#else
    oss << "  \"compiler\": \"unknown\",\n";
#endif
    oss << "  \"selftest\": {\n";
    oss << "    \"suites_run\": " << stats.suites << ",\n";
    oss << "    \"result_checks\": " << stats.totalChecks << ",\n";
    oss << "    \"failures\": " << stats.totalFailures << ",\n";
    oss << "    \"duration_ms\": " << selftestTotalMs << "\n";
    oss << "  },\n";
    oss << "  \"metrics\": {\n";
    oss << "    \"selftest_total_ms\": " << selftestTotalMs;
    for (const auto& b : benchmarks) {
        oss << ",\n    \"" << b.name << "\": " << b.medianMs;
    }
    oss << "\n  },\n";
    oss << "  \"benchmarks\": [\n";
    for (std::size_t i = 0; i < benchmarks.size(); ++i) {
        const auto& b = benchmarks[i];
        oss << "    {\n";
        oss << "      \"name\": \"" << b.name << "\",\n";
        oss << "      \"iterations_per_sample\": " << b.iterationsPerSample << ",\n";
        oss << "      \"warmup_samples\": " << b.warmupSamples << ",\n";
        oss << "      \"measured_samples\": " << b.measuredSamples << ",\n";
        oss << "      \"median_ms\": " << b.medianMs << ",\n";
        oss << "      \"min_ms\": " << b.minMs << ",\n";
        oss << "      \"max_ms\": " << b.maxMs << "\n";
        oss << "    }" << (i + 1 < benchmarks.size() ? "," : "") << "\n";
    }
    oss << "  ]\n";
    oss << "}\n";
    return oss.str();
}

} // namespace

int main(int argc, char** argv) {
    bool runBenchmarks = false;
    std::string jsonOutPath;

    for (int i = 1; i < argc; ++i) {
        const std::string_view arg(argv[i]);
        if (arg == "--benchmark") {
            runBenchmarks = true;
        } else if (arg == "--json-out" && i + 1 < argc) {
            jsonOutPath = argv[++i];
        } else if (arg.rfind("--json-out=", 0) == 0) {
            jsonOutPath = std::string(arg.substr(11));
        } else if (arg == "--help" || arg == "-h") {
            std::printf("Usage: PolicyTests [--benchmark] [--json-out <path>]\n");
            return 0;
        } else {
            std::fprintf(stderr, "Unknown argument: %s\n", argv[i]);
            return 2;
        }
    }

    const auto selftestStart = std::chrono::steady_clock::now();
    RunnerStats stats;

    // 12 int-returning self-test suites (0 == pass).
    stats.recordIntSuite("AgentWearablesCofSyncPolicy.h",
                         linkpoint::cof_sync::runAgentWearablesCofSyncPolicySelfTest());
    stats.recordIntSuite("AgentWearablesFoundationPolicy.h",
                         linkpoint::wearables_foundation::runAgentWearablesFoundationPolicySelfTest());
    stats.recordIntSuite("BackgroundSessionPolicy.h",
                         linkpoint::background_session::runBackgroundSessionPolicySelfTest());
    stats.recordIntSuite("CinematicLook.h",
                         linkpoint::cinematic::runCinematicLookSelfTest());
    stats.recordIntSuite("GpuSkinningPolicy.h",
                         linkpoint::gpu_skinning::runGpuSkinningPolicySelfTest());
    stats.recordIntSuite("LoginMfaPolicy.h",
                         linkpoint::login_mfa::runLoginMfaPolicySelfTest());
    stats.recordIntSuite("NetworkRecoveryPolicy.h",
                         linkpoint::network_recovery::runNetworkRecoveryPolicySelfTest());
    stats.recordIntSuite("NotecardCodecPolicy.h",
                         linkpoint::notecard_codec::runNotecardCodecPolicySelfTest());
    stats.recordIntSuite("RendererCrashSafetyPolicy.h",
                         linkpoint::renderer_crash_safety::rendererCrashSafetySelfTest());
    stats.recordIntSuite("SafeListRowPolicy.h",
                         linkpoint::safe_list_row::runSafeListRowPolicySelfTest());
    stats.recordIntSuite("VoiceParityPolicy.h",
                         linkpoint::voice_parity::runVoiceParityPolicySelfTest());
    stats.recordIntSuite("WearableResolutionPolicy.h",
                         linkpoint::wearable_resolution::runWearableResolutionPolicySelfTest());

    // 26 SelfTestResult-returning self-test suites (checks > 0 && failures == 0).
    stats.recordResultSuite("CapsGonePolicy.h",
                            linkpoint::caps_gone::runCapsGonePolicySelfTest());
    stats.recordResultSuite("FilamentRendererSafetyPolicy.h",
                            linkpoint::filament_renderer_safety::runFilamentRendererSafetyPolicySelfTest());
    stats.recordResultSuite("FilamentUploadGradingPolicy.h",
                            linkpoint::filament_upload_grading::runFilamentUploadGradingPolicySelfTest());
    stats.recordResultSuite("HttpResponseCapPolicy.h",
                            linkpoint::http_response_cap::httpResponseCapSelfTest());
    stats.recordResultSuite("InventoryRecordPolicy.h",
                            linkpoint::inventory_record::inventoryRecordSelfTest());
    stats.recordResultSuite("LocalizationCatalogPolicy.h",
                            linkpoint::localization_catalog::localizationCatalogSelfTest());
    stats.recordResultSuite("MapSearchTeleportPolicy.h",
                            linkpoint::map_search_teleport::mapSearchTeleportSelfTest());
    stats.recordResultSuite("McpAppShellPolicy.h",
                            linkpoint::mcp_app_shell::runMcpAppShellPolicySelfTest());
    stats.recordResultSuite("McpBridgeLifecyclePolicy.h",
                            linkpoint::mcp_bridge_lifecycle::runMcpBridgeLifecyclePolicySelfTest());
    stats.recordResultSuite("McpRelayPolicy.h",
                            linkpoint::mcp_relay::runMcpRelayPolicySelfTest());
    stats.recordResultSuite("McpUiTeleportPolicy.h",
                            linkpoint::mcp_ui_teleport::runMcpUiTeleportPolicySelfTest());
    stats.recordResultSuite("NarrowRowSurfacePolicy.h",
                            linkpoint::narrow_row_surface::runNarrowRowSurfacePolicySelfTest());
    stats.recordResultSuite("NotificationCenterPolicy.h",
                            linkpoint::notification_center::notificationCenterSelfTest());
    stats.recordResultSuite("PortableStoragePolicy.h",
                            linkpoint::portable_storage::runPortableStoragePolicySelfTest());
    stats.recordResultSuite("PoseRiggedUnifyPolicy.h",
                            linkpoint::pose_rigged_unify::poseRiggedUnifySelfTest());
    stats.recordResultSuite("PredictivePreloadPolicy.h",
                            linkpoint::predictive_preload::predictivePreloadSelfTest());
    stats.recordResultSuite("RiggedPickMeshPolicy.h",
                            linkpoint::rigged_pick_mesh::runRiggedPickMeshPolicySelfTest());
    stats.recordResultSuite("RlvaPolicy.h",
                            linkpoint::rlva::rlvaSelfTest());
    stats.recordResultSuite("SceneDirtyMotionPolicy.h",
                            linkpoint::scene_dirty_motion::runSceneDirtyMotionPolicySelfTest());
    stats.recordResultSuite("SeedCapsHandoverPolicy.h",
                            linkpoint::seed_handover::seedCapsHandoverSelfTest());
    stats.recordResultSuite("SwapChainLifecyclePolicy.h",
                            linkpoint::swapchain_lifecycle::runSwapChainLifecyclePolicySelfTest());
    stats.recordResultSuite("TestVectorsEPolicy.h",
                            linkpoint::test_vectors_e::runTestVectorsEPolicySelfTest());
    stats.recordResultSuite("UploadedCpuEvictionPolicy.h",
                            linkpoint::uploaded_cpu_eviction::runUploadedCpuEvictionPolicySelfTest());
    stats.recordResultSuite("WaterMaterialDriverPolicy.h",
                            linkpoint::water_material_driver::runWaterMaterialDriverPolicySelfTest());
    stats.recordResultSuite("WeatherPrecipMaterialPolicy.h",
                            linkpoint::weather_precip_material::runWeatherPrecipMaterialPolicySelfTest());
    stats.recordResultSuite("XmlXxePolicy.h",
                            linkpoint::xml_xxe::xmlXxeSelfTest());

    // 4 Stage 1 & Stage 2 WinUI shell integration self-test suites.
    stats.recordIntSuite("NativeBaseBridge.h",
                         linkpoint::native_bridge::runNativeBaseBridgeSelfTest());
    stats.recordIntSuite("StateMigrationStore.h",
                         linkpoint::state_migration::runStateMigrationStoreSelfTest());
    stats.recordIntSuite("SessionShellController.h",
                         linkpoint::shell::runSessionShellControllerSelfTest());
    stats.recordIntSuite("FilamentViewportHost.h",
                         linkpoint::viewport::runFilamentViewportHostSelfTest());

    const auto selftestEnd = std::chrono::steady_clock::now();
    const double selftestTotalMs =
        std::chrono::duration<double, std::milli>(selftestEnd - selftestStart).count();

    std::printf("\nWinUI PolicyTests: %d suites run, %d result-suite checks, %d failures (%.3f ms).\n",
                stats.suites, stats.totalChecks, stats.totalFailures, selftestTotalMs);

    if (stats.totalFailures != 0) {
        return 1;
    }

    std::vector<BenchmarkSample> benchmarks;
    if (runBenchmarks) {
        benchmarks = runNativeBenchmarks();
        std::printf("\nNative C++20 Microbenchmarks (median of %d samples):\n",
                    benchmarks.empty() ? 0 : benchmarks.front().measuredSamples);
        for (const auto& b : benchmarks) {
            std::printf("BENCH %-38s median=%.3f ms (min=%.3f, max=%.3f, %d iters/sample)\n",
                        b.name.c_str(), b.medianMs, b.minMs, b.maxMs, b.iterationsPerSample);
        }
    }

    if (!jsonOutPath.empty()) {
        const std::string report = buildJsonReport(stats, selftestTotalMs, benchmarks);
        std::ofstream out(jsonOutPath, std::ios::binary | std::ios::trunc);
        if (!out) {
            std::fprintf(stderr, "ERROR: failed to open JSON output path: %s\n", jsonOutPath.c_str());
            return 1;
        }
        out << report;
        out.close();
        std::printf("Wrote native benchmark report to %s\n", jsonOutPath.c_str());
    }

    return 0;
}
