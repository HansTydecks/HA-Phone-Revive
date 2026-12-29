package de.phonerevive.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock

/** Prüft alle 5 Minuten, ob der Dienst läuft, und startet ihn sonst neu. */
class WatchdogReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (Config(context).setupDone && !SatelliteService.running) SatelliteService.start(context)
    }

    companion object {
        fun schedule(ctx: Context) {
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
            val pi = PendingIntent.getBroadcast(ctx, 1, Intent(ctx, WatchdogReceiver::class.java), flags)
            val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            am.setInexactRepeating(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + 5 * 60_000L, 5 * 60_000L, pi)
        }
    }
}
