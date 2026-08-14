#!/usr/bin/env bash
# Compile the library sources into build/kohala-mobile.jar without Gradle
# (this workspace has no Gradle; consumers use the checked-in Gradle files).
source "$(dirname "$0")/env.sh"

cd "$SDK_DIR"
fetch_libs
mkdir -p build
kotlinc -cp "$(classpath)" src/main/kotlin -d build/kohala-mobile.jar
echo "Built build/kohala-mobile.jar"
