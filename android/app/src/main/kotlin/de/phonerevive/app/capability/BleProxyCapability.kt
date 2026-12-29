package de.phonerevive.app.capability

import android.annotation.TargetApi
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import de.phonerevive.core.entity.EntityCategory
import de.phonerevive.core.entity.EntityKind
import de.phonerevive.core.entity.EntitySpec
import de.phonerevive.core.esphome.BleAdvertisement
import de.phonerevive.core.esphome.BleScannerControl
import de.phonerevive.core.esphome.EspHomeApiServer
import de.phonerevive.core.util.Log
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Bluetooth-Proxy (passiv): leitet BLE-Werbepakete an HA weiter, z. B. für Temperatursensoren,
 * Raumerkennung (Bermuda) oder Pflanzensensoren. Der Scan läuft nur, solange HA zuhört.
 */
class BleProxyCapability(sat: SatelliteContext, private val server: EspHomeApiServer) : AppCapability(sat) {
    private val adapter: BluetoothAdapter? = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
    private val queue = ConcurrentLinkedQueue<BleAdvertisement>()
    @Volatile private var scanning = false
    private var scanStartedAt = 0L
    private var seen = 0L
    private var callback21: Any? = null

    private val flush = object : Runnable {
        override fun run() {
            if (!scanning) return
            val batch = ArrayList<BleAdvertisement>()
            while (batch.size < 64) batch.add(queue.poll() ?: break)
            if (batch.isNotEmpty()) server.publishBleAdvertisements(batch)
            sat.main.postDelayed(this, 250)
        }
    }

    @Suppress("DEPRECATION")
    private val legacyCallback = BluetoothAdapter.LeScanCallback { device, rssi, record -> enqueue(device, rssi, record) }

    override fun start() {
        server.bluetoothProxyEnabled = true
        server.bleScanner = scannerControl
        registry.register(EntitySpec("ble_scanning", "BLE-Scan aktiv", EntityKind.BINARY_SENSOR, icon = "mdi:bluetooth-audio", category = EntityCategory.DIAGNOSTIC), false)
        registry.register(EntitySpec("ble_seen", "BLE-Pakete/min", EntityKind.SENSOR, icon = "mdi:bluetooth", category = EntityCategory.DIAGNOSTIC), 0f)
        registry.register(EntitySpec("ble_status", "Bluetooth-Status", EntityKind.TEXT_SENSOR, icon = "mdi:bluetooth-settings", category = EntityCategory.DIAGNOSTIC), status())
    }

    override fun stop() {
        stopScan()
        server.bleScanner = null
        server.bluetoothProxyEnabled = false
    }

    // Aufrufe vom ESPHome-Server (anderer Thread)
    private val scannerControl = object : BleScannerControl {
        override fun start(active: Boolean) { sat.main.post { startScan() } }
        override fun stop() { sat.main.post { stopScan() } }
    }

    private fun startScan() {
        val a = adapter ?: return
        if (scanning) return
        if (!a.isEnabled) {
            @Suppress("DEPRECATION")
            runCatching { a.enable() }
            sat.main.postDelayed({ startScan() }, 3000)
            return
        }
        try {
            if (Build.VERSION.SDK_INT >= 21) startScan21(a) else {
                @Suppress("DEPRECATION")
                a.startLeScan(legacyCallback)
            }
            scanning = true
            scanStartedAt = System.currentTimeMillis()
            registry.update("ble_scanning", true)
            sat.main.post(flush)
            Log.i("BLE", "Scan gestartet")
        } catch (e: Exception) {
            Log.w("BLE", "Scan nicht möglich: $e (Standort-Berechtigung?)")
        }
    }

    @TargetApi(21)
    private fun startScan21(a: BluetoothAdapter) {
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                enqueue(result.device, result.rssi, result.scanRecord?.bytes)
            }
            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach { enqueue(it.device, it.rssi, it.scanRecord?.bytes) }
            }
            override fun onScanFailed(errorCode: Int) {
                Log.w("BLE", "Scan fehlgeschlagen: $errorCode")
                scanning = false
                sat.main.postDelayed({ startScan() }, 10_000)
            }
        }
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).apply {
            if (Build.VERSION.SDK_INT >= 23) {
                setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
                setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
                setNumOfMatches(ScanSettings.MATCH_NUM_MAX_ADVERTISEMENT)
            }
            setReportDelay(0)
        }.build()
        // Ein leerer Filter verhindert, dass Android 8.1+ den Scan bei ausgeschaltetem Bildschirm stoppt
        a.bluetoothLeScanner?.startScan(listOf(ScanFilter.Builder().build()), settings, cb)
        callback21 = cb
    }

    private fun stopScan() {
        val a = adapter ?: return
        if (!scanning) return
        scanning = false
        runCatching {
            if (Build.VERSION.SDK_INT >= 21) (callback21 as? ScanCallback)?.let { a.bluetoothLeScanner?.stopScan(it) }
            else @Suppress("DEPRECATION") a.stopLeScan(legacyCallback)
        }
        queue.clear()
        registry.update("ble_scanning", false)
        Log.i("BLE", "Scan gestoppt")
    }

    private fun enqueue(device: BluetoothDevice, rssi: Int, record: ByteArray?) {
        if (record == null) return
        val addr = macToLong(device.address) ?: return
        seen++
        if (queue.size < 2000) queue.add(BleAdvertisement(addr, rssi, 0, trimRecord(record)))
    }

    /** Warum (nicht) gescannt wird; ohne Standort liefert Android ab 6 stillschweigend keine Ergebnisse. */
    private fun status(): String {
        val a = adapter ?: return "Kein Bluetooth"
        if (!a.isEnabled) return "Bluetooth aus"
        if (Build.VERSION.SDK_INT >= 23) {
            val fine = ctx.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
            val coarse = ctx.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!fine && !coarse) return "Keine Standort-Berechtigung"
            @Suppress("DEPRECATION")
            val mode = runCatching { android.provider.Settings.Secure.getInt(ctx.contentResolver, android.provider.Settings.Secure.LOCATION_MODE) }.getOrDefault(1)
            if (mode == 0) return "Standort aus (Android braucht ihn für BLE-Scans)"
        }
        return if (scanning) "Scannt" else "Wartet auf HA"
    }

    override fun tick() {
        registry.update("ble_status", status())
        registry.update("ble_seen", seen * 2f) // tick alle 30 s
        seen = 0
        // Android 7+ drosselt Scans, die länger als 30 min laufen: rechtzeitig neu starten
        if (scanning && System.currentTimeMillis() - scanStartedAt > 25 * 60_000L) { stopScan(); sat.main.postDelayed({ startScan() }, 1000) }
    }

    companion object {
        fun macToLong(mac: String): Long? = runCatching { mac.replace(":", "").toLong(16) }.getOrNull()

        /** Kürzt den Scan-Record auf die tatsächlich belegten AD-Strukturen (Rest ist Null-Auffüllung). */
        fun trimRecord(r: ByteArray): ByteArray {
            var i = 0
            while (i < r.size) {
                val len = r[i].toInt() and 0xFF
                if (len == 0) break
                i += len + 1
            }
            return r.copyOf(minOf(i, r.size, 62))
        }
    }
}
