package io.github.aryeh95.radarcount.engine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class RearVuePacketTest {
    @Test
    fun decodesSignedRangeAndClosingSpeedForMultipleTargets() {
        val packet = RearVuePacket.decode(bytes(
            0x02, 0x92,
            // ID 42 is 25.0 m behind, closing at 3.5 m/s, 4 m by 1.75 m.
            42, 23, 0x05, 0xd0, 0x07, 16, 7, 0xf9, 0x80,
            // ID 43 is 1.2 m ahead, falling back at 1 m/s, 15 m by 2.25 m.
            43, 36, 0xfc, 0xa7, 0xff, 60, 9, 2, 0x80
        )) as RearVuePacket.Targets
        assertEquals(
            listOf(
                RearVueTarget(42, 25.0, 3.5, VehicleSize.CAR_SIZED),
                RearVueTarget(43, -1.2, -1.0, VehicleSize.TRUCK_BUS_SIZED)
            ),
            packet.targets
        )
    }

    @Test
    fun distinguishesEmptyRadarFromStatusAndIncompleteFrames() {
        assertEquals(RearVuePacket.Targets(emptyList()), RearVuePacket.decode(bytes(2, 0x11)))
        assertEquals(RearVuePacket.RiderSpeed(8.5), RearVuePacket.decode(bytes(6, 0, 5, 0, 0, 34)))
        assertNull(RearVuePacket.decode(bytes(6, 0, 5, 0, 0)))
        assertNull(RearVuePacket.decode(bytes(3, 0)))
        assertNull(RearVuePacket.decode(bytes(2, 0, 42)))
        assertNull(RearVuePacket.decode(bytes()))
    }

    @Test
    fun tracksByRadarIdAndKeepsKnownSizeThroughUnclassifiedSamples() {
        val tracker = TargetTracker()
        val bicycle = RearVueTarget(8, 12.0, 3.0, VehicleSize.BICYCLE_SIZED)
        val car = RearVueTarget(9, 14.0, 6.0, VehicleSize.CAR_SIZED)
        tracker.updateBle(listOf(bicycle, car), 0, 1, 5.0)
        assertEquals(3.0, tracker.nearestClosingSpeedMps())
        tracker.updateBle(listOf(bicycle.copy(distanceM = 8.0), car.copy(distanceM = 7.0)), 350, 1, 5.0)
        assertEquals(11.0, tracker.nearestAbsoluteSpeedMps())
        tracker.updateBle(listOf(bicycle.copy(distanceM = 3.0, size = VehicleSize.UNKNOWN)), 700, 1, 6.0)
        assertEquals(2, tracker.updateBle(emptyList(), 1_500, 0, 9.0))
        assertEquals(setOf(VehicleSize.BICYCLE_SIZED, VehicleSize.CAR_SIZED), tracker.passedSizes.toSet())
        assertEquals(11.0, tracker.lastPass?.absoluteMps)
    }

    @Test
    fun absoluteSpeedUsesSignedClosingSpeedAndReachesFit() {
        val tracker = TargetTracker()
        val target = RearVueTarget(8, 12.0, -2.0, VehicleSize.UNKNOWN)
        tracker.updateBle(listOf(target), 0, 1, 8.0)
        val speed = tracker.nearestAbsoluteSpeedMps()
        assertEquals(0.0, tracker.nearestClosingSpeedMps())
        assertEquals(6.0, speed)
        val fit = FitRecordWriter().next(FitRecordWriter.Sample(true, 1, 12, 0, 0.0, 10.0, false, speed))
        assertEquals(0, fit.passingSpeed)
        assertEquals(22, fit.passingSpeedAbs)
    }

    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }
}
