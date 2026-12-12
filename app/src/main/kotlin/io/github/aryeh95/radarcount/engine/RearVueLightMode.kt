package io.github.aryeh95.radarcount.engine

import kotlinx.coroutines.flow.StateFlow

internal enum class RearVueLightMode(private val type: Int) {
    SOLID(0x11),
    PELOTON(0x12),
    DAY_FLASH(0x13),
    NIGHT_FLASH(0x14),
    OFF(0x1f),
    CUSTOM(0x01);

    companion object {
        // RearVue 820 control indications prefix the cycle list with 20 06 01 09 05.
        private val cycleReplyPrefix = byteArrayOf(0x20, 0x06, 0x01, 0x09, 0x05)

        fun cycleRequest() = byteArrayOf(0x06, 0x09, 0x05)

        fun decodeCycle(reply: ByteArray): List<RearVueLightSlot>? {
            if (reply.size <= cycleReplyPrefix.size || cycleReplyPrefix.indices.any { reply[it] != cycleReplyPrefix[it] }) {
                return null
            }
            return reply.asSequence().drop(cycleReplyPrefix.size)
                .takeWhile { it != 0xff.toByte() }
                .mapIndexedNotNull { index, type -> fromType(type)?.let { RearVueLightSlot(index, it) } }
                .distinctBy { it.mode }
                .toList()
        }

        fun decodeState(value: ByteArray): RearVueLightSlot? {
            if (value.size != 4 || value[0] != 0x01.toByte() || value[2] != 0xff.toByte()) return null
            return fromType(value[3])?.let { RearVueLightSlot(value[1].toInt() and 0xff, it) }
        }

        private fun fromType(type: Byte): RearVueLightMode? =
            entries.firstOrNull { it.type.toByte() == type }
    }
}

internal data class RearVueLightSlot(val index: Int, val mode: RearVueLightMode) {
    // Select a configured slot so the radar publishes the change in its mode state.
    fun selectCommand() = byteArrayOf(0x07, 0x00, (index + 1).toByte())
}

internal class RearVueLightControl(
    val availableModes: suspend () -> List<RearVueLightSlot>,
    val observeMode: suspend () -> Unit,
    val currentMode: StateFlow<RearVueLightMode?>,
    val setMode: suspend (RearVueLightSlot) -> Unit
)
