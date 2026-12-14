#!/bin/bash
# Compile the trajectory research code against the read-only baseline classes.
set -e
export JAVA_TOOL_OPTIONS=
cd /home/claude/research/traj
B=/home/claude/research/baseline/app/src
if [ ! -f build/base.jar ]; then
  /home/claude/kt/kotlinc/bin/kotlinc $B/main/java/com/houseofswish/swishvision/core/Geometry.kt $B/main/java/com/houseofswish/swishvision/core/ShotTracker.kt $B/test/java/com/houseofswish/swishvision/core/RealSessions.kt -d build/base.jar 2>&1 | grep -v "^Picked\|^warning" || true
fi
/home/claude/kt/kotlinc/bin/kotlinc -nowarn -cp build/base.jar src/*.kt -d build/traj.jar 2>&1 | grep -v "^Picked" || true
