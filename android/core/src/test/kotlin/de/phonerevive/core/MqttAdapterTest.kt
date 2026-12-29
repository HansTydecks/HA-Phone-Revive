package de.phonerevive.core

import de.phonerevive.core.entity.Command
import de.phonerevive.core.entity.EntityKind
import de.phonerevive.core.entity.EntityRegistry
import de.phonerevive.core.entity.EntitySpec
import de.phonerevive.core.entity.LightState
import de.phonerevive.core.mqtt.MqttAdapter
import de.phonerevive.core.mqtt.MqttLink
import de.phonerevive.core.mqtt.PahoMqttLink
import de.phonerevive.core.util.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FakeLink : MqttLink {
    val published = ArrayList<Triple<String, String, Boolean>>()
    val subs = HashMap<String, (String, ByteArray) -> Unit>()
    override var isConnected = false
    override fun connect(willTopic: String, willPayload: String, onConnected: () -> Unit) { isConnected = true; onConnected() }
    override fun publish(topic: String, payload: ByteArray, retain: Boolean) { published += Triple(topic, String(payload), retain) }
    override fun subscribe(topic: String, handler: (String, ByteArray) -> Unit) { subs[topic] = handler }
    override fun disconnect() { isConnected = false }
    fun deliver(topic: String, payload: String) = subs.filterKeys { PahoMqttLink.matches(it, topic) }.values.forEach { it(topic, payload.toByteArray()) }
    fun last(topic: String) = published.lastOrNull { it.first == topic }?.second
}

class MqttAdapterTest {
    @Test fun discoveryStatesAndCommands() {
        val reg = EntityRegistry()
        reg.register(EntitySpec("battery_level", "Akkustand", EntityKind.SENSOR, unit = "%", deviceClass = "battery"), 55f)
        var sw = false
        reg.register(EntitySpec("compute_allowed", "Rechnen erlaubt", EntityKind.SWITCH), false) { c -> sw = (c as Command.SetBool).value; reg.update("compute_allowed", sw) }
        var light: Command.SetLight? = null
        reg.register(EntitySpec("screen", "Bildschirm", EntityKind.LIGHT), LightState(true, 1f)) { c -> light = c as Command.SetLight }
        val link = FakeLink()
        val a = MqttAdapter(reg, link, "flur", "Flur", "Tab", "Samsung", "1.0")
        a.start()

        assertEquals("online", link.last("phonerevive/flur/status"))
        val cfg = Json.parseObject(link.last("homeassistant/sensor/flur/battery_level/config")!!)
        assertEquals("flur_battery_level", cfg["unique_id"])
        assertEquals("phonerevive/flur/battery_level/state", cfg["state_topic"])
        assertEquals("%", cfg["unit_of_measurement"])
        assertEquals("55", link.last("phonerevive/flur/battery_level/state"))
        assertEquals("OFF", link.last("phonerevive/flur/compute_allowed/state"))

        link.deliver("phonerevive/flur/compute_allowed/set", "ON")
        assertTrue(sw)
        assertEquals("ON", link.last("phonerevive/flur/compute_allowed/state"))

        link.deliver("phonerevive/flur/screen/set", """{"state":"ON","brightness":128}""")
        assertEquals(true, light?.on)
        assertEquals(128 / 255f, light?.brightness!!, 0.001f)

        reg.update("battery_level", 56f)
        assertEquals("56", link.last("phonerevive/flur/battery_level/state"))
    }

    @Test fun haBridgeOverMqtt() {
        val reg = EntityRegistry()
        val link = FakeLink()
        val a = MqttAdapter(reg, link, "flur", "Flur", "Tab", "Samsung", "1.0")
        var got: String? = null
        a.subscribeState("sensor.einspeisung") { got = it }
        a.start()
        link.deliver("homeassistant/statestream/sensor/einspeisung/state", "\"812.5\"")
        assertEquals("812.5", got)
        assertTrue(a.callAction("switch.turn_on", mapOf("entity_id" to "switch.ladestecker")))
        val action = Json.parseObject(link.last("phonerevive/flur/ha_action")!!)
        assertEquals("switch.turn_on", action["action"])
        a.stop()
        assertFalse(link.isConnected)
    }

    @Test fun topicMatching() {
        assertTrue(PahoMqttLink.matches("a/+/set", "a/b/set"))
        assertFalse(PahoMqttLink.matches("a/+/set", "a/b/c/set"))
        assertTrue(PahoMqttLink.matches("a/#", "a/b/c"))
    }
}
