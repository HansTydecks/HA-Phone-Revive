package de.phonerevive.app.voice

import android.content.Context
import de.phonerevive.app.platform.Microphone
import de.phonerevive.core.esphome.WakeWord
import de.phonerevive.core.util.Log
import de.phonerevive.core.voice.QuantizedModel
import de.phonerevive.core.voice.StreamingWakeWord
import de.phonerevive.core.voice.WakeWordEngine
import de.phonerevive.core.voice.WakeWordSpec
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Wake-Word-Erkennung auf dem Gerät mit microWakeWord-Modellen (TFLite, int8). Das Audio
 * verlässt das Gerät erst, wenn das Wort erkannt wurde.
 *
 * Mitgeliefert: Okay Nabu, Hey Jarvis, Alexa, Hey Mycroft (assets/wakewords). Eigene Modelle
 * (Paar aus .json und .tflite im microWakeWord-Format) können per HA-Update oder adb in
 * Android/data/de.phonerevive.app/files/wakewords abgelegt werden.
 */
class MicroWakeWordDetector(private val ctx: Context) : WakeWordDetector {
    private class Source(val spec: WakeWordSpec, val bytes: () -> ByteArray)

    private val sources: List<Source> = loadSources()
    override val available: List<WakeWord> = sources.map { WakeWord(it.spec.id, it.spec.phrase, it.spec.languages) }

    @Volatile override var active: List<String> = available.take(1).map { it.id }
        set(value) {
            field = value.filter { id -> sources.any { it.spec.id == id } }
            if (engine != null) rebuild()
        }

    @Volatile override var paused = false
        set(value) {
            if (field && !value) synchronized(lock) { engine?.reset() }
            field = value
        }

    private val lock = Any()
    @Volatile private var engine: WakeWordEngine? = null
    @Volatile private var callback: ((WakeWord) -> Unit)? = null

    private val listener = Microphone.Listener { pcm, len ->
        if (paused) return@Listener
        val hits = synchronized(lock) { engine?.feed(pcm, len) } ?: return@Listener
        for (h in hits) {
            Log.i("WakeWord", "Erkannt: ${h.phrase}")
            available.firstOrNull { it.id == h.id }?.let { ww -> callback?.invoke(ww) }
        }
    }

    /** Höchste aktuelle Wahrscheinlichkeit, z. B. für den Test im Wizard. */
    val level: Float get() = engine?.maxProbability() ?: 0f

    override fun start(onDetected: (WakeWord) -> Unit) {
        callback = onDetected
        rebuild()
        Microphone.add(listener)
    }

    override fun stop() {
        Microphone.remove(listener)
        callback = null
        synchronized(lock) { engine?.models?.forEach { it.close() }; engine = null }
    }

    private fun rebuild() {
        synchronized(lock) {
            val ids = active.ifEmpty { available.take(1).map { it.id } }
            val old = engine
            val models = sources.filter { it.spec.id in ids }.mapNotNull { src ->
                runCatching { StreamingWakeWord(src.spec, TfliteModel(src.bytes())) }
                    .onFailure { Log.w("WakeWord", "Modell ${src.spec.id} nicht ladbar: $it") }.getOrNull()
            }
            engine = WakeWordEngine(models)
            old?.models?.forEach { it.close() }
            Log.i("WakeWord", "Aktiv: ${models.joinToString { it.spec.phrase }}")
        }
    }

    private fun loadSources(): List<Source> {
        val out = ArrayList<Source>()
        val am = ctx.assets
        // „Okay Nabu“ zuerst: Standard in HA und auch auf Deutsch trainiert
        am.list("wakewords")?.filter { it.endsWith(".json") }?.sortedBy { if (it.startsWith("okay_nabu")) "" else it }?.forEach { name ->
            runCatching {
                val spec = WakeWordSpec.parse(am.open("wakewords/$name").bufferedReader().readText())
                out += Source(spec) { am.open("wakewords/${spec.modelFile}").readBytes() }
            }.onFailure { Log.w("WakeWord", "Modell $name fehlerhaft: $it") }
        }
        val extra = ctx.getExternalFilesDir("wakewords")
        extra?.listFiles { f -> f.name.endsWith(".json") }?.sortedBy { it.name }?.forEach { f ->
            runCatching {
                val spec = WakeWordSpec.parse(f.readText())
                val model = File(f.parentFile, spec.modelFile)
                if (model.isFile && out.none { it.spec.id == spec.id }) out += Source(spec) { model.readBytes() }
            }.onFailure { Log.w("WakeWord", "Eigenes Modell ${f.name} fehlerhaft: $it") }
        }
        return out
    }
}

/** TFLite-Interpreter für ein quantisiertes Streaming-Modell. */
private class TfliteModel(bytes: ByteArray) : QuantizedModel {
    private val buffer: ByteBuffer = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply { put(bytes); rewind() }
    private var interpreter = newInterpreter()
    override val stride: Int
    override val inputScale: Float
    override val inputZeroPoint: Int
    override val outputScale: Float
    override val outputZeroPoint: Int
    override val signedInput: Boolean
    private val signedOutput: Boolean
    private val input: ByteBuffer
    private val output: ByteBuffer

    init {
        val inT = interpreter.getInputTensor(0)
        val outT = interpreter.getOutputTensor(0)
        stride = inT.shape()[1]
        inputScale = inT.quantizationParams().scale
        inputZeroPoint = inT.quantizationParams().zeroPoint
        outputScale = outT.quantizationParams().scale
        outputZeroPoint = outT.quantizationParams().zeroPoint
        signedInput = inT.dataType() == DataType.INT8
        signedOutput = outT.dataType() == DataType.INT8
        require(inT.dataType() == DataType.INT8 || inT.dataType() == DataType.UINT8) { "Modell nicht quantisiert" }
        input = ByteBuffer.allocateDirect(inT.numBytes()).order(ByteOrder.nativeOrder())
        output = ByteBuffer.allocateDirect(outT.numBytes()).order(ByteOrder.nativeOrder())
    }

    private fun newInterpreter(): Interpreter {
        de.phonerevive.app.platform.TfLiteLoader.ensure()
        return Interpreter(buffer, Interpreter.Options().setNumThreads(1))
    }

    override fun invoke(input: ByteArray): Int {
        this.input.clear(); this.input.put(input, 0, minOf(input.size, this.input.capacity())); this.input.rewind()
        output.clear()
        interpreter.run(this.input, output)
        val b = output.get(0).toInt()
        return if (signedOutput) b else b and 0xFF
    }

    /** Die Modelle halten Zustände in Ressourcen-Variablen; sicher zurücksetzen heißt neu laden. */
    override fun reset() {
        interpreter.close()
        interpreter = newInterpreter()
    }

    override fun close() = interpreter.close()
}
