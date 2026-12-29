package de.phonerevive.core.proto

import java.io.ByteArrayOutputStream

/**
 * Minimaler Protobuf-Encoder. Bewusst ohne Codegenerator, damit die App klein bleibt
 * und auf Android 4.4 läuft. Felder mit Standardwert werden wie in proto3 weggelassen.
 */
class ProtoWriter {
    private val out = ByteArrayOutputStream()

    private fun tag(field: Int, wireType: Int) = rawVarint(((field shl 3) or wireType).toLong())

    private fun rawVarint(value: Long) {
        var v = value
        while (true) {
            if ((v and 0x7FL.inv()) == 0L) {
                out.write(v.toInt()); return
            }
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
    }

    fun uint32(field: Int, value: Int) = apply { if (value != 0) { tag(field, 0); rawVarint(value.toLong() and 0xFFFFFFFFL) } }
    fun uint64(field: Int, value: Long) = apply { if (value != 0L) { tag(field, 0); rawVarint(value) } }
    fun int32(field: Int, value: Int) = apply { if (value != 0) { tag(field, 0); rawVarint(value.toLong()) } }
    fun sint32(field: Int, value: Int) = apply { if (value != 0) { tag(field, 0); rawVarint(((value shl 1) xor (value shr 31)).toLong() and 0xFFFFFFFFL) } }
    fun bool(field: Int, value: Boolean) = apply { if (value) { tag(field, 0); out.write(1) } }
    fun enum(field: Int, value: Int) = uint32(field, value)

    fun fixed32(field: Int, value: Int) = apply {
        tag(field, 5)
        out.write(value and 0xFF); out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF); out.write((value ushr 24) and 0xFF)
    }

    /** float wird immer geschrieben, wenn [force], sonst nur ungleich 0. */
    fun float(field: Int, value: Float, force: Boolean = false) = apply {
        if (value != 0f || force) fixed32(field, java.lang.Float.floatToIntBits(value))
    }

    fun bytes(field: Int, value: ByteArray, force: Boolean = false) = apply {
        if (value.isNotEmpty() || force) { tag(field, 2); rawVarint(value.size.toLong()); out.write(value) }
    }

    fun string(field: Int, value: String?, force: Boolean = false) = apply {
        if (value != null) bytes(field, value.toByteArray(Charsets.UTF_8), force)
    }

    /** Gepackte Liste von Varints (proto3 Standard für repeated enum/uint32). */
    fun packedVarints(field: Int, values: List<Int>) = apply {
        if (values.isEmpty()) return@apply
        val inner = ProtoWriter()
        values.forEach { inner.rawVarint(it.toLong() and 0xFFFFFFFFL) }
        bytes(field, inner.toByteArray(), force = true)
    }

    fun message(field: Int, msg: ProtoWriter) = apply { bytes(field, msg.toByteArray(), force = true) }

    fun toByteArray(): ByteArray = out.toByteArray()
}

/** Gelesene Protobuf-Nachricht: Feldnummer → Liste der Rohwerte. */
class ProtoMessage(private val fields: Map<Int, List<Any>>) {
    fun has(field: Int) = fields.containsKey(field)
    private fun first(field: Int): Any? = fields[field]?.lastOrNull()

    fun varint(field: Int): Long = (first(field) as? Long) ?: 0L
    fun uint32(field: Int): Int = varint(field).toInt()
    fun bool(field: Int): Boolean = varint(field) != 0L
    fun sint32(field: Int): Int { val v = varint(field).toInt(); return (v ushr 1) xor -(v and 1) }
    fun fixed32(field: Int): Int = (first(field) as? Int) ?: 0
    fun float(field: Int): Float = java.lang.Float.intBitsToFloat(fixed32(field))
    fun bytes(field: Int): ByteArray = (first(field) as? ByteArray) ?: ByteArray(0)
    fun string(field: Int): String = String(bytes(field), Charsets.UTF_8)
    fun messages(field: Int): List<ProtoMessage> = fields[field].orEmpty().filterIsInstance<ByteArray>().map { parse(it) }
    fun strings(field: Int): List<String> = fields[field].orEmpty().filterIsInstance<ByteArray>().map { String(it, Charsets.UTF_8) }

    companion object {
        fun parse(data: ByteArray): ProtoMessage {
            val map = HashMap<Int, MutableList<Any>>()
            var pos = 0
            fun readVarint(): Long {
                var result = 0L
                var shift = 0
                while (true) {
                    if (pos >= data.size) throw IllegalArgumentException("Protobuf: Varint abgeschnitten")
                    val b = data[pos++].toInt() and 0xFF
                    result = result or ((b and 0x7F).toLong() shl shift)
                    if (b and 0x80 == 0) return result
                    shift += 7
                    if (shift > 63) throw IllegalArgumentException("Protobuf: Varint zu lang")
                }
            }
            while (pos < data.size) {
                val key = readVarint()
                val field = (key ushr 3).toInt()
                val value: Any = when ((key and 7).toInt()) {
                    0 -> readVarint()
                    1 -> { pos += 8; 0L }
                    2 -> {
                        val len = readVarint().toInt()
                        if (len < 0 || pos + len > data.size) throw IllegalArgumentException("Protobuf: Länge ungültig")
                        val b = data.copyOfRange(pos, pos + len); pos += len; b
                    }
                    5 -> {
                        if (pos + 4 > data.size) throw IllegalArgumentException("Protobuf: fixed32 abgeschnitten")
                        val v = (data[pos].toInt() and 0xFF) or ((data[pos + 1].toInt() and 0xFF) shl 8) or
                            ((data[pos + 2].toInt() and 0xFF) shl 16) or ((data[pos + 3].toInt() and 0xFF) shl 24)
                        pos += 4; v
                    }
                    else -> throw IllegalArgumentException("Protobuf: Wire-Typ ${key and 7} nicht unterstützt")
                }
                map.getOrPut(field) { ArrayList() }.add(value)
            }
            return ProtoMessage(map)
        }
    }
}
