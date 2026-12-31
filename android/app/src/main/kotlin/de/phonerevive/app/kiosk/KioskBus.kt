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
        /** Sprechblase: [role] = "user", "assistant", "listening" oder "clear". */
        fun onConversation(role: String, text: String) {}
        fun onTimersChanged() {}
        fun onPopupChanged() {}
    }

    /** Hinweis-Fenster aus HA (Türklingel, Erinnerung, Rückfrage mit Knöpfen). */
    data class Popup(val id: String, val title: String, val message: String, val imageUrl: String,
                     val buttons: List<String>, val timeoutSec: Int, val refreshSec: Int)

    /** Ein laufender Sprach-Timer, für die Anzeige im Kiosk. */
    data class Timer(val id: String, val name: String, val totalSeconds: Int, val endsAt: Long, val active: Boolean,
                     val pausedLeft: Int, val ringing: Boolean = false) {
        fun secondsLeft(now: Long = System.currentTimeMillis()): Int =
            if (ringing) 0 else if (!active) pausedLeft else maxOf(0, ((endsAt - now + 999) / 1000).toInt())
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

    /** Laufende und klingelnde Timer, nach Ablaufzeit sortiert. */
    @Volatile var timers: List<Timer> = emptyList()
        private set
    /** Wird vom Sprachassistenten gesetzt: Tippen auf einen klingelnden Timer stoppt ihn. */
    @Volatile var dismissAlarm: (() -> Unit)? = null

    /** Aktuelles Popup (oder null). */
    @Volatile var popup: Popup? = null
        private set
    /** Wird von der Popup-Fähigkeit gesetzt: Knopf im Popup gedrückt (null = geschlossen/abgelaufen). */
    @Volatile var popupAnswer: ((id: String, button: String?) -> Unit)? = null
    /** Wird von der Tasten-Fähigkeit gesetzt: Tasten und Gesten aus der Oberfläche. */
    @Volatile var gesture: ((String) -> Unit)? = null
    /** Lautstärketasten an HA statt an Android geben. */
    @Volatile var volumeKeysToHa = false
    /** Wird von der NFC-Fähigkeit gesetzt: Tag-ID (hex) angetippt. */
    @Volatile var nfcTag: ((String) -> Unit)? = null

    fun showPopup(p: Popup) { popup = p; post { it.onPopupChanged() } }
    fun closePopup(id: String? = null) {
        val cur = popup ?: return
        if (id != null && id.isNotEmpty() && id != cur.id) return
        popup = null
        post { it.onPopupChanged() }
    }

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
    fun conversation(role: String, text: String = "") = post { it.onConversation(role, text) }
    fun publishTimers(list: List<Timer>) { timers = list.sortedBy { it.endsAt }; post { it.onTimersChanged() } }

    fun touched() { lastInteraction = System.currentTimeMillis() }
    fun inUse(windowMs: Long = 60_000L) = System.currentTimeMillis() - lastInteraction < windowMs
}
