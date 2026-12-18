// FilamentUploadGradingPolicy.h -- Windows mirror of Android
// PR #58 merge e66ea60000914d798d0eaf7a6cbc04d10acc0f68
// (parents fad5c26a + a5d63988, 7 files +176/-21): "Isolate
// Filament texture uploads and use non-deprecated ToneMapper in
// glow grading", mirror cycle 439. Android added
// FilamentTextureUploads.kt (74 lines, sole
// Texture.PixelBufferDescriptor / deprecation-suppress seam,
// three uploadImage overloads), rerouted 7 call sites in
// GpuTextures.kt / Materials.kt / ReflectionsManager.kt /
// Terrain.kt, switched WorldRenderer.kt glow grading to
// ToneMapper.Linear/ACES/Filmic via
// ColorGrading.Builder.toneMapper(...) + view.colorGrading
// assignment (NEUTRAL -> Linear), cleared view.colorGrading
// before destroyColorGrading in destroy(), and added
// FilamentDeprecationGuardTest.kt (83 lines, static guard).
// Zero core/base files, so base is untouched here too.
//
// Pure C++ header/logic only: no WinRT, no Filament calls, no
// UI, no file IO. The WinUI shell has no live Filament
// renderer surface yet, so this pins the contract that surface
// must implement; no live wiring is claimed.
//
// Windows translation (never a literal Android copy):
//   * The deprecation Android isolates is a Java-binding
//     artifact: Filament 1.81.0 marks the Java
//     Texture.PixelBufferDescriptor @Deprecated while every
//     Texture.setImage overload still requires one. In the
//     C++ API the descriptor is the ordinary upload vehicle,
//     so there is no deprecation to suppress -- but the seam
//     discipline travels unchanged in substance: exactly ONE
//     Windows translation unit (pinned below as
//     FilamentTextureUploads.h/.cpp, the future live seam)
//     may name PixelBufferDescriptor or call setImage, so a
//     Filament upgrade, a descriptor-lifetime/callback change,
//     or a future C++ deprecation touches one file. If a
//     warning suppression is ever needed it is exactly one
//     MSVC #pragma warning(suppress: 4996) in that seam and
//     zero anywhere else (the analogue of Android's single
//     @Suppress("DEPRECATION") and of syncGlow losing its own).
//   * Buffer lifetime differs and is pinned, not assumed:
//     Android hands over a direct ByteBuffer; the C++
//     descriptor carries a raw pointer + byte size + completion
//     callback, so the Windows seam owns keeping the source
//     bytes alive until the callback fires. Callers pass
//     (bytes, byteCount, format, type) and never construct a
//     descriptor themselves.
//   * Tone mapping: the curve enum already exists on Windows
//     (cinematic::ToneMapperCurve, cycle 417); this header
//     pins its mapping onto the non-deprecated Filament
//     ToneMapper classes exactly as Android now does --
//     Neutral and Linear both resolve to Linear, Aces to
//     ACES, Filmic to Filmic -- and forbids the deprecated
//     toneMapping/setToneMapping spellings in shell sources.
//   * ColorGrading lifetime ordering is pinned as data:
//     assign the new grading (or null) to the view BEFORE
//     destroying the old one, and in teardown clear
//     view.colorGrading, then destroyColorGrading, then
//     destroyView -- never destroy a grading still assigned.
//
// UNVERIFIED-ON-WINDOWS: authored and host-compiled on Linux
// only; no MSVC/WinUI compile, no Filament link.
#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <string_view>
#include <vector>

#include "CinematicLook.h"

namespace linkpoint::filament_upload_grading {

// ---- The sole-seam contract ----------------------------------

// The only Windows files allowed to name PixelBufferDescriptor
// or call Texture::setImage (future live seam; not yet landed,
// which is why this cycle is contract-only).
inline constexpr std::string_view kSeamHeader =
    "FilamentTextureUploads.h";
inline constexpr std::string_view kSeamSource =
    "FilamentTextureUploads.cpp";
// Exactly one warning suppression may exist, in the seam only.
inline constexpr std::string_view kSuppressToken =
    "#pragma warning(suppress: 4996)";
inline constexpr std::string_view kDescriptorToken =
    "PixelBufferDescriptor";
inline constexpr std::string_view kSetImageToken = "setImage(";

// Deprecated spellings forbidden in every shell source,
// including the seam (Android guard: no setToneMapping(, no
// .toneMapping(); the C++ spellings are pinned the same way).
inline constexpr std::array<std::string_view, 3>
    kForbiddenGradingTokens{{
        "setToneMapping(",
        ".toneMapping(",
        "->toneMapping(",
    }};

// ---- Upload shapes (the three Android overloads) -------------

enum class UploadKind {
    FullLevel,        // uploadImage(engine, level, buffer, ...)
    SubRect2D,        // + xOffset, yOffset, width, height
    Slice3DOrCubeFace // + x/y/zOffset, width, height, depth
                      // (cubemap: zOffset = face 0..5, depth 1)
};

// Only the format/type pairs the 7 rerouted Android call sites
// actually use are pinned; anything else is rejected until a
// call site needs it (no invented combinations).
enum class PixelFormat { R,
                         Rgb,
                         Rgba };
enum class PixelType { UByte,
                       UInt10F11F11FRev };

// Bytes per pixel for the pinned pairs; 0 = not a pinned pair.
inline constexpr std::size_t bytesPerPixel(PixelFormat format,
                                           PixelType type) {
    if (type == PixelType::UByte) {
        if (format == PixelFormat::R) return 1;
        if (format == PixelFormat::Rgba) return 4;
        return 0; // RGB/UBYTE: no pinned call site
    }
    // Packed HDR cubemap texel (ReflectionsManager).
    if (format == PixelFormat::Rgb) return 4;
    return 0;
}

struct UploadRequest {
    UploadKind kind = UploadKind::FullLevel;
    int level = 0;
    int xOffset = 0;
    int yOffset = 0;
    int zOffset = 0; // slice index, or cubemap face
    int width = 0;   // FullLevel: texture level width
    int height = 0;  // FullLevel: texture level height
    int depth = 1;
    bool cubemap = false;
    std::size_t bufferBytes = 0;
    PixelFormat format = PixelFormat::Rgba;
    PixelType type = PixelType::UByte;
};

enum class UploadRejection {
    None,
    UnpinnedFormatType,
    NegativeLevel,
    NegativeOffset,
    NonPositiveExtent,
    CubeFaceOutOfRange,
    CubeDepthNotOne,
    BufferTooSmall,
    SizeOverflow,
};

// Required source bytes, or 0 on overflow / unpinned pair.
// Overflow-safe: extents are int, the product is checked in
// 64-bit before narrowing.
inline constexpr std::size_t requiredBytes(
    const UploadRequest& req) {
    const std::size_t bpp = bytesPerPixel(req.format, req.type);
    if (bpp == 0 || req.width <= 0 || req.height <= 0 ||
        req.depth <= 0) {
        return 0;
    }
    // Stepwise, so no intermediate product can wrap.
    std::uint64_t texels = static_cast<std::uint64_t>(req.width);
    const std::uint64_t height =
        static_cast<std::uint64_t>(req.height);
    const std::uint64_t depth =
        static_cast<std::uint64_t>(req.depth);
    if (texels > UINT64_MAX / height) return 0;
    texels *= height;
    if (texels > UINT64_MAX / depth) return 0;
    texels *= depth;
    if (texels > (UINT64_MAX / bpp)) return 0;
    const std::uint64_t bytes = texels * bpp;
    if (bytes > static_cast<std::uint64_t>(SIZE_MAX)) return 0;
    return static_cast<std::size_t>(bytes);
}

inline constexpr UploadRejection validateUpload(
    const UploadRequest& req) {
    if (bytesPerPixel(req.format, req.type) == 0) {
        return UploadRejection::UnpinnedFormatType;
    }
    if (req.level < 0) return UploadRejection::NegativeLevel;
    if (req.xOffset < 0 || req.yOffset < 0 || req.zOffset < 0) {
        return UploadRejection::NegativeOffset;
    }
    if (req.width <= 0 || req.height <= 0 || req.depth <= 0) {
        return UploadRejection::NonPositiveExtent;
    }
    if (req.cubemap) {
        if (req.zOffset > 5) {
            return UploadRejection::CubeFaceOutOfRange;
        }
        if (req.depth != 1) {
            return UploadRejection::CubeDepthNotOne;
        }
    }
    const std::size_t need = requiredBytes(req);
    if (need == 0) return UploadRejection::SizeOverflow;
    if (req.bufferBytes < need) {
        return UploadRejection::BufferTooSmall;
    }
    return UploadRejection::None;
}

// ---- The 7 rerouted call sites, pinned as an inventory ------

struct CallSite {
    std::string_view owner; // Android owner; Windows analogue
                            // keeps the same responsibility
    UploadKind kind;
    PixelFormat format;
    PixelType type;
    bool generateMipmapsAfter; // only when levels > 1
};

inline constexpr std::array<CallSite, 7> kCallSites{{
    // GpuTextures: media frame dirty-rect upload.
    {"GpuTextures.mediaDirtyRect", UploadKind::SubRect2D,
     PixelFormat::Rgba, PixelType::UByte, false},
    // GpuTextures: generated placeholder texture.
    {"GpuTextures.placeholder", UploadKind::FullLevel,
     PixelFormat::Rgba, PixelType::UByte, false},
    // GpuTextures: decoded texture (+ generateMipmaps if
    // levels > 1, exactly as Android keeps it).
    {"GpuTextures.decoded", UploadKind::FullLevel,
     PixelFormat::Rgba, PixelType::UByte, true},
    // Materials: 1x1 white texture.
    {"Materials.white", UploadKind::FullLevel,
     PixelFormat::Rgba, PixelType::UByte, false},
    // Materials: 1x1 white cubemap, faces 0..5, depth 1.
    {"Materials.whiteCube", UploadKind::Slice3DOrCubeFace,
     PixelFormat::Rgba, PixelType::UByte, false},
    // ReflectionsManager: per level, per face, packed HDR.
    {"ReflectionsManager.cubemap", UploadKind::Slice3DOrCubeFace,
     PixelFormat::Rgb, PixelType::UInt10F11F11FRev, false},
    // Terrain: single-channel composition map.
    {"Terrain.composition", UploadKind::FullLevel,
     PixelFormat::R, PixelType::UByte, false},
}};

// ---- Tone mapper + ColorGrading builder contract -------------

enum class FilamentToneMapper { Linear,
                                Aces,
                                Filmic };

// Android PR #58 mapping, verbatim in substance: NEUTRAL has
// no Filament ToneMapper class and resolves to Linear (as it
// already did through the deprecated enum); it is NOT a
// distinct curve and must not silently become ACES/Filmic.
inline constexpr FilamentToneMapper resolveToneMapper(
    cinematic::ToneMapperCurve curve) {
    switch (curve) {
    case cinematic::ToneMapperCurve::Linear:
        return FilamentToneMapper::Linear;
    case cinematic::ToneMapperCurve::Neutral:
        return FilamentToneMapper::Linear;
    case cinematic::ToneMapperCurve::Aces:
        return FilamentToneMapper::Aces;
    case cinematic::ToneMapperCurve::Filmic:
        return FilamentToneMapper::Filmic;
    }
    return FilamentToneMapper::Linear;
}

// ColorGrading.Builder chain Android builds in syncGlow:
// toneMapper(...), exposure(ev), contrast, saturation,
// whiteBalance(temperature, tint) with tint pinned to 0.
struct ColorGradingSpec {
    FilamentToneMapper toneMapper = FilamentToneMapper::Linear;
    double exposureEv = 0.0;
    double contrast = 1.0;
    double saturation = 1.0;
    double temperature = 0.0;
    double tint = 0.0; // pinned: Android passes literal 0f
};

inline constexpr ColorGradingSpec colorGradingSpec(
    cinematic::ToneMapperCurve curve, double exposureEv,
    double contrast, double saturation, double temperature) {
    ColorGradingSpec spec;
    spec.toneMapper = resolveToneMapper(curve);
    spec.exposureEv = exposureEv;
    spec.contrast = contrast;
    spec.saturation = saturation;
    spec.temperature = temperature;
    spec.tint = 0.0;
    return spec;
}

// ---- ColorGrading lifetime ordering, as ordered steps --------

enum class GradingStep {
    BuildNewGrading,
    AssignNewToView,   // view.colorGrading = newGrading
    AssignNullToView,  // view.colorGrading = null
    DestroyOldGrading, // engine.destroyColorGrading(old)
    DestroyAppliedGrading,
    EnablePostProcessing,
    DestroyView, // engine.destroyView(view), last
};

// syncGlow, needsPost branch: build, assign new, THEN destroy
// old, then enable post-processing. The old grading is never
// destroyed while still assigned to the view.
inline std::vector<GradingStep> syncGlowSteps(bool needsPost,
                                              bool hasOldGrading) {
    std::vector<GradingStep> steps;
    if (needsPost) {
        steps.push_back(GradingStep::BuildNewGrading);
        steps.push_back(GradingStep::AssignNewToView);
        if (hasOldGrading) {
            steps.push_back(GradingStep::DestroyOldGrading);
        }
        steps.push_back(GradingStep::EnablePostProcessing);
    } else {
        // As-is from Android: assign null, then destroy old.
        // (The else branch does not touch the post-processing
        // flag in the PR #58 diff; not invented here.)
        steps.push_back(GradingStep::AssignNullToView);
        if (hasOldGrading) {
            steps.push_back(GradingStep::DestroyOldGrading);
        }
    }
    return steps;
}

// destroy(): clear view.colorGrading first (the PR #58
// addition), then destroyColorGrading, then destroyView.
// The Android guard asserts exactly this index ordering.
inline std::vector<GradingStep> destroySteps(
    bool hasAppliedGrading) {
    std::vector<GradingStep> steps;
    steps.push_back(GradingStep::AssignNullToView);
    if (hasAppliedGrading) {
        steps.push_back(GradingStep::DestroyAppliedGrading);
    }
    steps.push_back(GradingStep::DestroyView);
    return steps;
}

inline bool stepBefore(const std::vector<GradingStep>& steps,
                       GradingStep first, GradingStep second) {
    std::size_t firstAt = steps.size();
    std::size_t secondAt = steps.size();
    for (std::size_t i = 0; i < steps.size(); ++i) {
        if (steps[i] == first && firstAt == steps.size()) {
            firstAt = i;
        }
        if (steps[i] == second && secondAt == steps.size()) {
            secondAt = i;
        }
    }
    // Both steps must be present: an absent step is not
    // "after" anything.
    return firstAt < steps.size() && secondAt < steps.size() &&
           firstAt < secondAt;
}

// ---- Static guard (Android FilamentDeprecationGuardTest) -----

struct SourceFile {
    std::string_view name;
    std::string_view text;
};

struct GuardReport {
    bool descriptorOnlyInSeam = false;
    bool setImageOnlyInSeam = false;
    bool suppressAtMostOneInSeamOnly = false;
    bool noForbiddenGradingTokens = false;
    bool seamPresent = false;
    bool ok() const {
        return descriptorOnlyInSeam && setImageOnlyInSeam &&
               suppressAtMostOneInSeamOnly &&
               noForbiddenGradingTokens && seamPresent;
    }
};

inline std::size_t countOccurrences(std::string_view text,
                                    std::string_view token) {
    std::size_t count = 0;
    std::size_t pos = 0;
    while (true) {
        pos = text.find(token, pos);
        if (pos == std::string_view::npos) break;
        ++count;
        pos += token.size();
    }
    return count;
}

inline bool isSeamFile(std::string_view name) {
    return name == kSeamHeader || name == kSeamSource;
}

// The Windows analogue of the Android static guard, runnable
// over shell sources once the live seam lands: descriptor and
// setImage appear only in the seam, at most one suppression
// and only there, no deprecated grading spelling anywhere,
// and the seam itself must exist (a guard over a tree with no
// seam proves nothing).
inline GuardReport runDeprecationGuard(
    const std::vector<SourceFile>& files) {
    GuardReport report;
    report.descriptorOnlyInSeam = true;
    report.setImageOnlyInSeam = true;
    report.suppressAtMostOneInSeamOnly = true;
    report.noForbiddenGradingTokens = true;
    std::size_t suppressTotal = 0;
    for (const SourceFile& file : files) {
        const bool seam = isSeamFile(file.name);
        if (seam) report.seamPresent = true;
        if (!seam &&
            file.text.find(kDescriptorToken) !=
                std::string_view::npos) {
            report.descriptorOnlyInSeam = false;
        }
        if (!seam &&
            file.text.find(kSetImageToken) !=
                std::string_view::npos) {
            report.setImageOnlyInSeam = false;
        }
        const std::size_t suppresses =
            countOccurrences(file.text, kSuppressToken);
        suppressTotal += suppresses;
        if (!seam && suppresses > 0) {
            report.suppressAtMostOneInSeamOnly = false;
        }
        for (std::string_view token : kForbiddenGradingTokens) {
            if (file.text.find(token) != std::string_view::npos) {
                report.noForbiddenGradingTokens = false;
            }
        }
    }
    if (suppressTotal > 1) {
        report.suppressAtMostOneInSeamOnly = false;
    }
    return report;
}

// ---- Self-test ------------------------------------------------

struct SelfTestResult {
    int checks = 0;
    int failures = 0;
};

inline SelfTestResult runFilamentUploadGradingPolicySelfTest() {
    SelfTestResult r;
    auto check = [&r](bool ok) {
        ++r.checks;
        if (!ok) ++r.failures;
    };

    // Pinned format/type pairs and byte sizes.
    check(bytesPerPixel(PixelFormat::R, PixelType::UByte) == 1);
    check(bytesPerPixel(PixelFormat::Rgba, PixelType::UByte) ==
          4);
    check(bytesPerPixel(PixelFormat::Rgb,
                        PixelType::UInt10F11F11FRev) == 4);
    check(bytesPerPixel(PixelFormat::Rgb, PixelType::UByte) == 0);
    check(bytesPerPixel(PixelFormat::Rgba,
                        PixelType::UInt10F11F11FRev) == 0);
    check(bytesPerPixel(PixelFormat::R,
                        PixelType::UInt10F11F11FRev) == 0);

    // Full-level RGBA (decoded texture / placeholder shape).
    UploadRequest full;
    full.width = 512;
    full.height = 256;
    full.bufferBytes = 512u * 256u * 4u;
    check(requiredBytes(full) == 512u * 256u * 4u);
    check(validateUpload(full) == UploadRejection::None);
    full.bufferBytes -= 1;
    check(validateUpload(full) ==
          UploadRejection::BufferTooSmall);
    full.bufferBytes += 1;
    full.level = -1;
    check(validateUpload(full) == UploadRejection::NegativeLevel);
    full.level = 0;
    full.width = 0;
    check(validateUpload(full) ==
          UploadRejection::NonPositiveExtent);

    // Media dirty-rect sub-rectangle.
    UploadRequest rect;
    rect.kind = UploadKind::SubRect2D;
    rect.xOffset = 10;
    rect.yOffset = 20;
    rect.width = 64;
    rect.height = 32;
    rect.bufferBytes = 64u * 32u * 4u;
    check(validateUpload(rect) == UploadRejection::None);
    rect.xOffset = -1;
    check(validateUpload(rect) ==
          UploadRejection::NegativeOffset);
    rect.xOffset = 10;
    rect.format = PixelFormat::Rgb; // RGB/UBYTE unpinned
    check(validateUpload(rect) ==
          UploadRejection::UnpinnedFormatType);

    // White cubemap: every face 0..5 at 1x1x1 RGBA is valid;
    // face 6 and depth 2 are not.
    for (int face = 0; face < 6; ++face) {
        UploadRequest cube;
        cube.kind = UploadKind::Slice3DOrCubeFace;
        cube.cubemap = true;
        cube.zOffset = face;
        cube.width = 1;
        cube.height = 1;
        cube.depth = 1;
        cube.bufferBytes = 4;
        check(validateUpload(cube) == UploadRejection::None);
    }
    UploadRequest badFace;
    badFace.kind = UploadKind::Slice3DOrCubeFace;
    badFace.cubemap = true;
    badFace.zOffset = 6;
    badFace.width = 1;
    badFace.height = 1;
    badFace.bufferBytes = 4;
    check(validateUpload(badFace) ==
          UploadRejection::CubeFaceOutOfRange);
    badFace.zOffset = 0;
    badFace.depth = 2;
    badFace.bufferBytes = 8;
    check(validateUpload(badFace) ==
          UploadRejection::CubeDepthNotOne);

    // Reflections packed-HDR level slice: size^2 * 4 bytes.
    UploadRequest refl;
    refl.kind = UploadKind::Slice3DOrCubeFace;
    refl.cubemap = true;
    refl.level = 2;
    refl.zOffset = 3;
    refl.width = 64;
    refl.height = 64;
    refl.format = PixelFormat::Rgb;
    refl.type = PixelType::UInt10F11F11FRev;
    refl.bufferBytes = 64u * 64u * 4u;
    check(validateUpload(refl) == UploadRejection::None);

    // Terrain single-channel composition.
    UploadRequest terrain;
    terrain.format = PixelFormat::R;
    terrain.width = 256;
    terrain.height = 256;
    terrain.bufferBytes = 256u * 256u;
    check(requiredBytes(terrain) == 256u * 256u);
    check(validateUpload(terrain) == UploadRejection::None);

    // Overflow fails closed, never wraps to a small size.
    UploadRequest huge;
    huge.width = 2000000000;
    huge.height = 2000000000;
    huge.depth = 2000000000;
    huge.bufferBytes = SIZE_MAX;
    check(requiredBytes(huge) == 0);
    check(validateUpload(huge) == UploadRejection::SizeOverflow);

    // Call-site inventory: 7 sites, 3 kinds, mipmaps only on
    // the decoded-texture site.
    check(kCallSites.size() == 7);
    int fullCount = 0;
    int rectCount = 0;
    int sliceCount = 0;
    int mipmapCount = 0;
    for (const CallSite& site : kCallSites) {
        if (site.kind == UploadKind::FullLevel) ++fullCount;
        if (site.kind == UploadKind::SubRect2D) ++rectCount;
        if (site.kind == UploadKind::Slice3DOrCubeFace) {
            ++sliceCount;
        }
        if (site.generateMipmapsAfter) ++mipmapCount;
        check(bytesPerPixel(site.format, site.type) > 0);
    }
    check(fullCount == 4);
    check(rectCount == 1);
    check(sliceCount == 2);
    check(mipmapCount == 1);

    // Tone mapper mapping, NEUTRAL -> Linear pinned.
    check(resolveToneMapper(cinematic::ToneMapperCurve::Linear) ==
          FilamentToneMapper::Linear);
    check(resolveToneMapper(cinematic::ToneMapperCurve::Neutral) ==
          FilamentToneMapper::Linear);
    check(resolveToneMapper(cinematic::ToneMapperCurve::Aces) ==
          FilamentToneMapper::Aces);
    check(resolveToneMapper(cinematic::ToneMapperCurve::Filmic) ==
          FilamentToneMapper::Filmic);

    // Builder spec passes values through, tint pinned to 0.
    const ColorGradingSpec spec = colorGradingSpec(
        cinematic::ToneMapperCurve::Neutral, 0.5, 1.1, 1.2, 0.3);
    check(spec.toneMapper == FilamentToneMapper::Linear);
    check(spec.exposureEv == 0.5 && spec.contrast == 1.1 &&
          spec.saturation == 1.2 && spec.temperature == 0.3);
    check(spec.tint == 0.0);

    // syncGlow ordering: assign before destroy-old, both
    // branches; no old grading means no destroy step.
    const auto glow = syncGlowSteps(true, true);
    check(glow.size() == 4);
    check(stepBefore(glow, GradingStep::BuildNewGrading,
                     GradingStep::AssignNewToView));
    check(stepBefore(glow, GradingStep::AssignNewToView,
                     GradingStep::DestroyOldGrading));
    check(stepBefore(glow, GradingStep::DestroyOldGrading,
                     GradingStep::EnablePostProcessing));
    const auto glowNoOld = syncGlowSteps(true, false);
    check(glowNoOld.size() == 3);
    check(!stepBefore(glowNoOld, GradingStep::AssignNewToView,
                      GradingStep::DestroyOldGrading));
    const auto noGlow = syncGlowSteps(false, true);
    check(noGlow.size() == 2);
    check(stepBefore(noGlow, GradingStep::AssignNullToView,
                     GradingStep::DestroyOldGrading));
    check(syncGlowSteps(false, false).size() == 1);

    // destroy() ordering: clear, destroy grading, destroy
    // view -- the Android guard's index assertions as data.
    const auto teardown = destroySteps(true);
    check(teardown.size() == 3);
    check(stepBefore(teardown, GradingStep::AssignNullToView,
                     GradingStep::DestroyAppliedGrading));
    check(stepBefore(teardown,
                     GradingStep::DestroyAppliedGrading,
                     GradingStep::DestroyView));
    const auto teardownBare = destroySteps(false);
    check(teardownBare.size() == 2);
    check(stepBefore(teardownBare, GradingStep::AssignNullToView,
                     GradingStep::DestroyView));

    // Static guard: clean tree passes.
    const std::vector<SourceFile> clean{
        {kSeamSource,
         "tex->setImage(engine, level, "
         "Texture::PixelBufferDescriptor(buf, size, fmt, "
         "type, cb, user));"},
        {"WorldRenderer.cpp",
         "view->setColorGrading(grading); "
         "builder.toneMapper(new ToneMapper::Linear());"},
        {"GpuTextures.cpp", "uploadImage(engine, 0, buf);"},
    };
    check(runDeprecationGuard(clean).ok());

    // Descriptor leaking outside the seam fails.
    std::vector<SourceFile> leaked = clean;
    leaked.push_back(
        {"Terrain.cpp", "Texture::PixelBufferDescriptor d;"});
    check(!runDeprecationGuard(leaked).descriptorOnlyInSeam);
    check(!runDeprecationGuard(leaked).ok());

    // Direct setImage outside the seam fails.
    std::vector<SourceFile> direct = clean;
    direct.push_back({"Materials.cpp", "tex->setImage(e, 0, d);"});
    check(!runDeprecationGuard(direct).setImageOnlyInSeam);

    // One suppression in the seam is allowed; a second, or one
    // outside the seam, is not.
    std::vector<SourceFile> suppressed = clean;
    suppressed[0].text =
        "#pragma warning(suppress: 4996)\n"
        "tex->setImage(engine, level, "
        "Texture::PixelBufferDescriptor(buf, size, fmt, "
        "type, cb, user));";
    check(runDeprecationGuard(suppressed).ok());
    std::vector<SourceFile> suppressedOutside = suppressed;
    suppressedOutside.push_back(
        {"WorldRenderer.cpp",
         "#pragma warning(suppress: 4996)\nvoid syncGlow() {}"});
    check(!runDeprecationGuard(suppressedOutside)
               .suppressAtMostOneInSeamOnly);

    // Deprecated grading spellings fail anywhere, seam incl.
    std::vector<SourceFile> deprecated = clean;
    deprecated.push_back(
        {"Glow.cpp", "builder.toneMapping(ToneMapping::LINEAR);"});
    check(!runDeprecationGuard(deprecated)
               .noForbiddenGradingTokens);
    std::vector<SourceFile> deprecatedView = clean;
    deprecatedView.push_back(
        {"Glow.cpp", "view->setToneMapping(0);"});
    check(!runDeprecationGuard(deprecatedView)
               .noForbiddenGradingTokens);

    // No seam in the tree: guard must not pass vacuously.
    const std::vector<SourceFile> noSeam{
        {"WorldRenderer.cpp", "view->setColorGrading(g);"}};
    check(!runDeprecationGuard(noSeam).seamPresent);
    check(!runDeprecationGuard(noSeam).ok());
    check(!runDeprecationGuard({}).ok());

    return r;
}

} // namespace linkpoint::filament_upload_grading
