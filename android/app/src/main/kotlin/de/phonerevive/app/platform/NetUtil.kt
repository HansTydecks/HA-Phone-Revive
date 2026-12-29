package de.phonerevive.app.platform

import android.content.Context
import android.net.wifi.WifiManager
import java.net.Inet4Address
import java.net.NetworkInterface

object NetUtil {
    fun ipAddress(ctx: Context): String {
        runCatching {
            for (nif in NetworkInterface.getNetworkInterfaces()) {
                if (!nif.isUp || nif.isLoopback) continue
                for (addr in nif.inetAddresses) if (addr is Inet4Address && !addr.isLoopbackAddress) return addr.hostAddress ?: continue
            }
        }
        @Suppress("DEPRECATION")
        val ip = (ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.connectionInfo?.ipAddress ?: 0
        return if (ip == 0) "0.0.0.0" else "${ip and 0xFF}.${ip shr 8 and 0xFF}.${ip shr 16 and 0xFF}.${ip shr 24 and 0xFF}"
    }

    @Suppress("DEPRECATION")
    fun wifiRssi(ctx: Context): Int? = (ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.connectionInfo?.rssi?.takeIf { it > -127 && it < 0 }

    @Suppress("DEPRECATION")
    fun wifiSsid(ctx: Context): String = (ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.connectionInfo?.ssid?.trim('"') ?: ""
}
