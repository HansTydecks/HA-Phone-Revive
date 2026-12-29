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
    @Volatile private var thread: Thread? = null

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
            rec.startRecording()
            val buf = ByteArray(1024) // 32 ms
            try {
                while (true) {
                    synchronized(this) { if (listeners.isEmpty()) { thread = null; return@Thread } }
                    val n = rec.read(buf, 0, buf.size)
                    if (n <= 0) { Thread.sleep(20); continue }
                    listeners.forEach { runCatching { it.onAudio(buf, n) } }
                }
            } finally {
                runCatching { rec.stop() }
                rec.release()
            }
        }, "microphone")
        t.isDaemon = true
        thread = t
        t.start()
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
