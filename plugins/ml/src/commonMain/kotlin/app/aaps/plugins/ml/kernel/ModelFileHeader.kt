// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.kernel

import app.aaps.plugins.aimilearning.registry.HeadMode
import app.aaps.plugins.aimilearning.schema.AimiUamFeatureSchemaV1
import app.aaps.plugins.aimilearning.schema.SmbFeatureSchemaV1

/**
 * Reads the few fields of a `.aimi` file (spec 3, rust `aimi-ml-core/src/format.rs`) that the
 * registry stores. It is NOT a validator: it only finds the fields, and refuses a file where it
 * cannot find them. [NativeAimiMlKernel.readModelInfo] then asks the kernel to validate the whole
 * file, so no field read here is trusted before the kernel accepted the file.
 *
 * Little-endian. Header 48 bytes, then sections `kind u16, flags u16, len u32, payload` padded to
 * 4 bytes, up to the INTEGRITY section.
 */
internal object ModelFileHeader {

    /** The fields found in a file. Not a data class: it holds byte arrays. */
    class Fields(
        val formatVersion: Int,
        val teacherModelVersion: Long,
        val featureCount: Int,
        val datasetFingerprint: ByteArray,
        val trainingJournalId: ByteArray,
        val hostId: String,
        val headModeCode: Int,
        val blockMask: Int,
        val stepsMissingPermille: Int,
    )

    private val MAGIC = byteArrayOf(0x41, 0x49, 0x4D, 0x49, 0x1A, 0x4D, 0x44, 0x4C)
    private const val HEADER_LEN = 48
    private const val SECTION_HEADER_LEN = 8
    private const val MAX_FILE_LEN = 65_536
    private const val SECTION_FEATURE_SCHEMA = 0x0002
    private const val SECTION_TRAINING_META = 0x0006
    private const val SECTION_INTEGRITY = 0x00FF
    private const val TRAINING_META_LEN = 128
    private const val OFF_FORMAT_VERSION = 8
    private const val OFF_TOTAL_LEN = 12
    private const val OFF_TEACHER_MODEL_VERSION = 24
    private const val META_DATASET_FINGERPRINT = 0
    private const val META_TRAINING_JOURNAL_ID = 48
    private const val META_HOST_ID = 108
    private const val META_HOST_ID_LEN = 16
    private const val META_HEAD_MODE = 124
    private const val META_BLOCK_MASK = 125
    private const val META_STEPS_MISSING_PERMILLE = 126

    /** The fields of [bytes], or null when the file is too short, too long, or a section is missing. Never throws. */
    fun read(bytes: ByteArray): Fields? {
        if (bytes.size < HEADER_LEN || bytes.size > MAX_FILE_LEN) return null
        if (!bytes.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) return null
        if (u32(bytes, OFF_TOTAL_LEN) != bytes.size.toLong()) return null
        var featureCount: Int? = null
        var meta: Int? = null
        var offset = HEADER_LEN
        while (offset + SECTION_HEADER_LEN <= bytes.size) {
            val kind = u16(bytes, offset)
            val len = u32(bytes, offset + 4)
            val payload = offset + SECTION_HEADER_LEN
            if (len > bytes.size - payload) return null
            when (kind) {
                SECTION_FEATURE_SCHEMA -> if (featureCount == null && len >= 2) featureCount = u16(bytes, payload)
                SECTION_TRAINING_META -> if (meta == null && len == TRAINING_META_LEN.toLong()) meta = payload
                SECTION_INTEGRITY -> break
            }
            offset = payload + ((len.toInt() + 3) and 3.inv())
        }
        val count = featureCount ?: return null
        val m = meta ?: return null
        return Fields(
            formatVersion = u16(bytes, OFF_FORMAT_VERSION),
            teacherModelVersion = u64(bytes, OFF_TEACHER_MODEL_VERSION),
            featureCount = count,
            datasetFingerprint = bytes.copyOfRange(m + META_DATASET_FINGERPRINT, m + META_DATASET_FINGERPRINT + 32),
            trainingJournalId = bytes.copyOfRange(m + META_TRAINING_JOURNAL_ID, m + META_TRAINING_JOURNAL_ID + 16),
            hostId = asciiUntilZero(bytes, m + META_HOST_ID, META_HOST_ID_LEN),
            headModeCode = bytes[m + META_HEAD_MODE].toInt() and 0xFF,
            blockMask = bytes[m + META_BLOCK_MASK].toInt() and 0xFF,
            stepsMissingPermille = u16(bytes, m + META_STEPS_MISSING_PERMILLE),
        )
    }

    /** The schema id of a feature count, or null when no known schema has it. */
    fun schemaIdOf(featureCount: Int): String? = when (featureCount) {
        AimiUamFeatureSchemaV1.FEATURE_COUNT -> AimiUamFeatureSchemaV1.SCHEMA_ID
        SmbFeatureSchemaV1.FEATURE_COUNT -> SmbFeatureSchemaV1.SCHEMA_ID
        else -> null
    }

    /** The head mode of a TRAINING_META code, or null. */
    fun headModeOf(code: Int): HeadMode? = HeadMode.entries.firstOrNull { it.code == code }

    private fun u16(b: ByteArray, o: Int): Int = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

    private fun u32(b: ByteArray, o: Int): Long = u16(b, o).toLong() or (u16(b, o + 2).toLong() shl 16)

    private fun u64(b: ByteArray, o: Int): Long = u32(b, o) or (u32(b, o + 4) shl 32)

    private fun asciiUntilZero(b: ByteArray, o: Int, len: Int): String {
        val out = StringBuilder()
        for (i in o until o + len) {
            val c = b[i].toInt() and 0xFF
            if (c == 0) break
            out.append(c.toChar())
        }
        return out.toString()
    }
}
