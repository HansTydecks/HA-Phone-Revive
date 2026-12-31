package de.phonerevive.core.runtime

/**
 * Uhrzeit nach Home Assistant. Geräte ohne Internet bekommen keine Zeit per NTP; ihre Uhr läuft
 * davon oder steht nach einem Neustart auf 1970. HA schickt die Zeit über die ESPHome-API, die
 * App rechnet mit dem Versatz weiter (Uhr im Panel, Zeitstempel), auch wenn sich die Systemzeit
 * nicht stellen lässt.
 */
object HaClock {
    @Volatile var offsetMs = 0L; private set
    @Volatile var synced = false; private set
    @Volatile var timezone: String = ""; private set

    fun now(): Long = System.currentTimeMillis() + offsetMs

    /** Neue Zeit von HA; [systemNowMs] ist die Systemzeit zum Empfangszeitpunkt. Gibt den Versatz zurück. */
    fun update(epochSeconds: Long, tz: String, systemNowMs: Long = System.currentTimeMillis()): Long {
        offsetMs = epochSeconds * 1000 - systemNowMs
        synced = true
        if (tz.isNotEmpty()) timezone = tz
        return offsetMs
    }

    /** Nachdem die Systemzeit gestellt wurde, ist kein Versatz mehr nötig. */
    fun systemTimeCorrected() { offsetMs = 0 }
}
