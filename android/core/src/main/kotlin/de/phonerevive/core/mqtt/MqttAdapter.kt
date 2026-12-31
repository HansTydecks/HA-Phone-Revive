package de.phonerevive.core.mqtt

import de.phonerevive.core.entity.Command
import de.phonerevive.core.entity.EntityKind
import de.phonerevive.core.entity.EntityRegistry
import de.phonerevive.core.entity.EntitySpec
import de.phonerevive.core.entity.HomeAssistantBridge
import de.phonerevive.core.entity.LightState
import de.phonerevive.core.entity.MediaAction
import de.phonerevive.core.entity.MediaPlayerState
import de.phonerevive.core.util.Json
import de.phonerevive.core.util.Log
import java.util.concurrent.CopyOnWriteArrayList

/** Abstraktion über den MQTT-Client, damit der Adapter ohne Broker testbar ist. */
interface MqttLink {
    fun connect(willTopic: String, willPayload: String, onConnected: () -> Unit)
    fun publish(topic: String, payload: ByteArray, retain: Boolean)
    fun subscribe(topic: String, handler: (topic: String, payload: ByteArray) -> Unit)
    fun disconnect()
    val isConnected: Boolean
}

/**
 * Bildet das Entity-Modell auf MQTT mit Home-Assistant-Discovery ab.
 *
 * Topics:
 *  - `homeassistant/<komponente>/<node>/<object_id>/config`  Discovery (retained)
 *  - `phonerevive/<node>/status`                            online/offline (LWT)
 *  - `phonerevive/<node>/<object_id>/state`                 Zustand
 *  - `phonerevive/<node>/<object_id>/set`                   Befehle
 *  - `phonerevive/<node>/ha_action`                         Aktionswünsche an HA (Blueprint führt sie aus)
 *  - `<statestream>/<domain>/<objekt>/state`                HA-Zustände (Integration mqtt_statestream)
 */
class MqttAdapter(
    private val registry: EntityRegistry,
    private val link: MqttLink,
    private val node: String,
    private val deviceName: String,
    private val model: String,
    private val manufacturer: String,
    private val swVersion: String,
    private val discoveryPrefix: String = "homeassistant",
    private val statestreamPrefix: String = "homeassistant/statestream",
) : HomeAssistantBridge {

    private val base = "phonerevive/$node"
    private val availability = "$base/status"
    private val haSubscriptions = CopyOnWriteArrayList<Triple<String, String?, (String) -> Unit>>()
    @Volatile private var started = false

    override val connected: Boolean get() = link.isConnected

    private val stateListener = EntityRegistry.Listener { spec, state -> publishState(spec, state) }
    private val structureListener = EntityRegistry.StructureListener { if (link.isConnected) publishDiscovery() }

    fun start() {
        started = true
        registry.addListener(stateListener)
        registry.addStructureListener(structureListener)
        link.connect(availability, "offline") {
            link.publish(availability, "online".toByteArray(), true)
            link.subscribe("$base/+/set") { topic, payload -> onCommand(topic, String(payload, Charsets.UTF_8)) }
            link.subscribe("$discoveryPrefix/status") { _, payload ->
                // HA wurde neu gestartet: Discovery und Zustände erneut senden
                if (String(payload) == "online") republishAll()
            }
            haSubscriptions.forEach { subscribeHa(it) }
            republishAll()
        }
    }

    fun stop() {
        started = false
        registry.removeListener(stateListener)
        registry.removeStructureListener(structureListener)
        if (link.isConnected) link.publish(availability, "offline".toByteArray(), true)
        link.disconnect()
    }

    private fun republishAll() {
        publishDiscovery()
        registry.all().forEach { spec -> if (spec.kind != EntityKind.EVENT) publishState(spec, registry.state(spec.objectId)) }
    }

    // ---------- Discovery ----------

    internal fun component(spec: EntitySpec): String? = when (spec.kind) {
        EntityKind.SENSOR, EntityKind.TEXT_SENSOR -> "sensor"
        EntityKind.BINARY_SENSOR -> "binary_sensor"
        EntityKind.SWITCH -> "switch"
        EntityKind.NUMBER -> "number"
        EntityKind.SELECT -> "select"
        EntityKind.TEXT -> "text"
        EntityKind.BUTTON -> "button"
        EntityKind.LIGHT -> "light"
        EntityKind.CAMERA -> "camera"
        EntityKind.EVENT -> "event"
        EntityKind.MEDIA_PLAYER -> null // Über MQTT gibt es keinen Media-Player; Text-Entities übernehmen das.
    }

    private fun stateTopic(spec: EntitySpec) = "$base/${spec.objectId}/state"
    private fun commandTopic(spec: EntitySpec) = "$base/${spec.objectId}/set"

    internal fun discoveryPayload(spec: EntitySpec): Map<String, Any?> {
        val m = LinkedHashMap<String, Any?>()
        m["name"] = spec.name
        m["unique_id"] = "${node}_${spec.objectId}"
        m["object_id"] = "${node}_${spec.objectId}"
        m["availability_topic"] = availability
        if (spec.icon.isNotEmpty()) m["icon"] = spec.icon
        spec.category.mqtt?.let { m["entity_category"] = it }
        if (spec.deviceClass.isNotEmpty()) m["device_class"] = spec.deviceClass
        if (spec.disabledByDefault) m["enabled_by_default"] = false
        m["device"] = linkedMapOf(
            "identifiers" to listOf("phonerevive_$node"),
            "name" to deviceName,
            "model" to model,
            "manufacturer" to manufacturer,
            "sw_version" to swVersion,
        )
        when (spec.kind) {
            EntityKind.SENSOR -> {
                m["state_topic"] = stateTopic(spec)
                if (spec.unit.isNotEmpty()) m["unit_of_measurement"] = spec.unit
                spec.stateClass.mqtt?.let { m["state_class"] = it }
                if (spec.accuracy > 0) m["suggested_display_precision"] = spec.accuracy
            }
            EntityKind.TEXT_SENSOR -> m["state_topic"] = stateTopic(spec)
            EntityKind.BINARY_SENSOR -> { m["state_topic"] = stateTopic(spec); m["payload_on"] = "ON"; m["payload_off"] = "OFF" }
            EntityKind.SWITCH -> { m["state_topic"] = stateTopic(spec); m["command_topic"] = commandTopic(spec); m["payload_on"] = "ON"; m["payload_off"] = "OFF" }
            EntityKind.NUMBER -> {
                m["state_topic"] = stateTopic(spec); m["command_topic"] = commandTopic(spec)
                m["min"] = spec.min; m["max"] = spec.max; m["step"] = spec.step; m["mode"] = "slider"
                if (spec.unit.isNotEmpty()) m["unit_of_measurement"] = spec.unit
            }
            EntityKind.SELECT -> { m["state_topic"] = stateTopic(spec); m["command_topic"] = commandTopic(spec); m["options"] = spec.options }
            EntityKind.TEXT -> { m["state_topic"] = stateTopic(spec); m["command_topic"] = commandTopic(spec); m["max"] = spec.textMaxLength; if (spec.password) m["mode"] = "password" }
            EntityKind.BUTTON -> { m["command_topic"] = commandTopic(spec); m["payload_press"] = "PRESS" }
            EntityKind.LIGHT -> {
                m["schema"] = "json"; m["state_topic"] = stateTopic(spec); m["command_topic"] = commandTopic(spec)
                if (spec.dimmable) { m["brightness"] = true; m["supported_color_modes"] = listOf("brightness") }
                else m["supported_color_modes"] = listOf("onoff")
            }
            EntityKind.CAMERA -> m["topic"] = stateTopic(spec)
            EntityKind.EVENT -> { m["state_topic"] = stateTopic(spec); m["event_types"] = spec.options }
            EntityKind.MEDIA_PLAYER -> {}
        }
        return m
    }

    private fun publishDiscovery() {
        registry.all().forEach { spec ->
            val comp = component(spec) ?: return@forEach
            link.publish("$discoveryPrefix/$comp/$node/${spec.objectId}/config", Json.write(discoveryPayload(spec)).toByteArray(), true)
        }
    }

    // ---------- Zustände ----------

    internal fun encodeState(spec: EntitySpec, state: Any?): ByteArray? = when (spec.kind) {
        EntityKind.SENSOR -> (state as? Number)?.toFloat()?.takeIf { !it.isNaN() }?.let { formatNumber(it, spec.accuracy).toByteArray() }
            ?: "unknown".toByteArray()
        EntityKind.TEXT_SENSOR, EntityKind.SELECT, EntityKind.TEXT -> (state?.toString() ?: "").toByteArray()
        EntityKind.BINARY_SENSOR, EntityKind.SWITCH -> (if (state == true) "ON" else "OFF").toByteArray()
        EntityKind.NUMBER -> (state as? Number)?.let { formatNumber(it.toFloat(), 2).toByteArray() }
        EntityKind.LIGHT -> (state as? LightState)?.let {
            Json.write(mapOf("state" to if (it.on) "ON" else "OFF", "brightness" to Math.round(it.brightness * 255), "color_mode" to if (spec.dimmable) "brightness" else "onoff")).toByteArray()
        }
        EntityKind.EVENT -> (state as? String)?.let { Json.write(mapOf("event_type" to it)).toByteArray() }
        EntityKind.CAMERA -> state as? ByteArray
        EntityKind.MEDIA_PLAYER -> (state as? MediaPlayerState)?.let { it.state.name.lowercase().toByteArray() }
        EntityKind.BUTTON -> null
    }

    private fun formatNumber(v: Float, decimals: Int): String =
        if (v == Math.round(v).toFloat() && decimals == 0) Math.round(v).toString() else String.format(java.util.Locale.ROOT, "%.${maxOf(decimals, 1)}f", v)

    private fun publishState(spec: EntitySpec, state: Any?) {
        if (!link.isConnected) return
        val payload = encodeState(spec, state) ?: return
        // Events und Kamerabilder nicht behalten, damit HA sie nach Neustart nicht erneut auslöst
        val retain = spec.kind != EntityKind.EVENT && spec.kind != EntityKind.CAMERA
        link.publish(stateTopic(spec), payload, retain)
    }

    // ---------- Befehle ----------

    internal fun onCommand(topic: String, payload: String) {
        val objectId = topic.removePrefix("$base/").removeSuffix("/set")
        val spec = registry.byObjectId(objectId) ?: return
        val cmd: Command? = when (spec.kind) {
            EntityKind.SWITCH -> Command.SetBool(payload.equals("ON", true))
            EntityKind.NUMBER -> payload.toFloatOrNull()?.let { Command.SetNumber(it) }
            EntityKind.SELECT, EntityKind.TEXT -> Command.SetText(payload)
            EntityKind.BUTTON -> Command.Press
            EntityKind.LIGHT -> {
                val json = runCatching { Json.parseObject(payload) }.getOrNull()
                if (json == null) Command.SetLight(payload.equals("ON", true), null)
                else Command.SetLight(
                    (json["state"] as? String)?.equals("ON", true),
                    (json["brightness"] as? Number)?.toFloat()?.div(255f),
                )
            }
            EntityKind.MEDIA_PLAYER -> Command.Media(MediaAction.PLAY_URL, url = payload)
            else -> null
        }
        if (cmd != null) {
            try { registry.dispatch(objectId, cmd) } catch (e: Exception) { Log.w("Mqtt", "Befehl $objectId: $e") }
        }
    }

    // ---------- Rückkanal ----------

    override fun callAction(action: String, data: Map<String, String>): Boolean {
        if (!link.isConnected) return false
        link.publish("$base/ha_action", Json.write(mapOf("action" to action, "data" to data)).toByteArray(), false)
        return true
    }

    override fun fireEvent(event: String, data: Map<String, String>): Boolean {
        if (!link.isConnected) return false
        link.publish("$base/ha_event", Json.write(mapOf("event" to event, "data" to data)).toByteArray(), false)
        return true
    }

    override fun subscribeState(entityId: String, attribute: String?, callback: (String) -> Unit) {
        val sub = Triple(entityId, attribute, callback)
        haSubscriptions.add(sub)
        if (link.isConnected) subscribeHa(sub)
    }

    private fun subscribeHa(sub: Triple<String, String?, (String) -> Unit>) {
        val (entityId, attribute, cb) = sub
        val path = entityId.replace('.', '/')
        val topic = if (attribute == null) "$statestreamPrefix/$path/state" else "$statestreamPrefix/$path/$attribute"
        link.subscribe(topic) { _, payload -> cb(String(payload, Charsets.UTF_8).trim('"')) }
    }
}
