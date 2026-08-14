#!/usr/bin/env bash
# Compile main + test sources and run the zero-dependency test runner.
source "$(dirname "$0")/env.sh"

cd "$SDK_DIR"
fetch_libs
mkdir -p build
kotlinc -cp "$(classpath)" src/main/kotlin src/test/kotlin -d build/tests.jar
java -cp "build/tests.jar:$(classpath):$(dirname "$(command -v kotlinc)")/../lib/kotlin-stdlib.jar" \
  ai.kohala.mobile.TestMainKt
