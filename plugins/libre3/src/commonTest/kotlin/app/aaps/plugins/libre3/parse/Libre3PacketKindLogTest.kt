package app.aaps.plugins.libre3.parse

import app.aaps.plugins.libre3.crypto.Libre3PacketKind
import app.aaps.plugins.libre3.gatt.Libre3BluetoothUuids
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Listening to the sensor so that a command never has to guess its descriptor.
 *
 * The one case these tests exist for is the last one: two descriptors on a channel must not look
 * like an answer, because that is exactly the case where writing would be a guess again.
 */
class Libre3PacketKindLogTest {

    private val control = Libre3BluetoothUuids.PATCH_CONTROL
    private val history = Libre3BluetoothUuids.HISTORIC_DATA

    @Test
    fun aChannelReportsItsDescriptorOnceAndThenOnlyCounts() {
        val log = Libre3PacketKindLog()

        assertTrue(log.record(control, Libre3PacketKind.KIND_0))
        assertFalse(log.record(control, Libre3PacketKind.KIND_0))
        assertFalse(log.record(control, Libre3PacketKind.KIND_0))

        assertEquals(mapOf(Libre3PacketKind.KIND_0 to 3), log.kindsOf(control))
        assertEquals(Libre3PacketKind.KIND_0, log.settledKindOf(control))
    }

    @Test
    fun aChannelThatHasUsedTwoDescriptorsHasNoSettledAnswer() {
        // The whole point of listening is to replace a guess with a fact. A channel that answers
        // with two descriptors has not given one, and must not be read as if it had.
        val log = Libre3PacketKindLog()

        log.record(control, Libre3PacketKind.KIND_0)
        log.record(control, Libre3PacketKind.KIND_3)

        assertNull(log.settledKindOf(control))
        assertEquals(2, log.kindsOf(control).size)
    }

    @Test
    fun channelsAreKeptApart() {
        val log = Libre3PacketKindLog()

        log.record(control, Libre3PacketKind.KIND_0)
        log.record(history, Libre3PacketKind.PATCH_DATA)

        assertEquals(Libre3PacketKind.KIND_0, log.settledKindOf(control))
        assertEquals(Libre3PacketKind.PATCH_DATA, log.settledKindOf(history))
    }

    @Test
    fun aChannelThatSpeaksWithNoMatchingDescriptorIsReportedOnceAndCounted() {
        // This is a finding, not a failure: it would mean the three bytes are not among the eight
        // this driver knows, and no amount of listening on this channel would settle a command.
        val log = Libre3PacketKindLog()

        assertTrue(log.record(control, null))
        assertFalse(log.record(control, null))

        assertEquals(2, log.unreadableOn(control))
        assertNull(log.settledKindOf(control))
        assertTrue(log.kindsOf(control).isEmpty())
    }

    @Test
    fun theChannelIsFoundWhateverTheCaseOfItsText() {
        val log = Libre3PacketKindLog()

        log.record(control.lowercase(), Libre3PacketKind.KIND_0)

        assertEquals(Libre3PacketKind.KIND_0, log.settledKindOf(control.uppercase()))
    }

    @Test
    fun theSummaryNamesChannelsAndIsPlainWhenNothingWasHeard() {
        val log = Libre3PacketKindLog()
        assertTrue(log.isEmpty())
        assertEquals("nothing heard yet", log.summary())

        log.record(control, Libre3PacketKind.KIND_0)
        log.record(control, null)

        assertFalse(log.isEmpty())
        val text = log.summary()
        assertTrue("control" in text, text)
        assertTrue("KIND_0 x1" in text, text)
        assertTrue("no descriptor matched x1" in text, text)
    }

    @Test
    fun everyKnownChannelHasAReadableName() {
        val channels = Libre3BluetoothUuids.DATA_PLANE_CHANNELS + Libre3BluetoothUuids.HANDSHAKE_CHANNELS

        channels.forEach { channel ->
            val name = Libre3ChannelNames.of(channel)
            assertTrue(name != channel, "no name for $channel")
        }
        // Anything else is given back as it came, so a log line is never empty.
        assertEquals("not-a-channel", Libre3ChannelNames.of("not-a-channel"))
    }
}
