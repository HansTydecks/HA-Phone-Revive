package de.phonerevive.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import de.phonerevive.app.kiosk.KioskActivity

/** Startet Dienst und Kiosk nach dem Booten, nach Updates und nach Abstürzen. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val cfg = Config(context)
        if (!cfg.setupDone) return
        if (intent.action == Intent.ACTION_BOOT_COMPLETED && !cfg.bootStart) return
        SatelliteService.start(context)
        context.startActivity(Intent(context, KioskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        WatchdogReceiver.schedule(context)
    }

    companion object {
        const val ACTION_RESTART = "de.phonerevive.app.RESTART"
    }
}
