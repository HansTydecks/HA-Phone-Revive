package de.phonerevive.core

import de.phonerevive.core.battery.RootChargeControl
import de.phonerevive.core.battery.RootShell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Simuliert ein Gerät, bei dem nur input_suspend wirklich das Laden stoppt. */
class FakeSysfs(private val present: Map<String, String>, private val effective: String) : RootShell {
    val files = HashMap(present)
    override val available = true
    override fun exec(command: String): Pair<Int, String> {
        if (command.contains("[ -e")) {
            return 0 to files.keys.filter { command.contains("[ -e $it ]") }.joinToString("\n")
        }
        val m = Regex("echo '(.*)' > (\\S+)").find(command) ?: return 1 to "?"
        val path = m.groupValues[2]
        if (path !in files) return 1 to "No such file"
        files[path] = m.groupValues[1]
        return 0 to ""
    }
    val charging: Boolean get() = files[effective] == "0"
}

class RootChargeControlTest {
    @Test fun detectsWorkingSwitch() {
        val fs = FakeSysfs(
            mapOf(
                "/sys/class/power_supply/battery/charging_enabled" to "1",
                "/sys/class/power_supply/battery/input_suspend" to "0",
            ),
            effective = "/sys/class/power_supply/battery/input_suspend",
        )
        val rc = RootChargeControl(fs)
        assertEquals(2, rc.findCandidates().size)
        val sw = rc.detect({ fs.charging }, settleMs = 1)
        assertEquals("/sys/class/power_supply/battery/input_suspend", sw?.path)
        assertTrue(fs.charging)
        assertTrue(rc.setCharging(false)); assertFalse(fs.charging)
        assertTrue(rc.setCharging(true)); assertTrue(fs.charging)
    }

    @Test fun noRootNoSwitch() {
        val rc = RootChargeControl(object : RootShell {
            override val available = false
            override fun exec(command: String) = 1 to ""
        })
        assertTrue(rc.findCandidates().isEmpty())
        assertFalse(rc.setCharging(false))
        assertNull(rc.active)
    }
}
