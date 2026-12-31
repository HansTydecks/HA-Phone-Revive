package de.phonerevive.core

import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import de.phonerevive.core.vision.BarcodeReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Random

class BarcodeReaderTest {
    /** Rendert einen Code in ein 640×480-Graubild mit Rauschen, wie es eine Kamera liefert. */
    private fun frame(text: String, format: BarcodeFormat, w: Int, h: Int, rotate: Boolean = false): ByteArray {
        val m = MultiFormatWriter().encode(text, format, w, h)
        val fw = 640; val fh = 480
        val out = ByteArray(fw * fh) { 180.toByte() }
        val rnd = Random(1)
        val ox = (fw - (if (rotate) h else w)) / 2; val oy = (fh - (if (rotate) w else h)) / 2
        for (y in 0 until h) for (x in 0 until w) {
            val px = if (rotate) ox + y else ox + x
            val py = if (rotate) oy + x else oy + y
            out[py * fw + px] = (if (m[x, y]) 40 else 200).toByte()
        }
        for (i in out.indices) out[i] = ((out[i].toInt() and 0xFF) + rnd.nextInt(21) - 10).coerceIn(0, 255).toByte()
        return out
    }

    @Test fun readsQrAndEan() {
        val r = BarcodeReader()
        val qr = r.decode(frame("WLAN:Gast", BarcodeFormat.QR_CODE, 240, 240), 640, 480, now = 0)!!
        assertEquals("WLAN:Gast", qr.text); assertEquals("QR_CODE", qr.format)
        val ean = r.decode(frame("4006381333931", BarcodeFormat.EAN_13, 380, 160), 640, 480, now = 1)!!
        assertEquals("4006381333931", ean.text)
        assertEquals(true, BarcodeReader.isProductCode(ean.format))
    }

    @Test fun readsRotatedBarcodeAndSuppressesRepeats() {
        val r = BarcodeReader(repeatMs = 4000)
        val f = frame("4006381333931", BarcodeFormat.EAN_13, 380, 140, rotate = true)
        assertEquals("4006381333931", r.decode(f, 640, 480, now = 0)?.text)
        assertNull(r.decode(f, 640, 480, now = 1000))
        assertNull(r.decode(ByteArray(640 * 480) { 128.toByte() }, 640, 480, now = 2000))
    }
}
