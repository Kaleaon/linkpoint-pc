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
#   DEPS_DIR    folder holding dependency jars from app/deps.sha256 (downloaded if absent; native jars live in DEPS_DIR/<arch>)
#   TARGET_ARCH target Windows architecture: x64 (default) or arm64 (can also pass --arch <arch> or <arch>)
set -euo pipefail

# Optional CLI flags: --arch <x64|arm64>, --benchmark [--benchmark-out <path>]
TARGET_ARCH="${TARGET_ARCH:-x64}"
RUN_BENCHMARK="${RUN_BENCHMARK:-0}"
BENCHMARK_OUT="${BENCHMARK_OUT:-}"
while [ "$#" -gt 0 ]; do
  case "$1" in
    --arch)
      if [ "$#" -lt 2 ]; then
        echo "ERROR: --arch requires a value (x64 or arm64)" >&2
        exit 1
      fi
      TARGET_ARCH="$2"
      shift 2
      ;;
    --arch=*)
      TARGET_ARCH="${1#--arch=}"
      shift
      ;;
    x64|arm64)
      TARGET_ARCH="$1"
      shift
      ;;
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

case "$TARGET_ARCH" in
  x64|arm64) ;;
  *)
    echo "ERROR: unsupported target architecture '$TARGET_ARCH' (expected x64 or arm64)" >&2
    exit 1
    ;;
esac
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
ARCH_DEPS_DIR="$DEPS_DIR/$TARGET_ARCH"
OUT_DIR="$APP_DIR/build"
PLUGIN="$(dirname "$(dirname "$KOTLINC")")/lib/kotlinx-serialization-compiler-plugin.jar"

mkdir -p "$DEPS_DIR" "$ARCH_DEPS_DIR" "$OUT_DIR"
# Dependency jars: verified against app/deps.sha256 (both fresh downloads and
# pre-existing cached files in DEPS_DIR and DEPS_DIR/<arch>).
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
native_jar_arch() { # filename -> common | x64 | arm64
  case "$1" in
    *-natives-windows-arm64.jar|*-windows-aarch64.jar) echo "arm64" ;;
    *-natives-windows.jar|*-windows-x86_64.jar) echo "x64" ;;
    *) echo "common" ;;
  esac
}
fetch_and_verify() { # expected-sha256 name maven-path dest-dir
  local expected="$1"
  local name="$2"
  local maven_path="$3"
  local dest_dir="$4"
  local file="$dest_dir/$name"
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
CP=""
while IFS= read -r raw_line || [ -n "$raw_line" ]; do
  line="${raw_line%$'\r'}"
  # Skip blank/whitespace-only lines and comments.
  line="${line#"${line%%[![:space:]]*}"}"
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
      jar_arch="$(native_jar_arch "$name")"
      if [ "$jar_arch" = "common" ]; then
        fetch_and_verify "$expected_sha" "$name" "$source" "$DEPS_DIR"
        CP="${CP:+$CP:}$DEPS_DIR/$name"
        jar_count=$((jar_count + 1))
      elif [ "$jar_arch" = "$TARGET_ARCH" ]; then
        fetch_and_verify "$expected_sha" "$name" "$source" "$ARCH_DEPS_DIR"
        CP="${CP:+$CP:}$ARCH_DEPS_DIR/$name"
        jar_count=$((jar_count + 1))
      fi
      ;;
  esac
done < "$MANIFEST"

if [ "$jar_count" -eq 0 ]; then
  echo "ERROR: no JAR entries found in $MANIFEST" >&2
  exit 1
fi

# The base gained a javaMain intermediate source set after M5.2 (the
# JVM/Android-shared actuals: UrlConnectionHttp, JvmUdpSocket, the
# classpath resource loader). It compiles on the platform side, like
# jvmMain; only commonMain is listed in -Xcommon-sources.
find "$BASE_SEED/src/commonMain/kotlin" "$BASE_SEED/src/javaMain/kotlin" "$BASE_SEED/src/jvmMain/kotlin" "$APP_DIR/src/main/kotlin" \
  -name "*.kt" > "$OUT_DIR/sources.txt"
COMMON="$(find "$BASE_SEED/src/commonMain/kotlin" -name "*.kt" | paste -sd, -)"

KOTLINC_LOG="$OUT_DIR/kotlinc.log"
set +e
"$KOTLINC" @"$OUT_DIR/sources.txt" \
  -cp "$CP" \
  -Xplugin="$PLUGIN" \
  -Xmulti-platform "-Xcommon-sources=$COMMON" \
  -include-runtime \
  -d "$OUT_DIR/linkpoint-pc.jar" 2>&1 | tee "$KOTLINC_LOG"
KOTLINC_STATUS="${PIPESTATUS[0]}"
set -e
if [ "$KOTLINC_STATUS" -ne 0 ]; then
  exit "$KOTLINC_STATUS"
fi

# Scoped -Werror gate: fail the build on any Kotlin compiler warning originating
# in app/src/main/kotlin/ while allowing upstream linkpoint-base warnings to be
# reported separately without silencing app warnings.
APP_WARNINGS="$(grep -E '(^|/)app/src/main/kotlin/.*: warning:' "$KOTLINC_LOG" || true)"
if [ -n "$APP_WARNINGS" ]; then
  echo "ERROR: Kotlin compiler warnings in app/src/main/kotlin/ are treated as errors:" >&2
  printf '%s\n' "$APP_WARNINGS" >&2
  exit 1
fi
BASE_WARNING_COUNT="$(grep -cE ': warning:' "$KOTLINC_LOG" || true)"
if [ "$BASE_WARNING_COUNT" -gt 0 ]; then
  echo "Note: $BASE_WARNING_COUNT upstream Kotlin compiler warning(s) from linkpoint-base (0 in app/src/main/kotlin/)."
fi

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
