package de.phonerevive.core.voice

import de.phonerevive.core.util.Json

/** Beschreibung eines microWakeWord-Modells (aus der mitgelieferten JSON-Datei). */
data class WakeWordSpec(
    val id: String,
    val phrase: String,
    val languages: List<String>,
    val modelFile: String,
    val cutoff: Float,
    val windowSize: Int,
) {
    companion object {
        /** Liest das Manifest im Format von microWakeWord/ESPHome ("type": "micro"). */
        fun parse(json: String): WakeWordSpec {
            val o = Json.parseObject(json)
            val micro = o["micro"] as? Map<*, *> ?: emptyMap<String, Any?>()
            val model = o["model"] as String
            @Suppress("UNCHECKED_CAST")
            return WakeWordSpec(
                id = model.substringBeforeLast('.'),
                phrase = o["wake_word"] as String,
                languages = (o["trained_languages"] as? List<String>) ?: emptyList(),
                modelFile = model,
                cutoff = (micro["probability_cutoff"] as? Number)?.toFloat() ?: 0.9f,
                windowSize = (micro["sliding_window_size"] as? Number)?.toInt() ?: 5,
            )
        }
    }
}

/**
 * Ein quantisiertes Streaming-Modell (TFLite). Die App liefert die Umsetzung, im Test genügt
 * ein Ersatz. Eingabe: [stride] × 40 quantisierte Werte, Ausgabe: der rohe quantisierte Wert.
 */
interface QuantizedModel {
    val stride: Int
    val inputScale: Float
    val inputZeroPoint: Int
    val outputScale: Float
    val outputZeroPoint: Int
    /** true: int8, false: uint8. */
    val signedInput: Boolean
    fun invoke(input: ByteArray): Int
    /** Innere Zustände zurücksetzen (bei TFLite: Modell neu laden). */
    fun reset()
    fun close()
}

/** Ein Wake-Word im Datenstrom; Rechnung wie pymicro-wakeword / ESPHome. */
class StreamingWakeWord(val spec: WakeWordSpec, private val model: QuantizedModel) {
    private val features = ArrayList<FloatArray>()
    private val probs = FloatArray(spec.windowSize)
    private var probCount = 0
    private var probPos = 0
    /** Letzte gemittelte Wahrscheinlichkeit (zur Anzeige und Diagnose). */
    var lastProbability = 0f
        private set

    /** Nimmt einen Merkmalsvektor; true, wenn das Wake-Word erkannt wurde. */
    fun onFeatures(f: FloatArray): Boolean {
        features += f
        if (features.size < model.stride) return false
        val input = ByteArray(model.stride * MicroFrontend.NUM_CHANNELS)
        var k = 0
        for (frame in features) for (v in frame) {
            val q = Math.rint((v / model.inputScale + model.inputZeroPoint).toDouble()).toInt()
            input[k++] = (if (model.signedInput) q.coerceIn(-128, 127) else q.coerceIn(0, 255)).toByte()
        }
        features.clear()
        val raw = model.invoke(input)
        val p = (raw - model.outputZeroPoint) * model.outputScale
        probs[probPos] = p
        probPos = (probPos + 1) % probs.size
        if (probCount < probs.size) probCount++
        if (probCount < probs.size) { lastProbability = 0f; return false }
        lastProbability = probs.average().toFloat()
        return lastProbability > spec.cutoff
    }

    fun reset() {
        features.clear(); probCount = 0; probPos = 0; lastProbability = 0f
        model.reset()
    }

    fun close() = model.close()
}

/**
 * Erkennt mehrere Wake-Words gleichzeitig in 16-kHz-PCM. Nach einem Treffer setzt sie alle
 * Modelle zurück und schweigt [refractoryMs] lang, damit ein Wort nicht mehrfach auslöst.
 */
class WakeWordEngine(models: List<StreamingWakeWord>, private val refractoryMs: Long = 2000) {
    private val frontend = MicroFrontend()
    @Volatile var models: List<StreamingWakeWord> = models
    private val chunk = ShortArray(MicroFrontend.STEP_SAMPLES)
    private var chunkFill = 0
    private var mutedSamples = 0L
    private val consumed = IntArray(1)

    /** Verarbeitet 16-Bit-PCM (little endian) und meldet erkannte Wake-Words. */
    fun feed(pcm: ByteArray, len: Int): List<WakeWordSpec> {
        var hits: MutableList<WakeWordSpec>? = null
        var i = 0
        while (i + 1 < len) {
            chunk[chunkFill++] = ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)).toShort()
            i += 2
            if (chunkFill == chunk.size) {
                chunkFill = 0
                val h = step()
                if (h != null) (hits ?: ArrayList<WakeWordSpec>().also { hits = it }) += h
            }
        }
        return hits ?: emptyList()
    }

    private fun step(): WakeWordSpec? {
        val f = frontend.process(chunk, 0, chunk.size, consumed) ?: return null
        if (mutedSamples > 0) { mutedSamples -= chunk.size; return null }
        for (m in models) {
            if (m.onFeatures(f)) {
                models.forEach { it.reset() }
                mutedSamples = refractoryMs * MicroFrontend.SAMPLE_RATE / 1000
                return m.spec
            }
        }
        return null
    }

    fun reset() {
        frontend.reset(); chunkFill = 0; mutedSamples = 0
        models.forEach { it.reset() }
    }

    /** Höchste aktuelle Wahrscheinlichkeit (0..1), z. B. für einen Pegel im Wizard. */
    fun maxProbability(): Float = models.maxOfOrNull { it.lastProbability } ?: 0f
}
