package com.houseofswish.swishvision.core

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Mixes everything the app plays into one endless 44.1 kHz mono stream. Pure logic (no Android), so it can be tested.
 *
 * Two layers: an effect (swish or buzzer) and a voice line made of parts played one after another (the make
 * count, then the call). A new shot replaces whatever was playing, with a short fade so it doesn't click.
 * Between shots the stream is not pure zero but +-1 step of noise (inaudible): Bluetooth speakers fall asleep or
 * mute on pure silence, and then swallow the start of the next sound.
 */
class SoundMixer {
    private class Playing(val pcm: ShortArray, var wait: Int, var pos: Int = 0, var fade: Int = -1)

    private val playing = ArrayList<Playing>()
    private var noise = 12345

    /** Voice parts start [leadMs] from now, [gapMs] apart. Null [effect]: no swish/buzzer. */
    @Synchronized
    fun shot(effect: ShortArray?, voice: List<ShortArray>, leadMs: Int, gapMs: Int = 60) {
        stop()
        if (effect != null) playing += Playing(effect, 0)
        var at = samples(leadMs)
        for (v in voice) {
            playing += Playing(v, at)
            at += v.size + samples(gapMs)
        }
    }

    /** Fade out what is playing (5 ms) and drop what is waiting. */
    @Synchronized
    fun stop() {
        playing.removeAll { it.wait > 0 }
        for (p in playing) if (p.fade < 0) p.fade = FADE
    }

    @Synchronized
    fun isBusy(): Boolean = playing.isNotEmpty()

    /** Fill [out] with the next samples. */
    @Synchronized
    fun render(out: ShortArray) {
        for (i in out.indices) {
            var sum = 0
            for (p in playing) {
                if (p.wait > 0) { p.wait--; continue }
                if (p.pos >= p.pcm.size || p.fade == 0) continue
                var v = p.pcm[p.pos++].toInt()
                if (p.fade > 0) { v = v * p.fade / FADE; p.fade-- }
                sum += v
            }
            noise = noise * 1103515245 + 12345
            sum += (noise ushr 16) % 3 - 1
            out[i] = sum.coerceIn(-32767, 32767).toShort()
        }
        playing.removeAll { it.wait <= 0 && (it.pos >= it.pcm.size || it.fade == 0) }
    }

    companion object {
        const val RATE = 44_100
        private const val FADE = 220
        fun samples(ms: Int) = ms * RATE / 1000

        /** 16-bit PCM WAV (any rate, mono or stereo) to 44.1 kHz mono. Null if it isn't one. */
        fun wav(b: ByteArray): ShortArray? {
            fun u16(i: Int) = (b[i].toInt() and 255) or ((b[i + 1].toInt() and 255) shl 8)
            fun i32(i: Int) = u16(i) or (u16(i + 2) shl 16)
            fun tag(i: Int) = String(b, i, 4, Charsets.US_ASCII)
            if (b.size < 44 || tag(0) != "RIFF" || tag(8) != "WAVE") return null
            var at = 12
            var channels = 0
            var rate = 0
            while (at + 8 <= b.size) {
                val name = tag(at)
                val size = i32(at + 4)
                val body = at + 8
                if (name == "fmt " && body + 16 <= b.size) {
                    channels = u16(body + 2)
                    rate = i32(body + 4)
                    if (u16(body + 14) != 16) return null
                } else if (name == "data") {
                    if (channels !in 1..2 || rate !in 8000..96_000) return null
                    // Phone voices sometimes leave the size unset: then take everything that's there.
                    val len = if (size <= 0) b.size - body else min(size, b.size - body)
                    val n = len / (2 * channels)
                    val mono = ShortArray(n) { i ->
                        var s = 0
                        for (c in 0 until channels) s += u16(body + 2 * (i * channels + c)).toShort()
                        (s / channels).toShort()
                    }
                    return resample(mono, rate)
                }
                if (size < 0) return null
                at = body + size + (size and 1)
            }
            return null
        }

        private fun resample(x: ShortArray, rate: Int): ShortArray {
            if (rate == RATE || x.isEmpty()) return x
            return ShortArray((x.size.toLong() * RATE / rate).toInt()) { i ->
                val p = i.toDouble() * rate / RATE
                val a = p.toInt().coerceAtMost(x.size - 1)
                val z = (a + 1).coerceAtMost(x.size - 1)
                (x[a] + (x[z] - x[a]) * (p - a)).toInt().toShort()
            }
        }

        /** Phone voice: cut the silence at both ends and bring it up to the level of the recorded calls. */
        fun voice(x: ShortArray): ShortArray? {
            val first = x.indexOfFirst { abs(it.toInt()) > 300 }
            if (first < 0) return null
            val last = x.indexOfLast { abs(it.toInt()) > 300 }
            val y = x.copyOfRange((first - samples(10)).coerceAtLeast(0), (last + samples(30)).coerceAtMost(x.size))
            var sum = 0.0
            for (v in y) sum += v.toDouble() * v
            val gain = (LEVEL / sqrt(sum / y.size)).coerceIn(0.5, 8.0)
            return ShortArray(y.size) { (32_000 * tanh(y[it] * gain / 32_000)).toInt().toShort() }
        }

        private const val LEVEL = 10_500.0 // a bit over the recordings' average, as the limiter takes some off
    }
}
