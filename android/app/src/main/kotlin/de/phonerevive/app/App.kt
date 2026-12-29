package de.phonerevive.app

import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import androidx.multidex.MultiDex
import de.phonerevive.core.util.Log

class App : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        // Android 4.4 lädt nur eine DEX-Datei von selbst
        MultiDex.install(this)
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        Log.minLevel = if (BuildConfig.DEBUG) Log.DEBUG else Log.INFO
        Log.addSink { level, tag, msg ->
            when (level) {
                Log.ERROR -> android.util.Log.e(tag, msg)
                Log.WARN -> android.util.Log.w(tag, msg)
                Log.INFO -> android.util.Log.i(tag, msg)
                else -> if (level <= Log.minLevel) android.util.Log.d(tag, msg)
            }
        }
        installCrashRestart()
        WatchdogReceiver.schedule(this)
    }

    /** Nach einem Absturz startet die App sich nach 3 s selbst neu. Ein Satellit soll nie liegen bleiben. */
    private fun installCrashRestart() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                android.util.Log.e("PhoneRevive", "Absturz in ${t.name}", e)
                de.phonerevive.app.platform.AndroidStore(this).putStringNow("diag.last_crash", "${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.ROOT).format(java.util.Date())} ${t.name}: ${e.javaClass.simpleName}: ${e.message}".take(250))
                val intent = Intent(this, BootReceiver::class.java).setAction(BootReceiver.ACTION_RESTART)
                val flags = PendingIntent.FLAG_ONE_SHOT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
                val pi = PendingIntent.getBroadcast(this, 7, intent, flags)
                val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
                am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + 3000, pi)
            }
            previous?.uncaughtException(t, e)
        }
    }

    companion object {
        lateinit var instance: App
            private set
    }
}
