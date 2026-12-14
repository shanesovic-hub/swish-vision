#!/bin/bash
# Runs the simulator: java with the baseline core, the simulator and the Kotlin stdlib.
# JOPTS=-Dclean=true removes every false detection and the "hard" detector sessions.
export JAVA_TOOL_OPTIONS=
exec java -Xmx3g $JOPTS -cp /home/claude/research/sim/build/core.jar:/home/claude/research/sim/build/sim.jar:/home/claude/kt/kotlinc/lib/kotlin-stdlib.jar swishsim.Main "$@"
