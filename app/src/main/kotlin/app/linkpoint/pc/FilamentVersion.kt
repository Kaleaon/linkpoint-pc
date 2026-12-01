package app.linkpoint.pc

/**
 * Filament version pin for the Windows shell (mirror cycle 36).
 *
 * Android LANDED the Filament 1.53.4 → 1.81.0 upgrade on main
 * (2199047a + 3a8a7df7 + 75933f79, Dec 1 11:50–11:54 CST; toolchain
 * follow-ons 9e62f13c → ae773152, 12:44–13:44 CST — `gradle/
 * libs.versions.toml` at ae773152 reads `filament = "1.81.0"`,
 * `kotlin = "2.4.0"`, `agp = "9.5.3"`; `gradle-wrapper.properties`
 * reads Gradle 9.9.3; `app/build.gradle.kts` reads `compileSdk = 37`,
 * `minSdk = 26`, `targetSdk = 35`, `jvmTarget` JVM_17 via
 * `compilerOptions`). This file records that pin as the Windows
 * renderer's target version, plus the rules the future WinUI 3
 * Filament backend inherits from the Android landing. There is no
 * Filament code on Windows to bump — the bridge is a forward-GL JVM
 * renderer (LWJGL) and the WinUI 3 Filament shell does not exist as
 * code yet (`winui/` holds only a README, strings, and a .resw
 * generator) — so this record is a pin + audit, not a migration.
 *
 * MATERIAL-VERSION RULE (from the Android landing, verified from the
 * 1.81.0 matc output): all 13 `.mat` sources recompiled with matc
 * 1.81.0, ZERO source changes; `matinfo` reports material Version 81.
 * Compiled `.filamat` binaries are NOT interchangeable between the
 * 1.53.4 and 1.81.0 runtimes ("matc and runtime versions must match").
 * The Windows backend, when it lands, compiles its material sources
 * with matc 1.81.0 from day one; it must never ship a 1.53.4-compiled
 * `.filamat` to a 1.81.0 runtime, or vice versa. The `.mat` sources
 * themselves are unchanged and still shared in content with
 * React-Linkpoint (which bumped separately, 0bb92e0b3).
 *
 * CORRECTED API-BREAK LIST (the upgrade scope report's "0 confirmed
 * mandatory migrations" was WRONG on both counts — both breaks
 * surfaced only by compiling against the real 1.81 AAR):
 * 1. `Scene.removeEntity(int)` was renamed to `Scene.remove(int)` in
 *    the APIGEN bindings (Android commit 3a8a7df7, 9 call sites in 4
 *    files: EnvironmentRenderer ×3, WorldRenderer ×3, Terrain ×2,
 *    Particles ×1). Windows equivalent: NONE — the bridge makes no
 *    Filament calls at all (verified: zero `com.google.android.
 *    filament` imports in `app/src` at remote head 7f849ea7d), so
 *    there is nothing to rename here. The future C++ backend uses
 *    `Scene::remove` (the native name was never `removeEntity` in
 *    the C++ API — the rename is a Java-bindings artefact).
 * 2. The cubemap `FaceOffsets` `setImage` overload does NOT exist in
 *    1.81's APIGEN-generated Java bindings (the scope report assumed
 *    it did). Joe's crash fix moved the Android reflection cubemap to
 *    that overload on 1.53.4; commit 75933f79 returns it to per-face
 *    uploads (zoffset = face, depth 1). Windows equivalent: NONE —
 *    the bridge has no cubemap upload path at all (verified: zero
 *    `glTexImage3D` / `GL_TEXTURE_CUBE_MAP` references in `app/src`
 *    at remote head). The future backend uploads cubemap faces
 *    per-face; it must never assume a face-offsets overload exists.
 *
 * THE 3 VERIFY-AT-COMPILE ITEMS, as they apply to Windows:
 * 1. `setImage` overloads under APIGEN — N/A on the bridge (no
 *    Filament, no JNI texture calls: zero `setImage` / `nSetImage`
 *    references in `app/src` at remote head). Applies to the future
 *    WinUI 3 backend as a compile-time check against the 1.81 C++
 *    headers: the 1.81 Java `Texture` exposes exactly three
 *    `setImage` overloads; the C++ side is unchanged in shape.
 * 2. `Engine.destroySwapChain()` now releases the `ANativeWindow`
 *    and waits for the driver thread — N/A on the bridge (no
 *    `SwapChain`, no `Engine`). Applies to the future backend as a
 *    teardown-latency watch: never call it from a thread that must
 *    not block on the driver thread.
 * 3. `Engine.create` — N/A on the bridge; the 1.81 overloads
 *    (`create()` / `create(Backend)` / `create(Object)`) are
 *    unchanged. The future backend creates its engine the same way
 *    Android does (`Engine.Backend` selection is a backend choice,
 *    not a version issue).
 *
 * JNI DOUBLE-SHIFT BUG — does NOT apply to Windows (re-verified
 * against the remote-head tree this cycle, not just the Dec 1
 * cross-repo audit): the bridge uploads textures through raw LWJGL
 * OpenGL, never through a JNI layer that computes buffer sizes.
 * `SceneRenderer.uploadTextureData` (`SceneRenderer.kt:1166-1176`
 * at db811ee) loops `data.levels.forEachIndexed` and calls
 * `GL11.glTexImage2D` with the level and the already-level-scaled
 * `data.levelWidth(level)` / `data.levelHeight(level)` passed
 * straight to GL — GL takes the explicit dimensions, so there is no
 * second shift and no size computation to get wrong. `uploadRawTexture`
 * uploads level 0 only. There is no 3D or cubemap upload anywhere in
 * the bridge. The Android-side bug (1.53.4 `nSetImage3D` halving an
 * already-scaled height) is gone upstream at 1.79/1.81 anyway — the
 * APIGEN JNI takes the buffer size from the NIO buffer — but the
 * Windows path never had the bug class in the first place.
 *
 * BRIDGE KOTLIN PIN — checked, NO bump: the bridge does not consume
 * Filament, so the Android Kotlin 2.1.21 → 2.4.0 plugin bump (forced
 * by Filament 1.81's POM dragging kotlin-stdlib 2.4.0) does not apply
 * here. The bridge compiles with standalone kotlinc 2.4.21
 * (`app/build.sh`, `KOTLINC=.../kotlin/v2.4.21/kotlinc/bin/kotlinc`)
 * against the base core; it has no Gradle Kotlin plugin and no
 * `libs.versions.toml`. Do not "align" the bridge to Android's
 * Kotlin 2.4.0 plugin version — the two version lines are unrelated.
 *
 * DESCRIPTIVE "1.53.4" REFERENCES — deliberately left alone: the
 * `1.53.4` mentions in `FilamentLights.kt` (KDoc pins to the
 * `LightManager` API the spec was captured against),
 * `SpotShadow.kt:45`, and `SceneRenderer.kt:1547` are provenance —
 * they record what a survey was captured against, not a live pin.
 * The Dec 1 all-versions sweep left them for exactly this reason.
 * A future cycle that re-captures those specs against 1.81.0 may
 * update them with fresh evidence; this cycle does not.
 *
 * EXCLUDED from this pin: the entity-vs-instance segfault fix
 * (Android 4a80bc16) — Android-JNI-only, no sibling needs it.
 * Owed on Android (not mirror work): Studio/Gradle full-app build,
 * device run, 1–2 weeks renderer parity re-verification.
 *
 * UNVERIFIED-ON-WINDOWS until Joe runs it — no MSVC/WinUI compile
 * exists in this sandbox; the WinUI 3 Filament backend is the
 * follow-up that consumes this pin.
 */
object FilamentVersion {
    /** Pinned Filament version — the Windows renderer's target (Android: `filament = "1.81.0"`). */
    const val FILAMENT_VERSION = "1.81.0"

    /** Previous pin, kept for the material-binary incompatibility rule. */
    const val FILAMENT_PREVIOUS_VERSION = "1.53.4"

    /** Material package version produced by matc 1.81.0 (`matinfo` Version 81). */
    const val MATERIAL_VERSION = 81

    /** `.mat` sources recompiled with matc 1.81.0 on Android (zero source changes). */
    const val MATERIAL_SOURCE_COUNT = 13

    /** Android Kotlin plugin version after the upgrade (toolchain fallout; bridge N/A — see KDoc). */
    const val ANDROID_KOTLIN_VERSION = "2.4.0"

    /** Android Gradle plugin version after the upgrade. */
    const val ANDROID_AGP_VERSION = "9.5.3"

    /** Android Gradle version after the upgrade. */
    const val ANDROID_GRADLE_VERSION = "9.9.3"

    /** Android compileSdk after the upgrade (the 1.81 AAR metadata demands 37+). */
    const val ANDROID_COMPILE_SDK = 37

    /** Android minSdk / targetSdk — unchanged by the upgrade. */
    const val ANDROID_MIN_SDK = 26

    /** Android targetSdk — unchanged by the upgrade. */
    const val ANDROID_TARGET_SDK = 35

    /** Bridge kotlinc version (`app/build.sh`) — standalone, unrelated to the Android plugin pin. */
    const val BRIDGE_KOTLIN_COMPILER = "2.4.21"

    /** `Scene.removeEntity` → `Scene.remove` in 1.81 APIGEN bindings (Android: 9 call sites). */
    const val SCENE_REMOVE_ENTITY_RENAMED = true

    /** The cubemap FaceOffsets `setImage` overload exists in 1.81's Java API — it does NOT. */
    const val FACE_OFFSETS_OVERLOAD_EXISTS_IN_181 = false

    /** The 1.53.4 JNI `nSetImage3D` double-shift bug class applies to the Windows upload path — it does NOT. */
    const val JNI_DOUBLE_SHIFT_APPLIES_TO_WINDOWS = false
}
