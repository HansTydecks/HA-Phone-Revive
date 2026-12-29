package de.phonerevive.core.esphome

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

class Packet(val type: Int, val data: ByteArray)

/** Rahmenformat einer ESPHome-API-Verbindung (Klartext oder Noise). */
interface FrameCodec {
    fun read(): Packet
    fun write(type: Int, data: ByteArray)
}

internal fun InputStream.readFully(n: Int): ByteArray {
    val buf = ByteArray(n)
    var off = 0
    while (off < n) {
        val r = read(buf, off, n - off)
        if (r < 0) throw EOFException()
        off += r
    }
    return buf
}

internal fun InputStream.readByteOrEof(): Int {
    val b = read()
    if (b < 0) throw EOFException()
    return b
}

/** Klartext-Rahmen: 0x00, Varint Länge, Varint Typ, Daten. */
class PlaintextCodec(private val input: InputStream, private val output: OutputStream, private var firstByteConsumed: Boolean) : FrameCodec {
    private fun readVarint(): Int {
        var result = 0
        var shift = 0
        while (true) {
            val b = input.readByteOrEof()
            result = result or ((b and 0x7F) shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
            if (shift > 28) throw IOException("Varint zu lang")
        }
    }

    override fun read(): Packet {
        if (!firstByteConsumed) {
            val pre = input.readByteOrEof()
            if (pre != 0) throw IOException("Ungültiges Präambel-Byte $pre")
        }
        firstByteConsumed = false
        val len = readVarint()
        val type = readVarint()
        if (len > 1 shl 20) throw IOException("Nachricht zu groß")
        return Packet(type, input.readFully(len))
    }

    override fun write(type: Int, data: ByteArray) {
        val header = java.io.ByteArrayOutputStream()
        header.write(0)
        writeVarint(header, data.size)
        writeVarint(header, type)
        synchronized(output) {
            output.write(header.toByteArray())
            output.write(data)
            output.flush()
        }
    }

    private fun writeVarint(out: java.io.ByteArrayOutputStream, value: Int) {
        var v = value
        while (v >= 0x80) { out.write((v and 0x7F) or 0x80); v = v ushr 7 }
        out.write(v)
    }
}

/**
 * Noise-Rahmen: 0x01, Länge (16 Bit, Big Endian), Daten.
 * Ablauf wie ESPHome: Client-Hello (leer) → Server-Hello (Protokoll, Name, MAC) → Handshake → verschlüsselte Nachrichten.
 */
class NoiseCodec(
    private val input: InputStream,
    private val output: OutputStream,
    private val psk: ByteArray,
    private val serverName: String,
    private val mac: String,
) : FrameCodec {
    private lateinit var transport: NoiseHandshake.Transport

    private fun readFrame(preambleConsumed: Boolean = false): ByteArray {
        if (!preambleConsumed) {
            val pre = input.readByteOrEof()
            if (pre != 1) throw IOException("Ungültiges Noise-Präambel-Byte $pre")
        }
        val hi = input.readByteOrEof(); val lo = input.readByteOrEof()
        return input.readFully((hi shl 8) or lo)
    }

    private fun writeFrame(data: ByteArray) {
        if (data.size > 0xFFFF) throw IOException("Noise-Rahmen zu groß")
        synchronized(output) {
            output.write(byteArrayOf(1, (data.size ushr 8).toByte(), data.size.toByte()))
            output.write(data)
            output.flush()
        }
    }

    /** Führt den Handshake durch. Das erste Byte (0x01) wurde bereits gelesen. */
    fun handshake() {
        val clientHello = readFrame(preambleConsumed = true)
        val prologue = "NoiseAPIInit".toByteArray(Charsets.US_ASCII) +
            byteArrayOf((clientHello.size ushr 8).toByte(), clientHello.size.toByte()) + clientHello
        writeFrame(byteArrayOf(1) + serverName.toByteArray() + byteArrayOf(0) + mac.toByteArray() + byteArrayOf(0))
        val hs = readFrame()
        if (hs.isEmpty() || hs[0].toInt() != 0) throw IOException("Ungültiger Handshake-Rahmen")
        val noise = NoiseHandshake(psk, prologue)
        try {
            noise.readMessage1(hs.copyOfRange(1, hs.size))
        } catch (e: NoiseException) {
            writeFrame(byteArrayOf(1) + "Handshake MAC failure".toByteArray())
            throw IOException("Noise-Handshake fehlgeschlagen: falscher Schlüssel", e)
        }
        val (msg2, t) = noise.writeMessage2()
        writeFrame(byteArrayOf(0) + msg2)
        transport = t
    }

    override fun read(): Packet {
        val frame = readFrame()
        val pt = try { transport.decrypt.decrypt(frame) } catch (e: NoiseException) { throw IOException(e.message, e) }
        if (pt.size < 4) throw IOException("Noise-Nachricht zu kurz")
        val type = ((pt[0].toInt() and 0xFF) shl 8) or (pt[1].toInt() and 0xFF)
        val len = ((pt[2].toInt() and 0xFF) shl 8) or (pt[3].toInt() and 0xFF)
        if (len > pt.size - 4) throw IOException("Noise-Nachricht: Länge ungültig")
        return Packet(type, pt.copyOfRange(4, 4 + len))
    }

    override fun write(type: Int, data: ByteArray) {
        val pt = ByteArray(4 + data.size)
        pt[0] = (type ushr 8).toByte(); pt[1] = type.toByte()
        pt[2] = (data.size ushr 8).toByte(); pt[3] = data.size.toByte()
        System.arraycopy(data, 0, pt, 4, data.size)
        synchronized(this) { writeFrame(transport.encrypt.encrypt(pt)) }
    }
}
