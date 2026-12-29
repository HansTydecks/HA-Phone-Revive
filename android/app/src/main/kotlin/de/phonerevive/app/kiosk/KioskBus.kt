package de.phonerevive.app.kiosk

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList

/** Verbindung zwischen Dienst (Befehle aus HA) und Kiosk-Oberfläche. */
object KioskBus {
    interface Listener {
        fun onScreenChanged() {}
        fun onReload() {}
        fun onDisplayChanged() {}
        fun onAssistStateChanged(listening: Boolean) {}
        fun onToast(text: String) {}
    }

    private val listeners = CopyOnWriteArrayList<Listener>()
    private val main = Handler(Looper.getMainLooper())

    @Volatile var screenOn = true
    @Volatile var brightness = 1f
    /** Bildschirm aus = Gerät sperren (lockNow). Sonst nur abdunkeln, z. B. damit die Kamera weiterläuft. */
    @Volatile var lockWhenOff = true
    @Volatile var lastInteraction = System.currentTimeMillis()
    @Volatile var activityVisible = false
    @Volatile var assistEnabled = false
    /** Wird von der Bildschirm-Fähigkeit gesetzt: Aktivität meldet Bedienung bei dunklem Bildschirm. */
    @Volatile var requestScreen: ((Boolean) -> Unit)? = null
    /** Wird vom Sprachassistenten gesetzt: Mikrofon-Taste im Kiosk. */
    @Volatile var startAssist: (() -> Unit)? = null

    fun add(l: Listener) = listeners.add(l)
    fun remove(l: Listener) = listeners.remove(l)

    private fun post(block: (Listener) -> Unit) = main.post { listeners.forEach(block) }

    fun setScreen(on: Boolean, brightness: Float? = null) {
        screenOn = on
        if (brightness != null) this.brightness = brightness.coerceIn(0.01f, 1f)
        post { it.onScreenChanged() }
    }

    fun reload() = post { it.onReload() }
    fun displayChanged() = post { it.onDisplayChanged() }
    fun assistState(listening: Boolean) = post { it.onAssistStateChanged(listening) }
    fun toast(text: String) = post { it.onToast(text) }

    fun touched() { lastInteraction = System.currentTimeMillis() }
    fun inUse(windowMs: Long = 60_000L) = System.currentTimeMillis() - lastInteraction < windowMs
}
