package de.phonerevive.core

import de.phonerevive.core.runtime.HaClock
import de.phonerevive.core.sensor.MagneticContact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SensorsSecurityTest {
    @Test fun magneticContactOpensAndCloses() {
        val c = MagneticContact(thresholdUt = 15f, smoothing = 3)
        repeat(5) { c.onSample(20f, -5f, 40f) } // Magnet an der geschlossenen Tür
        assertFalse(c.calibrated)
        c.calibrate()
        assertFalse(c.open)
        // Tür auf: Magnet weg → Erdfeld bleibt
        var changed = false
        repeat(3) { changed = c.onSample(5f, -2f, 25f) || changed }
        assertTrue(changed); assertTrue(c.open)
        // kleine Schwankung ändert nichts
        repeat(3) { c.onSample(6f, -2f, 26f) }
        assertTrue(c.open)
        repeat(3) { c.onSample(19f, -5f, 39f) }
        assertFalse(c.open)
        assertTrue(c.deviation < 3f)
    }

    @Test fun clockOffsetFromHa() {
        val off = HaClock.update(1_800_000_000L, "Europe/Berlin", systemNowMs = 1_000_000_000_000L)
        assertEquals(1_800_000_000_000L - 1_000_000_000_000L, off)
        assertTrue(HaClock.synced)
        assertEquals("Europe/Berlin", HaClock.timezone)
        HaClock.systemTimeCorrected()
        assertEquals(0L, HaClock.offsetMs)
    }
}
