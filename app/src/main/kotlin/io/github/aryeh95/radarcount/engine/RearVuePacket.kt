package io.github.aryeh95.radarcount.engine

enum class VehicleSize {
    BICYCLE_SIZED, CAR_SIZED, TRUCK_BUS_SIZED, UNKNOWN;

    companion object {
        internal fun fromDimensions(lengthM: Double, widthM: Double): VehicleSize = when {
            lengthM <= 0.0 || widthM <= 0.0 -> UNKNOWN
            lengthM >= 8.0 || widthM >= 2.25 -> TRUCK_BUS_SIZED
            lengthM <= 3.0 && widthM <= 1.25 -> BICYCLE_SIZED
            else -> CAR_SIZED
        }
    }
}

internal data class RearVueTarget(
    val id: Int,
    val distanceM: Double,
    val closingMps: Double,
    val size: VehicleSize
)

internal sealed interface RearVuePacket {
    data class Targets(val targets: List<RearVueTarget>) : RearVuePacket
    data class RiderSpeed(val mps: Double) : RearVuePacket

    companion object {
        // Wire layout and units: https://github.com/partymola/bike-radar-docs/blob/main/PROTOCOL.md
        fun decode(bytes: ByteArray): RearVuePacket? {
            if (bytes.size < 2) return null
            val flags = bytes.unsigned(0)
            if (flags and 1 != 0) return null
            if (flags and 4 != 0) {
                return if (bytes.size == 6) RiderSpeed(bytes.unsigned(5) * 0.25) else null
            }
            if ((bytes.size - 2) % 9 != 0) return null

            return Targets((2 until bytes.size step 9).map { offset ->
                val packedRange = bytes.unsigned(offset + 2) or
                    (bytes.unsigned(offset + 3) shl 8) or (bytes.unsigned(offset + 4) shl 16)
                val signedRangeY = (packedRange shl 8) shr 19
                RearVueTarget(
                    id = bytes.unsigned(offset),
                    distanceM = signedRangeY / 10.0,
                    closingMps = -bytes[offset + 7].toInt() * 0.5,
                    size = VehicleSize.fromDimensions(bytes.unsigned(offset + 5) * 0.25, bytes.unsigned(offset + 6) * 0.25)
                )
            })
        }

        private fun ByteArray.unsigned(index: Int): Int = this[index].toInt() and 0xff
    }
}
