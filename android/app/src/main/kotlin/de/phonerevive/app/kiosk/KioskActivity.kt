package de.phonerevive.app.kiosk

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.Log
import android.os.SystemClock
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import de.phonerevive.app.AdminReceiver
import de.phonerevive.app.Config
import de.phonerevive.app.SatelliteService
import de.phonerevive.app.platform.DeviceProbe
import de.phonerevive.app.platform.Http
import de.phonerevive.app.settings.SettingsActivity
import de.phonerevive.app.wizard.WizardActivity

/**
 * Die Kiosk-Oberfläche. Zeigt je nach Anzeige-Modus das HA-Dashboard (WebView), das native
 * Lite-Panel (für alte Geräte), ein regelmäßig geladenes Bild oder nichts (schwarz).
 * Admin-Zugang: 5× schnell in die obere linke Ecke tippen, dann PIN.
 */
class KioskActivity : Activity(), KioskBus.Listener {
    private lateinit var cfg: Config
    private lateinit var root: FrameLayout
    private var content: View? = null
    private var webView: WebView? = null
    /** Zeitpunkte, an denen der WebView-Renderer abgestürzt ist (z. B. Speichermangel auf alten Geräten). */
    private var rendererCrashes = listOf<Long>()
    private var imageView: ImageView? = null
    private var litePanel: LitePanel? = null
    private lateinit var dimOverlay: View
    private lateinit var micButton: TextView
    private lateinit var conversation: ConversationOverlay
    private lateinit var timerOverlay: TimerOverlay
    private lateinit var popupOverlay: PopupOverlay
    private lateinit var gestures: android.view.GestureDetector
    private val handler = Handler(Looper.getMainLooper())
    private var cornerTaps = 0
    private var lastCornerTap = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cfg = Config(this)
        if (!cfg.setupDone) {
            startActivity(Intent(this, WizardActivity::class.java))
            finish()
            return
        }
        SatelliteService.start(this)
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
        )
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        dimOverlay = View(this).apply { setBackgroundColor(Color.BLACK); visibility = View.GONE; isClickable = true }
        micButton = TextView(this).apply {
            text = "🎤"
            textSize = 28f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xCC03A9F4.toInt()) }
            setOnClickListener { KioskBus.startAssist?.invoke() }
            visibility = View.GONE
        }
        conversation = ConversationOverlay(this)
        timerOverlay = TimerOverlay(this)
        popupOverlay = PopupOverlay(this)
        gestures = android.view.GestureDetector(this, object : android.view.GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean { KioskBus.gesture?.invoke("doppeltipp"); return false }
            override fun onLongPress(e: MotionEvent) { KioskBus.gesture?.invoke("langdruck") }
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                // Wischen mit zwei Dritteln der Bildschirmbreite: links/rechts als Ereignis (z. B. Szenen wechseln)
                val start = e1 ?: return false
                val dx = e2.rawX - start.rawX
                if (Math.abs(dx) > resources.displayMetrics.widthPixels * 0.66f && Math.abs(vx) > Math.abs(vy) * 2) {
                    KioskBus.gesture?.invoke(if (dx > 0) "wischen_rechts" else "wischen_links")
                }
                return false
            }
        })
        setContentView(root)
        buildContent()
        root.addView(conversation.view, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = dp(88) })
        root.addView(timerOverlay.view, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END))
        root.addView(micButton, FrameLayout.LayoutParams(dp(64), dp(64), Gravity.BOTTOM or Gravity.END).apply { setMargins(dp(16), dp(16), dp(16), dp(16)) })
        root.addView(popupOverlay.view, FrameLayout.LayoutParams(-1, -1))
        root.addView(dimOverlay, FrameLayout.LayoutParams(-1, -1))
        enterKioskMode()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    @SuppressLint("SetJavaScriptEnabled")
    private fun buildContent() {
        content?.let { root.removeView(it) }
        webView?.destroy(); webView = null
        litePanel?.stop(); litePanel = null
        imageView = null
        handler.removeCallbacks(imageRefresh)

        var mode = cfg.displayMode
        // Alte WebView kann das HA-Frontend nicht darstellen: automatisch Lite-Panel
        if (mode == "web" && DeviceProbe.webViewMajor(this) in 1..89 && cfg.store.getBool("display.auto_lite", true)) mode = "lite"
        if (!cfg.has(de.phonerevive.core.profile.Capability.DASHBOARD)) mode = "blank"
        // Stürzt der Renderer immer wieder ab, lieber das Lite-Panel als eine Absturzschleife
        if (mode == "web" && rendererCrashes.size >= 3) mode = "lite"

        val view: View = when (mode) {
            "web" -> WebView(this).also { wv ->
                wv.settings.javaScriptEnabled = true
                wv.settings.domStorageEnabled = true
                wv.settings.databaseEnabled = true
                wv.settings.mediaPlaybackRequiresUserGesture = false
                wv.settings.loadWithOverviewMode = true
                wv.settings.useWideViewPort = true
                wv.webChromeClient = WebChromeClient()
                wv.webViewClient = object : WebViewClient() {
                    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                        if (Build.VERSION.SDK_INT >= 21 && request.isForMainFrame) handler.postDelayed({ view.reload() }, 15_000)
                    }

                    // Ab Android 8: ohne diese Behandlung reißt ein abgestürzter Renderer die ganze App mit
                    override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                        Log.w("Kiosk", "WebView-Renderer beendet, baue Ansicht neu auf")
                        val now = SystemClock.elapsedRealtime()
                        rendererCrashes = rendererCrashes.filter { now - it < 600_000 } + now
                        if (webView === view) {
                            content?.let { root.removeView(it) }
                            content = null
                            webView = null
                        }
                        view.destroy()
                        handler.postDelayed({ if (!isFinishing) buildContent() }, 3_000)
                        return true
                    }
                }
                val url = cfg.dashboardUrl
                if (url.isEmpty()) wv.loadData(placeholderHtml(), "text/html; charset=utf-8", null) else wv.loadUrl(url)
                webView = wv
            }
            "lite" -> LitePanel(this, cfg).also { litePanel = it; it.start() }.view
            "image" -> ImageView(this).also {
                it.scaleType = ImageView.ScaleType.FIT_CENTER
                imageView = it
                handler.post(imageRefresh)
            }
            else -> View(this).apply { setBackgroundColor(Color.BLACK) }
        }
        root.addView(view, 0, FrameLayout.LayoutParams(-1, -1))
        content = view
    }

    private fun placeholderHtml() = """
        <html><body style="background:#111;color:#eee;font-family:sans-serif;text-align:center;padding-top:20%">
        <h1>Phone Revive</h1><p>Noch keine Dashboard-URL gesetzt.</p>
        <p>In Home Assistant: Entity <b>Dashboard-URL</b> dieses Geräts setzen,<br>z. B. http://homeassistant.local:8123/dashboard-flur?kiosk</p>
        </body></html>
    """.trimIndent()

    private val imageRefresh = object : Runnable {
        override fun run() {
            val url = cfg.imageUrl
            if (url.isNotEmpty()) Thread {
                val bmp = runCatching { Http.getBytes(url).let { BitmapFactory.decodeByteArray(it, 0, it.size) } }.getOrNull()
                if (bmp != null) handler.post { imageView?.setImageBitmap(bmp) }
            }.start()
            handler.postDelayed(this, maxOf(5, cfg.imageRefreshSec) * 1000L)
        }
    }

    /** Admin-Geste: 5× schnell oben links. Hier statt am Inhalt, weil WebView und Lite-Panel Berührungen selbst verbrauchen. */
    private fun checkCornerTap(ev: MotionEvent) {
        if (ev.actionMasked != MotionEvent.ACTION_DOWN) return
        if (ev.rawX < dp(80) && ev.rawY < dp(80)) {
            // Zeitpunkt des Ereignisses statt Verarbeitungszeit: auf langsamen Geräten kommen Berührungen gebündelt an
            val now = ev.eventTime
            cornerTaps = if (now - lastCornerTap < 700) cornerTaps + 1 else 1
            lastCornerTap = now
            if (cornerTaps >= 5) { cornerTaps = 0; askPin() }
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        KioskBus.touched()
        // Abgedunkelt: erste Berührung weckt nur den Bildschirm
        if (!KioskBus.screenOn) {
            if (ev.action == MotionEvent.ACTION_DOWN) KioskBus.requestScreen?.invoke(true) ?: KioskBus.setScreen(true)
            return true
        }
        checkCornerTap(ev)
        if (KioskBus.gesture != null) runCatching { gestures.onTouchEvent(ev) }
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        val code = event.keyCode
        if (KioskBus.volumeKeysToHa && KioskBus.gesture != null &&
            (code == android.view.KeyEvent.KEYCODE_VOLUME_UP || code == android.view.KeyEvent.KEYCODE_VOLUME_DOWN)) {
            if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                KioskBus.touched()
                KioskBus.gesture?.invoke(if (code == android.view.KeyEvent.KEYCODE_VOLUME_UP) "taste_lauter" else "taste_leiser")
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    /** NFC-Tags lesen, solange die Oberfläche sichtbar ist (Android schaltet NFC bei aus-Bildschirm ab). */
    private fun enableNfc(on: Boolean) {
        if (Build.VERSION.SDK_INT < 19) return
        val nfc = runCatching { android.nfc.NfcAdapter.getDefaultAdapter(this) }.getOrNull() ?: return
        runCatching {
            if (on && KioskBus.nfcTag != null) {
                val flags = android.nfc.NfcAdapter.FLAG_READER_NFC_A or android.nfc.NfcAdapter.FLAG_READER_NFC_B or
                    android.nfc.NfcAdapter.FLAG_READER_NFC_F or android.nfc.NfcAdapter.FLAG_READER_NFC_V or
                    android.nfc.NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK
                nfc.enableReaderMode(this, { tag ->
                    val id = tag.id.joinToString("") { "%02x".format(it) }
                    handler.post { KioskBus.touched(); KioskBus.nfcTag?.invoke(id) }
                }, flags, null)
            } else nfc.disableReaderMode(this)
        }
    }

    private fun askPin() {
        val input = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD; hint = "PIN" }
        AlertDialog.Builder(this)
            .setTitle("Admin-Zugang")
            .setView(input)
            .setPositiveButton("Öffnen") { _, _ ->
                if (input.text.toString() == cfg.adminPin) {
                    exitLockTask()
                    startActivity(Intent(this, SettingsActivity::class.java))
                } else Toast.makeText(this, "Falsche PIN", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    private fun enterKioskMode() {
        hideSystemUi()
        if (Build.VERSION.SDK_INT >= 21 && DeviceProbe.isDeviceOwner(this)) {
            runCatching {
                val dpm = getSystemService(DEVICE_POLICY_SERVICE) as android.app.admin.DevicePolicyManager
                dpm.setLockTaskPackages(AdminReceiver.component(this), arrayOf(packageName))
                if (Build.VERSION.SDK_INT >= 23) dpm.setKeyguardDisabled(AdminReceiver.component(this), true)
                if (Build.VERSION.SDK_INT >= 23) dpm.setStatusBarDisabled(AdminReceiver.component(this), true)
                startLockTask()
            }
        }
    }

    private fun exitLockTask() {
        if (Build.VERSION.SDK_INT >= 21) runCatching {
            stopLockTask()
            if (Build.VERSION.SDK_INT >= 23 && DeviceProbe.isDeviceOwner(this)) {
                (getSystemService(DEVICE_POLICY_SERVICE) as android.app.admin.DevicePolicyManager).setStatusBarDisabled(AdminReceiver.component(this), false)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun hideSystemUi() {
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUi()
    }

    override fun onResume() {
        super.onResume()
        KioskBus.activityVisible = true
        KioskBus.add(this)
        onScreenChanged()
        onAssistStateChanged(false)
        onTimersChanged()
        onPopupChanged()
        enableNfc(true)
        webView?.onResume()
        hideSystemUi()
    }

    override fun onPause() {
        timerOverlay.stop()
        enableNfc(false)
        KioskBus.activityVisible = false
        KioskBus.remove(this)
        webView?.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        popupOverlay.stop()
        litePanel?.stop()
        webView?.destroy()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // Im Kiosk keine Rückkehr; im Dashboard eine Seite zurück
        webView?.takeIf { it.canGoBack() }?.goBack()
    }

    // ---------- KioskBus ----------

    override fun onScreenChanged() {
        val lp = window.attributes
        if (KioskBus.screenOn) {
            lp.screenBrightness = KioskBus.brightness
            dimOverlay.visibility = View.GONE
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            // Abdunkeln (Kamera läuft weiter); mit Geräteadmin sperrt die Bildschirm-Fähigkeit zusätzlich
            lp.screenBrightness = 0.01f
            dimOverlay.visibility = View.VISIBLE
            if (KioskBus.lockWhenOff) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        window.attributes = lp
    }

    override fun onReload() {
        webView?.reload()
        litePanel?.refresh()
        if (imageView != null) { handler.removeCallbacks(imageRefresh); handler.post(imageRefresh) }
    }

    override fun onDisplayChanged() {
        cfg = Config(this)
        buildContent()
    }

    override fun onAssistStateChanged(listening: Boolean) {
        micButton.visibility = if (KioskBus.assistEnabled && KioskBus.screenOn) View.VISIBLE else View.GONE
        (micButton.background as? GradientDrawable)?.setColor(if (listening) 0xEEF44336.toInt() else 0xCC03A9F4.toInt())
    }

    override fun onConversation(role: String, text: String) = conversation.on(role, text)

    override fun onTimersChanged() = timerOverlay.update()

    // Das Popup weckt den Bildschirm (PopupCapability), die Abdunklung liegt dann nicht mehr darüber
    override fun onPopupChanged() = popupOverlay.update()

    override fun onToast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }
}
