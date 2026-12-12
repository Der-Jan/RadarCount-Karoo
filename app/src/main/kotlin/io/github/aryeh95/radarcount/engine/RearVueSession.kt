package io.github.aryeh95.radarcount.engine

import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/**
 * RearVue 820 AMV wire exchange after Bluetooth Secure Connections bonding.
 * Wire reference: https://github.com/partymola/bike-radar-docs/blob/main/PROTOCOL.md
 * Request bytes cross-checked against https://github.com/partymola/android-bike-radar-overlay.
 */
internal object RearVueSession {
    private val amv = "AMV".encodeToByteArray()

    suspend fun enable(send: suspend (ByteArray) -> Unit, receive: suspend () -> ByteArray) {
        send(command(0, header = 5, argument = byteArrayOf(0)))
        reply(receive, "open") { it.isCommand(0, type = 6) }
        delay(400)

        send(command(4))
        val enumeration = reply(receive, "enumeration") { it.size >= 14 && it.isCommand(4) }[13]
        delay(50)
        // These requests populate the AMV session. Only the later channel
        // and identity replies provide values the client needs to continue.
        for (page in 0..4) {
            send(byteArrayOf(enumeration, page.toByte()))
            delay(180)
        }

        send(command(1, argument = byteArrayOf(0, 2)))
        delay(20)
        send(command(0x16))
        var identity: ByteArray? = null
        val commandChannel = reply(receive, "capability channel") {
            if (it.isDeviceIdentity()) identity = it
            it.size >= 14 && it.isCommand(0x16)
        }[13]
        val deviceChannel = (identity ?: reply(receive, "device identity") { it.isDeviceIdentity() })[0]

        send(byteArrayOf(commandChannel, 1, 0x19, 0, 0, 0))
        delay(30)
        send(byteArrayOf(deviceChannel) + "4000023f058813a013029608ffffffffffff9b2fffff".hex() +
            identityField("RadarCount") + identityField("Hammerhead") + identityField("Karoo") + "01148400".hex())
        delay(180)

        val capabilities = listOf(
            "81000209010481ba13039de900",
            "820002130432800c010101010101010380100404f66a00",
            "c3000218032b8101010101010204010102040101046a024203d21000",
            "44000211010482b41301010101010101010398dd00"
        )
        for ((index, capability) in capabilities.withIndex()) {
            val channel = if (index == capabilities.lastIndex) (deviceChannel + 1).toByte() else deviceChannel
            send(byteArrayOf(channel) + capability.hex())
            delay(140)
        }
    }

    private fun command(opcode: Int, header: Byte = 0, argument: ByteArray = byteArrayOf(0, 0)) =
        byteArrayOf(0, header, 0, 0, 0, 0, 0) + amv + byteArrayOf(opcode.toByte()) + argument

    private fun ByteArray.isCommand(opcode: Int, type: Int = 1): Boolean =
        size >= 11 && this[1].toInt() == type &&
            amv.indices.all { this[7 + it] == amv[it] } && this[10].toInt() == opcode

    private fun ByteArray.isDeviceIdentity(): Boolean =
        size > 20 && this[0].toInt() and 0x80 != 0 && this[1].toInt() == 0

    private suspend fun reply(
        receive: suspend () -> ByteArray, step: String, matches: (ByteArray) -> Boolean
    ): ByteArray = withTimeoutOrNull(2_500) {
        var message: ByteArray
        do {
            message = receive()
        } while (!matches(message))
        message
    } ?: throw IOException("No RearVue AMV reply for $step")

    private fun identityField(value: String) = byteArrayOf(value.length.toByte()) + value.encodeToByteArray()
    private fun String.hex() = chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
