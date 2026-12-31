package de.phonerevive.app.platform

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.ConsumerIrManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Build
import android.webkit.WebSettings
import de.phonerevive.core.profile.DeviceFeatures

/** Ermittelt, was das Gerät kann. */
object DeviceProbe {
    fun probe(ctx: Context, checkRoot: Boolean = true): DeviceFeatures {
        val pm = ctx.packageManager
        val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        @Suppress("DEPRECATION")
        val cams = runCatching { android.hardware.Camera.getNumberOfCameras() }.getOrDefault(0)
        var front = false
        @Suppress("DEPRECATION")
        for (i in 0 until cams) {
            val info = android.hardware.Camera.CameraInfo()
            runCatching { android.hardware.Camera.getCameraInfo(i, info) }
            if (info.facing == android.hardware.Camera.CameraInfo.CAMERA_FACING_FRONT) front = true
        }
        val ir = runCatching { (ctx.getSystemService(Context.CONSUMER_IR_SERVICE) as? ConsumerIrManager)?.hasIrEmitter() == true }.getOrDefault(false)
        return DeviceFeatures(
            sdkInt = Build.VERSION.SDK_INT,
            hasCamera = cams > 0,
            hasFrontCamera = front,
            hasMicrophone = pm.hasSystemFeature(PackageManager.FEATURE_MICROPHONE),
            hasBluetoothLe = pm.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE),
            hasIrEmitter = ir,
            hasLightSensor = sm.getDefaultSensor(Sensor.TYPE_LIGHT) != null,
            hasProximitySensor = sm.getDefaultSensor(Sensor.TYPE_PROXIMITY) != null,
            hasPressureSensor = sm.getDefaultSensor(Sensor.TYPE_PRESSURE) != null,
            hasAccelerometer = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null,
            hasFlash = pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH),
            hasRoot = checkRoot && AndroidRootShell.available,
            isDeviceOwner = isDeviceOwner(ctx),
            supportedAbis = abis(),
            webViewMajor = webViewMajor(ctx),
            hasMagnetometer = sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD) != null,
            hasNfc = pm.hasSystemFeature(PackageManager.FEATURE_NFC),
            hasTelephony = pm.hasSystemFeature(PackageManager.FEATURE_TELEPHONY),
            hasSpeaker = Build.VERSION.SDK_INT < 21 || pm.hasSystemFeature(PackageManager.FEATURE_AUDIO_OUTPUT),
            cpuCores = Runtime.getRuntime().availableProcessors(),
        )
    }

    /**
     * Als Device Owner (ab Android 6) erteilt sich die App alle angeforderten Laufzeit-Berechtigungen
     * selbst, damit ein Kiosk-Gerät ohne Antippen von Dialogen läuft. Gibt die Anzahl neu erteilter zurück.
     */
    fun grantPermissionsAsOwner(ctx: Context): Int {
        if (android.os.Build.VERSION.SDK_INT < 23 || !isDeviceOwner(ctx)) return 0
        val dpm = ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val admin = de.phonerevive.app.AdminReceiver.component(ctx)
        val requested = runCatching {
            ctx.packageManager.getPackageInfo(ctx.packageName, android.content.pm.PackageManager.GET_PERMISSIONS).requestedPermissions
        }.getOrNull() ?: return 0
        var granted = 0
        for (perm in requested) {
            if (ctx.checkSelfPermission(perm) == android.content.pm.PackageManager.PERMISSION_GRANTED) continue
            val dangerous = runCatching {
                val info = ctx.packageManager.getPermissionInfo(perm, 0)
                @Suppress("DEPRECATION")
                (info.protectionLevel and android.content.pm.PermissionInfo.PROTECTION_MASK_BASE) == android.content.pm.PermissionInfo.PROTECTION_DANGEROUS
            }.getOrDefault(false)
            if (!dangerous) continue
            if (runCatching { dpm.setPermissionGrantState(admin, ctx.packageName, perm, DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED) }.getOrDefault(false)) granted++
        }
        return granted
    }

    fun isDeviceOwner(ctx: Context): Boolean {
        val dpm = ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        return runCatching { dpm.isDeviceOwnerApp(ctx.packageName) }.getOrDefault(false)
    }

    @Suppress("DEPRECATION")
    fun abis(): List<String> = if (Build.VERSION.SDK_INT >= 21) Build.SUPPORTED_ABIS.toList() else listOfNotNull(Build.CPU_ABI, Build.CPU_ABI2).filter { it.isNotEmpty() }

    fun webViewMajor(ctx: Context): Int {
        val ua = runCatching { WebSettings.getDefaultUserAgent(ctx) }.getOrNull() ?: return 0
        return Regex("Chrome/(\\d+)").find(ua)?.groupValues?.get(1)?.toIntOrNull() ?: 0
    }

    fun summary(f: DeviceFeatures): List<String> = listOf(
        "Android-API ${f.sdkInt}",
        "Kamera: " + if (f.hasCamera) (if (f.hasFrontCamera) "ja (inkl. Front)" else "ja") else "nein",
        "Mikrofon: " + yn(f.hasMicrophone),
        "Bluetooth LE: " + yn(f.hasBluetoothLe),
        "IR-Sender: " + yn(f.hasIrEmitter),
        "Lichtsensor: " + yn(f.hasLightSensor) + ", Annäherung: " + yn(f.hasProximitySensor) + ", Luftdruck: " + yn(f.hasPressureSensor),
        "Magnetsensor: " + yn(f.hasMagnetometer) + ", NFC: " + yn(f.hasNfc) + ", SIM/Telefonie: " + yn(f.hasTelephony),
        "Root: " + yn(f.hasRoot),
        "Device Owner: " + yn(f.isDeviceOwner),
        "WebView: " + (if (f.webViewMajor > 0) "Chromium ${f.webViewMajor}" else "unbekannt") +
            if (f.canRunHaFrontend) " (HA-Dashboard möglich)" else " (zu alt für das HA-Dashboard, Lite-Panel empfohlen)",
        "Prozessor: " + f.supportedAbis.joinToString(", "),
    )

    private fun yn(b: Boolean) = if (b) "ja" else "nein"
}
