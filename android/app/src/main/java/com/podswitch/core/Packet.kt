package com.podswitch.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class Packet(key: ByteArray, address: String) {
    private val secret = SecretKeySpec(key, "HmacSHA256")
    private val target = address.replace(":", "").uppercase().toByteArray()
    private fun tag(data: ByteArray) = Mac.getInstance("HmacSHA256").run {
        init(secret)
        update(data, 0, 11)
        doFinal(target).copyOf(12)
    }

    fun encode(command: Int, time: Long): ByteArray {
        val raw = ByteBuffer.allocate(23).order(ByteOrder.LITTLE_ENDIAN)
            .put(80).put(83).put(command.toByte()).putLong(time).array()
        tag(raw).copyInto(raw, 11)
        return raw
    }

    fun decode(data: ByteArray, now: Long): Pair<Int, Long>? {
        if (data.size != 23 || data[0].toInt() != 80 || data[1].toInt() != 83) return null
        val command = (data[2].toInt() and 255) - 128
        if (command !in 1..Handoff.EARS_OUT) return null
        val time = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).getLong(3)
        if (time !in now - 15000..now + 15000) return null
        if (!MessageDigest.isEqual(tag(data), data.copyOfRange(11, 23))) return null
        return command to time
    }
}
