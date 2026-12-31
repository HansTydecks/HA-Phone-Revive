package de.phonerevive.core

import de.phonerevive.core.voice.QuantizedModel
import de.phonerevive.core.voice.StreamingWakeWord
import de.phonerevive.core.voice.WakeWordEngine
import de.phonerevive.core.voice.WakeWordSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeWordEngineTest {
    private class FakeModel(var out: Int) : QuantizedModel {
        override val stride = 3
        override val inputScale = 0.1f
        override val inputZeroPoint = -128
        override val outputScale = 1f / 256
        override val outputZeroPoint = -128
        override val signedInput = true
        var calls = 0; var resets = 0; var lastInput = ByteArray(0)
        override fun invoke(input: ByteArray): Int { calls++; lastInput = input; return out }
        override fun reset() { resets++ }
        override fun close() {}
    }

    private val json = """{"type":"micro","wake_word":"Okay Nabu","model":"okay_nabu.tflite",
        "trained_languages":["en","de"],"micro":{"probability_cutoff":0.85,"sliding_window_size":5}}"""

    @Test fun parsesManifest() {
        val s = WakeWordSpec.parse(json)
        assertEquals("okay_nabu", s.id); assertEquals("Okay Nabu", s.phrase)
        assertEquals(listOf("en", "de"), s.languages); assertEquals(0.85f, s.cutoff); assertEquals(5, s.windowSize)
    }

    @Test fun slidingWindowAndCutoff() {
        val m = FakeModel(127) // (127+128)/256 = 0.996
        val w = StreamingWakeWord(WakeWordSpec.parse(json), m)
        val f = FloatArray(40) { 1.0f } // 1.0/0.1 - 128 = -118
        var hit = -1
        for (i in 0 until 30) if (w.onFeatures(f)) { hit = i; break }
        // Eine Inferenz je 3 Merkmalsvektoren, Mittel über 5 Inferenzen → erst nach 15 Vektoren
        assertEquals(14, hit)
        assertEquals(5, m.calls)
        assertEquals(120, m.lastInput.size)
        assertTrue(m.lastInput.all { it.toInt() == -118 })
        m.out = 0 // 0.5 < 0.85
        w.reset()
        for (i in 0 until 30) assertTrue(!w.onFeatures(f))
    }

    @Test fun engineRefractory() {
        val m = FakeModel(127)
        val e = WakeWordEngine(listOf(StreamingWakeWord(WakeWordSpec.parse(json), m)), refractoryMs = 1000)
        val pcm = ByteArray(320 * 100) // 1 s Stille in 10-ms-Blöcken
        var hits = 0
        repeat(3) { hits += e.feed(pcm, pcm.size).size }
        // Treffer bei ~0,17 s, je 1 s Sperre, dann ~0,15 s bis zum nächsten: 0,17 / 1,32 / 2,47 s
        assertEquals(3, hits)
        assertTrue(m.resets >= 2)
    }
}
