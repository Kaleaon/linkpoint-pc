// CinematicLook.h — Windows mirror of the Android CinematicLook core
// contract (Android 087c87c7), mirror cycle 417.
//
// Pure C++ header/logic only: no WinRT, no Filament, no UI wiring. This
// pins the shared photo-look values (filters, tone curves, studio
// backdrops, settings defaults, resolve/clamp rules) so the WinUI 3
// shell (mouse/keyboard desktop parameters) expresses the same contract
// Android does. Live Filament post-process / DOF / backdrop rendering
// and any settings UI are NOT wired by this header and are not claimed.
//
// UNVERIFIED-ON-WINDOWS: authored and host-compiled on Linux only;
// no MSVC/WinUI compile has run.
#pragma once

#include <cmath>

namespace linkpoint::cinematic {

// --- Photo look filters -------------------------------------------------
// Field order: exposureOffsetEv, contrastMult, saturationMult,
// temperatureOffset.
enum class PhotoLookFilter {
    Neutral,
    GoldenFilm,
    Noir,
    CyberNeon,
    PastelDream,
    ArcticFrost,
};

struct PhotoLookFilterValues {
    const char* label;
    double exposureOffsetEv;
    double contrastMult;
    double saturationMult;
    double temperatureOffset;
};

inline constexpr PhotoLookFilterValues photoLookFilterValues(PhotoLookFilter filter) {
    switch (filter) {
        case PhotoLookFilter::Neutral:     return {"Neutral",       0.0,  1.0,  1.0,   0.0};
        case PhotoLookFilter::GoldenFilm:  return {"Golden Film",   0.12, 1.08, 1.14,  0.26};
        case PhotoLookFilter::Noir:        return {"Noir B&W",      0.05, 1.32, 0.04, -0.05};
        case PhotoLookFilter::CyberNeon:   return {"Cyber Neon",    0.08, 1.20, 1.38, -0.18};
        case PhotoLookFilter::PastelDream: return {"Pastel Dream",  0.22, 0.90, 0.86,  0.10};
        case PhotoLookFilter::ArcticFrost: return {"Arctic Frost",  0.06, 1.06, 0.88, -0.34};
    }
    return {"Neutral", 0.0, 1.0, 1.0, 0.0};
}

// --- Tone mapper curves ---------------------------------------------------
enum class ToneMapperCurve {
    Neutral,
    Aces,
    Filmic,
    Linear,
};

// --- Studio backdrop modes --------------------------------------------------
// Field order: replacesWorld, r, g, b.
enum class StudioBackdropMode {
    World,
    StudioBlack,
    StudioWhite,
    ChromaGreen,
    SoftSlate,
};

struct StudioBackdropValues {
    bool replacesWorld;
    double r;
    double g;
    double b;
};

inline constexpr StudioBackdropValues studioBackdropValues(StudioBackdropMode mode) {
    switch (mode) {
        case StudioBackdropMode::World:       return {false, 0.0,  0.0,  0.0};
        case StudioBackdropMode::StudioBlack: return {true,  0.02, 0.02, 0.03};
        case StudioBackdropMode::StudioWhite: return {true,  0.96, 0.96, 0.98};
        case StudioBackdropMode::ChromaGreen: return {true,  0.02, 0.78, 0.14};
        case StudioBackdropMode::SoftSlate:   return {true,  0.14, 0.17, 0.22};
    }
    return {false, 0.0, 0.0, 0.0};
}

// --- Settings (defaults are the contract) -----------------------------------
struct CinematicLookSettings {
    PhotoLookFilter filter = PhotoLookFilter::Neutral;
    ToneMapperCurve toneMapper = ToneMapperCurve::Neutral;
    double exposureEv = 0.0;
    double contrast = 1.0;
    double saturation = 1.0;
    double temperature = 0.0;
    bool depthOfFieldEnabled = false;
    double focusDistanceMeters = 4.0;
    double fStop = 2.8;
    bool isolateSelfOnly = false;
    StudioBackdropMode backdrop = StudioBackdropMode::World;
};

// --- Resolve ------------------------------------------------------------------
struct ResolvedCinematicLook {
    PhotoLookFilter filter;
    ToneMapperCurve toneMapper;
    StudioBackdropMode backdrop;
    StudioBackdropValues backdropValues;
    double exposureEv;
    double contrast;
    double saturation;
    double temperature;
    bool depthOfFieldEnabled;
    double focusDistanceMeters;
    double fStop;
    // Circle-of-confusion scale derived from the clamped f-stop.
    double cocScale;
    bool isolateSelfOnly;
    // True when the look departs from neutral enough to engage the
    // cinematic path (backdrop/isolate alone do not activate it).
    bool active;
};

inline double clampValue(double value, double lo, double hi) {
    return value < lo ? lo : (value > hi ? hi : value);
}

inline ResolvedCinematicLook resolveCinematicLook(const CinematicLookSettings& s) {
    const PhotoLookFilterValues f = photoLookFilterValues(s.filter);
    ResolvedCinematicLook r;
    r.filter = s.filter;
    r.toneMapper = s.toneMapper;
    r.backdrop = s.backdrop;
    r.backdropValues = studioBackdropValues(s.backdrop);
    r.exposureEv = clampValue(s.exposureEv + f.exposureOffsetEv, -2.5, 2.5);
    r.contrast = clampValue(s.contrast * f.contrastMult, 0.4, 2.0);
    r.saturation = clampValue(s.saturation * f.saturationMult, 0.0, 2.0);
    r.temperature = clampValue(s.temperature + f.temperatureOffset, -1.0, 1.0);
    r.depthOfFieldEnabled = s.depthOfFieldEnabled;
    r.focusDistanceMeters = clampValue(s.focusDistanceMeters, 0.5, 120.0);
    r.fStop = clampValue(s.fStop, 1.4, 16.0);
    r.cocScale = clampValue(2.8 / r.fStop, 0.18, 2.2);
    r.isolateSelfOnly = s.isolateSelfOnly;
    r.active = s.depthOfFieldEnabled ||
               s.filter != PhotoLookFilter::Neutral ||
               s.toneMapper != ToneMapperCurve::Neutral ||
               std::fabs(r.exposureEv) > 0.02 ||
               std::fabs(r.contrast - 1.0) > 0.02 ||
               std::fabs(r.saturation - 1.0) > 0.02 ||
               std::fabs(r.temperature) > 0.02;
    return r;
}

// --- Self-test ------------------------------------------------------------------
// Authored checks for the contract above. Returns the number of failed
// checks (0 = all pass). Not wired into the app; host-compiled and run
// on Linux for cycle 417, UNVERIFIED-ON-WINDOWS under MSVC.
inline int runCinematicLookSelfTest() {
    int failures = 0;
    auto check = [&failures](bool ok) { if (!ok) ++failures; };
    auto close = [](double a, double b) { return std::fabs(a - b) <= 1e-9; };

    // Filter table + labels.
    const auto neutral = photoLookFilterValues(PhotoLookFilter::Neutral);
    check(close(neutral.exposureOffsetEv, 0.0) && close(neutral.contrastMult, 1.0) &&
          close(neutral.saturationMult, 1.0) && close(neutral.temperatureOffset, 0.0));
    const auto golden = photoLookFilterValues(PhotoLookFilter::GoldenFilm);
    check(close(golden.exposureOffsetEv, 0.12) && close(golden.contrastMult, 1.08) &&
          close(golden.saturationMult, 1.14) && close(golden.temperatureOffset, 0.26));
    const auto noir = photoLookFilterValues(PhotoLookFilter::Noir);
    check(close(noir.exposureOffsetEv, 0.05) && close(noir.contrastMult, 1.32) &&
          close(noir.saturationMult, 0.04) && close(noir.temperatureOffset, -0.05));
    const auto neon = photoLookFilterValues(PhotoLookFilter::CyberNeon);
    check(close(neon.exposureOffsetEv, 0.08) && close(neon.contrastMult, 1.20) &&
          close(neon.saturationMult, 1.38) && close(neon.temperatureOffset, -0.18));
    const auto pastel = photoLookFilterValues(PhotoLookFilter::PastelDream);
    check(close(pastel.exposureOffsetEv, 0.22) && close(pastel.contrastMult, 0.90) &&
          close(pastel.saturationMult, 0.86) && close(pastel.temperatureOffset, 0.10));
    const auto arctic = photoLookFilterValues(PhotoLookFilter::ArcticFrost);
    check(close(arctic.exposureOffsetEv, 0.06) && close(arctic.contrastMult, 1.06) &&
          close(arctic.saturationMult, 0.88) && close(arctic.temperatureOffset, -0.34));

    // Backdrop table.
    check(!studioBackdropValues(StudioBackdropMode::World).replacesWorld);
    const auto black = studioBackdropValues(StudioBackdropMode::StudioBlack);
    check(black.replacesWorld && close(black.r, 0.02) && close(black.g, 0.02) && close(black.b, 0.03));
    const auto white = studioBackdropValues(StudioBackdropMode::StudioWhite);
    check(white.replacesWorld && close(white.r, 0.96) && close(white.g, 0.96) && close(white.b, 0.98));
    const auto chroma = studioBackdropValues(StudioBackdropMode::ChromaGreen);
    check(chroma.replacesWorld && close(chroma.r, 0.02) && close(chroma.g, 0.78) && close(chroma.b, 0.14));
    const auto slate = studioBackdropValues(StudioBackdropMode::SoftSlate);
    check(slate.replacesWorld && close(slate.r, 0.14) && close(slate.g, 0.17) && close(slate.b, 0.22));

    // Defaults resolve to the neutral, inactive look.
    const CinematicLookSettings defaults;
    check(defaults.filter == PhotoLookFilter::Neutral &&
          defaults.toneMapper == ToneMapperCurve::Neutral &&
          close(defaults.exposureEv, 0.0) && close(defaults.contrast, 1.0) &&
          close(defaults.saturation, 1.0) && close(defaults.temperature, 0.0) &&
          !defaults.depthOfFieldEnabled && close(defaults.focusDistanceMeters, 4.0) &&
          close(defaults.fStop, 2.8) && !defaults.isolateSelfOnly &&
          defaults.backdrop == StudioBackdropMode::World);
    const auto resolvedDefaults = resolveCinematicLook(defaults);
    check(!resolvedDefaults.active && close(resolvedDefaults.cocScale, 1.0) &&
          close(resolvedDefaults.exposureEv, 0.0) && close(resolvedDefaults.contrast, 1.0) &&
          close(resolvedDefaults.saturation, 1.0) && close(resolvedDefaults.temperature, 0.0));

    // Filter offsets compose with user settings.
    CinematicLookSettings goldenSettings;
    goldenSettings.filter = PhotoLookFilter::GoldenFilm;
    goldenSettings.exposureEv = 0.5;
    const auto resolvedGolden = resolveCinematicLook(goldenSettings);
    check(resolvedGolden.active && close(resolvedGolden.exposureEv, 0.62) &&
          close(resolvedGolden.contrast, 1.08) && close(resolvedGolden.saturation, 1.14) &&
          close(resolvedGolden.temperature, 0.26));

    // Clamps at every bound.
    CinematicLookSettings extreme;
    extreme.exposureEv = 10.0;
    extreme.contrast = 10.0;
    extreme.saturation = -1.0;
    extreme.temperature = -10.0;
    extreme.focusDistanceMeters = 1000.0;
    extreme.fStop = 0.5;
    const auto resolvedExtreme = resolveCinematicLook(extreme);
    check(close(resolvedExtreme.exposureEv, 2.5) && close(resolvedExtreme.contrast, 2.0) &&
          close(resolvedExtreme.saturation, 0.0) && close(resolvedExtreme.temperature, -1.0) &&
          close(resolvedExtreme.focusDistanceMeters, 120.0) && close(resolvedExtreme.fStop, 1.4) &&
          close(resolvedExtreme.cocScale, 2.0));
    CinematicLookSettings extremeLow;
    extremeLow.exposureEv = -10.0;
    extremeLow.contrast = 0.0;
    extremeLow.saturation = 10.0;
    extremeLow.temperature = 10.0;
    extremeLow.focusDistanceMeters = 0.0;
    extremeLow.fStop = 100.0;
    const auto resolvedExtremeLow = resolveCinematicLook(extremeLow);
    check(close(resolvedExtremeLow.exposureEv, -2.5) && close(resolvedExtremeLow.contrast, 0.4) &&
          close(resolvedExtremeLow.saturation, 2.0) && close(resolvedExtremeLow.temperature, 1.0) &&
          close(resolvedExtremeLow.focusDistanceMeters, 0.5) && close(resolvedExtremeLow.fStop, 16.0) &&
          close(resolvedExtremeLow.cocScale, 0.18));

    // Active rule: each trigger alone, and the 0.02 deadband.
    CinematicLookSettings dofOnly;
    dofOnly.depthOfFieldEnabled = true;
    check(resolveCinematicLook(dofOnly).active);
    CinematicLookSettings toneOnly;
    toneOnly.toneMapper = ToneMapperCurve::Aces;
    check(resolveCinematicLook(toneOnly).active);
    CinematicLookSettings insideDeadband;
    // Just inside the band (exactly 0.02 is not representable in
    // binary floating point, so the boundary itself is not asserted).
    insideDeadband.exposureEv = 0.019;
    insideDeadband.contrast = 1.019;
    insideDeadband.saturation = 0.981;
    insideDeadband.temperature = -0.019;
    check(!resolveCinematicLook(insideDeadband).active);
    CinematicLookSettings outsideDeadband;
    outsideDeadband.temperature = 0.021;
    check(resolveCinematicLook(outsideDeadband).active);
    // Backdrop / isolate alone do not activate (per contract).
    CinematicLookSettings backdropOnly;
    backdropOnly.backdrop = StudioBackdropMode::ChromaGreen;
    backdropOnly.isolateSelfOnly = true;
    const auto resolvedBackdrop = resolveCinematicLook(backdropOnly);
    check(!resolvedBackdrop.active && resolvedBackdrop.backdropValues.replacesWorld &&
          resolvedBackdrop.isolateSelfOnly);

    return failures;
}

}  // namespace linkpoint::cinematic
