package de.phonerevive.app

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Base64
import de.phonerevive.app.capability.AppCapability
import de.phonerevive.app.capability.AssistCapability
import de.phonerevive.app.capability.SoundEventsCapability
import de.phonerevive.app.capability.BatteryCapability
import de.phonerevive.app.capability.BleProxyCapability
import de.phonerevive.app.capability.BoincEngine
import de.phonerevive.app.capability.CameraCapability
import de.phonerevive.app.capability.DeviceCapability
import de.phonerevive.app.capability.DisplayCapability
import de.phonerevive.app.capability.FlashlightCapability
import de.phonerevive.app.capability.IrCapability
import de.phonerevive.app.capability.MediaCapability
import de.phonerevive.app.capability.SatelliteContext
import de.phonerevive.app.capability.SensorsCapability
import de.phonerevive.app.capability.SoundLevelCapability
import de.phonerevive.app.kiosk.KioskBus
import de.phonerevive.app.platform.NetUtil
import de.phonerevive.core.entity.CompositeBridge
import de.phonerevive.core.entity.EntityRegistry
import de.phonerevive.core.entity.HomeAssistantBridge
import de.phonerevive.core.esphome.DeviceIdentity
import de.phonerevive.core.esphome.EspHomeApiServer
import de.phonerevive.core.mqtt.MqttAdapter
import de.phonerevive.core.mqtt.PahoMqttLink
import de.phonerevive.core.profile.Capability
import de.phonerevive.core.runtime.ComputeManager
import de.phonerevive.core.util.Log
import java.util.Locale

/** Der laufende Satellit: Entities, Transporte und alle aktiven Fähigkeiten. */
class Satellite(private val ctx: Context, val config: Config) {
    val registry = EntityRegistry()
    var espHome: EspHomeApiServer? = null
        private set
    var mqtt: MqttAdapter? = null
        private set
    lateinit var bridge: HomeAssistantBridge
        private set
    lateinit var haStates: HaStateCache
        private set
    private val capabilities = ArrayList<AppCapability>()
    private var compute: ComputeManager? = null
    private var boinc: BoincEngine? = null
    private var nsd: NsdManager? = null
    private var nsdListener: NsdManager.RegistrationListener? = null
    private var ticker: Thread? = null
    @Volatile private var stopped = false

    fun identity() = DeviceIdentity(
        name = config.nodeName,
        friendlyName = config.friendlyName,
        mac = config.pseudoMac,
        model = "${Build.MANUFACTURER} ${Build.MODEL}".take(60),
        manufacturer = Build.MANUFACTURER.replaceFirstChar { it.uppercase() }.take(20),
        appVersion = BuildConfig.VERSION_NAME,
        suggestedArea = config.area,
        bluetoothMac = config.bluetoothMac,
    )

    fun start() {
        val id = identity()
        val bridges = ArrayList<HomeAssistantBridge>()
        if (config.useEspHome) {
            val psk = config.espHomeKey.takeIf { it.isNotEmpty() }?.let { Base64.decode(it, Base64.DEFAULT) }
            val server = EspHomeApiServer(registry, id, psk, config.espHomePort)
            espHome = server
            bridges += server
            Log.addSink(logForwarder)
        }
        if (config.useMqtt && config.mqttHost.isNotEmpty()) {
            val uri = if (config.mqttHost.contains("://")) config.mqttHost else "tcp://${config.mqttHost}:${config.mqttPort}"
            val adapter = MqttAdapter(registry, PahoMqttLink(uri, config.nodeName, config.mqttUser, config.mqttPassword),
                config.nodeName, config.friendlyName, id.model, id.manufacturer, BuildConfig.VERSION_NAME)
            mqtt = adapter
            bridges += adapter
        }
        bridge = CompositeBridge(bridges)
        haStates = HaStateCache(bridge)

        val caps = config.capabilities
        val sat = SatelliteContext(ctx, config, registry, bridge, espHome)

        // Rechnen und Akku zuerst: der Akku-Manager braucht den PV-Zustand
        if (Capability.COMPUTE in caps) {
            val engine = BoincEngine(ctx, config)
            boinc = engine
            compute = ComputeManager(registry, config.store, bridge, engine).also {
                it.userActive = { KioskBus.inUse(120_000) }
                it.cameraActive = { sat.camera?.active == true }
                it.registerEntities()
            }
            registry.register(de.phonerevive.core.entity.EntitySpec("compute_proxy", "Rechnen: Proxy (host:port)", de.phonerevive.core.entity.EntityKind.TEXT,
                category = de.phonerevive.core.entity.EntityCategory.CONFIG, icon = "mdi:server-network", textMaxLength = 128), config.boincProxy) { c ->
                if (c is de.phonerevive.core.entity.Command.SetText) { config.boincProxy = c.value; registry.update("compute_proxy", config.boincProxy) }
            }
        }
        add(BatteryCapability(sat, compute))
        add(DeviceCapability(sat))
        add(de.phonerevive.app.capability.NetworkGuardCapability(sat))
        if (Capability.DOOR_CONTACT in caps) add(de.phonerevive.app.capability.DoorContactCapability(sat))
        if (Capability.SCREEN_CONTROL in caps || Capability.DASHBOARD in caps) add(DisplayCapability(sat, Capability.DASHBOARD in caps))
        if (Capability.SENSORS in caps) add(SensorsCapability(sat))
        if (Capability.MEDIA in caps || Capability.ASSIST in caps) add(MediaCapability(sat, espHome != null))
        val vision = Capability.PRESENCE in caps || Capability.BARCODE in caps
        if (Capability.CAMERA in caps || vision) {
            // Gesichtserkennung braucht die Frontkamera (sofern nicht ausdrücklich anders gewählt)
            if (Capability.PRESENCE in caps && config.store.getString("camera.facing", "") == "") config.store.putString("camera.facing", "front")
            val cam = CameraCapability(sat, Capability.MOTION in caps).also { sat.camera = it }
            add(cam)
            if (vision) add(de.phonerevive.app.capability.VisionCapability(sat, cam, Capability.PRESENCE in caps, Capability.BARCODE in caps))
        }
        if (Capability.SOUND_LEVEL in caps) add(SoundLevelCapability(sat))
        if (Capability.SOUND_EVENTS in caps) add(SoundEventsCapability(sat))
        if (Capability.ASSIST in caps) espHome?.let { add(AssistCapability(sat, it, de.phonerevive.app.voice.WakeWords.create(ctx))) }
        if (Capability.BLE_PROXY in caps) espHome?.let { add(BleProxyCapability(sat, it)) }
        if (Capability.IR in caps) add(IrCapability(sat))
        val buttons = Capability.BUTTONS in caps
        val popups = Capability.POPUP in caps
        if (buttons || popups) add(de.phonerevive.app.capability.InteractionCapability(sat, buttons, popups))
        if (Capability.NFC in caps) add(de.phonerevive.app.capability.NfcCapability(sat))
        if (Capability.SMS in caps) add(de.phonerevive.app.capability.SmsCapability(sat))
        if (Capability.INTERCOM in caps) add(de.phonerevive.app.capability.IntercomCapability(sat))
        if (ctx.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_CAMERA_FLASH)) add(FlashlightCapability(sat))

        for (c in capabilities) {
            try { c.start() } catch (e: Exception) { Log.e("Satellite", "${c.javaClass.simpleName} konnte nicht starten: $e") }
        }
        compute?.attachIfConfigured()

        espHome?.start()
        espHome?.let { advertise(it.boundPort) }
        mqtt?.start()

        ticker = Thread({
            while (!stopped) {
                // Erst ticken, dann warten: Diagnosewerte (IP, Laufzeit, …) sind sofort da
                for (c in capabilities) runCatching { c.tick() }.onFailure { Log.w("Satellite", "tick ${c.javaClass.simpleName}: $it") }
                runCatching { compute?.tick() }
                try { Thread.sleep(30_000) } catch (e: InterruptedException) { break }
            }
        }, "satellite-tick").apply { isDaemon = true; start() }
        Log.i("Satellite", "Satellit läuft: ${capabilities.size} Fähigkeiten, Profil ${config.profile.title}")
    }

    private fun add(c: AppCapability) { capabilities += c }

    /** Leitet App-Logs an HA weiter (ESPHome-Logs in der Geräteansicht). */
    private val logForwarder = de.phonerevive.core.util.Log.Sink { level, tag, msg ->
        if (tag != "EspHomeApi") espHome?.log(level, "[$tag] $msg")
    }

    /** mDNS-Eintrag `_esphomelib._tcp`, damit HA das Gerät automatisch findet. */
    private fun advertise(port: Int) {
        val info = NsdServiceInfo().apply {
            serviceName = config.nodeName
            serviceType = "_esphomelib._tcp"
            this.port = port
            if (Build.VERSION.SDK_INT >= 21) {
                setAttribute("mac", config.pseudoMac.replace(":", "").lowercase(Locale.ROOT))
                setAttribute("version", EspHomeApiServer.ESPHOME_VERSION)
                setAttribute("friendly_name", config.friendlyName.take(60))
                setAttribute("platform", "Android")
                setAttribute("board", Build.MODEL.take(30))
                setAttribute("network", "wifi")
                setAttribute("project_name", "phonerevive.android")
                setAttribute("project_version", BuildConfig.VERSION_NAME)
                setAttribute("api_encryption", if (config.espHomeKey.isNotEmpty()) "Noise_NNpsk0_25519_ChaChaPoly_SHA256" else "")
            }
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) { Log.i("mDNS", "Angemeldet als ${i.serviceName}") }
            override fun onRegistrationFailed(i: NsdServiceInfo, code: Int) { Log.w("mDNS", "Anmeldung fehlgeschlagen: $code") }
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, code: Int) {}
        }
        runCatching {
            val m = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
            m.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
            nsd = m; nsdListener = listener
        }.onFailure { Log.w("mDNS", "NSD nicht verfügbar: $it") }
    }

    fun stop() {
        stopped = true
        ticker?.interrupt()
        runCatching { nsdListener?.let { nsd?.unregisterService(it) } }
        capabilities.reversed().forEach { runCatching { it.stop() } }
        boinc?.let { runCatching { it.shutdown() } }
        Log.removeSink(logForwarder)
        espHome?.stop()
        mqtt?.stop()
    }

    fun statusLine(): String {
        val parts = ArrayList<String>()
        espHome?.let { parts += "ESPHome ${NetUtil.ipAddress(ctx)}:${it.boundPort} (${if (it.connected) "HA verbunden" else "wartet auf HA"})" }
        mqtt?.let { parts += "MQTT ${if (it.connected) "verbunden" else "getrennt"}" }
        return parts.joinToString(" · ").ifEmpty { "Kein Protokoll eingerichtet" }
    }
}
