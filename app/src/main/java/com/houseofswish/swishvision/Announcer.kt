package com.houseofswish.swishvision

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.houseofswish.swishvision.core.AnnouncerScript
import com.houseofswish.swishvision.core.SoundMixer
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * All the game sounds. Make: swish, the make count, then one of Shane's recorded calls. Miss: buzzer, then an
 * encouraging line. See [AnnouncerScript] for which line plays when. A new shot, Undo or Wrong call cuts off
 * whatever is still playing.
 *
 * Everything goes through one stream ([SoundDeck]). The phone's voice is never played live: its lines are turned
 * into sound files ahead of time, so a slow voice engine or a Bluetooth speaker can't hold up or lose a call.
 * If a count isn't ready yet it is left out; the call always plays.
 */
class Announcer(context: Context) : TextToSpeech.OnInitListener {

    companion object {
        private const val AFTER_SWISH_MS = 420  // let the swish land first
        private const val AFTER_BUZZER_MS = 500 // the buzzer is 0.45 s
        private const val COUNTS_AHEAD = 6
        // Google TTS voices that sound most like a sports announcer, in order of preference.
        private val PREFERRED = listOf("en-us-x-iom-local", "en-us-x-tpd-local", "en-us-x-iol-local", "en-us-x-iom-network")

        private val CLIPS = mapOf(
            "bonus_1" to R.raw.bonus_1,
            "bonus_2" to R.raw.bonus_2,
            "bonus_3" to R.raw.bonus_3,
            "bonus_4" to R.raw.bonus_4,
            "bonus_5" to R.raw.bonus_5,
            "call_bang" to R.raw.call_bang,
            "call_boom_dynamite" to R.raw.call_boom_dynamite,
            "call_boomshakalaka" to R.raw.call_boomshakalaka,
            "call_booyah" to R.raw.call_booyah,
            "call_bottom_of_net" to R.raw.call_bottom_of_net,
            "call_buckets" to R.raw.call_buckets,
            "call_cold_blooded" to R.raw.call_cold_blooded,
            "call_cool_pillow" to R.raw.call_cool_pillow,
            "call_dagger" to R.raw.call_dagger,
            "call_hocus_pocus" to R.raw.call_hocus_pocus,
            "call_it_might_be" to R.raw.call_it_might_be,
            "call_money" to R.raw.call_money,
            "call_no_regard" to R.raw.call_no_regard,
            "call_nothing_but_net" to R.raw.call_nothing_but_net,
            "call_popcorn" to R.raw.call_popcorn,
            "call_right_between_eyes" to R.raw.call_right_between_eyes,
            "call_rye_bread" to R.raw.call_rye_bread,
            "call_splash" to R.raw.call_splash,
            "call_straight_cash" to R.raw.call_straight_cash,
            "call_yes" to R.raw.call_yes,
            "call_abracadabra" to R.raw.call_abracadabra,
            "call_entertained" to R.raw.call_entertained,
            "call_triple_double_rap" to R.raw.call_triple_double_rap,
            "call_great_scott" to R.raw.call_great_scott,
            "call_the_force" to R.raw.call_the_force,
            "call_inconceivable" to R.raw.call_inconceivable,
            "call_mashed_potatoes" to R.raw.call_mashed_potatoes,
            "call_dont_need_roads" to R.raw.call_dont_need_roads,
            "call_show_me_money" to R.raw.call_show_me_money,
            "call_infinity_beyond" to R.raw.call_infinity_beyond,
            "call_six_seven" to R.raw.call_six_seven,
            "call_sixty_percent" to R.raw.call_sixty_percent,
            "call_your_mama" to R.raw.call_your_mama,
            "miss_you_got_this" to R.raw.miss_you_got_this,
            "start_practice" to R.raw.start_practice,
            "streak_dare_en_fuego" to R.raw.streak_dare_en_fuego,
            "streak_en_fuego" to R.raw.streak_en_fuego,
            "streak_heating_up" to R.raw.streak_heating_up,
            "streak_on_fire" to R.raw.streak_on_fire,
            "three_downtown" to R.raw.three_downtown,
            "three_parking_lot" to R.raw.three_parking_lot,
            "three_way_downtown" to R.raw.three_way_downtown,
        )
    }

    private val app = context.applicationContext
    private val deck = SoundDeck()
    private val script = AnnouncerScript()
    private val sounds = ConcurrentHashMap<String, ShortArray>()  // recorded clips, swish, buzzer
    private val spoken = ConcurrentHashMap<String, ShortArray>()  // phone voice lines, by their words
    private val asked = HashSet<String>()                         // main thread
    private val voiceDir = File(app.cacheDir, "voice").apply { mkdirs() }
    @Volatile private var ready = false
    @Volatile private var closed = false
    private val tts = TextToSpeech(app, this)

    /** For the session record. */
    val status: String get() = "${deck.status} clips=${sounds.size} voice=${spoken.size}"

    init {
        Thread({
            // Swish, buzzer and "You got this" first: they cover any shot while the rest load.
            val all = listOf("swish" to R.raw.swish, "buzzer" to R.raw.buzzer) + CLIPS.toList().sortedBy { it.first != AnnouncerScript.YOU_GOT_THIS }
            for ((name, res) in all) {
                if (closed) return@Thread
                runCatching { SoundMixer.wav(app.resources.openRawResource(res).use { it.readBytes() }) }.getOrNull()?.let { sounds[name] = it }
            }
        }, "swish-clips").start()
    }

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS || closed) return
        val lang = runCatching { tts.setLanguage(Locale.US) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        if (lang == TextToSpeech.LANG_MISSING_DATA || lang == TextToSpeech.LANG_NOT_SUPPORTED) return
        runCatching {
            val voices = tts.voices.orEmpty()
            val pick = PREFERRED.firstNotNullOfOrNull { name -> voices.firstOrNull { it.name == name } }
                ?: voices.filter { it.locale.language == "en" && it.locale.country == "US" && !it.isNetworkConnectionRequired }
                    .maxByOrNull { it.quality }
            if (pick != null) tts.voice = pick
        }
        tts.setPitch(1.0f)
        tts.setSpeechRate(1.12f) // a little quicker, like play-by-play
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String) {}
            override fun onDone(utteranceId: String) {
                val file = fileFor(utteranceId)
                runCatching { SoundMixer.wav(file.readBytes())?.let { SoundMixer.voice(it) } }.getOrNull()?.let { spoken[utteranceId] = it }
                file.delete()
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String) { fileFor(utteranceId).delete() }
            override fun onError(utteranceId: String, errorCode: Int) { fileFor(utteranceId).delete() }
        })
        ready = true
        prepareCounts(0)
        AnnouncerScript.MISS_LINES.forEach { prepare(it) }
    }

    private fun fileFor(words: String) = File(voiceDir, Integer.toHexString(words.hashCode()) + ".wav")

    /** Turn [words] into sound ahead of time (once). */
    private fun prepare(words: String) {
        if (!ready || closed || !asked.add(words)) return
        val r = runCatching { tts.synthesizeToFile(words, Bundle(), fileFor(words), words) }.getOrDefault(TextToSpeech.ERROR)
        if (r != TextToSpeech.SUCCESS) asked -= words
    }

    private fun prepareCounts(makes: Int) {
        for (n in makes + 1..makes + COUNTS_AHEAD) prepare("$n!")
        // Forget counts long past, so a long session doesn't keep them all.
        val old = "${makes - 20}!"
        if (spoken.remove(old) != null) asked -= old
    }

    /** [makes] and [streak] include this make. [effect]: play the swish. [talk]: say the count and a call. */
    fun make(makes: Int, streak: Int, isThree: Boolean, effect: Boolean, talk: Boolean) {
        val lines = ArrayList<ShortArray>()
        if (talk) {
            val call = script.forMake(makes, streak, isThree)
            call.count?.let { spoken[it] }?.let(lines::add)
            line(call, AnnouncerScript.BONUS.last())?.let(lines::add)
        }
        deck.mixer.shot(if (effect) sounds["swish"] else null, lines, AFTER_SWISH_MS)
        if (talk) {
            prepareCounts(makes)
            if (streak >= 25) prepare(AnnouncerScript.bonus(streak / 5 + 1)) // the next bonus has no recording
        }
    }

    /** [missesInRow] includes this miss. [effect]: play the buzzer. [talk]: say something encouraging. */
    fun miss(missesInRow: Int, effect: Boolean, talk: Boolean) {
        val say = if (talk) line(script.forMiss(missesInRow), AnnouncerScript.YOU_GOT_THIS) else null
        deck.mixer.shot(if (effect) sounds["buzzer"] else null, listOfNotNull(say), AFTER_BUZZER_MS)
    }

    /** The clip or phone voice line for [call]; the recording [instead] if that isn't ready. */
    private fun line(call: AnnouncerScript.Call, instead: String): ShortArray? =
        call.clip?.let { sounds[it] } ?: call.say?.let { spoken[it] } ?: sounds[instead]

    /** Tracking is ready to go. */
    fun intro() {
        sounds[AnnouncerScript.START]?.let { deck.mixer.shot(null, listOf(it), 0) }
    }

    /** Undo, or the announcer was switched off: cut off anything still playing or waiting. */
    fun quiet() = deck.mixer.stop()

    /** The camera screen is showing / not showing. */
    fun resume() = deck.start()
    fun pause() = deck.stop()

    fun shutdown() {
        closed = true
        deck.stop()
        runCatching { tts.shutdown() }
    }
}
