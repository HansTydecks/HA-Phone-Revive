package de.phonerevive.app.sound

import android.content.Context
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** YAMNet (AudioSet, 521 Klassen): 0,975 s Audio bei 16 kHz → Wahrscheinlichkeit je Klasse. */
class YamnetClassifier(ctx: Context) {
    companion object { const val WINDOW = 15600 }

    val labels: List<String> = ctx.assets.open("sound/yamnet_label_list.txt").bufferedReader().readLines().filter { it.isNotBlank() }
    private val model: ByteBuffer = ctx.assets.open("sound/yamnet.tflite").readBytes().let { b ->
        ByteBuffer.allocateDirect(b.size).order(ByteOrder.nativeOrder()).apply { put(b); rewind() }
    }
    private val threads = if (Runtime.getRuntime().availableProcessors() >= 4) 2 else 1
    private val interpreter = run {
        de.phonerevive.app.platform.TfLiteLoader.ensure()
        Interpreter(model, Interpreter.Options().setNumThreads(threads))
    }
    private val input = ByteBuffer.allocateDirect(WINDOW * 4).order(ByteOrder.nativeOrder())
    private val output = Array(1) { FloatArray(521) }

    /** [samples]: genau [WINDOW] Werte im Bereich -1..1. */
    @Synchronized
    fun classify(samples: FloatArray): FloatArray {
        input.clear()
        input.asFloatBuffer().put(samples, 0, WINDOW)
        interpreter.run(input, output)
        return output[0].copyOf()
    }

    @Synchronized
    fun close() = interpreter.close()
}
