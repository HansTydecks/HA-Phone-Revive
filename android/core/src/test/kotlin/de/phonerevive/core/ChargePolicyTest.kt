package de.phonerevive.core

import de.phonerevive.core.battery.BatterySnapshot
import de.phonerevive.core.battery.ChargeMode
import de.phonerevive.core.battery.ChargePolicy
import de.phonerevive.core.battery.ChargeSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChargePolicyTest {
    private fun snap(level: Int, plugged: Boolean = true, temp: Float = 30f) = BatterySnapshot(level, plugged, plugged, temp)

    @Test fun hysteresisKeepsBatteryBetween20And80() {
        val p = ChargePolicy(ChargeSettings(20, 80))
        assertTrue(p.decide(snap(19)).wantCharge)
        assertTrue("lädt weiter bis 80", p.decide(snap(50)).wantCharge)
        assertTrue(p.decide(snap(79)).wantCharge)
        assertFalse(p.decide(snap(80)).wantCharge)
        assertFalse("entlädt bis 20", p.decide(snap(60, plugged = false)).wantCharge)
        assertFalse(p.decide(snap(21, plugged = false)).wantCharge)
        assertTrue(p.decide(snap(20, plugged = false)).wantCharge)
    }

    @Test fun overheatAlwaysStopsCharging() {
        val p = ChargePolicy(ChargeSettings(20, 80))
        val d = p.decide(snap(10, temp = 46f))
        assertFalse(d.wantCharge)
        assertTrue(d.reason.startsWith("Übertemperatur"))
        assertTrue(d.warnings.any { it.contains("warm") })
    }

    @Test fun solarModeChargesFullyOnlyWithSurplus() {
        val p = ChargePolicy(ChargeSettings(20, 80, ChargeMode.SOLAR))
        assertTrue(p.decide(snap(50), solarSurplus = true).wantCharge)
        assertFalse("ohne Sonne nur bis 30 %", p.decide(snap(50), solarSurplus = false).wantCharge)
        assertTrue(p.decide(snap(20), solarSurplus = false).wantCharge)
        assertTrue(p.decide(snap(25), solarSurplus = false).wantCharge)
        assertFalse(p.decide(snap(30), solarSurplus = false).wantCharge)
    }

    @Test fun alwaysOnMode() {
        val p = ChargePolicy(ChargeSettings(20, 80, ChargeMode.ALWAYS_ON))
        assertTrue(p.decide(snap(100)).wantCharge)
        assertEquals(0, p.decide(snap(100)).warnings.size)
    }

    @Test fun warnsWhenPlugDoesNotSwitchOff() {
        val p = ChargePolicy(ChargeSettings(20, 80))
        assertTrue(p.decide(snap(92)).warnings.any { it.contains("Steckdose") })
    }

    @Test(expected = IllegalArgumentException::class) fun rejectsInvalidRange() { ChargeSettings(80, 20) }
}
