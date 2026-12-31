package de.phonerevive.app.voice

import de.phonerevive.core.esphome.WakeWord

/** Erkennt ein Wake-Word direkt auf dem Gerät, ohne dass ständig Audio an HA geht. */
interface WakeWordDetector {
    /** Alle Wake-Words, die dieses Gerät erkennen kann. */
    val available: List<WakeWord>
    /** IDs der aktiven Wake-Words. */
    var active: List<String>
    /** Erkennung starten; [onDetected] läuft auf einem Hintergrund-Thread. */
    fun start(onDetected: (WakeWord) -> Unit)
    fun stop()
    /** Kurz aussetzen, z. B. während eine Pipeline läuft (vermeidet Doppel-Auslösung). */
    var paused: Boolean
}
