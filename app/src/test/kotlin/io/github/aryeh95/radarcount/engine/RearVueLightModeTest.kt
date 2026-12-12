package io.github.aryeh95.radarcount.engine

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class RearVueLightModeTest {
    @Test
    fun cycleReplyPreservesSlotIndicesThroughUnknownAndDuplicateTypes() {
        val reply = byteArrayOf(0x20, 0x06, 0x01, 0x09, 0x05, 0x11, 0x10, 0x01, 0x11, 0x1f, 0xff.toByte(), 0x13)
        assertEquals(
            listOf(
                RearVueLightSlot(0, RearVueLightMode.SOLID),
                RearVueLightSlot(2, RearVueLightMode.CUSTOM),
                RearVueLightSlot(4, RearVueLightMode.OFF)
            ),
            RearVueLightMode.decodeCycle(reply)
        )
        assertNull(RearVueLightMode.decodeCycle(byteArrayOf(0x20, 0x07, 0x01, 0x09, 0x05, 0x13)))
    }

    @Test
    fun selectsTheDeviceSlotUsingItsOneBasedOrdinal() {
        assertArrayEquals(byteArrayOf(0x06, 0x09, 0x05), RearVueLightMode.cycleRequest())
        assertArrayEquals(byteArrayOf(0x07, 0x00, 0x03), RearVueLightSlot(2, RearVueLightMode.CUSTOM).selectCommand())
    }

    @Test
    fun readsRearRadarModeStateAndIgnoresOtherNotifications() {
        assertEquals(
            RearVueLightSlot(2, RearVueLightMode.DAY_FLASH),
            RearVueLightMode.decodeState(byteArrayOf(0x01, 0x02, 0xff.toByte(), 0x13))
        )
        assertEquals(
            RearVueLightSlot(0, RearVueLightMode.NIGHT_FLASH),
            RearVueLightMode.decodeState(byteArrayOf(0x01, 0x00, 0xff.toByte(), 0x14))
        )
        assertNull(RearVueLightMode.decodeState(byteArrayOf(0x02, 0x01)))
        assertNull(RearVueLightMode.decodeState(byteArrayOf(0x01, 0x00, 0x13)))
        assertNull(RearVueLightMode.decodeState(byteArrayOf(0x01, 0x00, 0x00, 0x13)))
        assertNull(RearVueLightMode.decodeState(byteArrayOf(0x01, 0x00, 0xff.toByte(), 0x10)))
    }
}
