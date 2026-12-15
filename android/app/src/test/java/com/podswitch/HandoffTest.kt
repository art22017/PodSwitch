package com.podswitch

import com.podswitch.core.EarHint
import com.podswitch.core.Handoff as H
import org.junit.Assert.*
import org.junit.Test

class HandoffTest {
    @Test fun callAndManualWinOnlyBeforeACallIsActive() {
        for (incoming in listOf(H.CALL, H.MANUAL, H.MEDIA, H.UNLOCK, H.NOTIFICATION, H.BACKGROUND)) {
            assertTrue(H.refuse(incoming, 0, true, false, false))
            assertTrue(H.refuse(incoming, H.CALL, false, false, false))
        }
        assertTrue(H.refuse(H.MEDIA, H.MANUAL, false, false, false))
        assertFalse(H.refuse(H.CALL, H.MANUAL, false, true, true))
        assertFalse(H.refuse(H.MANUAL, H.MEDIA, false, true, true))
    }

    @Test fun lowPriorityDoesNotInterruptPlayback() {
        for (incoming in listOf(H.UNLOCK, H.BACKGROUND, H.NOTIFICATION))
            assertTrue(H.refuse(incoming, 0, false, true, false))
        assertTrue(H.refuse(H.UNLOCK, 0, false, false, true))
        assertFalse(H.refuse(H.UNLOCK, 0, false, false, false))
        assertTrue(H.refuse(H.MEDIA, H.MEDIA, false, false, false))
        assertTrue(H.refuse(H.RETURN, 0, false, false, false))
    }

    @Test fun removalRequiresTwoSamplesOnBothSidesOfEdge() {
        val hint = EarHint()
        val buds = byteArrayOf(7,25,1,0x27,32,0x0a,0,0,0,0,0)
        assertFalse(hint.removed("A", buds, -55, 1000))
        assertFalse(hint.removed("A", buds, -55, 1200))
        buds[5] = 0
        assertFalse(hint.removed("A", buds, -90, 1300))
        assertFalse(hint.removed("A", buds, -55, 1400))
        assertTrue(hint.removed("A", buds, -55, 1600))
        assertFalse(hint.removed("A", buds, -55, 1800))
    }

    @Test fun noPauseFromUnrelatedOrStaleObservations() {
        val hint = EarHint()
        val buds = byteArrayOf(7,25,1,14,32,8,0,0,0,0,0)
        hint.removed("A", buds, -50, 1000)
        hint.removed("A", buds, -50, 2000)
        buds[5] = 0
        assertFalse(hint.removed("B", buds, -50, 2100))
        assertFalse(hint.removed("B", buds, -50, 2300))
        assertFalse(hint.removed("A", buds, -50, 25000))
        assertFalse(hint.removed("A", buds.copyOf(5), -50, 26000))
    }
}
