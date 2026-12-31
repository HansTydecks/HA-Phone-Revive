package de.phonerevive.core.vision

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer

/**
 * Liest Strichcodes (EAN/UPC für Lebensmittel, Code 128/39) und QR-Codes aus dem Graubild
 * (Y-Ebene von NV21). Doppelte Treffer desselben Codes innerhalb von [repeatMs] werden
 * unterdrückt, damit ein vor die Kamera gehaltenes Produkt nur einmal gemeldet wird.
 */
class BarcodeReader(private val repeatMs: Long = 4000) {
    data class Result(val text: String, val format: String)

    private val reader = MultiFormatReader().apply {
        setHints(mapOf(
            DecodeHintType.POSSIBLE_FORMATS to listOf(
                BarcodeFormat.QR_CODE, BarcodeFormat.EAN_13, BarcodeFormat.EAN_8, BarcodeFormat.UPC_A,
                BarcodeFormat.UPC_E, BarcodeFormat.CODE_128, BarcodeFormat.CODE_39, BarcodeFormat.DATA_MATRIX,
            ),
            DecodeHintType.TRY_HARDER to true,
        ))
    }
    private var lastText = ""
    private var lastAt = 0L

    /** [luma]: mindestens width×height Bytes (Y-Ebene). Gibt einen neuen Treffer oder null zurück. */
    fun decode(luma: ByteArray, width: Int, height: Int, now: Long = System.currentTimeMillis()): Result? {
        val r = decodeRaw(luma, width, height) ?: decodeRaw(rotate90(luma, width, height), height, width) ?: return null
        if (r.text == lastText && now - lastAt < repeatMs) { lastAt = now; return null }
        lastText = r.text; lastAt = now
        return r
    }

    private fun decodeRaw(luma: ByteArray, width: Int, height: Int): Result? = try {
        val src = PlanarYUVLuminanceSource(luma, width, height, 0, 0, width, height, false)
        val res = reader.decodeWithState(BinaryBitmap(HybridBinarizer(src)))
        Result(res.text, res.barcodeFormat.name)
    } catch (_: NotFoundException) { null } catch (_: Exception) { null } finally { reader.reset() }

    private fun rotate90(y: ByteArray, w: Int, h: Int): ByteArray {
        val out = ByteArray(w * h)
        for (row in 0 until h) for (col in 0 until w) out[col * h + (h - 1 - row)] = y[row * w + col]
        return out
    }

    companion object {
        /** EAN/UPC sind Produktcodes (z. B. für die Einkaufsliste), der Rest ist freier Text. */
        fun isProductCode(format: String) = format.startsWith("EAN") || format.startsWith("UPC")
    }
}
