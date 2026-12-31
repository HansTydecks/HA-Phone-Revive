package de.phonerevive.app.voice

import android.content.Context
import de.phonerevive.core.util.Log

/** Wählt die Wake-Word-Erkennung für dieses Gerät. */
object WakeWords {
    /**
     * microWakeWord mit TensorFlow Lite. Fehlt die Bibliothek für die CPU des Geräts
     * (sehr alte Prozessoren), gibt es kein Wake-Word auf dem Gerät; HA kann es dann übernehmen.
     */
    fun create(ctx: Context): WakeWordDetector? = try {
        MicroWakeWordDetector(ctx.applicationContext).takeIf { it.available.isNotEmpty() }
    } catch (e: Throwable) {
        Log.w("WakeWord", "Wake-Word auf dem Gerät nicht verfügbar: $e")
        null
    }
}
