package de.phonerevive.core

import de.phonerevive.core.voice.MicroFrontend
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Vergleicht die Kotlin-Vorverarbeitung mit Referenzwerten aus pymicro-features 2.0.2
 * (Sinus, Gleitton, Rauschen, laute und leise Stellen; erzeugt mit tests/tools/microfrontend_ref.py).
 */
class MicroFrontendTest {
    @Test
    fun matchesReferenceBitExact() {
        val pcm = javaClass.getResourceAsStream("/microfrontend/test.pcm")!!.readBytes()
        val expected = javaClass.getResourceAsStream("/microfrontend/features.txt")!!.bufferedReader()
            .readLines().filter { it.isNotBlank() }.map { l -> l.trim().split(" ").map { it.toInt() } }
        val samples = ShortArray(pcm.size / 2)
        ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)

        val fe = MicroFrontend()
        val got = ArrayList<List<Int>>()
        val consumed = IntArray(1)
        var i = 0
        while (i + MicroFrontend.STEP_SAMPLES <= samples.size) {
            val out = fe.processRaw(samples, i, MicroFrontend.STEP_SAMPLES, consumed)
            i += consumed[0]
            if (out != null) got += out.toList()
        }
        assertEquals(expected.size, got.size)
        for (f in expected.indices) assertEquals("Frame $f", expected[f], got[f])
    }

    @Test
    fun floatScale() {
        val fe = MicroFrontend()
        val silence = ShortArray(160)
        assertEquals(null, fe.process(silence))
        assertEquals(null, fe.process(silence))
        val f = fe.process(silence)!!
        assertEquals(MicroFrontend.NUM_CHANNELS, f.size)
    }
}
