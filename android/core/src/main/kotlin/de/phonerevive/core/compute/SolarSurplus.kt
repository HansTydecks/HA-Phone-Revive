package de.phonerevive.core.compute

/**
 * Erkennt PV-Überschuss mit Hysterese und Zeitfenster:
 * Überschuss gilt als vorhanden, wenn die Leistung [startWatts] für [startDelayMs] überschreitet,
 * und endet, wenn sie [stopWatts] für [stopDelayMs] unterschreitet.
 *
 * Eingabe ist ein Leistungswert in Watt, positiv = Überschuss (Einspeisung).
 * Wer einen Netzbezugssensor hat (positiv = Bezug), setzt [invert].
 */
class SolarSurplusDetector(
    @Volatile var startWatts: Float = 300f,
    @Volatile var stopWatts: Float = 100f,
    @Volatile var startDelayMs: Long = 10 * 60_000L,
    @Volatile var stopDelayMs: Long = 5 * 60_000L,
    @Volatile var invert: Boolean = false,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    @Volatile var surplus = false
        private set
    @Volatile var lastWatts: Float = Float.NaN
        private set
    @Volatile var lastUpdate: Long = 0
        private set
    private var hasData = false
    private var aboveSince: Long? = null
    private var belowSince: Long? = null

    /** Neuer Messwert. Gibt den aktuellen Überschuss-Zustand zurück. */
    @Synchronized
    fun update(rawWatts: Float): Boolean {
        val now = clock()
        if (rawWatts.isNaN()) return evaluateStale(now)
        val w = if (invert) -rawWatts else rawWatts
        lastWatts = w
        lastUpdate = now
        hasData = true
        if (w >= startWatts) {
            belowSince = null
            if (aboveSince == null) aboveSince = now
            if (!surplus && now - aboveSince!! >= startDelayMs) surplus = true
        } else if (w <= stopWatts) {
            aboveSince = null
            if (belowSince == null) belowSince = now
            if (surplus && now - belowSince!! >= stopDelayMs) surplus = false
        } else {
            // Zwischen den Schwellen: Zustand halten, Timer zurücksetzen
            aboveSince = null; belowSince = null
        }
        return surplus
    }

    /** Ohne frische Messwerte (über 15 Minuten alt) gilt: kein Überschuss. */
    @Synchronized
    fun evaluateStale(now: Long = clock()): Boolean {
        if (hasData && now - lastUpdate > 15 * 60_000L) { surplus = false; aboveSince = null; belowSince = null }
        return surplus
    }

    /** Zeit, bis die laufende Start- oder Stopp-Verzögerung abläuft (für Tests und Anzeige). */
    @Synchronized
    fun pendingMs(): Long? {
        val now = clock()
        aboveSince?.let { if (!surplus) return maxOf(0, startDelayMs - (now - it)) }
        belowSince?.let { if (surplus) return maxOf(0, stopDelayMs - (now - it)) }
        return null
    }
}
