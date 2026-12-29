package de.phonerevive.core.battery

/** Momentaufnahme des Akkus. */
data class BatterySnapshot(
    /** Ladestand 0..100 */
    val level: Int,
    /** Netzteil angeschlossen (unabhängig davon, ob gerade geladen wird). */
    val plugged: Boolean,
    /** Akku wird tatsächlich geladen. */
    val charging: Boolean,
    /** Temperatur in °C (NaN wenn unbekannt). */
    val temperatureC: Float,
    val voltageMv: Int = 0,
    val health: String = "unknown",
)

enum class ChargeMode {
    /** Hält den Akku zwischen Unter- und Obergrenze. */
    RANGE,
    /** Wie RANGE, aber ohne PV-Überschuss nur knapp über der Untergrenze. */
    SOLAR,
    /** Akku entfernt oder Netzbetrieb gewollt: immer Strom. */
    ALWAYS_ON,
}

data class ChargeSettings(
    val lower: Int = 20,
    val upper: Int = 80,
    val mode: ChargeMode = ChargeMode.RANGE,
    /** Über dieser Temperatur wird nie geladen. */
    val maxChargeTempC: Float = 45f,
    /** Ab dieser Temperatur gibt es eine Warnung. */
    val warnTempC: Float = 42f,
    /** Puffer über der Untergrenze im Solar-Modus ohne Sonne. */
    val solarIdleBuffer: Int = 10,
) {
    init {
        require(lower in 5..95 && upper in 10..100 && lower < upper) { "Ungültige Ladegrenzen $lower/$upper" }
    }
}

data class ChargeDecision(val wantCharge: Boolean, val reason: String, val warnings: List<String>)

/**
 * Entscheidet, ob Strom fließen soll. Hysterese: unter der Untergrenze an, über der Obergrenze aus,
 * dazwischen bleibt der letzte Zustand. Übertemperatur schaltet immer ab.
 */
class ChargePolicy(@Volatile var settings: ChargeSettings = ChargeSettings()) {
    @Volatile var lastDecision: Boolean? = null
        private set

    fun decide(b: BatterySnapshot, solarSurplus: Boolean = false): ChargeDecision {
        val s = settings
        val warnings = ArrayList<String>()
        if (!b.temperatureC.isNaN() && b.temperatureC >= s.warnTempC) warnings += "Akku warm: ${"%.1f".format(b.temperatureC)} °C"
        if (s.mode != ChargeMode.ALWAYS_ON && b.plugged && b.level >= 90) warnings += "Akku über 90 % am Netz: Steckdose reagiert nicht?"
        if (b.health.equals("overheat", true) || b.health.equals("dead", true) || b.health.equals("over_voltage", true)) {
            warnings += "Akkuzustand: ${b.health}. Akku prüfen (Schwellung = Brandgefahr)!"
        }

        val overheated = !b.temperatureC.isNaN() && b.temperatureC >= s.maxChargeTempC
        val decision = when {
            overheated -> ChargeDecision(false, "Übertemperatur (${"%.1f".format(b.temperatureC)} °C)", warnings)
            s.mode == ChargeMode.ALWAYS_ON -> ChargeDecision(true, "Netzbetrieb", warnings)
            else -> {
                val upper = if (s.mode == ChargeMode.SOLAR && !solarSurplus) minOf(s.upper, s.lower + s.solarIdleBuffer) else s.upper
                val prev = lastDecision ?: b.plugged
                when {
                    b.level <= s.lower -> ChargeDecision(true, "Unter ${s.lower} %", warnings)
                    b.level >= upper -> ChargeDecision(false, if (upper < s.upper) "Kein PV-Überschuss, Ziel $upper %" else "Obergrenze ${s.upper} % erreicht", warnings)
                    s.mode == ChargeMode.SOLAR && solarSurplus -> ChargeDecision(true, "PV-Überschuss, lade bis ${s.upper} %", warnings)
                    else -> ChargeDecision(prev, if (prev) "Lade bis $upper %" else "Entlade bis ${s.lower} %", warnings)
                }
            }
        }
        lastDecision = decision.wantCharge
        return decision
    }
}
