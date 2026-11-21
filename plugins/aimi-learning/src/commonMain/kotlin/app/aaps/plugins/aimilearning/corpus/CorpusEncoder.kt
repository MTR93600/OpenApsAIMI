// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.corpus

/**
 * Writes the corpus buffer of the training, byte for byte like `encode` in
 * `rust/aimi-ml/aimi-ml-train/src/corpus.rs` (SPEC_NOTES.md point 18). Pure, no I/O.
 *
 * Rows are written sorted by (timestamp, row id). The corpus hash of the training journal is the
 * SHA-256 of these bytes, so the same rows must always give the same buffer.
 *
 * Values are not checked here: a NaN or an out-of-domain feature is written as it is. The
 * training excludes and counts such rows itself (spec 2 step 4).
 */
object CorpusEncoder {

    /**
     * @param hostId ASCII 0x21 to 0x7E, 1 to 16 characters (`AIMI`, `OPENAPS_SMB`).
     * @param rowsInTable rows of the table before the shell's own filter (journal, step 1).
     * @throws IllegalArgumentException on a bad host id, a negative [rowsInTable], a row whose
     *   feature count is not the one of [schema], or a field that does not fit its byte width.
     *   These are bugs of the caller, never data problems.
     */
    fun encode(schema: CorpusSchema, headMode: CorpusHeadMode, hostId: String, rowsInTable: Int, rows: List<CorpusRow>): ByteArray {
        require(hostId.isNotEmpty() && hostId.length <= CorpusFormat.HOST_ID_LENGTH && hostId.all { it.code in 0x21..0x7E }) { "bad host id" }
        require(rowsInTable >= 0) { "negative rowsInTable" }
        val n = schema.featureCount
        val rowLength = CorpusFormat.rowLength(n)
        for (row in rows) {
            require(row.features.size == n) { "feature count is not the one of the schema" }
            require(row.baselineFormulaVersion in 0..0xFFFF) { "baselineFormulaVersion does not fit in u16" }
        }
        val sorted = rows.sortedWith(compareBy<CorpusRow>({ it.timestampMs }, { it.rowId }))
        val out = ByteWriter(CorpusFormat.HEADER_LENGTH + sorted.size * rowLength)

        out.bytes(CorpusFormat.magic())
        out.u16(CorpusFormat.FORMAT_VERSION)
        out.u16(CorpusFormat.HEADER_LENGTH)
        out.u16(CorpusFormat.FEATURE_SCHEMA_VERSION)
        out.u8(schema.code)
        out.u8(headMode.code)
        out.u16(n)
        out.u16(rowLength)
        out.i32(sorted.size)
        val host = hostId.encodeToByteArray()
        out.bytes(host)
        out.zeros(CorpusFormat.HOST_ID_LENGTH - host.size)
        out.i32(rowsInTable)
        out.zeros(CorpusFormat.HEADER_LENGTH - out.size)

        for (row in sorted) {
            out.i64(row.timestampMs)
            out.i64(row.rowId)
            for (v in row.features) out.f32(v.toFloat())
            out.f32(row.label.toFloat())
            out.f32(row.baseline.toFloat())
            out.i32(row.presence)
            out.i32(row.regimeId)
            out.i32(row.markers)
            out.u16(row.baselineFormulaVersion)
            out.u8(row.provenance.code)
            out.u8(0)
        }
        return out.toByteArray()
    }

    /** Little-endian writer into a buffer of known size. */
    private class ByteWriter(capacity: Int) {

        private val buffer = ByteArray(capacity)
        var size = 0
            private set

        fun u8(v: Int) {
            buffer[size++] = v.toByte()
        }

        fun u16(v: Int) {
            u8(v and 0xFF)
            u8((v ushr 8) and 0xFF)
        }

        fun i32(v: Int) {
            for (shift in 0 until 32 step 8) u8((v ushr shift) and 0xFF)
        }

        fun i64(v: Long) {
            for (shift in 0 until 64 step 8) u8(((v ushr shift) and 0xFFL).toInt())
        }

        /** The exact bits of [v], so a NaN keeps its payload like Rust `to_le_bytes`. */
        fun f32(v: Float) = i32(v.toRawBits())

        fun bytes(b: ByteArray) {
            b.copyInto(buffer, size)
            size += b.size
        }

        fun zeros(count: Int) {
            size += count
        }

        fun toByteArray(): ByteArray {
            check(size == buffer.size) { "corpus length does not match the row count" }
            return buffer
        }
    }
}
