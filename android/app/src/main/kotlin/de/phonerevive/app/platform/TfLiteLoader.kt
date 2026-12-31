package de.phonerevive.app.platform

import android.os.Build
import de.phonerevive.core.util.Log

/**
 * Lädt TensorFlow Lite. Auf Android 4.4 fehlt in der C-Bibliothek getpagesize(); dafür liegt
 * eine angepasste Kopie (libtflite19.so) mit kleiner Ersatzbibliothek (libtflshim.so) bei
 * (siehe tools/tflite19). Die JNI-Funktionen werden dann aus dieser Kopie aufgelöst.
 */
object TfLiteLoader {
    @Volatile private var done = false

    @Synchronized
    fun ensure() {
        if (done) return
        done = true
        if (Build.VERSION.SDK_INT < 21) {
            try {
                System.loadLibrary("tflshim")
                System.loadLibrary("tflite19")
                Log.i("TFLite", "Android-4.4-Variante geladen")
            } catch (e: Throwable) {
                Log.w("TFLite", "Android-4.4-Variante nicht ladbar: $e")
            }
        }
    }
}
