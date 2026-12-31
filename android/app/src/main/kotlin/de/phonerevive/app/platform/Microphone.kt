package de.phonerevive.app.platform

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import de.phonerevive.core.util.Log
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Gemeinsames Mikrofon (16 kHz, mono, 16 Bit). Mehrere Nutzer (Assist, Geräuschpegel)
 * hängen sich als Listener an; aufgenommen wird nur, solange jemand zuhört.
 */
object Microphone {
    const val SAMPLE_RATE = 16000
    fun interface Listener { fun onAudio(pcm: ByteArray, len: Int) }

    private val listeners = CopyOnWriteArrayList<Listener>()
    /** Echo-, Rausch- und Pegelfilter von Android nutzen (falls das Gerät sie hat). */
    @Volatile var useEffects = true
    /** Software-Verstärkung für leise Mikrofone alter Geräte (1 = aus). */
    @Volatile var gain = 1f
    /** Welche Filter beim letzten Start aktiv waren (Diagnose). */
    @Volatile var activeEffects = ""
        private set
    @Volatile private var thread: Thread? = null
    /** Nur für Tests (Debug-Build): ersetzt das Mikrofonsignal in Echtzeit durch diese Aufnahme. */
    @Volatile private var injected: ByteArray? = null
    private var injectedPos = 0

    fun inject(pcm: ByteArray) { synchronized(this) { injectedPos = 0; injected = pcm } }

    @Synchronized
    fun add(l: Listener) {
        listeners.addIfAbsent(l)
        if (thread == null) startThread()
    }

    @Synchronized
    fun remove(l: Listener) { listeners.remove(l) }

    private fun startThread() {
        val t = Thread({
            val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = try {
                AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, 8192) * 2)
            } catch (e: Exception) {
                Log.w("Mic", "Mikrofon nicht verfügbar: $e"); null
            }
            if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
                Log.w("Mic", "Mikrofon konnte nicht initialisiert werden (Berechtigung?)")
                rec?.release()
                synchronized(this) { thread = null }
                return@Thread
            }
            val effects = if (useEffects) enableEffects(rec.audioSessionId) else emptyList()
            activeEffects = effects.joinToString(", ") { it.first }.ifEmpty { "keine" }
            rec.startRecording()
            val buf = ByteArray(1024) // 32 ms
            try {
                while (true) {
                    synchronized(this) { if (listeners.isEmpty()) { thread = null; return@Thread } }
                    if (Thread.currentThread().isInterrupted) break
                    val n = rec.read(buf, 0, buf.size)
                    if (n <= 0) { Thread.sleep(20); continue }
                    injected?.let { inj ->
                        synchronized(this) {
                            java.util.Arrays.fill(buf, 0, n, 0)
                            val c = minOf(n, inj.size - injectedPos)
                            if (c > 0) System.arraycopy(inj, injectedPos, buf, 0, c)
                            injectedPos += n
                            if (injectedPos >= inj.size) injected = null
                        }
                    }
                    val g = gain
                    if (g > 1.01f) applyGain(buf, n, g)
                    listeners.forEach { runCatching { it.onAudio(buf, n) } }
                }
            } finally {
                runCatching { rec.stop() }
                effects.forEach { runCatching { it.second.release() } }
                rec.release()
            }
            // Neustart angefordert (restart()): mit neuen Einstellungen weiter aufnehmen
            synchronized(this) { thread = null; if (listeners.isNotEmpty()) startThread() }
        }, "microphone")
        t.isDaemon = true
        thread = t
        t.start()
    }

    /** Echounterdrückung, Rauschfilter und automatische Verstärkung des Geräts einschalten (ab Android 4.1). */
    private fun enableEffects(session: Int): List<Pair<String, android.media.audiofx.AudioEffect>> {
        val out = ArrayList<Pair<String, android.media.audiofx.AudioEffect>>()
        runCatching { if (android.media.audiofx.AcousticEchoCanceler.isAvailable()) android.media.audiofx.AcousticEchoCanceler.create(session)?.let { it.enabled = true; out += "Echo" to it } }
        runCatching { if (android.media.audiofx.NoiseSuppressor.isAvailable()) android.media.audiofx.NoiseSuppressor.create(session)?.let { it.enabled = true; out += "Rauschen" to it } }
        runCatching { if (android.media.audiofx.AutomaticGainControl.isAvailable()) android.media.audiofx.AutomaticGainControl.create(session)?.let { it.enabled = true; out += "Pegel" to it } }
        return out
    }

    /** Neustart der Aufnahme, z. B. nachdem Filter oder Verstärkung geändert wurden. */
    fun restart() {
        val t = synchronized(this) { thread } ?: return
        t.interrupt()
    }

    /** Verstärkt 16-Bit-PCM in place, mit Begrenzung statt Überlauf. */
    fun applyGain(pcm: ByteArray, len: Int, g: Float) {
        var i = 0
        while (i + 1 < len) {
            val s = ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)).toShort()
            val v = (s * g).toInt().coerceIn(-32768, 32767)
            pcm[i] = (v and 0xFF).toByte(); pcm[i + 1] = (v shr 8).toByte()
            i += 2
        }
    }

    /** Pegel in dBFS (0 = Vollaussteuerung, ca. -90 = Stille). */
    fun dbfs(pcm: ByteArray, len: Int): Double {
        var sum = 0.0
        var n = 0
        var i = 0
        while (i + 1 < len) {
            val s = ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)).toShort().toDouble()
            sum += s * s; n++; i += 2
        }
        if (n == 0) return -90.0
        val rms = Math.sqrt(sum / n)
        return if (rms < 1) -90.0 else 20 * Math.log10(rms / 32768.0)
    }
}
