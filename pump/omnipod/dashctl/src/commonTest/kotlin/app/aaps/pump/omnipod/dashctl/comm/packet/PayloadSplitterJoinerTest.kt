package app.aaps.pump.omnipod.dashctl.comm.packet

import app.aaps.pump.omnipod.dashctl.comm.message.CrcMismatchException
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Port of the milos/o5 `PayloadSplitterJoinerTest`: payloads go through [PayloadSplitter], then
 * [BlePacket.toByteArray], then [PayloadJoiner], for [BlePacketLayout.DASH] and
 * [BlePacketLayout.OMNIPOD_5].
 *
 * The O5 sweep checks the unsigned size bytes: a last-packet rest over 127 was negative as a signed
 * Kotlin Byte. Dash never reaches it (20-byte packets), O5 does for normal message sizes.
 *
 * The Dash tests at the end show that the default (no layout given) gives the same bytes as before.
 */
class PayloadSplitterJoinerTest {

    private fun payloadOf(size: Int, seed: Int): ByteArray = Random(seed).nextBytes(size)

    private fun roundTrip(payload: ByteArray, layout: BlePacketLayout): ByteArray {
        val packets = PayloadSplitter(payload, layout).splitInPackets()
        val encoded = packets.map { it.toByteArray(layout) }

        val joiner = PayloadJoiner(encoded.first(), layout)
        for (packetBytes in encoded.drop(1)) {
            joiner.accumulate(packetBytes)
        }
        return joiner.finalize()
    }

    @Test
    fun dashRoundTripHoldsForEverySupportedPayloadSize() {
        for (size in 1..283) {
            val payload = payloadOf(size, seed = size)
            assertContentEquals(payload, roundTrip(payload, BlePacketLayout.DASH), "size $size")
        }
    }

    @Test
    fun o5RoundTripHoldsForEveryPayloadSizeFrom1To2000Bytes() {
        for (size in 1..2000) {
            val payload = payloadOf(size, seed = size)
            assertContentEquals(payload, roundTrip(payload, BlePacketLayout.OMNIPOD_5), "size $size")
        }
    }

    @Test
    fun o5SplitGivesTheSamePacketCountsAsOmnipodKit() {
        val expected = mapOf(
            0 to 1, 100 to 1, 300 to 2, 242 to 2, 243 to 2, 500 to 3, 641 to 3, 642 to 3, 893 to 4, 953 to 4,
            18 to 1, 15 to 1, 11 to 1, 17 to 1, 204 to 1, 176 to 1, 20 to 1
        )

        for ((size, packetCount) in expected) {
            val packets = PayloadSplitter(payloadOf(size, seed = size), BlePacketLayout.OMNIPOD_5).splitInPackets()
            assertEquals(packetCount, packets.size, "size $size")
        }
    }

    @Test
    fun o5953BytePayloadHasThreeFullFragmentsAsOmnipodKit() {
        val packets = PayloadSplitter(payloadOf(953, seed = 2), BlePacketLayout.OMNIPOD_5).splitInPackets()

        assertEquals(4, packets.size)
        assertEquals(3, packets.filterIsInstance<FirstBlePacket>().single().fullFragments)
    }

    @Test
    fun o5LastPacketRestOver127RoundTrips() {
        val size = 242 + 2 * 243 + 200
        val payload = payloadOf(size, seed = 4242)

        val packets = PayloadSplitter(payload, BlePacketLayout.OMNIPOD_5).splitInPackets()
        val lastPacket = packets.filterIsInstance<LastBlePacket>().single()
        assertEquals(200, lastPacket.size.toUnsignedInt())

        assertContentEquals(payload, roundTrip(payload, BlePacketLayout.OMNIPOD_5))
    }

    @Test
    fun lastOptionalPlusOnePacketRoundTripsASizeByteOver127() {
        val layout = BlePacketLayout.OMNIPOD_5
        val payload = payloadOf(200, seed = 55)
        val packet = LastOptionalPlusOneBlePacket(index = 5, payload = payload, size = 200.toByte())

        val parsed = LastOptionalPlusOneBlePacket.parse(packet.toByteArray(layout), layout)

        assertEquals(200, parsed.size.toUnsignedInt())
        assertContentEquals(payload, parsed.payload)
    }

    @Test
    fun o5PacketsAreWrittenAtTheirExactLengthNotPaddedTo244() {
        val payload = payloadOf(44, seed = 7)

        val encoded = PayloadSplitter(payload, BlePacketLayout.OMNIPOD_5).splitInPackets().single().toByteArray(BlePacketLayout.OMNIPOD_5)

        assertEquals(51, encoded.size)
    }

    @Test
    fun o5MultiPacketMessagesPadNoPacketIncludingTheLast() {
        val payload = payloadOf(642, seed = 8)

        val encoded = PayloadSplitter(payload, BlePacketLayout.OMNIPOD_5).splitInPackets().map { it.toByteArray(BlePacketLayout.OMNIPOD_5) }

        assertTrue(encoded.last().size < BlePacketLayout.OMNIPOD_5.maxPayloadSize)
        val headerBytes = encoded.size * 1 + 1 + 4 + 1
        assertEquals(payload.size + headerBytes, encoded.sumOf { it.size })
        assertContentEquals(payload, roundTrip(payload, BlePacketLayout.OMNIPOD_5))
    }

    @Test
    fun byteToUnsignedIntReadsTheFull0To255Range() {
        assertEquals(0, 0.toByte().toUnsignedInt())
        assertEquals(127, 127.toByte().toUnsignedInt())
        assertEquals(128, 128.toByte().toUnsignedInt())
        assertEquals(200, 200.toByte().toUnsignedInt())
        assertEquals(255, 255.toByte().toUnsignedInt())
    }

    @Test
    fun aCorruptedO5PayloadIsStillFoundByTheCrcAfterJoining() {
        val payload = payloadOf(500, seed = 99)
        val encoded = PayloadSplitter(payload, BlePacketLayout.OMNIPOD_5).splitInPackets()
            .map { it.toByteArray(BlePacketLayout.OMNIPOD_5) }.toMutableList()
        val corruptIndex = 6
        encoded[encoded.lastIndex][corruptIndex] = (encoded.last()[corruptIndex] + 1).toByte()

        val joiner = PayloadJoiner(encoded.first(), BlePacketLayout.OMNIPOD_5)
        for (packetBytes in encoded.drop(1)) {
            joiner.accumulate(packetBytes)
        }

        assertFailsWith<CrcMismatchException> { joiner.finalize() }
    }

    // ---------------------------------------------------------------- Dash bytes unchanged

    @Test
    fun dashPacketsKeepTheirFullLengthPadding() {
        val encoded = PayloadSplitter(payloadOf(5, seed = 9), BlePacketLayout.DASH)
            .splitInPackets().single().toByteArray(BlePacketLayout.DASH)

        assertEquals(BlePacketLayout.DASH.maxPayloadSize, encoded.size)
    }

    /**
     * With no layout given, the splitter, the packets and the joiner use the Dash layout: every
     * packet of every Dash message size is the same as with [BlePacketLayout.DASH] given, and 20
     * bytes long except a middle packet (19 + 1, also 20).
     */
    @Test
    fun theDefaultLayoutIsDashForEveryPacketOfEveryDashMessageSize() {
        for (size in 0..283) {
            val payload = payloadOf(size, seed = 1000 + size)
            val byDefault = PayloadSplitter(payload).splitInPackets().map { it.toByteArray() }
            val byDash = PayloadSplitter(payload, BlePacketLayout.DASH).splitInPackets().map { it.toByteArray(BlePacketLayout.DASH) }

            assertEquals(byDash.size, byDefault.size, "size $size")
            byDash.indices.forEach { assertContentEquals(byDash[it], byDefault[it], "size $size packet $it") }
            assertTrue(byDefault.all { it.size == 20 }, "size $size")

            val joiner = PayloadJoiner(byDefault.first())
            byDefault.drop(1).forEach { joiner.accumulate(it) }
            assertContentEquals(payload, joiner.finalize(), "size $size")
        }
    }
}
