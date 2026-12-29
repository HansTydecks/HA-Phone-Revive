package de.phonerevive.core.runtime

import de.phonerevive.core.battery.BatterySnapshot
import de.phonerevive.core.battery.ChargeMode
import de.phonerevive.core.battery.ChargePolicy
import de.phonerevive.core.battery.ChargeSettings
import de.phonerevive.core.battery.RootChargeControl
import de.phonerevive.core.entity.Command
import de.phonerevive.core.entity.EntityCategory
import de.phonerevive.core.entity.EntityKind
import de.phonerevive.core.entity.EntityRegistry
import de.phonerevive.core.entity.EntitySpec
import de.phonerevive.core.entity.HomeAssistantBridge
import de.phonerevive.core.entity.StateClass
import de.phonerevive.core.util.KeyValueStore
import de.phonerevive.core.util.Log

/**
 * Akku-Manager: meldet Akkuwerte, entscheidet über das Laden (20–80 %) und setzt es um.
 *
 * Umsetzung, in dieser Reihenfolge:
 *  1. Root: Kernel-Ladeschalter (funktioniert auch ohne HA)
 *  2. Steckdose: Die App ruft selbst `switch.turn_on/off` für die eingetragene HA-Entity auf
 *  3. Immer: Entity "Ladewunsch", die der Blueprint `phone_revive_akku` auswerten kann
 */
class BatteryManager(
    private val registry: EntityRegistry,
    private val store: KeyValueStore,
    private val bridge: HomeAssistantBridge,
    private val root: RootChargeControl?,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    val policy = ChargePolicy(loadSettings())
    @Volatile var solarSurplus: () -> Boolean = { false }
    @Volatile var last: BatterySnapshot? = null
        private set
    private var lastPlugCommand: Boolean? = null
    private var lastPlugCommandAt = 0L

    var plugEntity: String
        get() = store.getString("charge.plug_entity", "")
        set(v) { store.putString("charge.plug_entity", v.trim()); lastPlugCommand = null }

    private fun loadSettings() = runCatching {
        ChargeSettings(
            lower = store.getInt("charge.lower", 20),
            upper = store.getInt("charge.upper", 80),
            mode = ChargeMode.values().firstOrNull { it.name == store.getString("charge.mode", "RANGE") } ?: ChargeMode.RANGE,
        )
    }.getOrDefault(ChargeSettings())

    private fun saveSettings(s: ChargeSettings) {
        store.putInt("charge.lower", s.lower); store.putInt("charge.upper", s.upper); store.putString("charge.mode", s.mode.name)
        policy.settings = s
        last?.let { onBattery(it) }
    }

    fun registerEntities() {
        registry.register(EntitySpec("battery_level", "Akkustand", EntityKind.SENSOR, unit = "%", deviceClass = "battery", stateClass = StateClass.MEASUREMENT))
        registry.register(EntitySpec("battery_temperature", "Akkutemperatur", EntityKind.SENSOR, unit = "°C", deviceClass = "temperature", accuracy = 1, stateClass = StateClass.MEASUREMENT))
        registry.register(EntitySpec("battery_voltage", "Akkuspannung", EntityKind.SENSOR, unit = "V", deviceClass = "voltage", accuracy = 2, stateClass = StateClass.MEASUREMENT, category = EntityCategory.DIAGNOSTIC))
        registry.register(EntitySpec("battery_health", "Akkuzustand", EntityKind.TEXT_SENSOR, icon = "mdi:battery-heart-variant", category = EntityCategory.DIAGNOSTIC))
        registry.register(EntitySpec("power_plugged", "Netzteil", EntityKind.BINARY_SENSOR, deviceClass = "plug"))
        registry.register(EntitySpec("battery_charging", "Lädt", EntityKind.BINARY_SENSOR, deviceClass = "battery_charging"))
        registry.register(EntitySpec("charge_request", "Ladewunsch", EntityKind.BINARY_SENSOR, deviceClass = "power", icon = "mdi:power-plug-battery"))
        registry.register(EntitySpec("charge_reason", "Ladesteuerung", EntityKind.TEXT_SENSOR, icon = "mdi:information-outline"))
        registry.register(EntitySpec("charge_warning", "Akku-Warnung", EntityKind.TEXT_SENSOR, icon = "mdi:alert"), "")
        registry.register(EntitySpec("charge_method", "Lademethode", EntityKind.TEXT_SENSOR, icon = "mdi:cog", category = EntityCategory.DIAGNOSTIC))

        val s = policy.settings
        registry.register(EntitySpec("charge_lower", "Untergrenze", EntityKind.NUMBER, unit = "%", min = 5f, max = 60f, step = 5f, icon = "mdi:battery-20", category = EntityCategory.CONFIG), s.lower.toFloat()) { c ->
            if (c is Command.SetNumber) runCatching { saveSettings(policy.settings.copy(lower = c.value.toInt())) }
                .onSuccess { registry.update("charge_lower", c.value) }
                .onFailure { Log.w("Battery", "Ungültige Untergrenze ${c.value}") }
        }
        registry.register(EntitySpec("charge_upper", "Obergrenze", EntityKind.NUMBER, unit = "%", min = 50f, max = 100f, step = 5f, icon = "mdi:battery-80", category = EntityCategory.CONFIG), s.upper.toFloat()) { c ->
            if (c is Command.SetNumber) runCatching { saveSettings(policy.settings.copy(upper = c.value.toInt())) }
                .onSuccess { registry.update("charge_upper", c.value) }
                .onFailure { Log.w("Battery", "Ungültige Obergrenze ${c.value}") }
        }
        val modes = listOf("Bereich", "Solar", "Netzbetrieb")
        registry.register(EntitySpec("charge_mode", "Lademodus", EntityKind.SELECT, options = modes, icon = "mdi:solar-power", category = EntityCategory.CONFIG), modes[s.mode.ordinal]) { c ->
            if (c is Command.SetText) {
                val i = modes.indexOf(c.value)
                if (i >= 0) { saveSettings(policy.settings.copy(mode = ChargeMode.values()[i])); registry.update("charge_mode", c.value) }
            }
        }
        registry.register(EntitySpec("charge_plug_entity", "Steckdose (Entity-ID)", EntityKind.TEXT, icon = "mdi:power-socket-de", category = EntityCategory.CONFIG), plugEntity) { c ->
            if (c is Command.SetText) { plugEntity = c.value; registry.update("charge_plug_entity", plugEntity); last?.let { onBattery(it) } }
        }
        registry.update("charge_method", method())
    }

    fun method(): String = when {
        root?.active != null -> "Root: ${root.active!!.path}"
        plugEntity.isNotEmpty() -> "Steckdose: $plugEntity"
        else -> "Ladewunsch (Blueprint)"
    }

    /** Neuer Akkustand von der Plattform. */
    fun onBattery(b: BatterySnapshot) {
        last = b
        registry.update("battery_level", b.level.toFloat())
        if (!b.temperatureC.isNaN()) registry.update("battery_temperature", b.temperatureC)
        if (b.voltageMv > 0) registry.update("battery_voltage", b.voltageMv / 1000f)
        registry.update("battery_health", b.health)
        registry.update("power_plugged", b.plugged)
        registry.update("battery_charging", b.charging)

        val d = policy.decide(b, solarSurplus())
        registry.update("charge_request", d.wantCharge)
        registry.update("charge_reason", d.reason)
        registry.update("charge_warning", d.warnings.joinToString("; "))
        registry.update("charge_method", method())
        actuate(d.wantCharge)
    }

    private fun actuate(want: Boolean) {
        if (root?.active != null) {
            root.setCharging(want)
            return
        }
        val plug = plugEntity
        if (plug.isEmpty() || !bridge.connected) return
        val now = clock()
        // Nur bei Änderung schalten, aber alle 10 Minuten bestätigen (falls jemand von Hand geschaltet hat)
        if (lastPlugCommand == want && now - lastPlugCommandAt < 10 * 60_000L) return
        val domain = plug.substringBefore('.', "switch")
        val action = "$domain.${if (want) "turn_on" else "turn_off"}"
        if (bridge.callAction(action, mapOf("entity_id" to plug))) {
            lastPlugCommand = want
            lastPlugCommandAt = now
            Log.i("Battery", "$action $plug")
        }
    }
}
