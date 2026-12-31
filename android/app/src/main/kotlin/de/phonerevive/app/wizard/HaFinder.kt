package de.phonerevive.app.wizard

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import de.phonerevive.app.platform.NetUtil
import de.phonerevive.core.ha.HaSetupClient
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Sucht Home Assistant im Heimnetz: per mDNS (`_home-assistant._tcp`), unter homeassistant.local
 * und zuletzt per Kurz-Scan des eigenen /24-Netzes auf Port 8123. Meldet die erste Adresse, unter der
 * wirklich ein HA antwortet.
 */
class HaFinder(private val ctx: Context, private val onFound: (String) -> Unit, private val onDone: (Boolean) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val found = AtomicBoolean(false)
    private val stopped = AtomicBoolean(false)
    private var nsd: NsdManager? = null
    private var listener: NsdManager.DiscoveryListener? = null
    private val pool = Executors.newFixedThreadPool(24)

    fun start() {
        startNsd()
        pool.execute { check("http://homeassistant.local:8123") }
        // Nach 4 s ohne mDNS-Treffer das Netz absuchen
        main.postDelayed({ if (!found.get() && !stopped.get()) scanSubnet() }, 4000)
        main.postDelayed({ if (!found.get()) finish() }, 25_000)
    }

    fun stop() {
        stopped.set(true)
        main.removeCallbacksAndMessages(null)
        listener?.let { l -> runCatching { nsd?.stopServiceDiscovery(l) } }
        listener = null
        pool.shutdownNow()
    }

    private fun finish() {
        val ok = found.get()
        stop()
        main.post { onDone(ok) }
    }

    private fun check(url: String) {
        if (found.get() || stopped.get()) return
        if (HaSetupClient(url).probe(2500) && found.compareAndSet(false, true)) {
            main.post { if (!stopped.get()) { onFound(url); finish() } }
        }
    }

    private fun startNsd() {
        val m = runCatching { ctx.getSystemService(Context.NSD_SERVICE) as NsdManager }.getOrNull() ?: return
        nsd = m
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                runCatching {
                    m.resolveService(info, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                        override fun onServiceResolved(s: NsdServiceInfo) {
                            val host = s.host?.hostAddress ?: return
                            if (host.contains(':')) return // IPv6 überspringen, IPv4 kommt meist auch
                            if (!stopped.get()) runCatching { pool.execute { check("http://$host:${s.port}") } }
                        }
                    })
                }
            }
        }
        if (runCatching { m.discoverServices("_home-assistant._tcp", NsdManager.PROTOCOL_DNS_SD, l) }.isSuccess) listener = l
    }

    private fun scanSubnet() {
        val ip = NetUtil.ipAddress(ctx)
        val parts = ip.split('.')
        if (parts.size != 4 || ip == "0.0.0.0") return
        val prefix = parts.take(3).joinToString(".")
        val own = parts[3].toIntOrNull() ?: 0
        // Router (.1) und typische Server-Adressen zuerst
        val order = (listOf(1, 2, 10, 100, 200, 254) + (2..253)).distinct().filter { it != own }
        for (i in order) {
            if (stopped.get() || found.get()) return
            runCatching {
                pool.execute {
                    if (found.get() || stopped.get()) return@execute
                    val open = runCatching { Socket().use { it.connect(InetSocketAddress("$prefix.$i", 8123), 400) }; true }.getOrDefault(false)
                    if (open) check("http://$prefix.$i:8123")
                }
            }
        }
    }
}
