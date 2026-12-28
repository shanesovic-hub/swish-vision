package com.houseofswish.swishvision

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.houseofswish.swishvision.core.SoundMixer

/**
 * The app's only sound output: one stream that keeps running while the camera screen is open. Keeping it open
 * means a Bluetooth speaker stays awake, and connecting or losing a speaker only has to move one stream. If the
 * stream dies (that can happen when the speaker changes), it is opened again.
 */
class SoundDeck {
    val mixer = SoundMixer()
    @Volatile private var running = false
    private var thread: Thread? = null

    /** For the session record: where sound is going and whether the stream had trouble. */
    @Volatile var status = "not started"
        private set
    @Volatile private var reopened = 0

    fun start() {
        if (running) return
        running = true
        thread = Thread({ loop() }, "swish-sound").apply { start() }
    }

    fun stop() {
        running = false
        mixer.stop()
        thread?.interrupt()
        thread = null
    }

    private fun open(): AudioTrack? = runCatching {
        val min = AudioTrack.getMinBufferSize(SoundMixer.RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SoundMixer.RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(min * 2, SoundMixer.samples(100) * 2))
            .build()
            .also { if (it.state != AudioTrack.STATE_INITIALIZED) { it.release(); error("not ready") } else it.play() }
    }.onFailure { Log.w("SwishSound", "open", it) }.getOrNull()

    private fun loop() {
        val me = Thread.currentThread()
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
        val block = ShortArray(SoundMixer.samples(20))
        var track: AudioTrack? = null
        var checked = 0L
        try {
            while (running && thread.let { it == null || it === me }) {
                val t = track ?: open()
                if (t == null) { status = "no sound output"; Thread.sleep(500); continue }
                track = t
                mixer.render(block)
                val n = t.write(block, 0, block.size)
                if (n < 0) {
                    reopened++
                    runCatching { t.release() }
                    track = null
                    Thread.sleep(100)
                    continue
                }
                val now = SystemClock.elapsedRealtime()
                if (now - checked > 5000) {
                    checked = now
                    val out = runCatching { t.routedDevice }.getOrNull()
                    status = "out=${out?.type ?: -1} name=${out?.productName ?: "?"} gaps=${t.underrunCount} reopened=$reopened"
                }
            }
        } catch (_: InterruptedException) {
        } catch (e: Exception) {
            Log.w("SwishSound", "stream", e)
            status = "stopped: ${e.message}"
        } finally {
            runCatching { track?.pause(); track?.flush() }
            runCatching { track?.release() }
        }
    }
}
