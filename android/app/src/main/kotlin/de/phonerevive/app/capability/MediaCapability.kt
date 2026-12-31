package de.phonerevive.app.capability

import android.content.Context
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import de.phonerevive.core.entity.Command
import de.phonerevive.core.entity.EntityCategory
import de.phonerevive.core.entity.EntityKind
import de.phonerevive.core.entity.EntitySpec
import de.phonerevive.core.entity.MediaAction
import de.phonerevive.core.entity.MediaPlayerState
import de.phonerevive.core.entity.MediaState
import de.phonerevive.core.util.Log
import java.util.Locale

/**
 * Lautsprecher: Media-Player (ESPHome), Sprachausgabe per Android-TTS und Medien-URL.
 * Die Text-Entities "Sprachausgabe" und "Medien-URL" funktionieren auch über MQTT.
 */
class MediaCapability(sat: SatelliteContext, private val withMediaPlayer: Boolean) : AppCapability(sat) {
    private val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var player: MediaPlayer? = null
    private var announcer: MediaPlayer? = null
    private val duckReasons = HashSet<String>()
    private var onAnnounceDone: (() -> Unit)? = null
    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false
    @Volatile private var state = MediaState.IDLE
    @Volatile private var muted = false
    private var onDone: (() -> Unit)? = null

    override fun start() {
        sat.media = this
        tts = TextToSpeech(ctx) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) runCatching { tts?.language = Locale.getDefault() }
        }
        if (withMediaPlayer) {
            registry.register(EntitySpec("media_player", "Lautsprecher", EntityKind.MEDIA_PLAYER, icon = "mdi:speaker"), currentState()) { c ->
                if (c is Command.Media) handle(c)
            }
        }
        registry.register(EntitySpec("say", "Sprachausgabe", EntityKind.TEXT, icon = "mdi:account-voice"), "") { c ->
            if (c is Command.SetText && c.value.isNotBlank()) { speak(c.value); registry.update("say", c.value) }
        }
        registry.register(EntitySpec("media_url", "Medien-URL abspielen", EntityKind.TEXT, icon = "mdi:music"), "") { c ->
            if (c is Command.SetText && c.value.isNotBlank()) { play(c.value, false); registry.update("media_url", c.value) }
        }
        registry.register(EntitySpec("volume", "Lautstärke", EntityKind.NUMBER, unit = "%", min = 0f, max = 100f, step = 5f, icon = "mdi:volume-high", category = EntityCategory.CONFIG), volume() * 100) { c ->
            if (c is Command.SetNumber) setVolume(c.value / 100f)
        }
        registry.register(EntitySpec("media_stop", "Wiedergabe stoppen", EntityKind.BUTTON, icon = "mdi:stop")) { c -> if (c is Command.Press) stopPlayback() }
    }

    override fun stop() {
        stopPlayback()
        tts?.shutdown()
        sat.media = null
    }

    private fun handle(c: Command.Media) {
        when (c.action) {
            MediaAction.PLAY_URL -> c.url?.let { play(it, c.announcement) }
            MediaAction.PLAY -> sat.main.post { player?.start(); setState(MediaState.PLAYING) }
            MediaAction.PAUSE -> sat.main.post { player?.pause(); setState(MediaState.PAUSED) }
            MediaAction.STOP, MediaAction.TURN_OFF -> stopPlayback()
            MediaAction.TURN_ON -> {}
            MediaAction.MUTE -> { muted = true; applyMute(); publish() }
            MediaAction.UNMUTE -> { muted = false; applyMute(); publish() }
            MediaAction.VOLUME -> c.volume?.let { setVolume(it) }
        }
    }

    fun volume(): Float = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)

    fun setVolume(v: Float) {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(v.coerceIn(0f, 1f) * max), 0)
        registry.update("volume", volume() * 100)
        publish()
    }

    @Suppress("DEPRECATION")
    private fun applyMute() { audio.setStreamMute(AudioManager.STREAM_MUSIC, muted) }

    /**
     * Spielt eine URL ab. Durchsagen laufen über einen eigenen Player: Musik wird dafür leiser
     * gestellt und läuft danach weiter. [done] wird nach dem Ende aufgerufen (auch bei Fehlern).
     */
    fun play(url: String, announcement: Boolean, done: (() -> Unit)? = null) {
        sat.main.post {
            if (announcement) {
                releaseAnnouncer()
                onAnnounceDone = done
                duckFor("announce", true)
            } else {
                releasePlayer()
                onDone = done
            }
            try {
                val mp = MediaPlayer()
                @Suppress("DEPRECATION")
                mp.setAudioStreamType(AudioManager.STREAM_MUSIC)
                mp.setDataSource(url)
                mp.setOnPreparedListener { it.start(); if (!announcement) setState(MediaState.PLAYING) else if (player == null) setState(MediaState.ANNOUNCING) }
                mp.setOnCompletionListener { if (announcement) announceFinished() else finished() }
                mp.setOnErrorListener { _, what, extra ->
                    Log.w("Media", "Wiedergabefehler $what/$extra: $url")
                    if (announcement) announceFinished() else finished(); true
                }
                mp.prepareAsync()
                if (announcement) announcer = mp else player = mp
            } catch (e: Exception) {
                Log.w("Media", "Kann $url nicht abspielen: $e")
                if (announcement) announceFinished() else finished()
            }
        }
    }

    private fun finished() {
        releasePlayer()
        setState(if (announcer != null) MediaState.ANNOUNCING else MediaState.IDLE)
        val d = onDone; onDone = null
        d?.invoke()
    }

    private fun announceFinished() {
        releaseAnnouncer()
        duckFor("announce", false)
        setState(if (player?.isPlayingSafe() == true) MediaState.PLAYING else MediaState.IDLE)
        val d = onAnnounceDone; onAnnounceDone = null
        d?.invoke()
    }

    private fun MediaPlayer.isPlayingSafe() = runCatching { isPlaying }.getOrDefault(false)

    /**
     * Musik leiser stellen, solange jemand spricht oder eine Durchsage läuft. Mehrere Gründe
     * (Zuhören, Durchsage, Wecker) zählen getrennt; erst wenn keiner mehr gilt, wird es wieder laut.
     */
    fun duckFor(reason: String, on: Boolean) {
        sat.main.post {
            if (on) duckReasons += reason else duckReasons -= reason
            val v = if (duckReasons.isEmpty()) 1f else 0.15f
            runCatching { player?.setVolume(v, v) }
        }
    }

    fun speak(text: String, done: (() -> Unit)? = null) {
        val t = tts
        if (t == null || !ttsReady) { Log.w("Media", "TTS nicht bereit"); done?.invoke(); return }
        duckFor("tts", true)
        setState(MediaState.ANNOUNCING)
        val end = {
            duckFor("tts", false)
            setState(if (player?.isPlayingSafe() == true) MediaState.PLAYING else MediaState.IDLE)
            done?.invoke()
        }
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { end() }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) { end() }
        })
        if (Build.VERSION.SDK_INT >= 21) {
            t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "say")
        } else {
            @Suppress("DEPRECATION")
            t.speak(text, TextToSpeech.QUEUE_FLUSH, hashMapOf(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID to "say"))
        }
    }

    /** Stoppt alles (Musik, Durchsage, Sprachausgabe). */
    fun stopPlayback() {
        sat.main.post {
            tts?.stop()
            releasePlayer()
            releaseAnnouncer()
            duckReasons.clear()
            setState(MediaState.IDLE)
            onDone = null
            onAnnounceDone = null
        }
    }

    /** Stoppt nur Durchsage und Sprachausgabe, die Musik läuft weiter. */
    fun stopAnnouncement() {
        sat.main.post {
            tts?.stop()
            releaseAnnouncer()
            duckFor("announce", false); duckFor("tts", false)
            onAnnounceDone = null
            setState(if (player?.isPlayingSafe() == true) MediaState.PLAYING else MediaState.IDLE)
        }
    }

    private fun releasePlayer() {
        player?.let { runCatching { it.stop() }; runCatching { it.release() } }
        player = null
    }

    private fun releaseAnnouncer() {
        announcer?.let { runCatching { it.stop() }; runCatching { it.release() } }
        announcer = null
    }

    val isPlaying: Boolean get() = state == MediaState.PLAYING || state == MediaState.ANNOUNCING
    val isAnnouncing: Boolean get() = announcer != null || state == MediaState.ANNOUNCING

    private fun setState(s: MediaState) { state = s; publish() }

    private fun currentState() = MediaPlayerState(state, volume(), muted)

    private fun publish() { if (withMediaPlayer) registry.update("media_player", currentState()) }
}
