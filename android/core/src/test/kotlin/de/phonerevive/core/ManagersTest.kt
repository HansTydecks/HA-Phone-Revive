package de.phonerevive.core

import de.phonerevive.core.battery.BatterySnapshot
import de.phonerevive.core.compute.BoincStatus
import de.phonerevive.core.entity.Command
import de.phonerevive.core.entity.EntityRegistry
import de.phonerevive.core.entity.HomeAssistantBridge
import de.phonerevive.core.runtime.BatteryManager
import de.phonerevive.core.runtime.ComputeEngine
import de.phonerevive.core.runtime.ComputeManager
import de.phonerevive.core.util.MemoryStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FakeBridge : HomeAssistantBridge {
    val calls = ArrayList<Pair<String, Map<String, String>>>()
    val subs = HashMap<String, (String) -> Unit>()
    override var connected = true
    override fun callAction(action: String, data: Map<String, String>): Boolean { calls += action to data; return true }
    override fun subscribeState(entityId: String, attribute: String?, callback: (String) -> Unit) { subs[entityId] = callback }
}

class FakeEngine : ComputeEngine {
    var running = false; var cpu = 0; var attached: String? = null
    override val available = true
    override val unavailableReason = ""
    override fun ensureStarted() = true
    override fun run(cpuPercent: Int) { running = true; cpu = cpuPercent }
    override fun pause() { running = false }
    override fun status() = BoincStatus("always", 0, 2, 0.5f, 123.0, listOf("Einstein@Home"))
    override fun attach(url: String, accountKey: String, name: String): Boolean { attached = "$url|$accountKey"; return true }
    override fun shutdown() {}
}

class ManagersTest {
    @Test fun batteryManagerSwitchesPlugThroughHa() {
        val reg = EntityRegistry(); val bridge = FakeBridge(); var now = 0L
        val bm = BatteryManager(reg, MemoryStore(), bridge, null) { now }
        bm.registerEntities()
        reg.dispatch("charge_plug_entity", Command.SetText("switch.tablet_flur"))
        bm.onBattery(BatterySnapshot(15, false, false, 25f))
        assertEquals("switch.turn_on" to mapOf("entity_id" to "switch.tablet_flur"), bridge.calls.last())
        assertEquals(true, reg.state("charge_request"))
        bm.onBattery(BatterySnapshot(50, true, true, 25f))
        assertEquals("keine doppelten Befehle", 1, bridge.calls.size)
        bm.onBattery(BatterySnapshot(80, true, true, 25f))
        assertEquals("switch.turn_off", bridge.calls.last().first)
        assertEquals(false, reg.state("charge_request"))
        now += 11 * 60_000L
        bm.onBattery(BatterySnapshot(79, true, false, 25f))
        assertEquals("nach 10 min bestätigt", 3, bridge.calls.size)
    }

    @Test fun batteryLimitsFromHa() {
        val reg = EntityRegistry(); val store = MemoryStore()
        val bm = BatteryManager(reg, store, FakeBridge(), null)
        bm.registerEntities()
        reg.dispatch("charge_upper", Command.SetNumber(70f))
        assertEquals(70, bm.policy.settings.upper)
        assertEquals(70, store.getInt("charge.upper", 0))
        reg.dispatch("charge_lower", Command.SetNumber(75f)) // ungültig, wird ignoriert
        assertEquals(20, bm.policy.settings.lower)
        reg.dispatch("charge_mode", Command.SetText("Solar"))
        assertEquals("SOLAR", store.getString("charge.mode", ""))
    }

    @Test fun computeRunsOnSurplusFromHaSensor() {
        val reg = EntityRegistry(); val bridge = FakeBridge(); val engine = FakeEngine(); val store = MemoryStore()
        store.putInt("pv.start_min", 0); store.putInt("pv.stop_min", 0)
        val cm = ComputeManager(reg, store, bridge, engine)
        cm.registerEntities()
        reg.dispatch("pv_entity", Command.SetText("sensor.einspeisung"))
        cm.onBattery(BatterySnapshot(70, true, true, 30f))
        assertFalse(engine.running)
        bridge.subs["sensor.einspeisung"]!!("650")
        assertTrue(engine.running)
        assertEquals(true, reg.state("compute_running"))
        assertEquals(true, reg.state("pv_surplus"))
        reg.dispatch("compute_allowed", Command.SetBool(false))
        assertFalse("HA-Sperre", engine.running)
        reg.dispatch("compute_allowed", Command.SetBool(true))
        assertTrue(engine.running)
        bridge.subs["sensor.einspeisung"]!!("20")
        assertFalse(engine.running)
        cm.tick()
        reg.dispatch("compute_account_key", Command.SetText("abc123"))
        Thread.sleep(200)
        assertEquals("https://einsteinathome.org/|abc123", engine.attached)
        assertEquals("••••••", reg.state("compute_account_key"))
    }
}
