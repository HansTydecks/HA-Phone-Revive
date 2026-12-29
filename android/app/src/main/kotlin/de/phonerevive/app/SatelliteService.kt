package de.phonerevive.app

import de.phonerevive.app.platform.DeviceProbe

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import de.phonerevive.app.kiosk.KioskActivity
import de.phonerevive.core.util.Log

/**
 * Vordergrund-Dienst: hält den Satelliten am Leben, auch wenn der Bildschirm aus ist.
 * START_STICKY, Watchdog und Neustart nach Abstürzen sorgen dafür, dass er praktisch immer läuft.
 */
class SatelliteService : Service() {
    private var satellite: Satellite? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private val handler = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForeground(NOTIFICATION_ID, notification("Startet …"))
        DeviceProbe.grantPermissionsAsOwner(this).let { if (it > 0) Log.i("Service", "$it Berechtigungen als Device Owner erteilt") }
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "phonerevive:service").apply { setReferenceCounted(false); acquire() }
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= 29) 4 /* WIFI_MODE_FULL_LOW_LATENCY */ else WifiManager.WIFI_MODE_FULL_HIGH_PERF
        wifiLock = wm.createWifiLock(mode, "phonerevive:wifi").apply { setReferenceCounted(false); acquire() }
        multicastLock = wm.createMulticastLock("phonerevive:mdns").apply { setReferenceCounted(false); acquire() }

        val cfg = Config(this)
        // Anwendungs-Kontext: Empfänger und TTS-Bindung überleben so das Ende des Dienstes, bis stop() sie abmeldet
        val sat = Satellite(applicationContext, cfg)
        satellite = sat
        running = true
        Thread({
            try {
                sat.start()
                // Erst jetzt sichtbar machen: Oberfläche und Admin greifen auf bridge/haStates zu
                if (satellite === sat) current = sat
                handler.post { updateNotification(sat.statusLine()) }
            } catch (e: Exception) {
                Log.e("Service", "Start fehlgeschlagen: $e")
                handler.post { updateNotification("Fehler: ${e.message}") }
            }
        }, "satellite-start").start()
        handler.postDelayed(object : Runnable {
            override fun run() {
                satellite?.let { updateNotification(it.statusLine()) }
                handler.postDelayed(this, 60_000)
            }
        }, 60_000)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        running = false
        handler.removeCallbacksAndMessages(null)
        val sat = satellite
        satellite = null
        if (current === sat) current = null
        Thread { runCatching { sat?.stop() } }.start()
        runCatching { wakeLock?.release() }
        runCatching { wifiLock?.release() }
        runCatching { multicastLock?.release() }
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Kiosk wurde weggewischt: Dienst läuft weiter, Kiosk kommt zurück
        startActivity(Intent(this, KioskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun notification(text: String): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "Satellit", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
            }
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this).setPriority(Notification.PRIORITY_MIN)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        val pi = PendingIntent.getActivity(this, 0, Intent(this, KioskActivity::class.java), flags)
        return builder.setContentTitle("Phone Revive")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFICATION_ID, notification(text))
    }

    companion object {
        private const val CHANNEL = "satellite"
        private const val NOTIFICATION_ID = 1
        @Volatile var running = false
            private set
        /** Der laufende, fertig gestartete Satellit (null während des Starts). */
        @Volatile var current: Satellite? = null
            private set

        fun start(ctx: Context) {
            val i = Intent(ctx, SatelliteService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun restart(ctx: Context) {
            ctx.stopService(Intent(ctx, SatelliteService::class.java))
            Handler(Looper.getMainLooper()).postDelayed({ start(ctx) }, 1500)
        }
    }
}
