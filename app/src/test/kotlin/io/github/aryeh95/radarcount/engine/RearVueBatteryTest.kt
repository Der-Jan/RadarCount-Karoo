package io.github.aryeh95.radarcount.engine

import io.hammerhead.karooext.models.BatteryStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class RearVueBatteryTest {
    @Test
    fun decodesOnlyValidBatteryPercentages() {
        assertEquals(0, RearVueBattery.decode(byteArrayOf(0)))
        assertEquals(100, RearVueBattery.decode(byteArrayOf(100)))
        assertNull(RearVueBattery.decode(byteArrayOf()))
        assertNull(RearVueBattery.decode(byteArrayOf(25, 0)))
        assertNull(RearVueBattery.decode(byteArrayOf(0xff.toByte())))
    }

    @Test
    fun classifiesInclusiveWarningBoundaries() {
        assertEquals(BatteryStatus.CRITICAL, RearVueBattery.status(0))
        assertEquals(BatteryStatus.CRITICAL, RearVueBattery.status(10))
        assertEquals(BatteryStatus.LOW, RearVueBattery.status(11))
        assertEquals(BatteryStatus.LOW, RearVueBattery.status(30))
        assertEquals(BatteryStatus.OK, RearVueBattery.status(31))
        assertEquals(BatteryStatus.GOOD, RearVueBattery.status(81))
        assertEquals(BatteryStatus.NEW, RearVueBattery.status(96))
        assertEquals(BatteryStatus.INVALID, RearVueBattery.status(101))
    }
}
