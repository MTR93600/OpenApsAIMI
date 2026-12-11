package app.aaps.pump.medtrum.rustcore

import kotlin.test.Test

/**
 * Locks the bytes of the Medtrum protocol in files that the Rust crate
 * `rust/aimi-ml/medtrum-core` reads too. The Rust code is a port of this layer, and these files
 * are the proof that both give the same bytes. One file per slice of the port:
 * - P1 ([MedtrumCoreVectors]): the checksum, the key, the cutting and joining of packets;
 * - P2 ([MedtrumCoreVectorsP2]): the commands and their answers;
 * - P3 ([MedtrumCoreVectorsP3]): the pump status;
 * - P4 ([MedtrumCoreVectorsP4]): the history records;
 * - P5 ([MedtrumCoreVectorsP5]): the pump state, the handover and the command counter.
 *
 * Each test builds every line again from the real Kotlin code and compares it with the file. A
 * difference means that the Kotlin code changed its bytes: these bytes go to an insulin pump, so
 * find out why before anything else. For a wanted change, write the file again and change the
 * Rust crate in the same commit.
 *
 * To write the files again, run this test on the JVM with the environment variable
 * `MEDTRUM_VECTORS_WRITE=1`. Such a run always fails, so that it can never be taken for a green
 * run. Then run it again without the variable, and run the Rust tests.
 */
class MedtrumCoreVectorsTest {

    @Test
    fun theVectorFileIsWhatTheKotlinCodeGives() {
        compareWithVectorFile(MedtrumCoreVectors.FILE_PATH, MedtrumCoreVectors.fileLines(), P1_COUNTS, MedtrumCoreVectors::kindOf)
    }

    @Test
    fun theCommandVectorFileIsWhatTheKotlinCodeGives() {
        compareWithVectorFile(MedtrumCoreVectorsP2.FILE_PATH, MedtrumCoreVectorsP2.fileLines(), P2_COUNTS, MedtrumCoreVectorsP2::kindOf)
    }

    @Test
    fun theStatusVectorFileIsWhatTheKotlinCodeGives() {
        compareWithVectorFile(MedtrumCoreVectorsP3.FILE_PATH, MedtrumCoreVectorsP3.fileLines(), P3_COUNTS, MedtrumCoreVectorsP3::kindOf)
    }

    @Test
    fun theRecordVectorFileIsWhatTheKotlinCodeGives() {
        compareWithVectorFile(MedtrumCoreVectorsP4.FILE_PATH, MedtrumCoreVectorsP4.fileLines(), P4_COUNTS, MedtrumCoreVectorsP4::kindOf)
    }

    @Test
    fun theStateVectorFileIsWhatTheKotlinCodeGives() {
        compareWithVectorFile(MedtrumCoreVectorsP5.FILE_PATH, MedtrumCoreVectorsP5.fileLines(), P5_COUNTS, MedtrumCoreVectorsP5::kindOf)
    }

    private companion object {

        /** The same numbers are in `rust/aimi-ml/medtrum-core/tests/vectors.rs`. */
        val P1_COUNTS = mapOf(
            "crc8" to 515,
            "keygen" to 433,
            "decrypt" to 433,
            "write" to 190,
            "read good" to 56,
            "read signed_size" to 5,
            "read bad_crc" to 36,
            "read wrong_order" to 17,
            "read truncated" to 26,
            "read extra" to 9,
            "read index_wrap" to 4,
            "read header_differs" to 15,
            "read short_then_right" to 12,
            "read long_packet" to 7,
        )

        /** The same numbers are in `rust/aimi-ml/medtrum-core/tests/vectors_p2.rs`. */
        val P2_COUNTS = mapOf(
            "num round" to 492,
            "num toint" to 492,
            "num steps" to 1151,
            "num cut" to 1151,
            "num units" to 4538,
            "num volt" to 272,
            "le long" to 135,
            "le int" to 75,
            "le float" to 50,
            "time to_millis" to 68,
            "time from_millis" to 61,
            "list pump_state" to 256,
            "list basal_type" to 256,
            "list end_reason" to 256,
            "list bolus_type" to 256,
            "list alarm_setting" to 8,
            "enc synchronize" to 1,
            "enc subscribe" to 1,
            "enc get_device_type" to 1,
            "enc get_time" to 1,
            "enc prime" to 1,
            "enc cancel_temp_basal" to 1,
            "enc cancel_bolus" to 1,
            "enc stop_patch" to 1,
            "enc resume_pump" to 1,
            "enc authorize" to 30,
            "enc set_time" to 61,
            "enc set_time_zone" to 128,
            "enc set_bolus" to 1151,
            "enc set_temp_basal" to 1194,
            "enc profile" to 96,
            "enc set_basal_profile" to 96,
            "enc activate" to 259,
            "enc set_patch" to 99,
            "enc clear_alarm" to 24,
            "enc get_record" to 52,
            "dec authorize" to 81,
            "dec get_device_type" to 81,
            "dec get_time" to 80,
            "dec set_basal_profile" to 141,
            "dec set_temp_basal" to 141,
            "dec cancel_temp_basal" to 141,
            "dec activate" to 149,
            "dec stop_patch" to 80,
            "dec subscribe" to 67,
            "dec set_time" to 67,
            "dec set_time_zone" to 67,
            "dec prime" to 67,
            "dec set_bolus" to 67,
            "dec cancel_bolus" to 67,
            "dec set_patch" to 67,
            "dec clear_alarm" to 67,
            "dec resume_pump" to 67,
        )

        /** The same numbers are in `rust/aimi-ml/medtrum-core/tests/vectors_p3.rs`. */
        val P3_COUNTS = mapOf(
            "status single" to 48,
            "status all" to 7,
            "status mixed" to 200,
            "status extra" to 13,
            "status short" to 52,
            "status limit" to 23,
            "status patch_id" to 30,
            "status order" to 6,
            "status bad_basal_type" to 12,
            "status alarm" to 18,
            "status bolus_type" to 256,
            "status random" to 80,
            "notif state_only" to 31,
            "notif bad_state" to 237,
            "notif mixed" to 126,
            "notif short" to 21,
            "notif single" to 1,
            "notif bad_basal_type" to 2,
            "notif limit" to 1,
            "notif patch_id" to 1,
            "notif fixed" to 24,
            "notif random" to 80,
            "sync mixed" to 51,
            "sync all" to 1,
            "sync base" to 19,
            "sync ext_bolus" to 82,
            "sync short" to 30,
            "sync bad_state" to 6,
            "sync limit" to 3,
            "sync patch_id" to 3,
            "sync bad_basal_type" to 4,
            "sync fixed" to 8,
            "sync random" to 60,
        )

        /** The same numbers are in `rust/aimi-ml/medtrum-core/tests/vectors_p4.rs`. */
        val P4_COUNTS = mapOf(
            "record bolus" to 79,
            "record bad_bolus_type" to 13,
            "record basal" to 119,
            "record bad_basal_type" to 5,
            "record tdd" to 257,
            "record not_read" to 26,
            "record bad_header" to 31,
            "record truncated" to 108,
            "record short" to 54,
            "record base" to 11,
            "record fixed" to 11,
            "record random" to 80,
        )

        /** The same numbers are in `rust/aimi-ml/medtrum-core/tests/vectors_p5.rs`. */
        val P5_COUNTS = mapOf(
            "step new" to 260,
            "step export" to 213,
            "step cmd_authorize" to 47,
            "step cmd_get_record" to 41,
            "step serial" to 92,
            "step token" to 91,
            "step dump" to 147,
            "step pump_state" to 72,
            "step notif" to 1562,
            "step sync" to 370,
            "step import" to 192,
            "step authorize" to 130,
            "step get_time" to 199,
            "step set_time_zone" to 50,
            "step activate" to 189,
            "step stop_patch" to 84,
            "step reset_patch" to 47,
            "step set_temp_basal" to 301,
            "step cancel_temp_basal" to 147,
            "step set_basal_profile" to 142,
            "step record" to 568,
            "step basal_duration" to 41,
            "step alarm_add" to 53,
            "step alarm_remove" to 40,
            "step alarm_clear" to 41,
            "rate day" to 820,
            "rate bad" to 416,
            "rate random" to 400,
            "link new" to 3,
            "link send" to 903,
            "limit handover" to 21,
        )
    }
}
