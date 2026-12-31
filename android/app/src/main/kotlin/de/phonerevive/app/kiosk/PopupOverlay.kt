package de.phonerevive.app.kiosk

import android.app.Activity
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import de.phonerevive.app.platform.Http

/**
 * Popup über allem: Titel, Text, optional ein (z. B. Kamera-)Bild, das sich regelmäßig neu lädt,
 * und Knöpfe. Ein Knopfdruck geht als Ereignis an HA. Schließt sich nach der Zeitvorgabe.
 */
class PopupOverlay(private val act: Activity) {
    val view = FrameLayout(act).apply { setBackgroundColor(0xAA000000.toInt()); visibility = View.GONE; isClickable = true }
    private val card = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        val pad = dp(20)
        setPadding(pad, pad, pad, pad)
        background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(0xF0202124.toInt()) }
    }
    private val title = TextView(act).apply { textSize = 26f; setTextColor(Color.WHITE) }
    private val message = TextView(act).apply { textSize = 20f; setTextColor(0xFFDDDDDD.toInt()); setPadding(0, dp(8), 0, dp(8)) }
    private val image = ImageView(act).apply { adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER; visibility = View.GONE }
    private val buttons = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
    private val handler = Handler(Looper.getMainLooper())
    private var current: KioskBus.Popup? = null

    init {
        card.addView(title)
        card.addView(message)
        card.addView(image, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        card.addView(buttons, LinearLayout.LayoutParams(-1, -2))
        view.addView(card, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply { setMargins(dp(24), dp(24), dp(24), dp(24)) })
    }

    private fun dp(v: Int) = (v * act.resources.displayMetrics.density).toInt()

    fun update() {
        handler.removeCallbacksAndMessages(null)
        val p = KioskBus.popup
        current = p
        if (p == null) { view.visibility = View.GONE; image.setImageDrawable(null); return }
        title.text = p.title
        title.visibility = if (p.title.isEmpty()) View.GONE else View.VISIBLE
        message.text = p.message
        message.visibility = if (p.message.isEmpty()) View.GONE else View.VISIBLE
        buttons.removeAllViews()
        val labels = p.buttons.ifEmpty { listOf("OK") }
        for (b in labels) {
            buttons.addView(Button(act).apply {
                text = b
                textSize = 20f
                setOnClickListener { answer(p, b) }
            }, LinearLayout.LayoutParams(-2, dp(64)).apply { leftMargin = dp(8) })
        }
        image.visibility = if (p.imageUrl.isEmpty()) View.GONE else View.VISIBLE
        if (p.imageUrl.isNotEmpty()) loadImage(p)
        if (p.timeoutSec > 0) handler.postDelayed({ if (current?.id == p.id) answer(p, null) }, p.timeoutSec * 1000L)
        view.visibility = View.VISIBLE
        view.bringToFront()
    }

    private fun answer(p: KioskBus.Popup, button: String?) {
        KioskBus.popupAnswer?.invoke(p.id, button)
        KioskBus.closePopup(p.id)
    }

    private fun loadImage(p: KioskBus.Popup) {
        Thread {
            val bmp = runCatching { Http.getBytes(p.imageUrl).let { BitmapFactory.decodeByteArray(it, 0, it.size) } }.getOrNull()
            handler.post { if (current?.id == p.id && bmp != null) image.setImageBitmap(bmp) }
        }.start()
        if (p.refreshSec > 0) handler.postDelayed({ if (current?.id == p.id) loadImage(p) }, p.refreshSec * 1000L)
    }

    fun stop() { handler.removeCallbacksAndMessages(null) }
}
