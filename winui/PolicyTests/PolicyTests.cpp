// PolicyTests.cpp — Compile and self-test runner for all 36 WinUI
// *Policy.h headers and CinematicLook.h.
//
// Built and executed on windows-latest by .github/workflows/winui-ci.yml
// (MSVC /std:c++20 /W4 /utf-8 /DNOMINMAX), and host-verifiable on Linux
// with g++ or clang++ (-std=c++20 -Wall -Wextra -DNOMINMAX).
#include <cstdio>
#include <string_view>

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

    template <typename ResultT>
    void recordResultSuite(std::string_view name, const ResultT& r) {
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

}  // namespace

int main() {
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

    // 25 SelfTestResult-returning self-test suites (checks > 0 && failures == 0).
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

    std::printf("\nWinUI PolicyTests: %d suites run, %d result-suite checks, %d failures.\n",
                stats.suites, stats.totalChecks, stats.totalFailures);
    return stats.totalFailures == 0 ? 0 : 1;
}
