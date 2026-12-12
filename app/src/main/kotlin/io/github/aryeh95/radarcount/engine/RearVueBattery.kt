package io.github.aryeh95.radarcount.engine

import io.hammerhead.karooext.models.BatteryStatus

internal object RearVueBattery {
    private const val LOW_PERCENT = 30
    private const val CRITICAL_PERCENT = 10

    fun decode(value: ByteArray): Int? =
        value.singleOrNull()?.let { it.toInt() and 0xff }?.takeIf { it in 0..100 }

    fun status(percent: Int): BatteryStatus = when {
        percent !in 0..100 -> BatteryStatus.INVALID
        percent <= CRITICAL_PERCENT -> BatteryStatus.CRITICAL
        percent <= LOW_PERCENT -> BatteryStatus.LOW
        percent > 95 -> BatteryStatus.NEW
        percent > 80 -> BatteryStatus.GOOD
        else -> BatteryStatus.OK
    }
}
