package de.phonerevive.core.runtime

import de.phonerevive.core.battery.BatterySnapshot
import de.phonerevive.core.compute.BoincProjects
import de.phonerevive.core.compute.BoincStatus
import de.phonerevive.core.compute.ComputeDecision
import de.phonerevive.core.compute.ComputeGuard
import de.phonerevive.core.compute.ComputeMode
import de.phonerevive.core.compute.ComputeSettings
import de.phonerevive.core.compute.SolarSurplusDetector
import de.phonerevive.core.entity.Command
import de.phonerevive.core.entity.EntityCategory
import de.phonerevive.core.entity.EntityKind
import de.phonerevive.core.entity.EntityRegistry
import de.phonerevive.core.entity.EntitySpec
import de.phonerevive.core.entity.HomeAssistantBridge
import de.phonerevive.core.entity.StateClass
import de.phonerevive.core.util.KeyValueStore
import de.phonerevive.core.util.Log

/** Die Rechen-Engine der Plattform (auf Android: BOINC-Client als Unterprozess). */
interface ComputeEngine {
    val available: Boolean
    val unavailableReason: String
    fun ensureStarted(): Boolean
    fun run(cpuPercent: Int)
    fun pause()
    fun status(): BoincStatus?
    /** Meldet Projekt mit URL und Konto-Schlüssel an. */
    fun attach(url: String, accountKey: String, name: String): Boolean
    fun reportDevice(battery: BatterySnapshot, userActive: Boolean) {}
    fun shutdown()
}

/**
 * PV-Überschuss erkennen und entscheiden, ob gerechnet wird.
 *
 * Die Regel ist fest eingebaut: Das Gerät abonniert selbst den Überschuss-Sensor aus HA
 * (z. B. Einspeiseleistung) und rechnet nach Hysterese. Zusätzlich kann HA per Schalter
 * "Rechnen erlaubt" sperren, z. B. aus dem Blueprint für gestaffeltes Zuschalten.
 */
class ComputeManager(
    private val registry: EntityRegistry,
    private val store: KeyValueStore,
    private val bridge: HomeAssistantBridge,
    private val engine: ComputeEngine,
) {
    val detector = SolarSurplusDetector(
        startWatts = store.getFloat("pv.start_w", 300f),
        stopWatts = store.getFloat("pv.stop_w", 100f),
        startDelayMs = store.getInt("pv.start_min", 10) * 60_000L,
        stopDelayMs = store.getInt("pv.stop_min", 5) * 60_000L,
        invert = store.getBool("pv.invert", false),
    )
    val guard = ComputeGuard(
        ComputeSettings(
            mode = ComputeMode.fromId(store.getString("compute.mode", ComputeMode.SOLAR.id)),
            maxTempC = store.getFloat("compute.max_temp", 40f),
            cpuPercent = store.getInt("compute.cpu", 100),
        ),
    )
    @Volatile var haAllowed: Boolean = store.getBool("compute.allowed", true)
        private set
    @Volatile var lastDecision: ComputeDecision? = null
        private set
    @Volatile private var running = false
    @Volatile var userActive: () -> Boolean = { false }
    @Volatile var cameraActive: () -> Boolean = { false }

    val surplusEntity: String get() = store.getString("pv.entity", "")

    fun registerEntities() {
        registry.register(EntitySpec("pv_surplus", "PV-Überschuss", EntityKind.BINARY_SENSOR, icon = "mdi:solar-power-variant"), false)
        registry.register(EntitySpec("pv_power", "PV-Überschuss Leistung", EntityKind.SENSOR, unit = "W", deviceClass = "power", stateClass = StateClass.MEASUREMENT, category = EntityCategory.DIAGNOSTIC))
        registry.register(EntitySpec("pv_entity", "Überschuss-Sensor (Entity-ID)", EntityKind.TEXT, icon = "mdi:transmission-tower-export", category = EntityCategory.CONFIG), surplusEntity) { c ->
            if (c is Command.SetText) { store.putString("pv.entity", c.value.trim()); registry.update("pv_entity", c.value.trim()); subscribeSurplus() }
        }
        number("pv_start_w", "PV Startschwelle", "pv.start_w", 300f, 0f, 5000f, 50f, "W") { detector.startWatts = it }
        number("pv_stop_w", "PV Stoppschwelle", "pv.stop_w", 100f, -2000f, 5000f, 50f, "W") { detector.stopWatts = it }
        number("pv_start_min", "PV Startverzögerung", "pv.start_min", 10f, 0f, 60f, 1f, "min") { detector.startDelayMs = (it * 60_000).toLong() }
        number("pv_stop_min", "PV Stoppverzögerung", "pv.stop_min", 5f, 0f, 60f, 1f, "min") { detector.stopDelayMs = (it * 60_000).toLong() }
        registry.register(EntitySpec("pv_invert", "Sensor zeigt Netzbezug", EntityKind.SWITCH, icon = "mdi:swap-vertical", category = EntityCategory.CONFIG), detector.invert) { c ->
            if (c is Command.SetBool) { detector.invert = c.value; store.putBool("pv.invert", c.value); registry.update("pv_invert", c.value) }
        }

        val modes = ComputeMode.values().map { it.label }
        registry.register(EntitySpec("compute_mode", "Rechenmodus", EntityKind.SELECT, options = modes, icon = "mdi:cpu-64-bit", category = EntityCategory.CONFIG), guard.settings.mode.label) { c ->
            if (c is Command.SetText) {
                val m = ComputeMode.fromId(c.value)
                guard.settings = guard.settings.copy(mode = m); store.putString("compute.mode", m.id)
                registry.update("compute_mode", m.label); evaluate()
            }
        }
        registry.register(EntitySpec("compute_allowed", "Rechnen erlaubt", EntityKind.SWITCH, icon = "mdi:hand-back-right-off"), haAllowed) { c ->
            if (c is Command.SetBool) { haAllowed = c.value; store.putBool("compute.allowed", c.value); registry.update("compute_allowed", c.value); evaluate() }
        }
        number("compute_cpu", "CPU-Anteil", "compute.cpu", 100f, 10f, 100f, 10f, "%") { guard.settings = guard.settings.copy(cpuPercent = it.toInt()) }
        number("compute_max_temp", "Max. Temperatur Rechnen", "compute.max_temp", 40f, 30f, 50f, 1f, "°C") { guard.settings = guard.settings.copy(maxTempC = it) }

        val projects = BoincProjects.ALL.map { it.name }
        val current = BoincProjects.byId(store.getString("boinc.project", "einstein"))?.name ?: projects[0]
        registry.register(EntitySpec("compute_project", "BOINC-Projekt", EntityKind.SELECT, options = projects, icon = "mdi:flask", category = EntityCategory.CONFIG), current) { c ->
            if (c is Command.SetText) {
                val p = BoincProjects.ALL.firstOrNull { it.name == c.value } ?: return@register
                store.putString("boinc.project", p.id); registry.update("compute_project", p.name); attachIfConfigured()
            }
        }
        registry.register(EntitySpec("compute_account_key", "BOINC Konto-Schlüssel", EntityKind.TEXT, icon = "mdi:key", category = EntityCategory.CONFIG, password = true),
            if (store.getString("boinc.key", "").isEmpty()) "" else "••••••") { c ->
            if (c is Command.SetText && c.value.isNotBlank() && c.value != "••••••") {
                store.putString("boinc.key", c.value.trim()); registry.update("compute_account_key", "••••••"); attachIfConfigured()
            }
        }
        registry.register(EntitySpec("compute_running", "Rechnet", EntityKind.BINARY_SENSOR, deviceClass = "running"), false)
        registry.register(EntitySpec("compute_reason", "Rechenstatus", EntityKind.TEXT_SENSOR, icon = "mdi:information-outline"))
        registry.register(EntitySpec("compute_tasks", "Aktive Arbeitspakete", EntityKind.SENSOR, icon = "mdi:format-list-checks", stateClass = StateClass.MEASUREMENT))
        registry.register(EntitySpec("compute_progress", "Fortschritt", EntityKind.SENSOR, unit = "%", accuracy = 1, icon = "mdi:progress-clock", stateClass = StateClass.MEASUREMENT))
        registry.register(EntitySpec("compute_credit", "BOINC-Credits", EntityKind.SENSOR, icon = "mdi:star-circle", stateClass = StateClass.TOTAL_INCREASING, accuracy = 0))
        if (!engine.available) registry.update("compute_reason", "Nicht verfügbar: ${engine.unavailableReason}")
        subscribeSurplus()
    }

    private fun number(id: String, name: String, key: String, def: Float, min: Float, max: Float, step: Float, unit: String, apply: (Float) -> Unit) {
        registry.register(EntitySpec(id, name, EntityKind.NUMBER, unit = unit, min = min, max = max, step = step, category = EntityCategory.CONFIG), store.getFloat(key, def)) { c ->
            if (c is Command.SetNumber) { store.putFloat(key, c.value); apply(c.value); registry.update(id, c.value); evaluate() }
        }
    }

    private var subscribedEntity: String? = null

    fun subscribeSurplus() {
        val e = surplusEntity
        if (e.isEmpty() || e == subscribedEntity) return
        subscribedEntity = e
        bridge.subscribeState(e) { state ->
            if (surplusEntity != e) return@subscribeState
            onSurplusPower(state.replace(',', '.').toFloatOrNull() ?: Float.NaN)
        }
    }

    /** Neuer Leistungswert des Überschuss-Sensors (W). */
    fun onSurplusPower(watts: Float) {
        val surplus = detector.update(watts)
        if (!watts.isNaN()) registry.update("pv_power", if (detector.invert) -watts else watts)
        registry.update("pv_surplus", surplus)
        evaluate()
    }

    val surplus: Boolean get() = detector.evaluateStale()

    private var lastBattery: BatterySnapshot? = null

    fun onBattery(b: BatterySnapshot) {
        lastBattery = b
        evaluate()
    }

    @Synchronized
    fun evaluate() {
        val b = lastBattery ?: return
        registry.update("pv_surplus", surplus)
        if (!engine.available) {
            registry.update("compute_running", false)
            registry.update("compute_reason", "Nicht verfügbar: ${engine.unavailableReason}")
            return
        }
        val d = guard.decide(haAllowed, surplus, b, userActive(), cameraActive())
        lastDecision = d
        try {
            if (d.run) {
                if (engine.ensureStarted()) { engine.run(d.cpuPercent); running = true }
            } else if (running) {
                engine.pause(); running = false
            }
        } catch (e: Exception) {
            Log.w("Compute", "Engine-Fehler: $e")
        }
        registry.update("compute_running", running)
        registry.update("compute_reason", d.reason + if (d.run) " (${d.cpuPercent} % CPU)" else "")
    }

    fun attachIfConfigured() {
        val key = store.getString("boinc.key", "")
        val p = BoincProjects.byId(store.getString("boinc.project", "einstein")) ?: return
        if (key.isEmpty() || !engine.available) return
        Thread {
            if (engine.ensureStarted() && engine.attach(p.url, key, p.name)) Log.i("Compute", "Bei ${p.name} angemeldet")
        }.start()
    }

    /** Regelmäßig aufrufen (z. B. alle 60 s): Statuswerte aktualisieren und Gerätedaten melden. */
    fun tick() {
        evaluate()
        if (!engine.available) return
        lastBattery?.let { runCatching { engine.reportDevice(it, userActive()) } }
        if (!running) return
        val st = runCatching { engine.status() }.getOrNull() ?: return
        registry.update("compute_tasks", st.activeTasks.toFloat())
        registry.update("compute_progress", st.avgProgress * 100f)
        registry.update("compute_credit", st.totalCredit.toFloat())
    }
}
