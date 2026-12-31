package de.phonerevive.app.kiosk

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import de.phonerevive.app.capability.formatDuration

private fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

private fun bubble(color: Int, radius: Float) = GradientDrawable().apply { setColor(color); cornerRadius = radius }

/**
 * Sprechblasen unten im Bild: was verstanden wurde und was der Assistent antwortet.
 * Verschwindet einige Sekunden nach dem Gesprächsende von selbst.
 */
class ConversationOverlay(private val ctx: Context) {
    val view = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        setPadding(ctx.dp(16), ctx.dp(8), ctx.dp(16), ctx.dp(8))
    }
    private val handler = Handler(Looper.getMainLooper())
    private val hide = Runnable { view.visibility = View.GONE; view.removeAllViews() }
    private var listening: TextView? = null

    fun on(role: String, text: String) {
        handler.removeCallbacks(hide)
        when (role) {
            "listening" -> {
                if (listening == null) listening = add("Ich höre zu …", user = true, hint = true)
            }
            "user" -> { listening?.let { view.removeView(it) }; listening = null; add(text, user = true) }
            "assistant" -> add(text, user = false)
            "end" -> { listening?.let { view.removeView(it) }; listening = null; handler.postDelayed(hide, 8_000) }
            "clear" -> hide.run()
        }
    }

    private fun add(text: String, user: Boolean, hint: Boolean = false): TextView {
        view.visibility = View.VISIBLE
        while (view.childCount >= 4) view.removeViewAt(0)
        val tv = TextView(ctx).apply {
            this.text = text
            textSize = 20f
            setTextColor(if (hint) 0xFFB3E5FC.toInt() else Color.WHITE)
            if (hint) setTypeface(typeface, Typeface.ITALIC)
            setPadding(ctx.dp(14), ctx.dp(10), ctx.dp(14), ctx.dp(10))
            background = bubble(if (user) 0xDD1565C0.toInt() else 0xDD37474F.toInt(), ctx.dp(16).toFloat())
        }
        val lp = LinearLayout.LayoutParams(-2, -2).apply {
            gravity = if (user) Gravity.END else Gravity.START
            topMargin = ctx.dp(6)
            if (user) leftMargin = ctx.dp(48) else rightMargin = ctx.dp(48)
        }
        view.addView(tv, lp)
        return tv
    }
}

/** Laufende Sprach-Timer oben rechts. Ein klingelnder Timer blinkt; Antippen stoppt ihn. */
class TimerOverlay(private val ctx: Context) {
    val view = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        setPadding(ctx.dp(12), ctx.dp(12), ctx.dp(12), ctx.dp(12))
        setOnClickListener { KioskBus.dismissAlarm?.invoke() }
    }
    private val handler = Handler(Looper.getMainLooper())
    private var blink = false
    private val tick = object : Runnable {
        override fun run() { render(); if (KioskBus.timers.isNotEmpty()) handler.postDelayed(this, 500) }
    }

    fun update() {
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    fun stop() = handler.removeCallbacks(tick)

    private fun render() {
        val list = KioskBus.timers
        if (list.isEmpty()) { view.visibility = View.GONE; view.removeAllViews(); return }
        view.visibility = View.VISIBLE
        blink = !blink
        val now = System.currentTimeMillis()
        while (view.childCount > list.size) view.removeViewAt(view.childCount - 1)
        list.forEachIndexed { i, t ->
            val tv = (view.getChildAt(i) as? TextView) ?: TextView(ctx).apply {
                textSize = 30f
                setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                setTextColor(Color.WHITE)
                setPadding(ctx.dp(16), ctx.dp(8), ctx.dp(16), ctx.dp(8))
                view.addView(this, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END; topMargin = ctx.dp(6) })
            }
            val label = t.name.ifEmpty { "Timer" }
            tv.text = if (t.ringing) "⏰ $label – Antippen zum Stoppen" else "⏱ ${formatDuration(t.secondsLeft(now))}  $label" + if (!t.active) " ⏸" else ""
            tv.textSize = if (t.ringing) 26f else 30f
            val bg = when {
                t.ringing && blink -> 0xEED32F2F.toInt()
                t.ringing -> 0xEE7F0000.toInt()
                else -> 0xCC263238.toInt()
            }
            tv.background = bubble(bg, ctx.dp(14).toFloat())
            tv.setOnClickListener { KioskBus.dismissAlarm?.invoke() }
        }
    }
}
