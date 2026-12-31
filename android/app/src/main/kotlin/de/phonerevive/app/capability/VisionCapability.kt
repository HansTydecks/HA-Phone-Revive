package de.phonerevive.app.capability

import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.FaceDetector
import de.phonerevive.app.kiosk.KioskBus
import de.phonerevive.core.entity.Command
import de.phonerevive.core.entity.EntityCategory
import de.phonerevive.core.entity.EntityKind
import de.phonerevive.core.entity.EntitySpec
import de.phonerevive.core.entity.StateClass
import de.phonerevive.core.util.Log
import de.phonerevive.core.vision.BarcodeReader
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Auswertung des Kamerabilds auf dem Gerät (es verlässt dafür das Gerät nicht):
 *  - Anwesenheit: Gesichtserkennung von Android (ab 4.4 vorhanden, keine Identifizierung,
 *    nur „jemand schaut her“); schaltet den Bildschirm ein.
 *  - Barcode/QR: z. B. Produkt vor die Kamera halten → HA-Ereignis, ein Blueprint setzt es auf
 *    die Einkaufsliste.
 */
class VisionCapability(sat: SatelliteContext, private val camera: CameraCapability, private val presence: Boolean, private val barcode: Boolean) : AppCapability(sat) {
    private val store = sat.config.store
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "vision").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    private val busy = AtomicBoolean(false)
    private val reader = BarcodeReader()
    @Volatile private var presenceOn = store.getBool("vision.presence", true)
    @Volatile private var barcodeOn = store.getBool("vision.barcode", true)
    @Volatile private var wakeOnFace = store.getBool("vision.wake_on_face", true)
    @Volatile private var holdSec = store.getInt("vision.presence_hold", 30)
    private var lastFaceCheck = 0L
    private var lastBarcodeCheck = 0L
    private var lastFaceAt = 0L
    private var present = false
    private var faces = 0

    private val listener = CameraCapability.FrameListener { nv21, w, h, rot ->
        val now = System.currentTimeMillis()
        val doFace = presence && presenceOn && now - lastFaceCheck > 1000
        val doCode = barcode && barcodeOn && now - lastBarcodeCheck > 300
        if (!doFace && !doCode) return@FrameListener
        if (!busy.compareAndSet(false, true)) return@FrameListener
        val luma = nv21.copyOf(w * h)
        if (doFace) lastFaceCheck = now
        if (doCode) lastBarcodeCheck = now
        worker.execute {
            try {
                if (doCode) scanBarcode(luma, w, h)
                if (doFace) detectFaces(luma, w, h, rot)
            } catch (e: Throwable) {
                Log.w("Vision", "Bildauswertung fehlgeschlagen: $e")
            } finally { busy.set(false) }
        }
    }

    override fun start() {
        if (presence) {
            registry.register(EntitySpec("presence", "Anwesenheit (Gesicht)", EntityKind.BINARY_SENSOR, deviceClass = "occupancy"), false)
            registry.register(EntitySpec("faces", "Gesichter", EntityKind.SENSOR, stateClass = StateClass.MEASUREMENT, icon = "mdi:face-recognition", accuracy = 0), 0f)
            registry.register(EntitySpec("presence_enabled", "Gesichtserkennung", EntityKind.SWITCH, category = EntityCategory.CONFIG, icon = "mdi:face-recognition"), presenceOn) { c ->
                if (c is Command.SetBool) { presenceOn = c.value; store.putBool("vision.presence", c.value); registry.update("presence_enabled", c.value) }
            }
            registry.register(EntitySpec("wake_on_face", "Bildschirm bei Gesicht an", EntityKind.SWITCH, category = EntityCategory.CONFIG, icon = "mdi:monitor-eye"), wakeOnFace) { c ->
                if (c is Command.SetBool) { wakeOnFace = c.value; store.putBool("vision.wake_on_face", c.value); registry.update("wake_on_face", c.value) }
            }
            registry.register(EntitySpec("presence_hold", "Anwesenheit halten", EntityKind.NUMBER, unit = "s", min = 5f, max = 600f, step = 5f, category = EntityCategory.CONFIG), holdSec.toFloat()) { c ->
                if (c is Command.SetNumber) { holdSec = c.value.toInt(); store.putInt("vision.presence_hold", holdSec); registry.update("presence_hold", c.value) }
            }
        }
        if (barcode) {
            registry.register(EntitySpec("barcode", "Letzter Barcode", EntityKind.TEXT_SENSOR, icon = "mdi:barcode-scan"), "")
            registry.register(EntitySpec("barcode_scanned", "Barcode gescannt", EntityKind.EVENT, options = listOf("produkt", "qr", "code"), icon = "mdi:barcode-scan"))
            registry.register(EntitySpec("barcode_enabled", "Barcode-Scanner", EntityKind.SWITCH, category = EntityCategory.CONFIG, icon = "mdi:barcode"), barcodeOn) { c ->
                if (c is Command.SetBool) { barcodeOn = c.value; store.putBool("vision.barcode", c.value); registry.update("barcode_enabled", c.value) }
            }
        }
        camera.frameListeners += listener
    }

    override fun stop() {
        camera.frameListeners -= listener
        worker.shutdown()
    }

    override fun tick() {
        if (present && System.currentTimeMillis() - lastFaceAt > holdSec * 1000L) sat.main.post { setPresent(false) }
    }

    private fun scanBarcode(luma: ByteArray, w: Int, h: Int) {
        val r = reader.decode(luma, w, h) ?: return
        val kind = when {
            BarcodeReader.isProductCode(r.format) -> "produkt"
            r.format == "QR_CODE" -> "qr"
            else -> "code"
        }
        Log.i("Vision", "Barcode $kind: ${r.text.take(80)}")
        sat.main.post {
            registry.update("barcode", r.text.take(255), force = true)
            registry.fireEvent("barcode_scanned", kind)
            sat.haEvent("barcode", mapOf("code" to r.text.take(255), "format" to r.format, "type" to kind))
            de.phonerevive.app.platform.Sounds.done()
        }
    }

    private fun detectFaces(luma: ByteArray, w: Int, h: Int, rot: Int) {
        // Auf ≤ 320 px verkleinern (FaceDetector ist langsam), Graubild als RGB565, aufrecht drehen
        val step = maxOf(1, w / 320)
        val sw = (w / step) and 1.inv() // FaceDetector braucht gerade Breite
        val sh = h / step
        val px = IntArray(sw * sh)
        for (y in 0 until sh) {
            val row = y * step * w
            for (x in 0 until sw) {
                val v = luma[row + x * step].toInt() and 0xFF
                px[y * sw + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            }
        }
        var bmp = Bitmap.createBitmap(px, sw, sh, Bitmap.Config.RGB_565)
        if (rot != 0) {
            val m = Matrix().apply { postRotate(rot.toFloat()) }
            val r = Bitmap.createBitmap(bmp, 0, 0, sw, sh, m, false)
            if (r != bmp) { bmp.recycle(); bmp = r }
            if (bmp.width % 2 != 0) { val c = Bitmap.createBitmap(bmp, 0, 0, bmp.width - 1, bmp.height); bmp.recycle(); bmp = c }
            if (bmp.config != Bitmap.Config.RGB_565) { val c = bmp.copy(Bitmap.Config.RGB_565, false); bmp.recycle(); bmp = c }
        }
        val found = arrayOfNulls<FaceDetector.Face>(4)
        val n = FaceDetector(bmp.width, bmp.height, found.size).findFaces(bmp, found)
        bmp.recycle()
        val good = found.take(n).count { it != null && it.confidence() >= 0.4f }
        sat.main.post {
            if (good != faces) { faces = good; registry.update("faces", good.toFloat()) }
            if (good > 0) { lastFaceAt = System.currentTimeMillis(); setPresent(true) }
        }
    }

    private fun setPresent(p: Boolean) {
        if (p == present) return
        present = p
        registry.update("presence", p)
        if (p && wakeOnFace && !KioskBus.screenOn) KioskBus.requestScreen?.invoke(true)
        if (p) KioskBus.lastInteraction = System.currentTimeMillis()
    }
}
