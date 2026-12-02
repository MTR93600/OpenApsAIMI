package app.aaps.pump.omnipod.o5ctl.pod.command.aid

/**
 * Sends one AID setup command and gives back the answer without its prefix. Throws on any failure.
 * `dashctl` `Session.sendAidSetupCommand` is the real one: a reference to it fits this interface.
 */
fun interface O5AidSetupChannel {

    fun sendAidSetupCommand(payload: ByteArray, expectedResponsePrefix: String): ByteArray
}

/**
 * The Omnipod 5 "AID setup" batch: 8 commands the pod needs right after pairing, before SetUniqueId.
 * AAPS runs O5 as a manual pod and never turns on the automated mode of the pod firmware, but that
 * firmware still expects this data. Every value is a fixed one the pod does not use for dosing, except
 * the UTC time. Any failure is thrown on and nothing after it is sent, so the activation stops.
 *
 * Ported from milos/o5 `pump/omnipod/omnipod5/.../pod/command/aid/O5AidSetupCommands.kt` (itself from
 * OmnipodKit `O5AidCommands.swift`, checked there against a recorded O5 pairing), same bytes, same
 * order. Changes required by KMP, no change of the bytes:
 * - the session is the small [O5AidSetupChannel] interface, so a test can record the commands;
 * - the clock is a parameter ([nowMs], milos/o5 reads `System.currentTimeMillis()`);
 * - `ByteBuffer` and `toByteArray(US_ASCII)` are written by hand; all the texts are ASCII.
 *
 * The 9th AID command of OmnipodKit (a pod status query) is not sent, as in OmnipodKit itself
 * (`skipO5AID9 = true`) and milos/o5.
 */
object O5AidSetupCommands {

    fun send(channel: O5AidSetupChannel, nowMs: Long) {
        channel.sendAidSetupCommand(utcCommand(nowMs), "ES255.2=")
        channel.sendAidSetupCommand(tdiCommand(), "3.2=")
        channel.sendAidSetupCommand(targetBgProfileCommand(), "3.1=")
        channel.sendAidSetupCommand(diaCommand(), "3.9=")
        channel.sendAidSetupCommand(egvCommand(), "3.7=")
        repeat(INSULIN_HISTORY_BATCH_COUNT) {
            channel.sendAidSetupCommand(insulinHistoryCommand(), "ES2.1=")
        }
    }

    /** Feature 255.2, extended SET: the only real value, the time of the phone in UTC seconds. */
    private fun utcCommand(nowMs: Long): ByteArray = ascii("SE255.2=${nowMs / 1000}")

    /**
     * Feature 3.2 (therapy delivery info), SET and GET: 5 fixed bytes, version 0x00, therapy type
     * 0x03, delivery mode 0x00, bolus speed 0x0E, reserved 0x00.
     */
    private fun tdiCommand(): ByteArray =
        ascii("S3.2=") + byteArrayOf(0x00, 0x03, 0x00, 0x0E, 0x00) + ascii(",G3.2")

    /**
     * Feature 3.1 (target BG profile), SET and GET: a 16-bit length, then 48 half-hour slots of a
     * 32-bit big-endian mg/dL value, all [DEFAULT_TARGET_MGDL].
     */
    private fun targetBgProfileCommand(): ByteArray {
        val body = ByteArray(2 + TARGET_SLOT_COUNT * 4)
        putShort(body, 0, TARGET_SLOT_COUNT * 4)
        repeat(TARGET_SLOT_COUNT) { putInt(body, 2 + it * 4, DEFAULT_TARGET_MGDL) }
        return ascii("S3.1=") + body + ascii(",G3.1")
    }

    /** Feature 3.9 (DIA), SET and GET: a fixed ASCII value. AAPS's own DIA is what doses. */
    private fun diaCommand(): ByteArray = ascii("S3.9=$DEFAULT_DIA_VALUE,G3.9")

    /** Feature 3.7 (CGM config), SET and GET: a fixed ASCII value, copied as OmnipodKit sends it. */
    private fun egvCommand(): ByteArray = ascii("S3.7=$DEFAULT_EGV_CONFIG,G3.7")

    /** Feature 2.1 (insulin history), extended SET: a 16-bit length, then 24 records of 7 zero bytes. */
    private fun insulinHistoryCommand(): ByteArray {
        val body = ByteArray(INSULIN_HISTORY_RECORD_COUNT * INSULIN_HISTORY_RECORD_SIZE)
        val header = ByteArray(2).also { putShort(it, 0, body.size) }
        return ascii("SE2.1=") + header + body
    }

    /** All the texts here are ASCII, so UTF-8 gives the bytes of US-ASCII. */
    private fun ascii(text: String): ByteArray = text.encodeToByteArray()

    private fun putShort(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value shr 8).toByte()
        target[offset + 1] = value.toByte()
    }

    private fun putInt(target: ByteArray, offset: Int, value: Int) {
        for (i in 0 until 4) target[offset + i] = (value shr (24 - 8 * i)).toByte()
    }

    private const val TARGET_SLOT_COUNT = 48
    private const val DEFAULT_TARGET_MGDL = 110
    private const val DEFAULT_DIA_VALUE = 8
    private const val DEFAULT_EGV_CONFIG = 3670015
    private const val INSULIN_HISTORY_RECORD_COUNT = 24
    private const val INSULIN_HISTORY_RECORD_SIZE = 7
    private const val INSULIN_HISTORY_BATCH_COUNT = 3
}
