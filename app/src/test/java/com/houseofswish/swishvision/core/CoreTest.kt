package com.houseofswish.swishvision.core

import org.junit.Assert.assertTrue
import org.junit.Test

class CoreTest {
    @Test
    fun trackerScenarios() {
        val failures = TrackerScenarios.runAll()
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun realSessions() {
        val failures = RealSessions.runAll(verbose = true)
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun rimKeeper() {
        val failures = RimKeeperChecks.runAll(verbose = true)
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun possibleShotLogging() {
        val failures = AttemptWatcherChecks.runAll()
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun netReviewAndLowArcs() {
        val failures = NetReviewChecks.runAll()
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun sounds() {
        val failures = SoundChecks.runAll()
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun netShadow() {
        val failures = NetShadowChecks.runAll()
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun sessionDecoderAndRoi() {
        val failures = SessionAndDecoderChecks.runAll()
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}
