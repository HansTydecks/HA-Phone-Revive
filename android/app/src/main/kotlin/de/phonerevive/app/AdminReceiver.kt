package de.phonerevive.app

import android.app.admin.DeviceAdminReceiver
import android.content.ComponentName
import android.content.Context

/** Geräteadministrator bzw. Device Owner: Bildschirm sperren, Kiosk-Sperre, Neustart, stille Updates. */
class AdminReceiver : DeviceAdminReceiver() {
    companion object {
        fun component(ctx: Context) = ComponentName(ctx, AdminReceiver::class.java)
        fun adbCommand(ctx: Context) = "adb shell dpm set-device-owner ${ctx.packageName}/.AdminReceiver"
    }
}
