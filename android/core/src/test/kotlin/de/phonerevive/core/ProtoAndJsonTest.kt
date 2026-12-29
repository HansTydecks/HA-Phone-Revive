package de.phonerevive.core

import de.phonerevive.core.entity.EntitySpec
import de.phonerevive.core.proto.ProtoMessage
import de.phonerevive.core.proto.ProtoWriter
import de.phonerevive.core.util.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtoAndJsonTest {
    @Test fun roundTrip() {
        val data = ProtoWriter().uint32(1, 300).string(2, "Ä-Test").fixed32(3, -5).float(4, 1.5f).bool(5, true)
            .sint32(6, -42).bytes(7, byteArrayOf(1, 2, 3)).uint64(8, 0xAABBCCDDEEL).toByteArray()
        val m = ProtoMessage.parse(data)
        assertEquals(300, m.uint32(1))
        assertEquals("Ä-Test", m.string(2))
        assertEquals(-5, m.fixed32(3))
        assertEquals(1.5f, m.float(4), 0f)
        assertTrue(m.bool(5))
        assertEquals(-42, m.sint32(6))
        assertArrayEquals(byteArrayOf(1, 2, 3), m.bytes(7))
        assertEquals(0xAABBCCDDEEL, m.varint(8))
    }

    @Test fun knownVarintEncoding() {
        // Beispiel aus der Protobuf-Doku: Feld 1 = 150 → 08 96 01
        assertArrayEquals(byteArrayOf(0x08, 0x96.toByte(), 0x01), ProtoWriter().uint32(1, 150).toByteArray())
    }

    @Test fun fnv1MatchesEsphome() {
        // FNV-1 32 Bit von "" ist der Offset-Basiswert, von "a" laut Referenz 0x050c5d7e
        assertEquals(0x811c9dc5.toInt(), EntitySpec.fnv1Hash(""))
        assertEquals(0x050c5d7e, EntitySpec.fnv1Hash("a"))
    }

    @Test fun json() {
        val s = Json.write(mapOf("a" to 1, "b" to listOf("x", true, null), "c" to 2.5f, "d" to "q\"\n"))
        assertEquals("""{"a":1,"b":["x",true,null],"c":2.5,"d":"q\"\n"}""", s)
        val m = Json.parseObject(s)
        assertEquals(1L, m["a"])
        assertEquals(listOf("x", true, null), m["b"])
        assertEquals("q\"\n", m["d"])
        assertEquals(mapOf("x" to mapOf("y" to listOf(1L))), Json.parse(""" { "x" : { "y" : [ 1 ] } } """))
    }
}
