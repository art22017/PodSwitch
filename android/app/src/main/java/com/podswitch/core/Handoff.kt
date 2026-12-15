package com.podswitch.core

object Handoff {
    const val MEDIA = 1
    const val RELEASED = 2
    const val BUSY = 3
    const val MANUAL = 4
    const val CALL = 5
    const val PING = 6
    const val PONG = 7
    const val UNLOCK = 8
    const val BACKGROUND = 9
    const val NOTIFICATION = 10
    const val RETURN = 11
    const val LOAN = 12
    const val EARS_OUT = 13

    fun rank(reason: Int) = when (reason) {
        CALL -> 6
        MANUAL -> 5
        MEDIA -> 4
        BACKGROUND -> 3
        NOTIFICATION -> 2
        UNLOCK -> 1
        else -> 0
    }

    fun refuse(incoming: Int, pending: Int, call: Boolean, playing: Boolean, interactive: Boolean) =
        call || rank(incoming) == 0 || (pending != 0 && rank(pending) >= rank(incoming)) ||
            (incoming == UNLOCK && interactive) || (playing && rank(incoming) < rank(MEDIA))
}

/** A proximity hint, not an identity. Require two strong consecutive observations
 * and a worn -> removed edge from the same advertisement address. */
class EarHint {
    private val proModels = setOf(0x0e, 0x14, 0x24, 0x27)
    private var source = ""
    private var previous = false
    var stable: Boolean? = null
        private set
    var last = 0L
        private set

    fun removed(id: String, data: ByteArray, dbm: Int, now: Long): Boolean {
        if (dbm !in -65..-1 || data.size < 11 || data[0].toInt() != 7 ||
            data[1].toInt() != 25 || data[2].toInt() != 1 || data[4].toInt() != 32 ||
            data[3].toInt() !in proModels) return false
        val worn = (data[5].toInt() and 0x0a) != 0
        if (id != source || now - last > 12000) {
            source = id
            stable = null
            previous = worn
            last = now
            return false
        }
        if (now - last < 100) return false
        last = now
        val edge = stable == true && !worn && !previous
        if (previous == worn) stable = worn
        previous = worn
        return edge
    }
}
