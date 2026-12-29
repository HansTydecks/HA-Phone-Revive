package de.phonerevive.core

import de.phonerevive.core.battery.BatterySnapshot
import de.phonerevive.core.compute.ComputeGuard
import de.phonerevive.core.compute.ComputeMode
import de.phonerevive.core.compute.ComputeSettings
import de.phonerevive.core.compute.SolarSurplusDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SolarComputeTest {
    private var now = 0L
    private fun minutes(m: Int) { now += m * 60_000L }

    @Test fun surplusNeedsStartDelayAndStopsWithHysteresis() {
        val d = SolarSurplusDetector(300f, 100f, 10 * 60_000L, 5 * 60_000L, clock = { now })
        assertFalse(d.update(500f))
        minutes(9); assertFalse(d.update(500f))
        minutes(1); assertTrue(d.update(450f))
        minutes(1); assertTrue("zwischen den Schwellen bleibt es an", d.update(200f))
        minutes(1); assertTrue(d.update(50f))
        minutes(4); assertTrue(d.update(50f))
        minutes(1); assertFalse(d.update(50f))
    }

    @Test fun shortCloudDoesNotStopComputing() {
        val d = SolarSurplusDetector(300f, 100f, 0, 5 * 60_000L, clock = { now })
        assertTrue(d.update(400f))
        minutes(2); assertTrue(d.update(0f))
        minutes(2); assertTrue(d.update(400f))
        minutes(4); assertTrue(d.update(0f))
        minutes(4); assertTrue(d.update(0f))
    }

    @Test fun invertedGridSensor() {
        val d = SolarSurplusDetector(300f, 100f, 0, 0, invert = true, clock = { now })
        assertTrue("-500 W Netzbezug = 500 W Einspeisung", d.update(-500f))
        assertFalse(d.update(200f))
    }

    @Test fun staleDataMeansNoSurplus() {
        val d = SolarSurplusDetector(300f, 100f, 0, 0, clock = { now })
        assertTrue(d.update(400f))
        minutes(16); assertFalse(d.evaluateStale())
    }

    private fun bat(level: Int = 70, plugged: Boolean = true, temp: Float = 30f) = BatterySnapshot(level, plugged, plugged, temp)

    @Test fun guardsHavePriority() {
        val g = ComputeGuard(ComputeSettings(ComputeMode.SOLAR, maxTempC = 40f, minLevelUnplugged = 50, cpuPercent = 100))
        assertTrue(g.decide(true, true, bat(), false, false).run)
        assertFalse(g.decide(true, false, bat(), false, false).run)
        assertFalse("HA sperrt", g.decide(false, true, bat(), false, false).run)
        assertFalse("zu warm", g.decide(true, true, bat(temp = 41f), false, false).run)
        assertFalse("Akku leer ohne Netz", g.decide(true, true, bat(level = 40, plugged = false), false, false).run)
        assertFalse("Bedienung", g.decide(true, true, bat(), true, false).run)
        assertEquals("Kamera halbiert", 50, g.decide(true, true, bat(), false, true).cpuPercent)
        assertEquals("warm drosselt", 50, g.decide(true, true, bat(temp = 38f), false, false).cpuPercent)
    }

    @Test fun modes() {
        val g = ComputeGuard(ComputeSettings(ComputeMode.ALWAYS))
        assertTrue(g.decide(true, false, bat(), false, false).run)
        g.settings = g.settings.copy(mode = ComputeMode.OFF)
        assertFalse(g.decide(true, true, bat(), false, false).run)
    }
}
