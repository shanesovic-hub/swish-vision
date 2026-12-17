package com.houseofswish.swishvision

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.houseofswish.swishvision.core.AudioCue
import kotlin.math.abs

/**
 * Lightweight acoustic cue detector (16 kHz mono ring buffer, zero ML model).
 * Measures peak transient energy and zero-crossing rate in a 350 ms window
 * around a rim crossing to help distinguish a metallic rim clank from a net swish.
 */
class AudioCueDetector(private val context: Context) : AutoCloseable {
    companion object {
        private const val SAMPLE_RATE = 16000
        private const val RING_SECONDS = 2
        private const val RING_SIZE = SAMPLE_RATE * RING_SECONDS
    }

    private val ring = ShortArray(RING_SIZE)
    @Volatile private var writePos = 0
    @Volatile private var running = false
    private var recorder: AudioRecord? = null
    private var thread: Thread? = null

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun start() {
        if (running || !hasPermission()) return
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(2048)

        val rec = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.CAMCORDER,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2,
            )
        }.getOrNull() ?: return

        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            return
        }

        recorder = rec
        running = true
        rec.startRecording()
        thread = Thread({
            val buf = ShortArray(512)
            while (running) {
                val n = rec.read(buf, 0, buf.size)
                if (n > 0) {
                    var pos = writePos
                    for (i in 0 until n) {
                        ring[pos] = buf[i]
                        pos = (pos + 1) % RING_SIZE
                    }
                    writePos = pos
                }
            }
        }, "SwishAudioCue").apply { isDaemon = true; start() }
    }

    /**
     * Classifies the most recent 350 ms of audio.
     * - Sharp, high-amplitude low-ZCR transient -> RIM_CLANK
     * - Moderate high-ZCR broadband rustle -> SWISH
     */
    fun classifyRecent(windowMs: Int = 350): AudioCue {
        if (!running) return AudioCue.NONE
        val count = ((SAMPLE_RATE * windowMs) / 1000).coerceIn(256, RING_SIZE)
        val end = writePos
        var peak = 0
        var sumAbs = 0L
        var zcr = 0
        var prevSign = 0
        for (i in 0 until count) {
            val idx = (end - count + i + RING_SIZE) % RING_SIZE
            val s = ring[idx].toInt()
            val a = abs(s)
            if (a > peak) peak = a
            sumAbs += a
            val sign = if (s >= 0) 1 else -1
            if (i > 0 && sign != prevSign) zcr++
            prevSign = sign
        }
        val mean = sumAbs.toFloat() / count
        val crestFactor = if (mean > 1f) peak / mean else 0f
        val zcrRate = zcr.toFloat() / count

        return when {
            peak > 6500 && crestFactor > 7.5f && zcrRate < 0.18f -> AudioCue.RIM_CLANK
            peak in 1400..9000 && zcrRate > 0.24f -> AudioCue.SWISH
            else -> AudioCue.NONE
        }
    }

    override fun close() {
        running = false
        runCatching { thread?.join(200) }
        thread = null
        runCatching { recorder?.stop() }
        runCatching { recorder?.release() }
        recorder = null
    }
}
