package de.phonerevive.core.compute

import de.phonerevive.core.battery.BatterySnapshot

enum class ComputeMode(val id: String, val label: String) {
    OFF("off", "Aus"),
    SOLAR("solar", "Bei PV-Überschuss"),
    ALWAYS("always", "Immer");

    companion object {
        fun fromId(id: String) = values().firstOrNull { it.id == id || it.label == id } ?: OFF
    }
}

data class ComputeSettings(
    val mode: ComputeMode = ComputeMode.SOLAR,
    val maxTempC: Float = 40f,
    /** Ohne Netzteil nur oberhalb dieses Ladestands rechnen. */
    val minLevelUnplugged: Int = 50,
    /** Anteil der CPU-Kerne (1..100 %). */
    val cpuPercent: Int = 100,
    /** Pausieren, solange jemand das Display bedient. */
    val pauseWhileInUse: Boolean = true,
)

data class ComputeDecision(val run: Boolean, val cpuPercent: Int, val reason: String)

/**
 * Lokale Wächter fürs Rechnen. Sie haben immer Vorrang vor HA: auch wenn HA "Rechnen erlaubt"
 * setzt, wird bei Hitze, leerem Akku oder Bedienung pausiert.
 */
class ComputeGuard(@Volatile var settings: ComputeSettings = ComputeSettings()) {
    fun decide(
        haAllowed: Boolean,
        solarSurplus: Boolean,
        battery: BatterySnapshot,
        userActive: Boolean,
        cameraActive: Boolean,
    ): ComputeDecision {
        val s = settings
        val wanted = when (s.mode) {
            ComputeMode.OFF -> return ComputeDecision(false, 0, "Rechnen aus")
            ComputeMode.ALWAYS -> true
            ComputeMode.SOLAR -> solarSurplus
        }
        if (!haAllowed) return ComputeDecision(false, 0, "In Home Assistant gesperrt")
        if (!wanted) return ComputeDecision(false, 0, "Kein PV-Überschuss")
        if (!battery.temperatureC.isNaN() && battery.temperatureC >= s.maxTempC) {
            return ComputeDecision(false, 0, "Zu warm (${"%.1f".format(battery.temperatureC)} °C)")
        }
        if (!battery.plugged && battery.level < s.minLevelUnplugged) return ComputeDecision(false, 0, "Akku unter ${s.minLevelUnplugged} % ohne Netzteil")
        if (s.pauseWhileInUse && userActive) return ComputeDecision(false, 0, "Display wird bedient")
        // Mit laufender Kamera nur die Hälfte der Kerne, damit Stream und Bewegungserkennung flüssig bleiben
        val cpu = if (cameraActive) minOf(s.cpuPercent, 50) else s.cpuPercent
        // Bei warmem Akku drosseln
        val throttled = if (!battery.temperatureC.isNaN() && battery.temperatureC >= s.maxTempC - 3) minOf(cpu, 50) else cpu
        return ComputeDecision(true, throttled.coerceIn(10, 100), if (s.mode == ComputeMode.ALWAYS) "Dauerbetrieb" else "PV-Überschuss")
    }
}
