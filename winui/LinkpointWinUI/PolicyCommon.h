// PolicyCommon.h -- Shared types and helpers for WinUI policy headers.
// Pure C++20, no Windows/WinRT headers.

#pragma once

namespace linkpoint::policy {

struct SelfTestResult {
    int checks = 0;
    int failures = 0;
};

inline bool isCapabilityGoneStatus(int status) {
    return status == 404 || status == 410;
}

}  // namespace linkpoint::policy
