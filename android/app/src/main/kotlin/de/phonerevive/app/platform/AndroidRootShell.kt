package de.phonerevive.app.platform

import de.phonerevive.core.battery.RootShell
import java.io.File
import java.util.concurrent.TimeUnit

/** Root-Befehle über `su`. Die Prüfung wird zwischengespeichert, damit nicht ständig Root-Dialoge erscheinen. */
object AndroidRootShell : RootShell {
    @Volatile private var cached: Boolean? = null

    override val available: Boolean
        get() {
            cached?.let { return it }
            val hasBinary = listOf("/system/xbin/su", "/system/bin/su", "/sbin/su", "/su/bin/su", "/data/adb/magisk", "/system/app/Superuser.apk")
                .any { File(it).exists() }
            val ok = hasBinary && runCatching { exec("id").second.contains("uid=0") }.getOrDefault(false)
            cached = ok
            return ok
        }

    override fun exec(command: String): Pair<Int, String> {
        val p = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        val out = StringBuilder()
        val reader = Thread { runCatching { out.append(p.inputStream.bufferedReader().readText()) } }
        reader.start()
        // Process.waitFor(timeout) gibt es erst ab API 26, daher selbst warten
        val deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(15)
        while (System.currentTimeMillis() < deadline) {
            try {
                val code = p.exitValue()
                reader.join(500)
                return code to out.toString()
            } catch (e: IllegalThreadStateException) {
                Thread.sleep(50)
            }
        }
        p.destroy()
        return -1 to "Zeitüberschreitung"
    }
}
