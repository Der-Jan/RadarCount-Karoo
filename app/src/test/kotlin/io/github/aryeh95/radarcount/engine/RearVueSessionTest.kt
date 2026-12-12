package io.github.aryeh95.radarcount.engine

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RearVueSessionTest {
    @Test
    fun opensSessionWithoutEnumerationPageRepliesWhenIdentityArrivesFirst() = runBlocking {
        val replies = Channel<ByteArray>(Channel.UNLIMITED)
        val requests = mutableListOf<ByteArray>()
        fun reply(vararg bytes: Int) = replies.trySend(ByteArray(bytes.size) { bytes[it].toByte() })
        fun amv(type: Int, opcode: Int, prefix: Int) =
            reply(0, type, 0, 0, 0, 0, 0, 0x41, 0x4d, 0x56, opcode, 0, 0, prefix)

        RearVueSession.enable(
            send = { message ->
                requests += message
                when (requests.lastIndex) {
                    0 -> amv(6, 0, 0)
                    1 -> amv(1, 4, 0x65)
                    7 -> { replies.trySend(ByteArray(24).apply { this[0] = 0xc0.toByte() }) }
                    8 -> amv(1, 0x16, 0x67)
                }
            },
            receive = { replies.receive() }
        )

        val enumeration = requests.subList(2, 7).map { it.map { byte -> byte.toInt() and 0xff } }
        assertEquals((0..4).map { listOf(0x65, it) }, enumeration)
        assertEquals(listOf(0x67, 0xc0, 0xc0, 0xc0, 0xc0, 0xc1), requests.drop(9).map { it[0].toInt() and 0xff })
    }
}
