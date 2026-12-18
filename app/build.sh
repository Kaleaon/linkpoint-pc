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

# Optional CLI flags: --benchmark [--benchmark-out <path>]
RUN_BENCHMARK="${RUN_BENCHMARK:-0}"
BENCHMARK_OUT="${BENCHMARK_OUT:-}"
while [ $# -gt 0 ]; do
  case "$1" in
    --benchmark)
      RUN_BENCHMARK=1
      shift
      ;;
    --benchmark-out)
      BENCHMARK_OUT="${2:?--benchmark-out requires a path}"
      RUN_BENCHMARK=1
      shift 2
      ;;
    --benchmark-out=*)
      BENCHMARK_OUT="${1#--benchmark-out=}"
      RUN_BENCHMARK=1
      shift
      ;;
    *)
      echo "ERROR: unknown build.sh argument: $1" >&2
      exit 2
      ;;
  esac
done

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
# Dependency jars: verified against app/deps.sha256 (both fresh downloads and
# pre-existing cached files in DEPS_DIR).
MANIFEST="$APP_DIR/deps.sha256"
if [ ! -f "$MANIFEST" ]; then
  echo "ERROR: checksum manifest not found: $MANIFEST" >&2
  exit 1
fi

sha256_file() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | awk '{print tolower($1)}'
  elif command -v shasum >/dev/null 2>&1; then
    shasum -a 256 "$1" | awk '{print tolower($1)}'
  else
    echo "ERROR: neither sha256sum nor shasum found on PATH" >&2
    exit 1
  fi
}
fetch_and_verify() { # expected-sha256 name maven-path
  local expected="$1"
  local name="$2"
  local maven_path="$3"
  local file="$DEPS_DIR/$name"
  if [ ! -f "$file" ]; then
    curl -fsSL -o "$file" "https://repo1.maven.org/maven2/$maven_path"
  fi
  local actual
  actual="$(sha256_file "$file")"
  if [ "$actual" != "$expected" ]; then
    rm -f "$file"
    echo "ERROR: SHA-256 mismatch for $name: expected $expected, got $actual" >&2
    exit 1
  fi
}

jar_count=0
while IFS= read -r raw_line || [ -n "$raw_line" ]; do
  line="${raw_line%$'\r'}"
  # Skip blank lines and comments.
  case "$line" in
    ""|\#*) continue ;;
  esac
  read -r expected_sha name source extra <<< "$line"
  if [ -z "${expected_sha:-}" ] || [ -z "${name:-}" ] || [ -z "${source:-}" ] || [ -n "${extra:-}" ]; then
    echo "ERROR: malformed line in $MANIFEST: $line" >&2
    exit 1
  fi
  expected_sha="$(printf '%s' "$expected_sha" | tr '[:upper:]' '[:lower:]')"
  if [[ ! "$expected_sha" =~ ^[0-9a-f]{64}$ ]]; then
    echo "ERROR: invalid SHA-256 digest for $name in $MANIFEST: $expected_sha" >&2
    exit 1
  fi
  case "$name" in
    *.jar)
      fetch_and_verify "$expected_sha" "$name" "$source"
      jar_count=$((jar_count + 1))
      ;;
  esac
done < "$MANIFEST"

if [ "$jar_count" -eq 0 ]; then
  echo "ERROR: no JAR entries found in $MANIFEST" >&2
  exit 1
fi

CP="$DEPS_DIR/kotlinx-coroutines-core-jvm-1.10.2.jar:$DEPS_DIR/kotlinx-serialization-core-jvm-1.8.1.jar:$DEPS_DIR/kotlinx-serialization-json-jvm-1.8.1.jar:$DEPS_DIR/atomicfu-jvm-0.29.0.jar:$DEPS_DIR/kotlinx-datetime-jvm-0.8.0.jar:$DEPS_DIR/lwjgl-3.3.6.jar:$DEPS_DIR/lwjgl-3.3.6-natives-linux.jar:$DEPS_DIR/lwjgl-opengl-3.3.6.jar:$DEPS_DIR/lwjgl-openal-3.3.6.jar:$DEPS_DIR/lwjgl-openal-3.3.6-natives-linux.jar:$DEPS_DIR/lwjgl-stb-3.3.6.jar:$DEPS_DIR/lwjgl-stb-3.3.6-natives-linux.jar:$DEPS_DIR/lwjgl-jawt-3.3.6.jar:$DEPS_DIR/lwjgl3-awt-0.2.1.jar:$DEPS_DIR/jorbis-0.0.17.4.jar:$DEPS_DIR/jlayer-1.0.1.jar:$DEPS_DIR/webrtc-java-1.0.2.jar:$DEPS_DIR/webrtc-java-1.0.2-windows-x86_64.jar:$DEPS_DIR/jna-5.15.0.jar:$DEPS_DIR/jna-platform-5.15.0.jar"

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

if [ "$RUN_BENCHMARK" = "1" ]; then
  BENCH_TARGET="${BENCHMARK_OUT:-$OUT_DIR/jvm-benchmark.json}"
  echo "Running headless JVM benchmark (output: $BENCH_TARGET)…"
  java -cp "$OUT_DIR/linkpoint-pc.jar:$CP" app.linkpoint.pc.MainKt --benchmark --json-out "$BENCH_TARGET"
fi
