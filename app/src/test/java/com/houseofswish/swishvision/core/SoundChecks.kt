package com.houseofswish.swishvision.core

import java.io.File
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/** Checks for the sound stream: every recorded clip loads, parts play in order, a new shot cuts in, never pure silence. */
object SoundChecks {
    private fun tone(ms: Int, level: Int) = ShortArray(SoundMixer.samples(ms)) { level.toShort() }

    private fun wavBytes(pcm: ShortArray, rate: Int, dataSize: Int = pcm.size * 2): ByteArray {
        val b = java.nio.ByteBuffer.allocate(44 + pcm.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + pcm.size * 2).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(dataSize)
        pcm.forEach { b.putShort(it) }
        return b.array()
    }

    private fun rms(x: ShortArray): Double = sqrt(x.sumOf { it.toDouble() * it } / x.size)

    fun runAll(raw: File = File("src/main/res/raw")): List<String> {
        val f = ArrayList<String>()
        fun check(ok: Boolean, what: String) { if (!ok) f += "sound: $what" }

        // Every sound the script can ask for exists, loads and is loud enough.
        val need = AnnouncerScript.CALLS + AnnouncerScript.THREES + AnnouncerScript.HOT + AnnouncerScript.BONUS + listOf(
            AnnouncerScript.HEATING_UP, AnnouncerScript.ON_FIRE, AnnouncerScript.YOU_GOT_THIS, AnnouncerScript.START,
            AnnouncerScript.SIX_SEVEN, "swish", "buzzer")
        for (n in need) {
            val pcm = File(raw, "$n.wav").takeIf { it.exists() }?.let { SoundMixer.wav(it.readBytes()) }
            check(pcm != null && pcm.size > SoundMixer.samples(300) && rms(pcm) > 3000, "$n is missing, unreadable or too quiet")
        }

        fun play(m: SoundMixer, ms: Int): ShortArray {
            val all = ArrayList<Short>()
            val block = ShortArray(SoundMixer.samples(20))
            repeat(ms / 20) { m.render(block); block.forEach { all += it } }
            return all.toShortArray()
        }
        fun at(x: ShortArray, ms: Int) = x[SoundMixer.samples(ms)].toInt()

        // Swish now, count at 420 ms, call 60 ms after the count.
        run {
            val m = SoundMixer()
            m.shot(tone(200, 1000), listOf(tone(300, 5000), tone(400, 9000)), 420)
            val x = play(m, 1400)
            check(abs(at(x, 100) - 1000) < 5 && abs(at(x, 300)) < 5, "swish should play first, then a pause")
            check(abs(at(x, 500) - 5000) < 5 && abs(at(x, 750)) < 5, "the count should follow the swish")
            check(abs(at(x, 900) - 9000) < 5 && abs(at(x, 1250)) < 5, "the call should follow the count")
            check(!m.isBusy(), "nothing should be left over")
        }
        // A new shot replaces the old one, including what was still waiting.
        run {
            val m = SoundMixer()
            m.shot(null, listOf(tone(500, 5000), tone(500, 9000)), 0)
            play(m, 100)
            m.shot(tone(100, 1000), listOf(tone(200, 3000)), 200)
            val x = play(m, 1200)
            check(abs(at(x, 50) - 1000) < 5 && abs(at(x, 300) - 3000) < 5, "the new shot should play")
            check(x.drop(SoundMixer.samples(10)).none { it > 3100 }, "the old shot should be cut off")
        }
        // Idle: never long runs of exact zero (speakers would sleep), and far below hearing.
        run {
            val x = play(SoundMixer(), 1000)
            check(x.all { abs(it.toInt()) <= 1 } && x.count { it.toInt() != 0 } > x.size / 2, "idle stream should be faint noise")
        }
        // Loud sounds on top of each other must not wrap around.
        run {
            val m = SoundMixer()
            m.shot(tone(200, 30000), listOf(tone(200, 30000)), 0)
            check(play(m, 100).all { it > 0 }, "overlap wrapped around")
        }
        // Phone voice: 24 kHz with silence around it, quiet -> 44.1 kHz, trimmed, as loud as the recordings.
        run {
            val sr = 24_000
            val quiet = ShortArray(sr * 2) { if (it in sr / 2 until sr) (2500 * sin(it * 0.06)).toInt().toShort() else 0 }
            for (size in listOf(quiet.size * 2, 0, -1)) {
                val v = SoundMixer.wav(wavBytes(quiet, sr, size))?.let { SoundMixer.voice(it) }
                check(v != null && v.size in SoundMixer.samples(480)..SoundMixer.samples(560), "voice line not trimmed (size field $size): ${v?.size}")
                check(v != null && rms(v) in 7500.0..12000.0, "voice line not brought up to level: ${v?.let(::rms)}")
            }
            check(SoundMixer.voice(ShortArray(1000)) == null, "an empty voice line should be refused")
            check(SoundMixer.wav(ByteArray(10)) == null && SoundMixer.wav(ByteArray(100)) == null, "junk accepted as a sound")
        }
        return f
    }
}
