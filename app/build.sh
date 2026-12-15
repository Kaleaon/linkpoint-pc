#!/usr/bin/env bash
# Build the Milestone-1 bridge app (app/) against the linkpoint-base core
# (base-seed commonMain + jvmMain) with standalone kotlinc — the same
# two-source-set shape Gradle KMP uses, via -Xmulti-platform +
# -Xcommon-sources. Then run the non-network selftest.
#
# Environment overrides (defaults match the build sandbox layout):
#   BASE_SEED   linkpoint-base checkout   (default: ../../linkpoint-repos-work/base-seed sibling)
#   KOTLINC     kotlinc binary
#   JAVA_HOME   JDK 21 home
#   DEPS_DIR    folder holding the three dependency jars (downloaded if absent)
set -euo pipefail

APP_DIR="$(cd "$(dirname "$0")" && pwd)"
REPOS_WORK="$(cd "$APP_DIR/../../.." && pwd)"   # linkpoint-repos-work/
BASE_SEED="${BASE_SEED:-$REPOS_WORK/base-seed}"
KOTLINC="${KOTLINC:-$HOME/workspace/tools/kotlin/v2.4.21/kotlinc/bin/kotlinc}"
export JAVA_HOME="${JAVA_HOME:-$HOME/workspace/tools/jdk21/jdk-21.0.13.1+2}"
export PATH="$JAVA_HOME/bin:$PATH"
# The compiler heap. kotlinc's launcher default is far too small for the
# base core + this app in one invocation: the compiler dies with
# java.lang.OutOfMemoryError during body resolution (and the runner then
# reports only exit code 137). build-windows.ps1 has always passed
# -Xmx3g to the compiler directly; the shell build relied on whoever
# called it to export JAVA_OPTS, which the sandbox did and CI did not.
# Pin the same 3g here so both paths compile the same way.
export JAVA_OPTS="${JAVA_OPTS:--Xmx3g}"
DEPS_DIR="${DEPS_DIR:-$APP_DIR/.deps}"
OUT_DIR="$APP_DIR/build"
PLUGIN="$(dirname "$(dirname "$KOTLINC")")/lib/kotlinx-serialization-compiler-plugin.jar"

mkdir -p "$DEPS_DIR" "$OUT_DIR"
# Dependency jars: the exact versions linkpoint-base declares.
fetch() { # name maven-path
  local file="$DEPS_DIR/$1"
  if [ ! -f "$file" ]; then
    curl -fsSL -o "$file" "https://repo1.maven.org/maven2/$2"
  fi
}
fetch kotlinx-coroutines-core-jvm-1.10.2.jar \
  org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/1.10.2/kotlinx-coroutines-core-jvm-1.10.2.jar
fetch kotlinx-serialization-core-jvm-1.8.1.jar \
  org/jetbrains/kotlinx/kotlinx-serialization-core-jvm/1.8.1/kotlinx-serialization-core-jvm-1.8.1.jar
fetch kotlinx-serialization-json-jvm-1.8.1.jar \
  org/jetbrains/kotlinx/kotlinx-serialization-json-jvm/1.8.1/kotlinx-serialization-json-jvm-1.8.1.jar
# Base deps added after M5.2: atomicfu (seam #8 concurrency) and
# kotlinx-datetime (seam #7), the exact versions linkpoint-base declares.
fetch atomicfu-jvm-0.29.0.jar \
  org/jetbrains/kotlinx/atomicfu-jvm/0.29.0/atomicfu-jvm-0.29.0.jar
fetch kotlinx-datetime-jvm-0.8.0.jar \
  org/jetbrains/kotlinx/kotlinx-datetime-jvm/0.8.0/kotlinx-datetime-jvm-0.8.0.jar
# LWJGL 3 for the Milestone-3 OpenGL view (core + OpenGL + the AWT canvas
# bridge), with the Windows natives the packaged app ships.
fetch lwjgl-3.3.6.jar org/lwjgl/lwjgl/3.3.6/lwjgl-3.3.6.jar
fetch lwjgl-3.3.6-natives-windows.jar org/lwjgl/lwjgl/3.3.6/lwjgl-3.3.6-natives-windows.jar
fetch lwjgl-opengl-3.3.6.jar org/lwjgl/lwjgl-opengl/3.3.6/lwjgl-opengl-3.3.6.jar
fetch lwjgl-opengl-3.3.6-natives-windows.jar org/lwjgl/lwjgl-opengl/3.3.6/lwjgl-opengl-3.3.6-natives-windows.jar
# lwjgl-jawt: a compile dependency of lwjgl3-awt (its canvas classes link
# org.lwjgl.system.jawt.JAWT during class initialisation). It ships no
# natives artifact — the bindings resolve the JDK's own jawt library
# (jawt.dll in the bundled JRE's bin) at runtime. Missing from the M5.1
# package, where its absence killed the 3D view on a real PC (M5.2 fix).
fetch lwjgl-jawt-3.3.6.jar org/lwjgl/lwjgl-jawt/3.3.6/lwjgl-jawt-3.3.6.jar
fetch lwjgl3-awt-0.2.1.jar org/lwjglx/lwjgl3-awt/0.2.1/lwjgl3-awt-0.2.1.jar
# JOrbis (pure-Java Vorbis decoder) for the Milestone-4 sound playback.
fetch jorbis-0.0.17.4.jar com/googlecode/soundlibs/jorbis/0.0.17.4/jorbis-0.0.17.4.jar
# webrtc-java (Milestone 5): the voice media engine — API jar plus the
# Windows x86_64 natives jar (the native DLL rides inside it and is
# extracted by the library's own loader at first use).
fetch webrtc-java-1.0.2.jar dev/onvoid/webrtc/webrtc-java/1.0.2/webrtc-java-1.0.2.jar
fetch webrtc-java-1.0.2-windows-x86_64.jar dev/onvoid/webrtc/webrtc-java/1.0.2/webrtc-java-1.0.2-windows-x86_64.jar
# JNA (Windows DPAPI credential store for remembered login passwords).
fetch jna-5.15.0.jar net/java/dev/jna/jna/5.15.0/jna-5.15.0.jar
fetch jna-platform-5.15.0.jar net/java/dev/jna/jna-platform/5.15.0/jna-platform-5.15.0.jar

CP="$DEPS_DIR/kotlinx-coroutines-core-jvm-1.10.2.jar:$DEPS_DIR/kotlinx-serialization-core-jvm-1.8.1.jar:$DEPS_DIR/kotlinx-serialization-json-jvm-1.8.1.jar:$DEPS_DIR/atomicfu-jvm-0.29.0.jar:$DEPS_DIR/kotlinx-datetime-jvm-0.8.0.jar:$DEPS_DIR/lwjgl-3.3.6.jar:$DEPS_DIR/lwjgl-opengl-3.3.6.jar:$DEPS_DIR/lwjgl-jawt-3.3.6.jar:$DEPS_DIR/lwjgl3-awt-0.2.1.jar:$DEPS_DIR/jorbis-0.0.17.4.jar:$DEPS_DIR/webrtc-java-1.0.2.jar:$DEPS_DIR/webrtc-java-1.0.2-windows-x86_64.jar:$DEPS_DIR/jna-5.15.0.jar:$DEPS_DIR/jna-platform-5.15.0.jar"

# The base gained a javaMain intermediate source set after M5.2 (the
# JVM/Android-shared actuals: UrlConnectionHttp, JvmUdpSocket, the
# classpath resource loader). It compiles on the platform side, like
# jvmMain; only commonMain is listed in -Xcommon-sources.
find "$BASE_SEED/src/commonMain/kotlin" "$BASE_SEED/src/javaMain/kotlin" "$BASE_SEED/src/jvmMain/kotlin" "$APP_DIR/src/main/kotlin" \
  -name "*.kt" > "$OUT_DIR/sources.txt"
COMMON="$(find "$BASE_SEED/src/commonMain/kotlin" -name "*.kt" | paste -sd, -)"

"$KOTLINC" @"$OUT_DIR/sources.txt" \
  -cp "$CP" \
  -Xplugin="$PLUGIN" \
  -Xmulti-platform "-Xcommon-sources=$COMMON" \
  -include-runtime \
  -d "$OUT_DIR/linkpoint-pc.jar"

printf 'Main-Class: app.linkpoint.pc.MainKt\n' > "$OUT_DIR/manifest.mf"
jar ufm "$OUT_DIR/linkpoint-pc.jar" "$OUT_DIR/manifest.mf"

# Bundled resources (6.0.3): the base's commonMain resources — above all
# the Windlight preset XMLs the 3D view's fallback sky loads by classpath
# name ("/windlight/A-12AM.xml" and its seven siblings) — must ride
# inside the jar. Before 6.0.3 they were never copied, so on every PC
# install the lookup returned null, SceneRenderer.frame() threw
# "missing windlight preset A-12AM" before glClear on every frame, and
# the 3D view stayed unpainted gray forever. The Android AAR build has
# always wired these in; the PC jar build simply never did.
jar uf "$OUT_DIR/linkpoint-pc.jar" -C "$BASE_SEED/src/commonMain/resources" .

echo "Built $OUT_DIR/linkpoint-pc.jar"
# CI (GitHub Actions, windows-latest) sets SKIP_SELFTEST=1: the Windows
# JVM wants ';' classpath separators, so the workflow runs the selftest
# itself with a Windows classpath right after this script.
if [ "${SKIP_SELFTEST:-0}" = "1" ]; then
  echo "Skipping selftest here (SKIP_SELFTEST=1) — the caller runs it."
else
  echo "Running selftest (no network)…"
  java -cp "$OUT_DIR/linkpoint-pc.jar:$CP" app.linkpoint.pc.MainKt --selftest
fi
