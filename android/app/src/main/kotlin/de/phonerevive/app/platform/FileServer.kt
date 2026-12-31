package de.phonerevive.app.platform

import de.phonerevive.core.util.Log
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * Kleiner HTTP-Server im Heimnetz für kurzlebige Dateien (Sprachnachrichten), die HA oder ein
 * anderes Gerät abspielen soll. Jede Datei bekommt eine zufällige, nicht erratbare Adresse und
 * verfällt nach einer Stunde.
 */
object FileServer {
    const val PORT = 6055
    private class Entry(val file: File, val mime: String, val expires: Long)
    private val files = ConcurrentHashMap<String, Entry>()
    private val rnd = SecureRandom()
    @Volatile private var server: ServerSocket? = null

    @Synchronized
    fun ensureStarted() {
        if (server != null) return
        val s = runCatching { ServerSocket(PORT) }.getOrElse { Log.w("Files", "Port $PORT belegt: $it"); return }
        server = s
        Thread({
            while (!s.isClosed) {
                val c = runCatching { s.accept() }.getOrNull() ?: break
                Thread({ serve(c) }, "file-http").apply { isDaemon = true }.start()
            }
        }, "file-server").apply { isDaemon = true }.start()
    }

    /** Stellt [file] bereit und gibt den Pfad (ohne Host) zurück, z. B. "/v/3f9a….wav". */
    fun publish(file: File, mime: String, ttlMs: Long = 3600_000L): String {
        ensureStarted()
        cleanup()
        val id = ByteArray(16).also { rnd.nextBytes(it) }.joinToString("") { "%02x".format(it) }
        files[id] = Entry(file, mime, System.currentTimeMillis() + ttlMs)
        return "/v/$id.${file.extension}"
    }

    private fun cleanup() {
        val now = System.currentTimeMillis()
        files.entries.removeAll { (_, e) -> (e.expires < now).also { if (it) e.file.delete() } }
    }

    private fun serve(c: Socket) {
        c.use { sock ->
            sock.soTimeout = 10_000
            val line = sock.getInputStream().bufferedReader().readLine() ?: return
            val path = line.split(' ').getOrNull(1) ?: ""
            val id = path.removePrefix("/v/").substringBefore('.')
            val e = files[id]?.takeIf { it.expires > System.currentTimeMillis() && it.file.isFile }
            val out = sock.getOutputStream()
            if (e == null) { out.write("HTTP/1.0 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray()); return }
            out.write("HTTP/1.0 200 OK\r\nContent-Type: ${e.mime}\r\nContent-Length: ${e.file.length()}\r\nCache-Control: no-store\r\n\r\n".toByteArray())
            e.file.inputStream().use { it.copyTo(out) }
            out.flush()
        }
    }
}
