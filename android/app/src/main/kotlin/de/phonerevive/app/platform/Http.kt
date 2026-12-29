package de.phonerevive.app.platform

import android.os.Build
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Socket
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Schlanker HTTP-Client. Auf Android 4.4 wird TLS 1.2 eingeschaltet (dort aus, aber vorhanden). */
object Http {
    private val tlsFactory: SSLSocketFactory? by lazy {
        if (Build.VERSION.SDK_INT >= 21) null else runCatching {
            val ctx = SSLContext.getInstance("TLSv1.2"); ctx.init(null, null, null)
            Tls12SocketFactory(ctx.socketFactory)
        }.getOrNull()
    }

    fun open(url: String, headers: Map<String, String> = emptyMap(), timeoutMs: Int = 20_000): HttpURLConnection {
        var current = url
        repeat(5) {
            val c = URL(current).openConnection() as HttpURLConnection
            if (c is HttpsURLConnection) tlsFactory?.let { c.sslSocketFactory = it }
            c.connectTimeout = timeoutMs; c.readTimeout = timeoutMs
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", "PhoneRevive")
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            val code = c.responseCode
            if (code in 300..399) {
                current = URL(URL(current), c.getHeaderField("Location") ?: throw IOException("Weiterleitung ohne Ziel")).toString()
                c.disconnect()
            } else {
                if (code !in 200..299) { c.disconnect(); throw IOException("HTTP $code für $current") }
                return c
            }
        }
        throw IOException("Zu viele Weiterleitungen")
    }

    fun getString(url: String, headers: Map<String, String> = emptyMap()): String {
        val c = open(url, headers)
        try { return c.inputStream.bufferedReader().readText() } finally { c.disconnect() }
    }

    fun getBytes(url: String, timeoutMs: Int = 15_000): ByteArray {
        val c = open(url, timeoutMs = timeoutMs)
        try { return c.inputStream.readBytes() } finally { c.disconnect() }
    }

    fun download(url: String, target: File) {
        val c = open(url, timeoutMs = 60_000)
        try { c.inputStream.use { i -> target.outputStream().use { i.copyTo(it) } } } finally { c.disconnect() }
    }

    private class Tls12SocketFactory(private val d: SSLSocketFactory) : SSLSocketFactory() {
        private fun patch(s: Socket): Socket { if (s is SSLSocket) s.enabledProtocols = s.supportedProtocols.filter { it == "TLSv1.2" || it == "TLSv1.1" }.toTypedArray(); return s }
        override fun getDefaultCipherSuites(): Array<String> = d.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = d.supportedCipherSuites
        override fun createSocket(s: Socket?, host: String?, port: Int, autoClose: Boolean) = patch(d.createSocket(s, host, port, autoClose))
        override fun createSocket(host: String?, port: Int) = patch(d.createSocket(host, port))
        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int) = patch(d.createSocket(host, port, localHost, localPort))
        override fun createSocket(host: InetAddress?, port: Int) = patch(d.createSocket(host, port))
        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int) = patch(d.createSocket(address, port, localAddress, localPort))
    }
}
