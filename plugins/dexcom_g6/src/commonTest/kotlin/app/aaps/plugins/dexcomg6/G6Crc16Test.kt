package app.aaps.plugins.dexcomg6

import app.aaps.plugins.dexcomg6.parse.G6Crc16
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class G6Crc16Test {

    @Test
    fun publishedPacketsHaveALittleEndianCrc() {
        for (hex in PACKETS) {
            assertTrue(G6Crc16.check(hex.g6Hex()), hex)
        }
    }

    @Test
    fun aFlippedTrailerFails() {
        val packet = "3100680a00008a715700cc0006ffc42a".g6Hex().toMutableArray()
        packet[packet.size - 1] = (packet[packet.size - 1].toInt() xor 0xff).toByte()
        assertFalse(G6Crc16.check(packet))
    }

    @Test
    fun aShortPacketFails() {
        assertFalse(G6Crc16.check(byteArrayOf(0x24, 0)))
    }

    @Test
    fun appendStoresTheLowByteFirstAndChecks() {
        val framed = G6Crc16.append(byteArrayOf(0x24))
        assertEquals(3, framed.size)
        assertEquals(0x24, framed[0].toInt() and 0xff)
        assertTrue(G6Crc16.check(framed))
        assertEquals(G6Crc16.value(byteArrayOf(0x24)) and 0xff, framed[1].toInt() and 0xff)
    }

    private fun ByteArray.toMutableArray(): ByteArray = copyOf()

    companion object {
        val PACKETS = listOf(
            "3100680a00008a715700cc0006ffc42a",
            "31006f0a0000be7957007a0006e4818d",
            "3100700a0000f17a5700584006e3cee9",
            "3100aa00000095a078008b00060a8b34",
            "3100000000008eb14d00820006f6a038",
            "23003c012f01cd021f247bae",
            "2500e8f87100ffffffff010000000a70",
            "2500470272007cff710001000000fa1d",
            "2700014bf871004bf87100e9f8710095d9",
            "29000128027200ffffffff47027200ba85",
            "4b0001000011df2900005100037000f00009b6",
            "50050200b7ff5200660453000000000000007138",
            "51000100b7ff52006604530032000000e6cb9805",
        )
    }
}
