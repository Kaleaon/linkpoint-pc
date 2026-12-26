// PolicyHeaderCheck.cpp — CI compilation gate for all WinUI policy headers.
//
// Ensures every *Policy.h header (and CinematicLook.h) listed in
// LinkpointWinUI.vcxproj compiles cleanly under MSVC /W4, /std:c++20,
// /permissive-, /utf-8, and NOMINMAX after pch.h (which includes <windows.h>).
// tools/check-winui-policy-headers.py asserts that this list matches every
// *Policy.h file on disk and in LinkpointWinUI.vcxproj.

#include "pch.h"

#include "CinematicLook.h"
#include "AgentWearablesCofSyncPolicy.h"
#include "AgentWearablesFoundationPolicy.h"
#include "BackgroundSessionPolicy.h"
#include "CapsGonePolicy.h"
#include "FilamentRendererSafetyPolicy.h"
#include "FilamentUploadGradingPolicy.h"
#include "GpuSkinningPolicy.h"
#include "HttpResponseCapPolicy.h"
#include "InventoryRecordPolicy.h"
#include "LocalizationCatalogPolicy.h"
#include "LoginMfaPolicy.h"
#include "MapSearchTeleportPolicy.h"
#include "McpAppShellPolicy.h"
#include "McpBridgeLifecyclePolicy.h"
#include "McpRelayPolicy.h"
#include "McpUiTeleportPolicy.h"
#include "NarrowRowSurfacePolicy.h"
#include "NetworkRecoveryPolicy.h"
#include "NotecardCodecPolicy.h"
#include "NotificationCenterPolicy.h"
#include "PortableStoragePolicy.h"
#include "PoseRiggedUnifyPolicy.h"
#include "PredictivePreloadPolicy.h"
#include "RendererCrashSafetyPolicy.h"
#include "RiggedPickMeshPolicy.h"
#include "RlvaPolicy.h"
#include "SafeListRowPolicy.h"
#include "SceneDirtyMotionPolicy.h"
#include "SeedCapsHandoverPolicy.h"
#include "SwapChainLifecyclePolicy.h"
#include "TestVectorsEPolicy.h"
#include "UploadedCpuEvictionPolicy.h"
#include "VoiceParityPolicy.h"
#include "WaterMaterialDriverPolicy.h"
#include "WearableResolutionPolicy.h"
#include "WeatherPrecipMaterialPolicy.h"
#include "XmlXxePolicy.h"

namespace linkpoint_policy_header_check {
inline constexpr int kCheckedPolicyHeaderCount = 37;
static_assert(kCheckedPolicyHeaderCount == 37, "Expected 37 policy headers");
} // namespace linkpoint_policy_header_check
