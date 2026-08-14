# Shared toolchain setup for the Kohala Kotlin SDK build/test scripts.
#
# The Replit workspace has no java/kotlinc on PATH, but the Nix store
# carries both. Probe for working installs rather than hardcoding a single
# store hash (hashes change across base-image updates).

set -euo pipefail

find_tool_dir() {
  local pattern="$1" probe="$2"
  for dir in /nix/store/*-"$pattern"*/bin; do
    if [ -x "$dir/$probe" ]; then
      echo "$dir"
      return 0
    fi
  done
  return 1
}

if ! command -v java >/dev/null 2>&1; then
  JDK_BIN=$(find_tool_dir "openjdk" "java") || JDK_BIN=$(find_tool_dir "zulu" "java") || {
    echo "No JDK found in /nix/store; install one (e.g. openjdk) first." >&2
    exit 1
  }
  export JAVA_HOME="${JDK_BIN%/bin}"
  export PATH="$JDK_BIN:$PATH"
fi

if ! command -v kotlinc >/dev/null 2>&1; then
  KOTLIN_BIN=$(find_tool_dir "kotlin-2" "kotlinc") || {
    echo "No Kotlin compiler found in /nix/store; install kotlin first." >&2
    exit 1
  }
  export PATH="$KOTLIN_BIN:$PATH"
fi

SDK_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
LIBS_DIR="$SDK_DIR/libs"

COROUTINES_VER=1.8.1
SERIALIZATION_VER=1.6.3
JARS=(
  "org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/$COROUTINES_VER/kotlinx-coroutines-core-jvm-$COROUTINES_VER.jar"
  "org/jetbrains/kotlinx/kotlinx-serialization-json-jvm/$SERIALIZATION_VER/kotlinx-serialization-json-jvm-$SERIALIZATION_VER.jar"
  "org/jetbrains/kotlinx/kotlinx-serialization-core-jvm/$SERIALIZATION_VER/kotlinx-serialization-core-jvm-$SERIALIZATION_VER.jar"
)

fetch_libs() {
  mkdir -p "$LIBS_DIR"
  for path in "${JARS[@]}"; do
    local_jar="$LIBS_DIR/$(basename "$path")"
    if [ ! -s "$local_jar" ]; then
      echo "Fetching $(basename "$path")…"
      curl -sf -o "$local_jar" "https://repo1.maven.org/maven2/$path"
    fi
  done
}

classpath() {
  local cp=""
  for path in "${JARS[@]}"; do
    cp="$cp:$LIBS_DIR/$(basename "$path")"
  done
  echo "${cp#:}"
}
