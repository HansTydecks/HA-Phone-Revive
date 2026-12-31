package de.phonerevive.app.kiosk

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import de.phonerevive.app.Config
import de.phonerevive.app.HaStateCache
import de.phonerevive.app.SatelliteService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Natives Panel für Geräte, deren WebView das HA-Frontend nicht schafft (Android 4.4 bis 6).
 * Zeigt Uhrzeit, Datum und Kacheln für die Entities aus "Lite-Panel Entities"
 * (kommagetrennt, optional mit Namen: "light.flur=Flurlicht, sensor.aussen_temperatur").
 * Ein Tipp auf schaltbare Kacheln schaltet um.
 */
class LitePanel(private val ctx: Context, private val cfg: Config) {
    private val handler = Handler(Looper.getMainLooper())
    private val clock = TextView(ctx).apply { textSize = 72f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; typeface = Typeface.create("sans-serif-light", Typeface.NORMAL) }
    private val date = TextView(ctx).apply { textSize = 22f; setTextColor(0xFFB0BEC5.toInt()); gravity = Gravity.CENTER }
    private val status = TextView(ctx).apply { textSize = 14f; setTextColor(0xFF78909C.toInt()); gravity = Gravity.CENTER }
    private val grid = GridLayout(ctx)
    private val tiles = LinkedHashMap<String, Pair<TextView, TextView>>()
    private var cache: HaStateCache? = null
    private var columns = 3

    val view: View = ScrollView(ctx).apply {
        setBackgroundColor(0xFF101418.toInt())
        isFillViewport = true
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(24), dp(16), dp(16))
            addView(clock); addView(date); addView(status)
            addView(grid, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(24) })
        })
    }

    private val listener: (HaStateCache.Key, String) -> Unit = { k, _ -> handler.post { updateTile(k.entityId) } }

    private val ticker = object : Runnable {
        override fun run() {
            // Zeit nach HA (ohne Internet kein NTP), in der Zeitzone von HA
            val now = Date(de.phonerevive.core.runtime.HaClock.now())
            val tz = de.phonerevive.core.runtime.HaClock.timezone.takeIf { it.isNotEmpty() }?.let { java.util.TimeZone.getTimeZone(it) }
            clock.text = SimpleDateFormat("HH:mm", Locale.getDefault()).apply { tz?.let { timeZone = it } }.format(now)
            date.text = SimpleDateFormat("EEEE, d. MMMM", Locale.getDefault()).apply { tz?.let { timeZone = it } }.format(now)
            val sat = SatelliteService.current
            status.text = if (sat == null) "Dienst startet …" else if (sat.bridge.connected) "" else "Keine Verbindung zu Home Assistant"
            if (cache == null) attach()
            handler.postDelayed(this, 10_000)
        }
    }

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    fun start() {
        val wDp = ctx.resources.displayMetrics.widthPixels / ctx.resources.displayMetrics.density
        columns = when { wDp >= 900 -> 4; wDp >= 600 -> 3; else -> 2 }
        grid.columnCount = columns
        buildTiles()
        handler.post(ticker)
    }

    fun stop() {
        handler.removeCallbacksAndMessages(null)
        cache?.removeListener(listener)
    }

    fun refresh() { tiles.keys.forEach { updateTile(it) } }

    private fun entries(): List<Pair<String, String?>> = cfg.panelEntities.split(',', '\n').map { it.trim() }.filter { it.contains('.') }.map {
        val parts = it.split('=', limit = 2)
        parts[0].trim() to parts.getOrNull(1)?.trim()
    }

    private fun buildTiles() {
        grid.removeAllViews(); tiles.clear()
        val list = entries()
        if (list.isEmpty()) {
            val hint = TextView(ctx).apply {
                text = "In Home Assistant beim Gerät \"Lite-Panel Entities\" setzen,\nz. B. light.flur, switch.kaffee, sensor.aussen_temperatur"
                setTextColor(0xFF90A4AE.toInt()); textSize = 16f; gravity = Gravity.CENTER
            }
            grid.addView(hint, GridLayout.LayoutParams().apply { columnSpec = GridLayout.spec(0, columns); width = -1 })
            return
        }
        val tileW = (ctx.resources.displayMetrics.widthPixels - dp(32)) / columns - dp(12)
        for ((id, name) in list) {
            val title = TextView(ctx).apply { text = name ?: id.substringAfter('.').replace('_', ' '); setTextColor(0xFFCFD8DC.toInt()); textSize = 15f; maxLines = 2 }
            val value = TextView(ctx).apply { text = "–"; setTextColor(Color.WHITE); textSize = 26f; typeface = Typeface.DEFAULT_BOLD }
            val tile = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(0xFF1E272E.toInt()) }
                addView(title); addView(value)
                if (toggleable(id)) setOnClickListener { toggle(id) }
            }
            grid.addView(tile, GridLayout.LayoutParams().apply { width = tileW; height = dp(110); setMargins(dp(6), dp(6), dp(6), dp(6)) })
            tiles[id] = title to value
        }
    }

    private fun attach() {
        val c = SatelliteService.current?.let { runCatching { it.haStates }.getOrNull() } ?: return
        cache = c
        c.addListener(listener)
        for ((id, _) in entries()) {
            c.watch(id); c.watch(id, "friendly_name"); c.watch(id, "unit_of_measurement")
            updateTile(id)
        }
    }

    private fun domain(id: String) = id.substringBefore('.')
    private fun toggleable(id: String) = domain(id) in setOf("light", "switch", "fan", "input_boolean", "script", "scene", "cover", "lock", "media_player", "button", "input_button")

    private fun toggle(id: String) {
        val c = cache ?: return
        KioskBus.touched()
        val action = when (domain(id)) {
            "script", "scene" -> "${domain(id)}.turn_on"
            "button", "input_button" -> "${domain(id)}.press"
            "cover" -> "cover.toggle"
            "lock" -> if (c.get(id) == "locked") "lock.unlock" else "lock.lock"
            "media_player" -> "media_player.media_play_pause"
            else -> "homeassistant.toggle"
        }
        if (!c.call(action, id)) KioskBus.toast("Aktion nicht möglich: In HA beim ESPHome-Gerät \"Aktionen ausführen erlauben\" einschalten")
    }

    private fun updateTile(id: String) {
        val (title, value) = tiles[id] ?: return
        val c = cache ?: return
        val entry = entries().firstOrNull { it.first == id }
        if (entry?.second == null) c.get(id, "friendly_name")?.let { title.text = it }
        val state = c.get(id) ?: return
        val unit = c.get(id, "unit_of_measurement").orEmpty()
        value.text = when (state) {
            "on" -> "An"; "off" -> "Aus"; "open" -> "Offen"; "closed" -> "Zu"
            "locked" -> "Verriegelt"; "unlocked" -> "Offen"; "unavailable" -> "Nicht verfügbar"
            "home" -> "Zuhause"; "not_home" -> "Weg"; "playing" -> "Spielt"; "paused" -> "Pause"; "idle" -> "Bereit"
            else -> formatNumber(state) + if (unit.isNotEmpty()) " $unit" else ""
        }
        val active = state in setOf("on", "open", "unlocked", "playing", "home")
        ((value.parent as? View)?.background as? GradientDrawable)?.setColor(if (active) 0xFF0277BD.toInt() else 0xFF1E272E.toInt())
    }

    private fun formatNumber(s: String): String {
        val d = s.toDoubleOrNull() ?: return s
        return if (Math.abs(d) >= 100 || d == Math.floor(d)) String.format(Locale.getDefault(), "%.0f", d) else String.format(Locale.getDefault(), "%.1f", d)
    }
}
