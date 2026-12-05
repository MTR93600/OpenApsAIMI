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
        requireHeader(hostId, rowsInTable)
        val rowLength = checkedRowLength(schema, rows)
        val sorted = rows.sortedWith(rowOrder)
        val out = ByteWriter(CorpusFormat.HEADER_LENGTH + sorted.size * rowLength)
        writeHeader(out, schema, headMode, hostId, rowsInTable, rowLength, sorted.size)
        for (row in sorted) writeRow(out, row)
        return out.toByteArray()
    }

    /**
     * The bytes of [rows] without the header, sorted by (timestamp, row id), for a corpus built in
     * parts (see [assemble]). The same bytes as the rows part of [encode].
     *
     * @throws IllegalArgumentException like [encode], for a row that does not fit [schema].
     */
    fun encodeRows(schema: CorpusSchema, rows: List<CorpusRow>): ByteArray {
        val rowLength = checkedRowLength(schema, rows)
        val out = ByteWriter(rows.size * rowLength)
        for (row in rows.sortedWith(rowOrder)) writeRow(out, row)
        return out.toByteArray()
    }

    /**
     * The corpus buffer from parts made by [encodeRows], written one after the other in the order
     * given. The caller must give the parts in (timestamp, row id) order, with no row twice: then
     * the buffer is byte for byte the one [encode] gives for all the rows at once.
     *
     * @throws IllegalArgumentException like [encode], or when a part is not a whole number of rows.
     */
    fun assemble(schema: CorpusSchema, headMode: CorpusHeadMode, hostId: String, rowsInTable: Int, parts: List<ByteArray>): ByteArray {
        requireHeader(hostId, rowsInTable)
        val rowLength = CorpusFormat.rowLength(schema.featureCount)
        var total = 0L
        for (part in parts) {
            require(part.size % rowLength == 0) { "a part is not a whole number of rows" }
            total += part.size
        }
        require(CorpusFormat.HEADER_LENGTH + total <= Int.MAX_VALUE) { "corpus too large" }
        val rowCount = (total / rowLength).toInt()
        val out = ByteWriter(CorpusFormat.HEADER_LENGTH + total.toInt())
        writeHeader(out, schema, headMode, hostId, rowsInTable, rowLength, rowCount)
        for (part in parts) out.bytes(part)
        return out.toByteArray()
    }

    /** Sort order of the rows in the buffer. */
    private val rowOrder = compareBy<CorpusRow>({ it.timestampMs }, { it.rowId })

    private fun requireHeader(hostId: String, rowsInTable: Int) {
        require(hostId.isNotEmpty() && hostId.length <= CorpusFormat.HOST_ID_LENGTH && hostId.all { it.code in 0x21..0x7E }) { "bad host id" }
        require(rowsInTable >= 0) { "negative rowsInTable" }
    }

    /** The row length of [schema], after checking that every row fits it. */
    private fun checkedRowLength(schema: CorpusSchema, rows: List<CorpusRow>): Int {
        val n = schema.featureCount
        for (row in rows) {
            require(row.features.size == n) { "feature count is not the one of the schema" }
            require(row.baselineFormulaVersion in 0..0xFFFF) { "baselineFormulaVersion does not fit in u16" }
        }
        return CorpusFormat.rowLength(n)
    }

    private fun writeHeader(out: ByteWriter, schema: CorpusSchema, headMode: CorpusHeadMode, hostId: String, rowsInTable: Int, rowLength: Int, rowCount: Int) {
        out.bytes(CorpusFormat.magic())
        out.u16(CorpusFormat.FORMAT_VERSION)
        out.u16(CorpusFormat.HEADER_LENGTH)
        out.u16(CorpusFormat.FEATURE_SCHEMA_VERSION)
        out.u8(schema.code)
        out.u8(headMode.code)
        out.u16(schema.featureCount)
        out.u16(rowLength)
        out.i32(rowCount)
        val host = hostId.encodeToByteArray()
        out.bytes(host)
        out.zeros(CorpusFormat.HOST_ID_LENGTH - host.size)
        out.i32(rowsInTable)
        out.zeros(CorpusFormat.HEADER_LENGTH - out.size)
    }

    private fun writeRow(out: ByteWriter, row: CorpusRow) {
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
