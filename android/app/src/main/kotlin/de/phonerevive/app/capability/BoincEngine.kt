package de.phonerevive.app.capability

import android.content.Context
import de.phonerevive.app.Config
import de.phonerevive.core.battery.BatterySnapshot
import de.phonerevive.core.compute.BoincRpcClient
import de.phonerevive.core.compute.BoincStatus
import de.phonerevive.core.runtime.ComputeEngine
import de.phonerevive.core.util.Log
import java.io.File

/**
 * Startet den BOINC-Client (offizielle Binärdatei, LGPL) als Unterprozess und steuert ihn per GUI-RPC.
 *
 * Die Binärdatei liegt als `lib/<abi>/libboinc.so` in der APK (siehe tools/fetch-boinc.sh), weil
 * Android Programme nur aus dem Bibliotheksverzeichnis zuverlässig ausführen lässt.
 */
class BoincEngine(private val ctx: Context, private val config: Config) : ComputeEngine {
    private val binary = File(ctx.applicationInfo.nativeLibraryDir, "libboinc.so")
    private val dataDir = File(ctx.filesDir, "boinc")
    private var process: Process? = null
    private var rpc: BoincRpcClient? = null
    private var lastCpu = -1
    private var appliedProxy: String? = null

    override val available: Boolean
        get() = binary.exists()

    override val unavailableReason: String
        get() = when {
            !binary.exists() -> "BOINC-Client fehlt in dieser APK (Build mit tools/fetch-boinc.sh)"
            else -> ""
        }

    @Synchronized
    override fun ensureStarted(): Boolean {
        if (!available) return false
        if (process != null && isAlive(process!!) && rpc?.isOpen == true) return true
        try {
            if (process == null || !isAlive(process!!)) startProcess()
            val client = BoincRpcClient(password = config.boincPassword)
            var lastError: Exception? = null
            rpc = null
            for (attempt in 0 until 20) {
                try { client.connect(); rpc = client; break } catch (e: Exception) { lastError = e; Thread.sleep(500) }
            }
            if (rpc == null) throw lastError ?: IllegalStateException("BOINC antwortet nicht")
            rpc!!.setRunMode("never")
            rpc!!.setNetworkMode("auto")
            lastCpu = -1
            appliedProxy = null
            applyProxy()
            return true
        } catch (e: Exception) {
            Log.w("Boinc", "Start fehlgeschlagen: $e")
            return false
        }
    }

    private fun startProcess() {
        dataDir.mkdirs()
        File(dataDir, "gui_rpc_auth.cfg").writeText(config.boincPassword)
        // Zertifikate für die Projekt-Server (HTTPS)
        val ca = File(dataDir, "ca-bundle.crt")
        if (!ca.exists()) runCatching { ctx.assets.open("boinc/ca-bundle.crt").use { i -> ca.outputStream().use { i.copyTo(it) } } }
        File(dataDir, "remote_hosts.cfg").delete()
        val pb = ProcessBuilder(binary.absolutePath, "--gui_rpc_port", "31416", "--redirectio", "--no_gpus")
            .directory(dataDir)
            .redirectErrorStream(true)
        process = pb.start()
        Thread { runCatching { process?.inputStream?.bufferedReader()?.forEachLine { Log.d("BoincClient", it) } } }.apply { isDaemon = true }.start()
        Log.i("Boinc", "BOINC-Client gestartet")
    }

    private fun isAlive(p: Process): Boolean = try { p.exitValue(); false } catch (e: IllegalThreadStateException) { true }

    @Synchronized
    override fun run(cpuPercent: Int) {
        val r = rpc ?: return
        try {
            if (cpuPercent != lastCpu) { r.setCpuPercent(cpuPercent); lastCpu = cpuPercent }
            applyProxy()
            r.setRunMode("always")
        } catch (e: Exception) { Log.w("Boinc", "run: $e"); rpc = null }
    }

    /** Ohne Internet braucht BOINC einen Proxy im Heimnetz; Änderungen aus HA gelten sofort. */
    private fun applyProxy() {
        val p = config.boincProxy
        if (p == appliedProxy) return
        runCatching { rpc?.setProxy(p); appliedProxy = p; Log.i("Boinc", if (p.isEmpty()) "Kein Proxy" else "Proxy: $p") }
            .onFailure { Log.w("Boinc", "Proxy setzen fehlgeschlagen: $it") }
    }

    @Synchronized
    override fun pause() {
        try { rpc?.setRunMode("never") } catch (e: Exception) { rpc = null }
    }

    @Synchronized
    override fun status(): BoincStatus? = try { rpc?.status() } catch (e: Exception) { rpc = null; null }

    @Synchronized
    override fun attach(url: String, accountKey: String, name: String): Boolean = try {
        val r = rpc ?: return false
        if (r.projectUrls().none { it.trimEnd('/') == url.trimEnd('/') }) r.attachProject(url, accountKey, name)
        true
    } catch (e: Exception) { Log.w("Boinc", "Anmeldung bei $name fehlgeschlagen: $e"); false }

    @Synchronized
    override fun reportDevice(battery: BatterySnapshot, userActive: Boolean) {
        try { rpc?.reportDeviceStatus(battery.plugged, battery.level, battery.temperatureC, userActive, config.nodeName) } catch (e: Exception) { rpc = null }
    }

    @Synchronized
    override fun shutdown() {
        rpc?.quit(); rpc?.close(); rpc = null
        process?.let { p -> Thread.sleep(500); runCatching { p.destroy() } }
        process = null
    }
}
