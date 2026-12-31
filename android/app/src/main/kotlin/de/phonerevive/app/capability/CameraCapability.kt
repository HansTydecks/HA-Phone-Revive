package de.phonerevive.app.capability

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.graphics.YuvImage
import android.os.Handler
import android.os.HandlerThread
import de.phonerevive.app.kiosk.KioskBus
import de.phonerevive.app.platform.NetUtil
import de.phonerevive.core.entity.Command
import de.phonerevive.core.entity.EntityCategory
import de.phonerevive.core.entity.EntityKind
import de.phonerevive.core.entity.EntitySpec
import de.phonerevive.core.esphome.CameraProvider
import de.phonerevive.core.util.Log
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger

/**
 * Kamera über die Camera1-API (läuft von Android 4.4 bis heute).
 * Liefert Einzelbilder an HA (ESPHome-Kamera bzw. MQTT-Bild), einen MJPEG-Stream
 * (`http://<ip>:8080/stream.mjpeg`) und eine Bewegungserkennung auf dem Gerät.
 */
@Suppress("DEPRECATION")
class CameraCapability(sat: SatelliteContext, private val withMotion: Boolean) : AppCapability(sat), CameraProvider {
    private val store = sat.config.store
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var camera: android.hardware.Camera? = null
    private var texture: SurfaceTexture? = null
    private var width = 0
    private var height = 0
    private val frameLock = Object()
    private var latestFrame: ByteArray? = null
    private var frameSeq = 0L
    @Volatile var active = false
        private set

    /** Bildauswertungen (Gesicht, Barcode); laufen im Kamera-Thread und müssen schnell zurückkehren. */
    fun interface FrameListener { fun onFrame(nv21: ByteArray, width: Int, height: Int, rotation: Int) }
    val frameListeners = java.util.concurrent.CopyOnWriteArrayList<FrameListener>()

    @Volatile private var enabled = store.getBool("camera.enabled", true)
    @Volatile private var facing = store.getString("camera.facing", "back")
    @Volatile private var rotation = store.getInt("camera.rotation", 0)
    @Volatile private var quality = store.getInt("camera.quality", 70)
    @Volatile private var maxFps = store.getInt("camera.fps", 5)
    @Volatile private var motionSensitivity = store.getInt("camera.motion_sensitivity", 50)
    @Volatile private var wakeOnMotion = store.getBool("camera.wake_on_motion", true)
    @Volatile private var torch = false

    private var prevGrid: IntArray? = null
    private var lastMotionAt = 0L
    private var motionState = false
    private var server: ServerSocket? = null
    private val clients = AtomicInteger(0)
    private var lastMqttPush = 0L

    override fun start() {
        registry.register(EntitySpec("camera", "Kamera", EntityKind.CAMERA))
        registry.register(EntitySpec("camera_enabled", "Kamera aktiv", EntityKind.SWITCH, icon = "mdi:camera"), enabled) { c ->
            if (c is Command.SetBool) { enabled = c.value; store.putBool("camera.enabled", c.value); registry.update("camera_enabled", c.value); restart() }
        }
        registry.register(EntitySpec("camera_facing", "Kamera", EntityKind.SELECT, options = listOf("back", "front"), icon = "mdi:camera-flip", category = EntityCategory.CONFIG), facing) { c ->
            if (c is Command.SetText) { facing = c.value; store.putString("camera.facing", c.value); registry.update("camera_facing", c.value); restart() }
        }
        registry.register(EntitySpec("camera_rotation", "Bilddrehung", EntityKind.SELECT, options = listOf("0", "90", "180", "270"), icon = "mdi:rotate-right", category = EntityCategory.CONFIG), rotation.toString()) { c ->
            if (c is Command.SetText) { rotation = c.value.toIntOrNull() ?: 0; store.putInt("camera.rotation", rotation); registry.update("camera_rotation", c.value) }
        }
        registry.register(EntitySpec("camera_fps", "Stream-Bildrate", EntityKind.NUMBER, unit = "fps", min = 1f, max = 15f, step = 1f, category = EntityCategory.CONFIG), maxFps.toFloat()) { c ->
            if (c is Command.SetNumber) { maxFps = c.value.toInt(); store.putInt("camera.fps", maxFps); registry.update("camera_fps", c.value) }
        }
        registry.register(EntitySpec("camera_quality", "JPEG-Qualität", EntityKind.NUMBER, unit = "%", min = 30f, max = 95f, step = 5f, category = EntityCategory.CONFIG), quality.toFloat()) { c ->
            if (c is Command.SetNumber) { quality = c.value.toInt(); store.putInt("camera.quality", quality); registry.update("camera_quality", c.value) }
        }
        registry.register(EntitySpec("camera_token", "Stream-Token", EntityKind.TEXT, icon = "mdi:key", category = EntityCategory.CONFIG, password = true, textMaxLength = 64),
            store.getString("camera.token", "")) { c ->
            if (c is Command.SetText) {
                // Leer = Stream ohne Schutz; sonst nur mit ?token=… erreichbar
                val t = c.value.trim().filter { it.isLetterOrDigit() || it == '-' || it == '_' }
                store.putString("camera.token", t)
                registry.update("camera_token", t)
                tick()
            }
        }
        registry.register(EntitySpec("camera_stream_url", "Stream-URL", EntityKind.TEXT_SENSOR, icon = "mdi:cctv", category = EntityCategory.DIAGNOSTIC))
        registry.register(EntitySpec("camera_clients", "Stream-Zuschauer", EntityKind.SENSOR, icon = "mdi:eye", category = EntityCategory.DIAGNOSTIC), 0f)
        if (withMotion) {
            registry.register(EntitySpec("motion", "Bewegung", EntityKind.BINARY_SENSOR, deviceClass = "motion"), false)
            registry.register(EntitySpec("motion_sensitivity", "Bewegung Empfindlichkeit", EntityKind.NUMBER, unit = "%", min = 1f, max = 100f, step = 1f, category = EntityCategory.CONFIG), motionSensitivity.toFloat()) { c ->
                if (c is Command.SetNumber) { motionSensitivity = c.value.toInt(); store.putInt("camera.motion_sensitivity", motionSensitivity); registry.update("motion_sensitivity", c.value) }
            }
            registry.register(EntitySpec("wake_on_motion", "Bildschirm bei Bewegung an", EntityKind.SWITCH, icon = "mdi:motion-sensor", category = EntityCategory.CONFIG), wakeOnMotion) { c ->
                if (c is Command.SetBool) { wakeOnMotion = c.value; store.putBool("camera.wake_on_motion", c.value); registry.update("wake_on_motion", c.value) }
            }
        }
        sat.espHome?.cameraProvider = this
        startHttpServer()
        val t = HandlerThread("camera").also { it.start() }
        thread = t
        handler = Handler(t.looper)
        restart()
    }

    @Volatile private var stopped = false

    override fun stop() {
        stopped = true
        handler?.post { closeCamera() }
        thread?.quitSafely()
        runCatching { server?.close() }
        sat.espHome?.cameraProvider = null
    }

    private fun restart() {
        handler?.post {
            closeCamera()
            if (enabled) openCamera()
        }
    }

    private fun openCamera() {
        try {
            val wanted = if (facing == "front") android.hardware.Camera.CameraInfo.CAMERA_FACING_FRONT else android.hardware.Camera.CameraInfo.CAMERA_FACING_BACK
            var id = 0
            for (i in 0 until android.hardware.Camera.getNumberOfCameras()) {
                val info = android.hardware.Camera.CameraInfo()
                android.hardware.Camera.getCameraInfo(i, info)
                if (info.facing == wanted) { id = i; break }
            }
            val cam = android.hardware.Camera.open(id)
            val p = cam.parameters
            // Etwa 640×480 wählen: reicht für HA und hält Wärme und Last gering
            val size = p.supportedPreviewSizes.minByOrNull { Math.abs(it.width * it.height - 640 * 480) } ?: p.previewSize
            p.setPreviewSize(size.width, size.height)
            p.previewFormat = ImageFormat.NV21
            if (p.supportedFocusModes?.contains(android.hardware.Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO) == true) {
                p.focusMode = android.hardware.Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO
            }
            p.supportedPreviewFpsRange?.lastOrNull { it[1] <= 15000 }?.let { p.setPreviewFpsRange(it[0], it[1]) }
            if (torch && p.supportedFlashModes?.contains(android.hardware.Camera.Parameters.FLASH_MODE_TORCH) == true) {
                p.flashMode = android.hardware.Camera.Parameters.FLASH_MODE_TORCH
            }
            cam.parameters = p
            width = size.width; height = size.height
            val tex = SurfaceTexture(42)
            cam.setPreviewTexture(tex)
            val bufSize = width * height * ImageFormat.getBitsPerPixel(ImageFormat.NV21) / 8
            repeat(3) { cam.addCallbackBuffer(ByteArray(bufSize)) }
            cam.setPreviewCallbackWithBuffer { data, c -> onFrame(data); c.addCallbackBuffer(data) }
            cam.setErrorCallback { err, _ -> Log.w("Camera", "Kamerafehler $err, starte neu"); handler?.postDelayed({ restart() }, 3000) }
            cam.startPreview()
            camera = cam; texture = tex; active = true
            Log.i("Camera", "Kamera $id läuft mit ${width}×$height")
        } catch (e: Exception) {
            Log.w("Camera", "Kamera konnte nicht geöffnet werden: $e")
            active = false
            handler?.postDelayed({ if (enabled && camera == null) openCamera() }, 30_000)
        }
    }

    private fun closeCamera() {
        active = false
        camera?.let { runCatching { it.setPreviewCallbackWithBuffer(null); it.stopPreview(); it.release() } }
        camera = null
        texture?.release(); texture = null
        prevGrid = null
    }

    /** Taschenlampe über die laufende Kamera (falls die Kamera-Fähigkeit aktiv ist). */
    fun setTorch(on: Boolean): Boolean {
        torch = on
        val cam = camera ?: return false
        handler?.post {
            runCatching {
                val p = cam.parameters
                p.flashMode = if (on) android.hardware.Camera.Parameters.FLASH_MODE_TORCH else android.hardware.Camera.Parameters.FLASH_MODE_OFF
                cam.parameters = p
            }
        }
        return true
    }

    private fun onFrame(data: ByteArray) {
        synchronized(frameLock) {
            val copy = latestFrame?.takeIf { it.size == data.size } ?: ByteArray(data.size)
            System.arraycopy(data, 0, copy, 0, data.size)
            latestFrame = copy
            frameSeq++
            frameLock.notifyAll()
        }
        if (withMotion && frameSeq % 3 == 0L) detectMotion(data)
        for (l in frameListeners) runCatching { l.onFrame(data, width, height, rotation) }
        // Über MQTT gibt es kein Abruf-Protokoll: alle 10 s ein Bild schicken
        if (sat.config.useMqtt && System.currentTimeMillis() - lastMqttPush > 10_000) {
            lastMqttPush = System.currentTimeMillis()
            Thread { snapshotJpeg()?.let { registry.update("camera", it, force = true) } }.start()
        }
    }

    /** Vergleicht ein 32×24-Raster mittlerer Helligkeiten mit dem letzten Bild. */
    private fun detectMotion(nv21: ByteArray) {
        val gw = 32; val gh = 24
        val grid = IntArray(gw * gh)
        val cw = width / gw; val ch = height / gh
        if (cw == 0 || ch == 0) return
        for (gy in 0 until gh) for (gx in 0 until gw) {
            var sum = 0; var n = 0
            var y = gy * ch
            while (y < (gy + 1) * ch) {
                var x = gx * cw
                while (x < (gx + 1) * cw) { sum += nv21[y * width + x].toInt() and 0xFF; n++; x += 4 }
                y += 4
            }
            grid[gy * gw + gx] = if (n == 0) 0 else sum / n
        }
        val prev = prevGrid
        prevGrid = grid
        if (prev == null) return
        // Empfindlichkeit 100 % = schon kleine Änderungen zählen
        val pixelThreshold = 8 + (100 - motionSensitivity) / 3
        val changed = grid.indices.count { Math.abs(grid[it] - prev[it]) > pixelThreshold }
        val areaThreshold = maxOf(2, (gw * gh) * (101 - motionSensitivity) / 1000)
        val now = System.currentTimeMillis()
        if (changed >= areaThreshold) {
            lastMotionAt = now
            if (!motionState) {
                motionState = true
                registry.update("motion", true)
                KioskBus.touched()
                if (wakeOnMotion && !KioskBus.screenOn) KioskBus.requestScreen?.invoke(true)
            } else {
                KioskBus.touched()
            }
        } else if (motionState && now - lastMotionAt > 10_000) {
            motionState = false
            registry.update("motion", false)
        }
    }

    override fun snapshotJpeg(): ByteArray? {
        val frame: ByteArray
        synchronized(frameLock) {
            if (latestFrame == null && active) frameLock.wait(2000)
            frame = latestFrame?.copyOf() ?: return null
        }
        return encode(frame)
    }

    private fun encode(nv21: ByteArray): ByteArray? = try {
        val out = ByteArrayOutputStream()
        YuvImage(nv21, ImageFormat.NV21, width, height, null).compressToJpeg(Rect(0, 0, width, height), quality, out)
        val jpeg = out.toByteArray()
        if (rotation == 0) jpeg else rotate(jpeg, rotation)
    } catch (e: Exception) {
        null
    }

    private fun rotate(jpeg: ByteArray, degrees: Int): ByteArray {
        val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return jpeg
        val m = Matrix().apply { postRotate(degrees.toFloat()) }
        val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        val out = ByteArrayOutputStream()
        rotated.compress(Bitmap.CompressFormat.JPEG, quality, out)
        bmp.recycle(); rotated.recycle()
        return out.toByteArray()
    }

    override fun tick() {
        registry.update("camera_clients", clients.get().toFloat())
        val token = store.getString("camera.token", "")
        registry.update("camera_stream_url", "http://${NetUtil.ipAddress(ctx)}:${sat.config.mjpegPort}/stream.mjpeg" + if (token.isNotEmpty()) "?token=$token" else "")
    }

    // ---------- MJPEG-HTTP-Server ----------

    private fun startHttpServer() {
        val port = sat.config.mjpegPort
        Thread({
            // Nach einem schnellen Neustart kann der Port noch kurz belegt sein: mehrfach versuchen
            for (attempt in 0 until 30) {
                if (stopped) return@Thread
                try {
                    val ss = ServerSocket()
                    ss.reuseAddress = true
                    ss.bind(java.net.InetSocketAddress(port))
                    server = ss
                    Log.i("Camera", "MJPEG-Stream auf Port $port")
                    while (!ss.isClosed) {
                        val s = ss.accept()
                        Thread({ runCatching { serve(s) } }, "mjpeg-client").apply { isDaemon = true }.start()
                    }
                    return@Thread
                } catch (e: IOException) {
                    if (stopped) return@Thread
                    Log.w("Camera", "MJPEG-Server: ${e.message}, neuer Versuch")
                    Thread.sleep(2000)
                }
            }
        }, "mjpeg-server").apply { isDaemon = true }.start()
    }

    private fun serve(s: Socket) {
        s.use { sock ->
            sock.soTimeout = 10_000
            val reader = sock.getInputStream().bufferedReader()
            val requestLine = reader.readLine() ?: return
            while (true) { val l = reader.readLine() ?: break; if (l.isEmpty()) break }
            val path = requestLine.split(' ').getOrNull(1) ?: "/"
            val token = store.getString("camera.token", "")
            if (token.isNotEmpty() && !path.contains("token=$token")) {
                sock.getOutputStream().write("HTTP/1.0 403 Forbidden\r\nContent-Length: 0\r\n\r\n".toByteArray()); return
            }
            val out = sock.getOutputStream()
            when {
                path.startsWith("/snapshot") -> {
                    val jpeg = snapshotJpeg()
                    if (jpeg == null) { out.write("HTTP/1.0 503 Service Unavailable\r\nContent-Length: 0\r\n\r\n".toByteArray()); return }
                    out.write("HTTP/1.0 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: ${jpeg.size}\r\nCache-Control: no-cache\r\n\r\n".toByteArray())
                    out.write(jpeg)
                }
                path.startsWith("/stream") -> {
                    clients.incrementAndGet()
                    try {
                        out.write("HTTP/1.0 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=frame\r\nCache-Control: no-cache\r\nConnection: close\r\n\r\n".toByteArray())
                        var lastSeq = -1L
                        while (!sock.isClosed) {
                            val start = System.currentTimeMillis()
                            val frame: ByteArray? = synchronized(frameLock) {
                                if (frameSeq == lastSeq) frameLock.wait(2000)
                                lastSeq = frameSeq
                                latestFrame?.copyOf()
                            }
                            val jpeg = frame?.let { encode(it) }
                            if (jpeg == null) { Thread.sleep(500); continue }
                            out.write("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: ${jpeg.size}\r\n\r\n".toByteArray())
                            out.write(jpeg)
                            out.write("\r\n".toByteArray())
                            out.flush()
                            val wait = 1000L / maxOf(1, maxFps) - (System.currentTimeMillis() - start)
                            if (wait > 0) Thread.sleep(wait)
                        }
                    } catch (e: IOException) {
                        // Zuschauer weg
                    } finally {
                        clients.decrementAndGet()
                    }
                }
                else -> {
                    val html = "<html><body style='margin:0;background:#000'><img src='/stream.mjpeg' style='width:100%'></body></html>"
                    out.write("HTTP/1.0 200 OK\r\nContent-Type: text/html\r\nContent-Length: ${html.length}\r\n\r\n$html".toByteArray())
                }
            }
            out.flush()
        }
    }
}
