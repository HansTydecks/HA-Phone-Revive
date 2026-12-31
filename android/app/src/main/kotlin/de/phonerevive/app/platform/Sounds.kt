package de.phonerevive.app.platform

import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper

/** Kurze Signaltöne (Zuhören, Fertig) und ein Wecker-Ton, der läuft, bis er gestoppt wird. */
object Sounds {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var alarm: ToneGenerator? = null
    private var alarmEnd = 0L

    private fun beep(tone: Int, ms: Int, stream: Int = AudioManager.STREAM_MUSIC) {
        runCatching {
            val tg = ToneGenerator(stream, 80)
            tg.startTone(tone, ms)
            main.postDelayed({ runCatching { tg.release() } }, ms + 200L)
        }
    }

    /** Signal: das Gerät hört jetzt zu. */
    fun listening() = beep(ToneGenerator.TONE_PROP_BEEP, 120)

    /** Signal: Aufnahme beendet. */
    fun done() = beep(ToneGenerator.TONE_PROP_ACK, 150)

    /** Gong für Türklingel/Popup: zwei Töne. */
    fun chime() {
        beep(ToneGenerator.TONE_CDMA_HIGH_L, 250)
        main.postDelayed({ beep(ToneGenerator.TONE_CDMA_MED_L, 400) }, 300)
    }

    val alarmRunning: Boolean get() = alarm != null

    /** Wecker-/Timer-Ton im Sekundentakt, höchstens [maxMs] lang. */
    fun startAlarm(maxMs: Long = 120_000) {
        main.post {
            if (alarm != null) { alarmEnd = System.currentTimeMillis() + maxMs; return@post }
            alarm = runCatching { ToneGenerator(AudioManager.STREAM_ALARM, 100) }.getOrNull() ?: return@post
            alarmEnd = System.currentTimeMillis() + maxMs
            main.post(alarmLoop)
        }
    }

    fun stopAlarm() {
        main.post {
            main.removeCallbacks(alarmLoop)
            alarm?.let { runCatching { it.stopTone(); it.release() } }
            alarm = null
        }
    }

    private val alarmLoop = object : Runnable {
        override fun run() {
            val a = alarm ?: return
            if (System.currentTimeMillis() > alarmEnd) { stopAlarm(); return }
            runCatching { a.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 600) }
            main.postDelayed(this, 1200)
        }
    }
}
