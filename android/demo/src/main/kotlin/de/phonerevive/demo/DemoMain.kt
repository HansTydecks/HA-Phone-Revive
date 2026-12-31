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

    // Einrichtungs-Modus wie im Wizard: Gerät mit HA-Benutzer selbst in HA einbinden
    arg("--ha-setup")?.let { url ->
        val c = de.phonerevive.core.ha.HaSetupClient(url)
        println("PROBE ${c.probe()}")
        try {
            c.login(arg("--ha-user") ?: "", arg("--ha-pass") ?: "")
            println("LOGIN ok")
            val r = c.addEspHome(arg("--setup-host") ?: "127.0.0.1", arg("--setup-port")?.toInt() ?: 6053, arg("--psk") ?: "", arg("--name") ?: "Demo")
            println("SETUP ${r.ok} ${r.entryId} ${r.message}")
            val ents = c.entities()
            println("ENTITIES ${ents.size}")
            de.phonerevive.core.ha.HaSetupClient.plugCandidates(ents, listOf("demo")).take(3).forEach { println("PLUG ${it.entityId}") }
            de.phonerevive.core.ha.HaSetupClient.powerCandidates(ents).take(3).forEach { println("POWER ${it.entityId}") }
        } catch (e: java.io.IOException) {
            println("ERROR ${e.message}")
        } finally {
            c.logout()
            println("LOGOUT")
        }
        return
    }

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
    registry.register(EntitySpec("update_url", "Update-Quelle", EntityKind.TEXT, textMaxLength = 255), "") { c ->
        if (c is Command.SetText) registry.update("update_url", c.value)
    }
    registry.register(EntitySpec("internet_reachable", "Internet erreichbar", EntityKind.BINARY_SENSOR, deviceClass = "problem"), false)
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
    // Aktionen wie in der App; der Test liest die Ausgabe "ACTION <name> <argumente>"
    fun printAction(name: String): (Map<String, Any>) -> Unit = { v -> println("ACTION $name ${v.toSortedMap()}"); System.out.flush() }
    registry.registerAction(DeviceAction("popup", listOf(
        ActionArg("titel", ArgType.STRING), ActionArg("text", ArgType.STRING), ActionArg("bild_url", ArgType.STRING),
        ActionArg("knoepfe", ArgType.STRING), ActionArg("dauer", ArgType.INT), ActionArg("bild_intervall", ArgType.INT),
        ActionArg("ton", ArgType.BOOL), ActionArg("id", ArgType.STRING)), printAction("popup")))
    registry.registerAction(DeviceAction("popup_schliessen", listOf(ActionArg("id", ArgType.STRING)), printAction("popup_schliessen")))
    registry.registerAction(DeviceAction("sms_senden", listOf(ActionArg("nummer", ArgType.STRING), ActionArg("text", ArgType.STRING)), printAction("sms_senden")))
    registry.registerAction(DeviceAction("sprachnachricht", listOf(ActionArg("sekunden", ArgType.INT), ActionArg("ziel", ArgType.STRING)), printAction("sprachnachricht")))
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
    if ("--voice" in args) enableVoice(registry, server)
    if ("--ble" in args) enableBle(server)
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

/**
 * Sprachassistent wie in der App (AssistCapability), aber mit Stille statt Mikrofon:
 * 1,5 s Audio, dann Ende des Streams. Die Ereignisse landen in Text-Sensoren.
 */
private fun enableVoice(registry: EntityRegistry, server: EspHomeApiServer) {
    registry.register(EntitySpec("voice_events", "Assist-Ereignisse", EntityKind.TEXT_SENSOR), "")
    registry.register(EntitySpec("assist_text", "Erkannt", EntityKind.TEXT_SENSOR), "")
    registry.register(EntitySpec("assist_response", "Antwort", EntityKind.TEXT_SENSOR), "")
    registry.register(EntitySpec("assist_tts_url", "Antwort-Audio", EntityKind.TEXT_SENSOR), "")
    registry.register(EntitySpec("announce_text", "Durchsage", EntityKind.TEXT_SENSOR), "")
    registry.register(EntitySpec("timers", "Timer", EntityKind.TEXT_SENSOR), "keine")
    val events = ArrayList<Int>()
    var continueConversation = false
    var conversationId = ""
    server.voiceAssistantEnabled = true
    server.voiceHandler = object : de.phonerevive.core.esphome.VoiceSatelliteHandler {
        override fun onPipelineStarted() {
            Thread {
                val chunk = ByteArray(1024)
                repeat(47) { server.sendVoiceAudio(chunk); Thread.sleep(32) }
                server.sendVoiceAudio(ByteArray(0), end = true)
            }.start()
        }
        override fun onStopListening() {}
        override fun onEvent(type: Int, data: Map<String, String>) {
            synchronized(events) { events += type; registry.update("voice_events", events.joinToString(",")) }
            when (type) {
                de.phonerevive.core.esphome.VoiceEvent.STT_END -> registry.update("assist_text", data["text"] ?: "")
                de.phonerevive.core.esphome.VoiceEvent.INTENT_END -> {
                    continueConversation = data["continue_conversation"] == "1"
                    conversationId = data["conversation_id"] ?: ""
                }
                // Wie in der App: nach einer Rückfrage sofort wieder zuhören
                de.phonerevive.core.esphome.VoiceEvent.RUN_END -> if (continueConversation) {
                    continueConversation = false
                    Thread { Thread.sleep(300); server.startVoicePipeline(conversationId) }.start()
                }
                de.phonerevive.core.esphome.VoiceEvent.TTS_START -> registry.update("assist_response", data["text"] ?: data["tts_input"] ?: "")
                de.phonerevive.core.esphome.VoiceEvent.TTS_END -> registry.update("assist_tts_url", data["url"] ?: "")
            }
        }
        override fun onTimerEvent(event: de.phonerevive.core.esphome.TimerEvent) {
            registry.update("timers", "${event.type}|${event.name}|${event.secondsLeft}")
        }
        override fun onAnnounce(mediaUrl: String, text: String, preannounceUrl: String, startConversation: Boolean) {
            registry.update("announce_text", "$text|$mediaUrl")
            Thread { Thread.sleep(300); server.announceFinished(true) }.start()
        }
    }
    registry.register(EntitySpec("assist_start", "Assist starten", EntityKind.BUTTON)) { c ->
        if (c is Command.Press) {
            synchronized(events) { events.clear() }
            server.startVoicePipeline()
        }
    }
}

/** BLE-Proxy wie in der App, aber mit einem simulierten Sensor „PR-Testsensor“ (AA:BB:CC:DD:EE:01). */
private fun enableBle(server: EspHomeApiServer) {
    server.bluetoothProxyEnabled = true
    val name = "PR-Testsensor".toByteArray()
    // Flags, vollständiger Name, Herstellerdaten (Firma 0x7FFE, 2 Bytes)
    val record = byteArrayOf(2, 0x01, 0x06, (name.size + 1).toByte(), 0x09) + name + byteArrayOf(5, 0xFF.toByte(), 0xFE.toByte(), 0x7F, 0x12, 0x34)
    var thread: Thread? = null
    server.bleScanner = object : de.phonerevive.core.esphome.BleScannerControl {
        override fun start(active: Boolean) {
            if (thread != null) return
            thread = Thread {
                var rssi = -60
                while (!Thread.currentThread().isInterrupted) {
                    server.publishBleAdvertisements(listOf(de.phonerevive.core.esphome.BleAdvertisement(0xAABBCCDDEE01L, rssi, 0, record)))
                    rssi = if (rssi < -50) rssi + 1 else -60
                    try { Thread.sleep(500) } catch (e: InterruptedException) { break }
                }
            }.apply { isDaemon = true; start() }
        }
        override fun stop() { thread?.interrupt(); thread = null }
    }
}

private const val TINY_JPEG = "/9j/4AAQSkZJRgABAQEASABIAAD/2wBDAP//////////////////////////////////////////////////////////////////////////////////////wgALCAABAAEBAREA/8QAFBABAAAAAAAAAAAAAAAAAAAAAP/aAAgBAQABPxA="
