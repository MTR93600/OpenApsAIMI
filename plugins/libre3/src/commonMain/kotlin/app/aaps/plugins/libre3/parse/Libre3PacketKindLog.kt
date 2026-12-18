package app.aaps.plugins.libre3.parse

import app.aaps.plugins.libre3.crypto.Libre3PacketKind

/**
 * What descriptor the sensor uses on each channel, learned by listening.
 *
 * Every data plane packet carries three descriptor bytes in the nonce that protects it. Reading
 * does not need to know them in advance: the driver tries all eight and the tag says which one was
 * right. Writing has no such luck. A command sealed with the wrong descriptor is simply ignored by
 * the sensor, which says nothing back, so a wrong guess cannot be told apart from a sensor that
 * does not answer.
 *
 * This is how the guess is avoided. The sensor also speaks on the channels a command would be
 * written to, and when it does, the tag tells us the descriptor for free. So the driver writes
 * nothing and only notes what it sees. Once a real sensor has been listened to, the descriptor to
 * use is a fact rather than one of eight candidates.
 *
 * Counts, not just names: a channel that answers with two different descriptors means the
 * descriptor depends on the message and not on the channel, and that is worth knowing before
 * anything is written.
 *
 * Nothing here changes a reading or reaches the loop. It is an observation and no more.
 */
class Libre3PacketKindLog {

    private val seen = mutableMapOf<String, MutableMap<Libre3PacketKind, Int>>()
    private val unreadable = mutableMapOf<String, Int>()

    /**
     * Notes one packet.
     *
     * @param channel the channel it arrived on
     * @param kind the descriptor whose tag matched, or null when no descriptor did
     * @return true the first time this channel and descriptor are seen together, which is when a
     *   caller should write a line in the log. After that the pair is only counted, so a sensor
     *   sending every minute does not fill the log with the same sentence. A channel that speaks
     *   but matches no descriptor also reports true once: that is a finding of its own, and it
     *   means the three bytes are not among the eight this driver knows.
     */
    fun record(channel: String, kind: Libre3PacketKind?): Boolean {
        val key = channel.uppercase()
        if (kind == null) {
            val before = unreadable[key]
            unreadable[key] = (before ?: 0) + 1
            return before == null
        }
        val kinds = seen.getOrPut(key) { mutableMapOf() }
        val before = kinds[kind]
        kinds[kind] = (before ?: 0) + 1
        return before == null
    }

    /** The descriptors seen on [channel] with their counts, newest knowledge included. */
    fun kindsOf(channel: String): Map<Libre3PacketKind, Int> =
        seen[channel.uppercase()]?.toMap() ?: emptyMap()

    /** How many packets on [channel] matched no descriptor at all. */
    fun unreadableOn(channel: String): Int = unreadable[channel.uppercase()] ?: 0

    /**
     * The one descriptor [channel] has used, or null when it has used none or more than one.
     *
     * Null for more than one on purpose: that case is exactly the one where picking a descriptor
     * to write with would be a guess again, so it must not look like an answer.
     */
    fun settledKindOf(channel: String): Libre3PacketKind? =
        kindsOf(channel).takeIf { it.size == 1 }?.keys?.first()

    /** True when nothing has been heard at all. */
    fun isEmpty(): Boolean = seen.isEmpty() && unreadable.isEmpty()

    /**
     * One line per channel, for the driver log and for a report. Channels are named, not spelled
     * out as a UUID, because the point of this text is to be read by a person.
     */
    fun summary(): String {
        if (isEmpty()) return "nothing heard yet"
        val channels = (seen.keys + unreadable.keys).sorted()
        return channels.joinToString("\n") { channel ->
            val kinds = kindsOf(channel).entries
                .sortedByDescending { it.value }
                .joinToString(", ") { "${it.key.name} x${it.value}" }
            val lost = unreadableOn(channel)
            val tail = if (lost > 0) (if (kinds.isEmpty()) "" else ", ") + "no descriptor matched x$lost" else ""
            "${Libre3ChannelNames.of(channel)}: ${kinds.ifEmpty { "" }}$tail"
        }
    }
}
