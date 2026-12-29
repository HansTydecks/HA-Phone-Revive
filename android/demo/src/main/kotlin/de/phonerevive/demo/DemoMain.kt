package de.phonerevive.demo

import de.phonerevive.core.entity.ActionArg
import de.phonerevive.core.entity.ArgType
import de.phonerevive.core.entity.Command
import de.phonerevive.core.entity.DeviceAction
import de.phonerevive.core.entity.EntityKind
import de.phonerevive.core.entity.EntityRegistry
import de.phonerevive.core.entity.EntitySpec
import de.phonerevive.core.entity.LightState
import de.phonerevive.core.esphome.DeviceIdentity
import de.phonerevive.core.esphome.EspHomeApiServer
import de.phonerevive.core.mqtt.MqttAdapter
import de.phonerevive.core.mqtt.PahoMqttLink
import de.phonerevive.core.util.Log
import java.util.Base64

/**
 * Demo-Satellit ohne Android. Dient für Integrationstests (aioesphomeapi, Mosquitto)
 * und zum Ausprobieren mit einem echten Home Assistant im selben Netz.
 *
 *   java -jar core.jar [--port 6053] [--psk BASE64] [--mqtt tcp://host:1883]
 */
fun main(args: Array<String>) {
    Log.minLevel = Log.DEBUG
    Log.addSink(Log.console)
    fun arg(name: String) = args.indexOf(name).takeIf { it >= 0 }?.let { args.getOrNull(it + 1) }
    val port = arg("--port")?.toInt() ?: 6053
    val psk = arg("--psk")?.let { Base64.getDecoder().decode(it) }
    val mqtt = arg("--mqtt")

    val registry = EntityRegistry()
    registry.register(EntitySpec("battery_level", "Akkustand", EntityKind.SENSOR, unit = "%", deviceClass = "battery", stateClass = de.phonerevive.core.entity.StateClass.MEASUREMENT), 55f)
    registry.register(EntitySpec("charge_request", "Ladewunsch", EntityKind.BINARY_SENSOR, deviceClass = "battery_charging"), false)
    registry.register(EntitySpec("app_version", "Version", EntityKind.TEXT_SENSOR, category = de.phonerevive.core.entity.EntityCategory.DIAGNOSTIC), "demo")
    registry.register(EntitySpec("compute_allowed", "Rechnen erlaubt", EntityKind.SWITCH, icon = "mdi:cpu-64-bit"), false) { c ->
        if (c is Command.SetBool) registry.update("compute_allowed", c.value)
    }
    registry.register(EntitySpec("charge_upper", "Obergrenze", EntityKind.NUMBER, unit = "%", min = 50f, max = 100f, step = 1f), 80f) { c ->
        if (c is Command.SetNumber) registry.update("charge_upper", c.value)
    }
    registry.register(EntitySpec("profile", "Profil", EntityKind.SELECT, options = listOf("wall_panel", "camera")), "wall_panel") { c ->
        if (c is Command.SetText) registry.update("profile", c.value)
    }
    registry.register(EntitySpec("say", "Sprachausgabe", EntityKind.TEXT), "") { c ->
        if (c is Command.SetText) registry.update("say", c.value)
    }
    registry.register(EntitySpec("screen", "Bildschirm", EntityKind.LIGHT), LightState(true, 0.5f)) { c ->
        if (c is Command.SetLight) {
            val old = registry.state("screen") as LightState
            registry.update("screen", LightState(c.on ?: old.on, c.brightness ?: old.brightness))
        }
    }
    registry.register(EntitySpec("reload", "Neu laden", EntityKind.BUTTON)) { c -> if (c is Command.Press) registry.fireEvent("touch", "pressed") }
    registry.register(EntitySpec("touch", "Berührung", EntityKind.EVENT, options = listOf("pressed")))
    registry.register(EntitySpec("camera", "Kamera", EntityKind.CAMERA))
    registry.registerAction(DeviceAction("send_ir", listOf(ActionArg("frequency", ArgType.INT), ActionArg("pattern", ArgType.STRING))) { v ->
        registry.update("say", "IR ${v["frequency"]} ${v["pattern"]}")
    })

    // Rückkanal testen: Gerät ruft eine HA-Aktion auf und spiegelt einen HA-Zustand
    val bridges = ArrayList<de.phonerevive.core.entity.HomeAssistantBridge>()
    val bridge = de.phonerevive.core.entity.CompositeBridge(bridges)
    registry.register(EntitySpec("ha_action_test", "HA-Aktion auslösen", EntityKind.BUTTON)) { c ->
        if (c is de.phonerevive.core.entity.Command.Press) bridge.callAction("input_boolean.toggle", mapOf("entity_id" to "input_boolean.demo"))
    }
    registry.register(EntitySpec("ha_echo", "HA-Zustand", EntityKind.TEXT_SENSOR), "")

    val identity = DeviceIdentity("demo-satellit", "Demo Satellit", "02:00:00:00:00:01", "Demo", "PhoneRevive", "0.0-demo")
    val server = EspHomeApiServer(registry, identity, psk, port)
    // Kleines Test-JPEG (1x1 Pixel)
    server.cameraProvider = de.phonerevive.core.esphome.CameraProvider { Base64.getDecoder().decode(TINY_JPEG) }
    bridges += server
    server.start()
    println("READY port=${server.boundPort}")

    if (mqtt != null) {
        val adapter = MqttAdapter(registry, PahoMqttLink(mqtt, "demo-satellit", null, null), "demo-satellit", "Demo Satellit", "Demo", "PhoneRevive", "0.0-demo")
        bridges += adapter
        adapter.start()
        println("MQTT gestartet")
    }

    bridge.subscribeState("input_boolean.demo") { registry.update("ha_echo", it) }

    var level = 55f
    while (true) {
        Thread.sleep(1000)
        level = if (level >= 80f) 20f else level + 1f
        registry.update("battery_level", level)
    }
}

private const val TINY_JPEG = "/9j/4AAQSkZJRgABAQEASABIAAD/2wBDAP//////////////////////////////////////////////////////////////////////////////////////wgALCAABAAEBAREA/8QAFBABAAAAAAAAAAAAAAAAAAAAAP/aAAgBAQABPxA="
