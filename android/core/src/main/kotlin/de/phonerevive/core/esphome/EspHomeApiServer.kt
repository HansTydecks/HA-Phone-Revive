package de.phonerevive.core.esphome

import de.phonerevive.core.entity.Command
import de.phonerevive.core.entity.EntityKind
import de.phonerevive.core.entity.EntityRegistry
import de.phonerevive.core.entity.EntitySpec
import de.phonerevive.core.entity.HomeAssistantBridge
import de.phonerevive.core.entity.LightState
import de.phonerevive.core.entity.MediaAction
import de.phonerevive.core.entity.MediaPlayerState
import de.phonerevive.core.entity.ArgType
import de.phonerevive.core.proto.ProtoMessage
import de.phonerevive.core.proto.ProtoWriter
import de.phonerevive.core.util.Log
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList

/**
 * ESPHome-Native-API-Server. Home Assistant verbindet sich hierher wie zu einem ESP32.
 *
 * Unterstützt: Entities (Sensor, Binärsensor, Textsensor, Schalter, Zahl, Auswahl, Text, Taste,
 * Licht, Kamera, Media-Player, Event), Benutzeraktionen, HA-Aktionen und -Zustände,
 * Logs, BLE-Proxy (passive Rohdaten) und den Sprach-Satelliten (Audio über die API).
 */
class EspHomeApiServer(
    private val registry: EntityRegistry,
    @Volatile var identity: DeviceIdentity,
    /** 32-Byte-PSK (Base64 in HA). null = unverschlüsselt. */
    private val psk: ByteArray?,
    private val port: Int = DEFAULT_PORT,
) : HomeAssistantBridge {

    companion object {
        const val DEFAULT_PORT = 6053
        const val API_MAJOR = 1
        const val API_MINOR = 12
        const val ESPHOME_VERSION = "2026.1.0"
        private const val TAG = "EspHomeApi"
        private const val CAMERA_CHUNK = 16 * 1024
    }

    var cameraProvider: CameraProvider? = null
    var bleScanner: BleScannerControl? = null
    var voiceHandler: VoiceSatelliteHandler? = null
    /** Uhrzeit von HA (Unix-Sekunden, Zeitzone als Text); Geräte ohne Internet haben kein NTP. */
    var timeListener: ((epochSeconds: Long, timezone: String) -> Unit)? = null

    /** Fragt bei allen verbundenen HA-Instanzen die Uhrzeit an. */
    fun requestTime() {
        connections.filter { it.haStatesSubscribed }.forEach { it.send(Msg.GET_TIME_REQUEST, ByteArray(0)) }
    }
    /** Wenn gesetzt, meldet das Gerät den BLE-Proxy an HA. */
    var bluetoothProxyEnabled = false
    var voiceAssistantEnabled = false

    private var serverSocket: ServerSocket? = null
    private val connections = CopyOnWriteArrayList<Connection>()
    private val haStateSubscriptions = CopyOnWriteArrayList<Triple<String, String?, (String) -> Unit>>()
    @Volatile private var running = false

    private val stateListener = EntityRegistry.Listener { spec, state ->
        val msg = encodeState(spec, state) ?: return@Listener
        connections.filter { it.statesSubscribed }.forEach { it.send(msg.first, msg.second) }
    }

    private val structureListener = EntityRegistry.StructureListener {
        // Neue Entities: HA liest die Liste nur beim Verbinden. Verbindung trennen, HA verbindet neu.
        connections.forEach { it.requestReconnect() }
    }

    val clientCount: Int get() = connections.count { it.authenticated }

    /** HA hat den Sprach-Satelliten abonniert. */
    val voiceReady: Boolean get() = connections.any { it.voiceSubscribed }

    override val connected: Boolean get() = connections.any { it.authenticated }

    fun start() {
        if (running) return
        running = true
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(port))
        serverSocket = ss
        registry.addListener(stateListener)
        registry.addStructureListener(structureListener)
        Thread({
            while (running) {
                try {
                    val s = ss.accept()
                    // Während stop() angenommen: sofort schließen, sonst bliebe eine verwaiste Verbindung offen
                    if (!running) { runCatching { s.close() }; break }
                    val c = Connection(s)
                    connections.add(c)
                    if (!running) { c.close(); connections.remove(c); break }
                    Thread(c, "esphome-conn-${s.inetAddress.hostAddress}").apply { isDaemon = true }.start()
                } catch (e: IOException) {
                    if (running) Log.w(TAG, "Accept fehlgeschlagen: ${e.message}")
                }
            }
        }, "esphome-accept").apply { isDaemon = true }.start()
        Log.i(TAG, "ESPHome-API lauscht auf Port $port (${if (psk != null) "verschlüsselt" else "unverschlüsselt"})")
    }

    fun stop() {
        running = false
        registry.removeListener(stateListener)
        registry.removeStructureListener(structureListener)
        // Erst nicht mehr annehmen, dann trennen: HA verbindet sich sofort neu und darf nicht beim alten Server landen
        runCatching { serverSocket?.close() }
        connections.forEach { it.close() }
        connections.clear()
        bleScanner?.stop()
    }

    val boundPort: Int get() = serverSocket?.localPort ?: port

    // ---------- Rückkanal zu Home Assistant ----------

    override fun callAction(action: String, data: Map<String, String>): Boolean {
        val targets = connections.filter { it.haServicesSubscribed }
        if (targets.isEmpty()) return false
        val w = ProtoWriter().string(1, action)
        data.forEach { (k, v) -> w.message(2, ProtoWriter().string(1, k).string(2, v)) }
        targets.forEach { it.send(Msg.HA_ACTION_REQUEST, w.toByteArray()) }
        return true
    }

    /** Löst ein HA-Event aus (z. B. "esphome.phone_revive_tap"). */
    fun fireHaEvent(event: String, data: Map<String, String>): Boolean {
        val w = ProtoWriter().string(1, event)
        data.forEach { (k, v) -> w.message(2, ProtoWriter().string(1, k).string(2, v)) }
        w.bool(5, true)
        val targets = connections.filter { it.haServicesSubscribed }
        targets.forEach { it.send(Msg.HA_ACTION_REQUEST, w.toByteArray()) }
        return targets.isNotEmpty()
    }

    override fun fireEvent(event: String, data: Map<String, String>): Boolean = fireHaEvent(event, data)

    override fun subscribeState(entityId: String, attribute: String?, callback: (String) -> Unit) {
        haStateSubscriptions.add(Triple(entityId, attribute, callback))
        val msg = ProtoWriter().string(1, entityId).string(2, attribute).toByteArray()
        connections.filter { it.haStatesSubscribed }.forEach { it.send(Msg.SUBSCRIBE_HA_STATE_RESPONSE, msg) }
    }

    fun log(level: Int, message: String) {
        val msg = ProtoWriter().enum(1, level).bytes(3, message.toByteArray()).toByteArray()
        connections.filter { it.logLevel >= level }.forEach { it.send(Msg.LOG_RESPONSE, msg) }
    }

    // ---------- BLE-Proxy ----------

    fun publishBleAdvertisements(ads: List<BleAdvertisement>) {
        if (ads.isEmpty()) return
        val targets = connections.filter { it.bleSubscribed }
        if (targets.isEmpty()) return
        val w = ProtoWriter()
        ads.forEach { a ->
            w.message(1, ProtoWriter().uint64(1, a.address).sint32(2, a.rssi).uint32(3, a.addressType).bytes(4, a.data))
        }
        val data = w.toByteArray()
        targets.forEach { it.send(Msg.BLE_RAW_ADVERTISEMENTS, data) }
    }

    private fun updateBleScanner() {
        val wanted = connections.any { it.bleSubscribed }
        if (wanted) bleScanner?.start(connections.any { it.bleActive }) else bleScanner?.stop()
    }

    // ---------- Sprach-Satellit ----------

    private val voiceTarget: Connection? get() = connections.firstOrNull { it.voiceSubscribed }

    /** Startet eine Sprach-Pipeline in HA. Gibt false zurück, wenn HA nicht als Satellit verbunden ist. */
    /** [useWakeWord]: HA erkennt das Wake-Word selbst (openWakeWord), das Gerät streamt dauerhaft. */
    /** [wakeWordPhrase]: das Gerät hat das Wake-Word selbst erkannt (wird in HA angezeigt). */
    fun startVoicePipeline(conversationId: String = "", useWakeWord: Boolean = false, wakeWordPhrase: String = ""): Boolean {
        val c = voiceTarget ?: return false
        val flags = 1 /* USE_VAD */ or (if (useWakeWord) 2 /* USE_WAKE_WORD */ else 0)
        c.send(Msg.VOICE_ASSISTANT_REQUEST, ProtoWriter().bool(1, true).string(2, conversationId)
            .uint32(3, flags).string(5, wakeWordPhrase).toByteArray())
        return true
    }

    fun stopVoicePipeline() {
        voiceTarget?.send(Msg.VOICE_ASSISTANT_REQUEST, ProtoWriter().bool(1, false).toByteArray())
    }

    /** 16 kHz, 16 Bit, mono, Little Endian. */
    fun sendVoiceAudio(pcm: ByteArray, end: Boolean = false) {
        voiceTarget?.send(Msg.VOICE_ASSISTANT_AUDIO, ProtoWriter().bytes(1, pcm).bool(2, end).toByteArray())
    }

    fun announceFinished(success: Boolean) {
        voiceTarget?.send(Msg.VOICE_ASSISTANT_ANNOUNCE_FINISHED, ProtoWriter().bool(1, success).toByteArray())
    }

    // ---------- Kodierung ----------

    private fun deviceInfo(): ByteArray {
        val id = identity
        val w = ProtoWriter()
            .string(2, id.name)
            .string(3, id.mac)
            .string(4, ESPHOME_VERSION)
            .string(5, "PhoneRevive ${id.appVersion}")
            .string(6, id.model)
            .string(8, "phonerevive.android")
            .string(9, id.appVersion)
            .string(12, id.manufacturer)
            .string(13, id.friendlyName)
            .string(16, id.suggestedArea)
            .bool(19, psk != null)
        if (bluetoothProxyEnabled) {
            w.uint32(15, Features.BLE_PASSIVE_SCAN or Features.BLE_RAW_ADVERTISEMENTS or Features.BLE_STATE_AND_MODE)
            w.string(18, id.bluetoothMac.ifEmpty { id.mac })
        }
        if (voiceAssistantEnabled) {
            w.uint32(17, Features.VOICE_ASSISTANT or Features.VOICE_API_AUDIO or Features.VOICE_ANNOUNCE or
                Features.VOICE_START_CONVERSATION or Features.VOICE_TIMERS)
        }
        return w.toByteArray()
    }

    private fun header(spec: EntitySpec): ProtoWriter = ProtoWriter().string(1, spec.objectId).fixed32(2, spec.key).string(3, spec.name)

    internal fun encodeListEntity(spec: EntitySpec): Pair<Int, ByteArray> {
        val cat = spec.category.esphome
        return when (spec.kind) {
            EntityKind.BINARY_SENSOR -> Msg.LIST_BINARY_SENSOR to header(spec).string(5, spec.deviceClass).bool(7, spec.disabledByDefault)
                .string(8, spec.icon).enum(9, cat).toByteArray()
            EntityKind.SENSOR -> Msg.LIST_SENSOR to header(spec).string(5, spec.icon).string(6, spec.unit).int32(7, spec.accuracy)
                .string(9, spec.deviceClass).enum(10, spec.stateClass.esphome).bool(12, spec.disabledByDefault).enum(13, cat).toByteArray()
            EntityKind.SWITCH -> Msg.LIST_SWITCH to header(spec).string(5, spec.icon).bool(7, spec.disabledByDefault).enum(8, cat)
                .string(9, spec.deviceClass).toByteArray()
            EntityKind.TEXT_SENSOR -> Msg.LIST_TEXT_SENSOR to header(spec).string(5, spec.icon).bool(6, spec.disabledByDefault).enum(7, cat)
                .string(8, spec.deviceClass).toByteArray()
            EntityKind.LIGHT -> Msg.LIST_LIGHT to header(spec).packedVarints(12, listOf(if (spec.dimmable) 3 else 1))
                .bool(5, spec.dimmable).bool(13, spec.disabledByDefault).string(14, spec.icon).enum(15, cat).toByteArray()
            EntityKind.NUMBER -> Msg.LIST_NUMBER to header(spec).string(5, spec.icon).float(6, spec.min, true).float(7, spec.max, true)
                .float(8, spec.step, true).bool(9, spec.disabledByDefault).enum(10, cat).string(11, spec.unit).enum(12, 2 /* Slider */)
                .string(13, spec.deviceClass).toByteArray()
            EntityKind.SELECT -> Msg.LIST_SELECT to header(spec).string(5, spec.icon).also { w -> spec.options.forEach { w.string(6, it, true) } }
                .bool(7, spec.disabledByDefault).enum(8, cat).toByteArray()
            EntityKind.BUTTON -> Msg.LIST_BUTTON to header(spec).string(5, spec.icon).bool(6, spec.disabledByDefault).enum(7, cat)
                .string(8, spec.deviceClass).toByteArray()
            EntityKind.TEXT -> Msg.LIST_TEXT to header(spec).string(5, spec.icon).bool(6, spec.disabledByDefault).enum(7, cat)
                .uint32(9, spec.textMaxLength).enum(11, if (spec.password) 1 else 0).toByteArray()
            EntityKind.CAMERA -> Msg.LIST_CAMERA to header(spec).bool(5, spec.disabledByDefault).string(6, spec.icon).enum(7, cat).toByteArray()
            EntityKind.MEDIA_PLAYER -> Msg.LIST_MEDIA_PLAYER to header(spec).string(5, spec.icon).bool(6, spec.disabledByDefault).enum(7, cat)
                .bool(8, true)
                .message(9, ProtoWriter().string(1, "mp3").uint32(2, 44100).uint32(3, 2).enum(4, 0).uint32(5, 2))
                .message(9, ProtoWriter().string(1, "mp3").uint32(2, 44100).uint32(3, 1).enum(4, 1).uint32(5, 2))
                .uint32(11, Features.MP_PAUSE or Features.MP_VOLUME_SET or Features.MP_VOLUME_MUTE or Features.MP_PLAY_MEDIA or
                    Features.MP_STOP or Features.MP_TURN_ON or Features.MP_TURN_OFF)
                .toByteArray()
            EntityKind.EVENT -> Msg.LIST_EVENT to header(spec).string(5, spec.icon).bool(6, spec.disabledByDefault).enum(7, cat)
                .string(8, spec.deviceClass).also { w -> spec.options.forEach { w.string(9, it, true) } }.toByteArray()
        }
    }

    internal fun encodeState(spec: EntitySpec, state: Any?): Pair<Int, ByteArray>? {
        val k = spec.key
        return when (spec.kind) {
            EntityKind.SENSOR -> {
                val v = (state as? Number)?.toFloat()
                Msg.SENSOR_STATE to ProtoWriter().fixed32(1, k).float(2, v ?: 0f).bool(3, v == null || v.isNaN()).toByteArray()
            }
            EntityKind.BINARY_SENSOR -> Msg.BINARY_SENSOR_STATE to ProtoWriter().fixed32(1, k).bool(2, state == true).bool(3, state == null).toByteArray()
            EntityKind.TEXT_SENSOR -> Msg.TEXT_SENSOR_STATE to ProtoWriter().fixed32(1, k).string(2, state?.toString() ?: "").bool(3, state == null).toByteArray()
            EntityKind.SWITCH -> Msg.SWITCH_STATE to ProtoWriter().fixed32(1, k).bool(2, state == true).toByteArray()
            EntityKind.NUMBER -> {
                val v = (state as? Number)?.toFloat()
                Msg.NUMBER_STATE to ProtoWriter().fixed32(1, k).float(2, v ?: 0f).bool(3, v == null).toByteArray()
            }
            EntityKind.SELECT -> Msg.SELECT_STATE to ProtoWriter().fixed32(1, k).string(2, state?.toString() ?: "").bool(3, state == null).toByteArray()
            EntityKind.TEXT -> Msg.TEXT_STATE to ProtoWriter().fixed32(1, k).string(2, state?.toString() ?: "").bool(3, state == null).toByteArray()
            EntityKind.LIGHT -> {
                val l = state as? LightState ?: LightState(false)
                Msg.LIGHT_STATE to ProtoWriter().fixed32(1, k).bool(2, l.on).float(3, l.brightness)
                    .enum(11, if (spec.dimmable) 3 else 1).float(10, 1f).toByteArray()
            }
            EntityKind.MEDIA_PLAYER -> {
                val m = state as? MediaPlayerState ?: return null
                Msg.MEDIA_PLAYER_STATE to ProtoWriter().fixed32(1, k).enum(2, m.state.esphome).float(3, m.volume).bool(4, m.muted).toByteArray()
            }
            EntityKind.EVENT -> {
                val t = state as? String ?: return null
                Msg.EVENT_RESPONSE to ProtoWriter().fixed32(1, k).string(2, t).toByteArray()
            }
            EntityKind.BUTTON, EntityKind.CAMERA -> null
        }
    }

    // ---------- Verbindung ----------

    private inner class Connection(private val socket: Socket) : Runnable {
        @Volatile var authenticated = false
        @Volatile var statesSubscribed = false
        @Volatile var haServicesSubscribed = false
        @Volatile var haStatesSubscribed = false
        @Volatile var bleSubscribed = false
        @Volatile var bleActive = false
        @Volatile var voiceSubscribed = false
        @Volatile var logLevel = 0
        private var codec: FrameCodec? = null
        private val remote = socket.inetAddress?.hostAddress ?: "?"
        /**
         * Eigener Sende-Thread: send() wird auch vom Android-Hauptthread aufgerufen (z. B. wenn eine
         * Durchsage endet), und Netzwerk-Zugriffe sind dort verboten. Hält außerdem die Reihenfolge.
         */
        private val writer = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "esphome-send-$remote").apply { isDaemon = true }
        }

        fun send(type: Int, data: ByteArray) {
            val c = codec ?: return
            try {
                writer.execute {
                    try {
                        c.write(type, data)
                    } catch (e: IOException) {
                        close()
                    }
                }
            } catch (e: java.util.concurrent.RejectedExecutionException) {
                // Verbindung ist schon geschlossen
            }
        }

        fun requestReconnect() {
            send(Msg.DISCONNECT_REQUEST, ByteArray(0))
        }

        fun close() {
            if (connections.remove(this)) {
                writer.shutdown()
                runCatching { socket.close() }
                if (bleSubscribed) { bleSubscribed = false; updateBleScanner() }
                if (voiceSubscribed) { voiceSubscribed = false; voiceHandler?.onStopListening() }
                Log.i(TAG, "Verbindung zu $remote beendet")
            }
        }

        override fun run() {
            try {
                socket.tcpNoDelay = true
                socket.soTimeout = 150_000
                val input = BufferedInputStream(socket.getInputStream())
                val output = BufferedOutputStream(socket.getOutputStream())
                val first = input.read()
                codec = when {
                    first == 0 && psk == null -> PlaintextCodec(input, output, firstByteConsumed = true)
                    first == 0 && psk != null -> {
                        // Client ohne Schlüssel: signalisieren, dass Verschlüsselung nötig ist.
                        output.write(byteArrayOf(1, 0, 0)); output.flush()
                        throw IOException("Client nutzt keine Verschlüsselung, Gerät verlangt sie")
                    }
                    first == 1 && psk != null -> NoiseCodec(input, output, psk, identity.name, identity.mac).also { it.handshake() }
                    first == 1 -> {
                        output.write(byteArrayOf(0)); output.flush()
                        throw IOException("Client verlangt Verschlüsselung, Gerät hat keinen Schlüssel")
                    }
                    else -> throw IOException("Unbekanntes Präambel-Byte $first")
                }
                Log.i(TAG, "Verbindung von $remote")
                while (true) {
                    val p = codec!!.read()
                    handle(p.type, ProtoMessage.parse(p.data))
                }
            } catch (e: SocketException) {
                // Verbindung geschlossen
            } catch (e: IOException) {
                Log.d(TAG, "Verbindung $remote: ${e.message}")
            } catch (e: Exception) {
                Log.w(TAG, "Fehler in Verbindung $remote: $e")
            } finally {
                close()
            }
        }

        private fun handle(type: Int, m: ProtoMessage) {
            when (type) {
                Msg.HELLO_REQUEST -> {
                    authenticated = true
                    send(Msg.HELLO_RESPONSE, ProtoWriter().uint32(1, API_MAJOR).uint32(2, API_MINOR)
                        .string(3, "PhoneRevive ${identity.appVersion}", true).string(4, identity.name, true).toByteArray())
                }
                Msg.AUTH_REQUEST -> send(Msg.AUTH_RESPONSE, ByteArray(0))
                Msg.DISCONNECT_REQUEST -> {
                    send(Msg.DISCONNECT_RESPONSE, ByteArray(0))
                    // erst schließen, wenn die Antwort raus ist
                    runCatching { writer.execute { close() } }.onFailure { close() }
                }
                Msg.DISCONNECT_RESPONSE -> close()
                Msg.PING_REQUEST -> send(Msg.PING_RESPONSE, ByteArray(0))
                Msg.PING_RESPONSE -> {}
                Msg.DEVICE_INFO_REQUEST -> send(Msg.DEVICE_INFO_RESPONSE, deviceInfo())
                Msg.LIST_ENTITIES_REQUEST -> {
                    registry.all().forEach { val (t, d) = encodeListEntity(it); send(t, d) }
                    registry.actions().forEach { a ->
                        val w = ProtoWriter().string(1, a.name).fixed32(2, a.key)
                        a.args.forEach { arg -> w.message(3, ProtoWriter().string(1, arg.name).enum(2, arg.type.esphome)) }
                        send(Msg.LIST_SERVICES, w.toByteArray())
                    }
                    send(Msg.LIST_DONE, ByteArray(0))
                }
                Msg.SUBSCRIBE_STATES -> {
                    statesSubscribed = true
                    registry.all().forEach { spec ->
                        if (spec.kind == EntityKind.EVENT) return@forEach
                        encodeState(spec, registry.state(spec.objectId))?.let { send(it.first, it.second) }
                    }
                }
                Msg.SUBSCRIBE_LOGS -> logLevel = m.uint32(1)
                Msg.SUBSCRIBE_HA_SERVICES -> haServicesSubscribed = true
                Msg.SUBSCRIBE_HA_STATES -> {
                    haStatesSubscribed = true
                    send(Msg.GET_TIME_REQUEST, ByteArray(0))
                    haStateSubscriptions.forEach { (e, a, _) -> send(Msg.SUBSCRIBE_HA_STATE_RESPONSE, ProtoWriter().string(1, e).string(2, a).toByteArray()) }
                }
                Msg.HA_STATE_RESPONSE -> {
                    val entity = m.string(1); val state = m.string(2); val attr = m.string(3).ifEmpty { null }
                    haStateSubscriptions.filter { it.first == entity && it.second == attr }.forEach { runCatching { it.third(state) } }
                }
                Msg.GET_TIME_RESPONSE -> {
                    val epoch = m.fixed32(1).toLong() and 0xFFFFFFFFL
                    if (epoch > 0) runCatching { timeListener?.invoke(epoch, m.string(2)) }
                }
                Msg.SWITCH_COMMAND -> command(m, Command.SetBool(m.bool(2)))
                Msg.NUMBER_COMMAND -> command(m, Command.SetNumber(m.float(2)))
                Msg.SELECT_COMMAND -> command(m, Command.SetText(m.string(2)))
                Msg.TEXT_COMMAND -> command(m, Command.SetText(m.string(2)))
                Msg.BUTTON_COMMAND -> command(m, Command.Press)
                Msg.LIGHT_COMMAND -> command(m, Command.SetLight(
                    if (m.bool(2)) m.bool(3) else null,
                    if (m.bool(4)) m.float(5) else null,
                ))
                Msg.MEDIA_PLAYER_COMMAND -> {
                    val announcement = m.bool(8) && m.bool(9)
                    val cmd = when {
                        m.bool(6) -> Command.Media(MediaAction.PLAY_URL, url = m.string(7), announcement = announcement)
                        m.bool(4) -> Command.Media(MediaAction.VOLUME, volume = m.float(5))
                        m.bool(2) -> when (m.uint32(3)) {
                            0 -> Command.Media(MediaAction.PLAY)
                            1 -> Command.Media(MediaAction.PAUSE)
                            2 -> Command.Media(MediaAction.STOP)
                            3 -> Command.Media(MediaAction.MUTE)
                            4 -> Command.Media(MediaAction.UNMUTE)
                            12 -> Command.Media(MediaAction.TURN_ON)
                            13 -> Command.Media(MediaAction.TURN_OFF)
                            else -> null
                        }
                        else -> null
                    }
                    if (cmd != null) command(m, cmd)
                }
                Msg.EXECUTE_SERVICE -> {
                    val action = registry.actionByKey(m.fixed32(1)) ?: return
                    val args = m.messages(2)
                    val values = HashMap<String, Any>()
                    action.args.forEachIndexed { i, arg ->
                        val a = args.getOrNull(i) ?: return@forEachIndexed
                        values[arg.name] = when (arg.type) {
                            ArgType.BOOL -> a.bool(1)
                            ArgType.INT -> if (a.has(5)) a.sint32(5) else a.uint32(2)
                            ArgType.FLOAT -> a.float(3)
                            ArgType.STRING -> a.string(4)
                        }
                    }
                    Thread { runCatching { action.handler(values) }.onFailure { Log.w(TAG, "Aktion ${action.name}: $it") } }.start()
                }
                Msg.CAMERA_IMAGE_REQUEST -> {
                    val cam = registry.all().firstOrNull { it.kind == EntityKind.CAMERA } ?: return
                    Thread {
                        val jpeg = runCatching { cameraProvider?.snapshotJpeg() }.getOrNull() ?: return@Thread
                        var off = 0
                        while (off < jpeg.size) {
                            val end = minOf(off + CAMERA_CHUNK, jpeg.size)
                            send(Msg.CAMERA_IMAGE_RESPONSE, ProtoWriter().fixed32(1, cam.key).bytes(2, jpeg.copyOfRange(off, end))
                                .bool(3, end == jpeg.size).toByteArray())
                            off = end
                        }
                    }.start()
                }
                Msg.SUBSCRIBE_BLE_ADVERTISEMENTS -> {
                    if (!bluetoothProxyEnabled) return
                    bleSubscribed = true
                    updateBleScanner()
                    send(Msg.BLE_SCANNER_STATE, ProtoWriter().enum(1, 2).enum(2, if (bleActive) 1 else 0).enum(3, if (bleActive) 1 else 0).toByteArray())
                }
                Msg.UNSUBSCRIBE_BLE_ADVERTISEMENTS -> { bleSubscribed = false; updateBleScanner() }
                Msg.SUBSCRIBE_BLE_CONNECTIONS_FREE -> send(Msg.BLE_CONNECTIONS_FREE, ProtoWriter().uint32(1, 0).uint32(2, 0).toByteArray())
                Msg.BLE_SCANNER_SET_MODE -> {
                    bleActive = m.uint32(1) == 1
                    updateBleScanner()
                    send(Msg.BLE_SCANNER_STATE, ProtoWriter().enum(1, 2).enum(2, if (bleActive) 1 else 0).enum(3, if (bleActive) 1 else 0).toByteArray())
                }
                Msg.SUBSCRIBE_VOICE_ASSISTANT -> {
                    if (!voiceAssistantEnabled) return
                    voiceSubscribed = m.bool(1)
                    if (!voiceSubscribed) voiceHandler?.onStopListening()
                }
                Msg.VOICE_ASSISTANT_RESPONSE -> {
                    if (m.bool(2)) voiceHandler?.onStopListening() else voiceHandler?.onPipelineStarted()
                }
                Msg.VOICE_ASSISTANT_EVENT -> {
                    val evType = m.uint32(1)
                    val data = m.messages(2).associate { it.string(1) to it.string(2) }
                    if (evType == VoiceEvent.STT_VAD_END || evType == VoiceEvent.STT_END || evType == VoiceEvent.ERROR || evType == VoiceEvent.RUN_END) {
                        voiceHandler?.onStopListening()
                    }
                    voiceHandler?.onEvent(evType, data)
                }
                Msg.VOICE_ASSISTANT_AUDIO -> {} // TTS-Audio über die API wird nicht genutzt (TTS kommt als URL)
                Msg.VOICE_ASSISTANT_ANNOUNCE_REQUEST -> voiceHandler?.onAnnounce(m.string(1), m.string(2), m.string(3), m.bool(4))
                Msg.VOICE_ASSISTANT_TIMER_EVENT -> voiceHandler?.onTimerEvent(
                    TimerEvent(m.uint32(1), m.string(2), m.string(3), m.uint32(4), m.uint32(5), m.bool(6)))
                Msg.VOICE_ASSISTANT_CONFIGURATION_REQUEST -> {
                    val cfg = voiceHandler?.wakeWordConfig() ?: WakeWordConfig(emptyList(), emptyList(), 0)
                    val w = ProtoWriter()
                    cfg.available.forEach { ww ->
                        val e = ProtoWriter().string(1, ww.id).string(2, ww.phrase)
                        ww.languages.forEach { e.string(3, it, true) }
                        w.message(1, e)
                    }
                    cfg.active.forEach { w.string(2, it, true) }
                    w.uint32(3, cfg.maxActive)
                    send(Msg.VOICE_ASSISTANT_CONFIGURATION_RESPONSE, w.toByteArray())
                }
                Msg.VOICE_ASSISTANT_SET_CONFIGURATION -> voiceHandler?.onSetActiveWakeWords(m.strings(1))
                else -> Log.d(TAG, "Unbekannte Nachricht $type ignoriert")
            }
        }

        private fun command(m: ProtoMessage, cmd: Command) {
            val spec = registry.byKey(m.fixed32(1)) ?: return
            try {
                registry.dispatch(spec.objectId, cmd)
            } catch (e: Exception) {
                Log.w(TAG, "Befehl für ${spec.objectId} fehlgeschlagen: $e")
            }
        }
    }
}
