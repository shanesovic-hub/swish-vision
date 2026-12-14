#!/bin/bash
export JAVA_TOOL_OPTIONS=
exec java -Xmx1500m -cp /home/claude/research/traj/build/base.jar:/home/claude/research/traj/build/traj.jar:/home/claude/kt/kotlinc/lib/kotlin-stdlib.jar "$@"
