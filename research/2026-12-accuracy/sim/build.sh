#!/bin/bash
# Builds build/core.jar (baseline core + its test helpers, read-only sources), build/sim.jar and build/reg.jar.
set -e
export JAVA_TOOL_OPTIONS=
cd /home/claude/research/sim
B=/home/claude/research/baseline/app
K=/home/claude/kt/kotlinc/bin/kotlinc
mkdir -p build
$K $B/src/main/java/com/houseofswish/swishvision/core/*.kt $B/src/test/java/com/houseofswish/swishvision/core/TrackerScenarios.kt $B/src/test/java/com/houseofswish/swishvision/core/RealSessions.kt -d build/core.jar
$K -cp build/core.jar src/*.kt -d build/sim.jar
$K -cp build/core.jar SimRegression.kt -d build/reg.jar
echo "regression checks: java -cp build/core.jar:build/reg.jar:/home/claude/kt/kotlinc/lib/kotlin-stdlib.jar com.houseofswish.swishvision.core.SimRegression"
