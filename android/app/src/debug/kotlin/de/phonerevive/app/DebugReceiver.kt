package de.phonerevive.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import de.phonerevive.app.platform.Microphone
import de.phonerevive.core.util.Log
import java.io.File

/**
 * Testhilfe (nur Debug-Build, nur von der adb-Shell aufrufbar wegen DUMP-Berechtigung):
 * spielt eine 16-kHz-Mono-WAV-Datei aus dem App-Verzeichnis als Mikrofonsignal ein.
 *
 *   adb shell "run-as de.phonerevive.app sh -c 'cat > files/t.wav'" < t.wav
 *   adb shell am broadcast -a de.phonerevive.debug.INJECT_AUDIO --es file t.wav
 */
class DebugReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == "de.phonerevive.debug.STATUS") {
            val sat = SatelliteService.current
            Log.i("Debug", "STATUS current=${sat != null} " + (sat?.statusLine() ?: "-") + " clients=${sat?.espHome?.clientCount}")
            return
        }
        val name = intent.getStringExtra("file") ?: return
        val f = File(ctx.filesDir, File(name).name)
        if (!f.isFile) { Log.w("Debug", "Datei fehlt: $f"); return }
        val bytes = f.readBytes()
        val pcm = if (bytes.size > 44 && String(bytes, 0, 4) == "RIFF") bytes.copyOfRange(44, bytes.size) else bytes
        Log.i("Debug", "Spiele ${pcm.size / 32000.0} s als Mikrofon ein")
        Microphone.inject(pcm)
    }
}
