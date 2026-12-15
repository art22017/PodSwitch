package com.podswitch

import com.podswitch.core.Packet
import org.junit.Assert.*
import org.junit.Test

class PacketTest {
    private val key = ByteArray(32) { it.toByte() }
    private val codec = Packet(key, "AA:BB:CC:DD:EE:FF")
    private val time = 1700000000000L
    private val request = "5053810068e5cf8b01000062cfb2347a21aff480562f7e"
        .chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun windowsVectorAndDirection() {
        assertArrayEquals(request, codec.encode(129, time))
        assertEquals(1 to time, codec.decode(request, time))
        assertNull(codec.decode(codec.encode(1, time), time))
    }

    @Test fun rejectsOtherHeadsetKeyAndOldPackets() {
        assertNull(Packet(key, "AA:BB:CC:DD:EE:01").decode(request, time))
        assertNull(Packet(ByteArray(32), "AA:BB:CC:DD:EE:FF").decode(request, time))
        assertNull(codec.decode(request, time + 16000))
        assertNull(codec.decode(request, time - 16000))
    }

    @Test fun rejectsCorruptionAndTruncation() {
        request.indices.forEach { i ->
            assertNull(codec.decode(request.copyOf(i), time))
            val damaged = request.clone()
            damaged[i] = (damaged[i].toInt() xor 1).toByte()
            assertNull(codec.decode(damaged, time))
        }
    }
}
