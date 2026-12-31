package de.phonerevive.core

import de.phonerevive.core.sound.AlarmToneDetector
import de.phonerevive.core.sound.AlarmToneDetector.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class AlarmToneDetectorTest {
    private val sr = 16000
    private val rnd = Random(3)

    /** Signal aus (Ton an?, Dauer ms)-Abschnitten mit Rauschen; Ton mit Obertönen wie ein Piezo. */
    private fun signal(parts: List<Pair<Boolean, Int>>, freq: Double = 3150.0, amp: Double = 0.2, noise: Double = 0.01): ShortArray {
        val out = ArrayList<Short>()
        var t = 0
        for ((on, ms) in parts) {
            repeat(ms * sr / 1000) {
                val x = t.toDouble() / sr
                var v = rnd.nextGaussian() * noise
                if (on) v += amp * (Math.sin(2 * Math.PI * freq * x) + 0.3 * Math.sin(2 * Math.PI * 3 * freq * x))
                out += (v * 32767).toInt().coerceIn(-32768, 32767).toShort()
                t++
            }
        }
        return out.toShortArray()
    }

    private fun t3(cycles: Int) = (0 until cycles).flatMap { listOf(true to 500, false to 500, true to 500, false to 500, true to 500, false to 1500) }
    private fun t4(cycles: Int) = (0 until cycles).flatMap { listOf(true to 100, false to 100, true to 100, false to 100, true to 100, false to 100, true to 100, false to 5000) }

    @Test fun detectsSmokeAlarm() {
        for (f in listOf(2900.0, 3150.0, 3480.0)) {
            val d = AlarmToneDetector(sr)
            val hits = d.feedSamples(signal(listOf(false to 1000) + t3(4), freq = f))
            assertEquals("Frequenz $f", listOf(Kind.SMOKE), hits)
            assertTrue(d.smokeActive())
        }
    }

    @Test fun detectsQuietSmokeAlarm() {
        val d = AlarmToneDetector(sr)
        assertEquals(listOf(Kind.SMOKE), d.feedSamples(signal(t3(3), amp = 0.02, noise = 0.005)))
    }

    @Test fun detectsCoAlarm() {
        val d = AlarmToneDetector(sr)
        assertEquals(listOf(Kind.CO), d.feedSamples(signal(listOf(false to 500) + t4(3))))
        assertTrue(d.coActive())
    }

    @Test fun ignoresNoiseSpeechAndSteadyTones() {
        val d = AlarmToneDetector(sr)
        // Rauschen
        assertTrue(d.feedSamples(signal(listOf(false to 20_000), noise = 0.2)).isEmpty())
        // Dauerton (Pfeifkessel)
        assertTrue(d.feedSamples(signal(listOf(true to 15_000))).isEmpty())
        // Einzelne Pieptöne (Mikrowelle: 3 × 0,25 s einmalig)
        assertTrue(d.feedSamples(signal(listOf(true to 250, false to 250, true to 250, false to 250, true to 250, false to 10_000))).isEmpty())
        // Tiefer Ton im T3-Takt (außerhalb 2,5–4 kHz)
        assertTrue(d.feedSamples(signal(t3(4), freq = 800.0)).isEmpty())
        assertTrue(!d.smokeActive() && !d.coActive())
    }
}
