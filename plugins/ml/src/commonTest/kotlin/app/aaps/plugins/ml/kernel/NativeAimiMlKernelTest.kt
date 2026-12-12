// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.kernel

import app.aaps.plugins.aimilearning.registry.HeadMode
import app.aaps.plugins.aimilearning.registry.HostModelKind
import app.aaps.plugins.aimilearning.registry.Sha256
import app.aaps.plugins.aimilearning.schema.AimiUamFeatureSchemaV1
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The rules of the binding, with a fake native library: they run on every platform, also where
 * there is no Rust kernel. The real kernel is checked by the iOS simulator test and the Rust tests.
 */
class NativeAimiMlKernelTest {

    /** A fake `libaimi_kernel`: answers what the test sets, and records the calls. */
    private class FakeNative : AimiMlNative {

        var predictCode = 0
        var predictOut = 0.5f
        var lastHost: ByteArray? = null
        var lastFeatureCount = -1
        var errorText = ""
        var collectSizes = intArrayOf(0, 0)
        var collectCode = 0
        var collectQueryCode = 0
        var collectCalls = 0

        /** False: the copy call writes nothing to the arrays (like a native failure). */
        var copyWrites = true

        /** When set, the copy call writes these lengths in place of [collectSizes]; null: they are not touched. */
        var copyLengths: IntArray? = intArrayOf(-1, -1)
        var abi = KernelAbi.VERSION

        override fun abiVersion(): Int = abi
        override fun lastError(): String = errorText

        override fun predictValue(model: ByteArray, host: ByteArray, features: FloatArray, out: FloatArray): Int {
            lastHost = host
            lastFeatureCount = features.size
            out[0] = if (predictCode == 0) predictOut else Float.NaN
            return predictCode
        }

        override fun predictResidual(model: ByteArray, host: ByteArray, features: FloatArray, out: FloatArray): Int =
            predictValue(model, host, features, out)

        override fun trainStart(corpus: ByteArray, config: ByteArray, outRunId: ByteArray): Int {
            for (i in outRunId.indices) outRunId[i] = i.toByte()
            return 0
        }

        override fun trainStatus(runId: ByteArray, outStatus: ByteArray): Int {
            outStatus[0] = 2
            outStatus[1] = 12
            outStatus[2] = 1
            outStatus[4] = 44
            outStatus[8] = 30
            outStatus[12] = 0x2C
            outStatus[13] = 0x01
            return 0
        }

        override fun trainCollect(runId: ByteArray, outModel: ByteArray?, outJournal: ByteArray?, lengths: IntArray): Int {
            collectCalls++
            if (lengths[0] == 0 && lengths[1] == 0) {
                lengths[0] = collectSizes[0]
                lengths[1] = collectSizes[1]
                return collectQueryCode
            }
            if (copyWrites) {
                for (i in 0 until collectSizes[0]) outModel!![i] = 7
                for (i in 0 until collectSizes[1]) outJournal!![i] = '{'.code.toByte()
            }
            val written = copyLengths
            if (written != null) {
                lengths[0] = if (written[0] < 0) collectSizes[0] else written[0]
                lengths[1] = if (written[1] < 0) collectSizes[1] else written[1]
            }
            return collectCode
        }

        override fun trainCancel(runId: ByteArray): Int = 0
    }

    private val features = FloatArray(AimiUamFeatureSchemaV1.FEATURE_COUNT)

    @Test
    fun okWithAFiniteValueIsOk() {
        val native = FakeNative()
        val r = NativeAimiMlKernel(native).predictValue(byteArrayOf(1), "AIMI", features)
        assertIs<KernelResult.Ok<Float>>(r)
        assertEquals(0.5f, r.value)
        assertEquals("AIMI", native.lastHost!!.decodeToString())
        assertEquals(28, native.lastFeatureCount)
    }

    @Test
    fun okWithNanIsNeverAValue() {
        val native = FakeNative().apply { predictOut = Float.NaN }
        val r = NativeAimiMlKernel(native).predictValue(byteArrayOf(1), "AIMI", features)
        assertEquals(KernelFailure.NUMERIC_FAILURE, assertIs<KernelResult.Failed>(r).failure)
        native.predictOut = Float.POSITIVE_INFINITY
        val r2 = NativeAimiMlKernel(native).predictResidual(byteArrayOf(1), "OPENAPS_SMB", features)
        assertEquals(KernelFailure.NUMERIC_FAILURE, assertIs<KernelResult.Failed>(r2).failure)
    }

    @Test
    fun everyCReturnCodeMapsToItsFailure() {
        val expected = mapOf(
            1 to KernelFailure.INVALID_ARGUMENT,
            2 to KernelFailure.BUSY,
            3 to KernelFailure.INSUFFICIENT_DATA,
            4 to KernelFailure.IO_ERROR,
            5 to KernelFailure.NUMERIC_FAILURE,
            6 to KernelFailure.BUDGET_EXCEEDED,
            7 to KernelFailure.NOT_IMPLEMENTED,
            8 to KernelFailure.INTERNAL,
            9 to KernelFailure.MODEL_REFUSED,
            10 to KernelFailure.UNKNOWN_CODE,
            -1 to KernelFailure.UNKNOWN_CODE,
            -2 to KernelFailure.UNKNOWN_CODE,
        )
        for ((code, failure) in expected) {
            val native = FakeNative().apply { predictCode = code; errorText = "model rejected: E_CRC_MISMATCH (0x0E)" }
            val r = assertIs<KernelResult.Failed>(NativeAimiMlKernel(native).predictValue(byteArrayOf(1), "AIMI", features))
            assertEquals(failure, r.failure, "code $code")
            assertTrue(r.message.contains("E_CRC_MISMATCH"))
        }
    }

    @Test
    fun aBadHostIdIsRefusedBeforeTheKernel() {
        val native = FakeNative()
        val kernel = NativeAimiMlKernel(native)
        for (host in listOf("", "A_HOST_ID_TOO_LONG", "AI MI", "AIMIé")) {
            val r = assertIs<KernelResult.Failed>(kernel.predictValue(byteArrayOf(1), host, features))
            assertEquals(KernelFailure.INVALID_ARGUMENT, r.failure)
        }
        assertNull(native.lastHost)
    }

    @Test
    fun anOtherAbiVersionGivesAnUnavailableKernel() {
        val kernel = kernelOf(FakeNative().apply { abi = 1 })
        assertEquals(false, kernel.isAvailable)
        val r = assertIs<KernelResult.Failed>(kernel.predictValue(byteArrayOf(1), "AIMI", features))
        assertEquals(KernelFailure.ABI_MISMATCH, r.failure)
        assertTrue(kernelOf(FakeNative()).isAvailable)
    }

    /**
     * The golden model as a RESIDUAL model (spec 7 D7-18): head mode 0 and block mask 0 in the
     * training meta section. Only the fake native is called, so the CRC is not checked here.
     */
    private fun residualGoldenModel(): ByteArray {
        val bytes = KernelGoldenFixture.model()
        fun u16(o: Int) = (bytes[o].toInt() and 0xFF) or ((bytes[o + 1].toInt() and 0xFF) shl 8)
        fun u32(o: Int) = u16(o) or (u16(o + 2) shl 16)
        var offset = 48
        while (offset + 8 <= bytes.size) {
            val id = u16(offset)
            val length = u32(offset + 4)
            if (id == 0x0006) {
                bytes[offset + 8 + 124] = 0 // head mode RESIDUAL
                bytes[offset + 8 + 125] = 0 // block mask
                return bytes
            }
            offset += 8 + ((length + 3) and 3.inv())
        }
        error("no training meta section in the golden model")
    }

    @Test
    fun readModelInfoGivesTheRegistryFactsOfAnAimiResidualModel() {
        val native = FakeNative()
        val model = residualGoldenModel()
        val info = assertIs<KernelResult.Ok<ModelInfo>>(NativeAimiMlKernel(native).readModelInfo(model, HostModelKind.HOST_AIMI)).value
        assertEquals("AIMI", info.hostId)
        assertEquals(HeadMode.RESIDUAL, info.headMode)
        assertEquals(AimiUamFeatureSchemaV1.SCHEMA_ID, info.schemaId)
        assertEquals(KernelGoldenFixture.FEATURE_COUNT, info.featureCount)
        assertEquals(KernelGoldenFixture.MODEL_VERSION, info.modelVersion)
        assertEquals(1, info.formatVersion)
        assertEquals(0, info.blockMask)
        assertEquals(0, info.stepsMissingPermille)
        assertEquals(Sha256.fingerprint(model), info.artifactSha256)
        assertEquals(model.size.toLong(), info.artifactSizeBytes)
        assertEquals(32, info.trainingRunId.length)
        assertTrue(Sha256.isFingerprint(info.datasetFingerprint))
        // The kernel was asked to validate the file, on 28 zero inputs, as a RESIDUAL model.
        assertEquals(28, native.lastFeatureCount)
    }

    @Test
    fun aValueModelIsNoLongerAModelOfTheAimiHost() {
        // Spec 7 D7-18: the golden file is a VALUE model; AIMI takes RESIDUAL models only.
        val native = FakeNative()
        val r = assertIs<KernelResult.Failed>(NativeAimiMlKernel(native).readModelInfo(KernelGoldenFixture.model(), HostModelKind.HOST_AIMI))
        assertEquals(KernelFailure.INVALID_ARGUMENT, r.failure)
        assertNull(native.lastHost)
    }

    @Test
    fun readModelInfoFailsWhenTheKernelRefusesTheFile() {
        val native = FakeNative().apply { predictCode = 1; errorText = "model rejected: E_CRC_MISMATCH (0x0E)" }
        val r = assertIs<KernelResult.Failed>(NativeAimiMlKernel(native).readModelInfo(KernelGoldenFixture.model(), "AIMI"))
        assertEquals(KernelFailure.INVALID_ARGUMENT, r.failure)
    }

    @Test
    fun readModelInfoRefusesAnotherHostOrABrokenFile() {
        val native = FakeNative()
        val kernel = NativeAimiMlKernel(native)
        val model = KernelGoldenFixture.model()
        // A VALUE model of aimi-uam-v1 is not a model of OpenAPS SMB, whatever the kernel says.
        assertIs<KernelResult.Failed>(kernel.readModelInfo(model, HostModelKind.HOST_OPENAPS_SMB))
        assertIs<KernelResult.Failed>(kernel.readModelInfo(model, "OTHER"))
        assertIs<KernelResult.Failed>(kernel.readModelInfo(model.copyOf(100), "AIMI"))
        assertIs<KernelResult.Failed>(kernel.readModelInfo(ByteArray(0), "AIMI"))
        assertNull(native.lastHost)
    }

    @Test
    fun trainStatusDecodesTheRecord() {
        val kernel = NativeAimiMlKernel(FakeNative())
        val id = assertIs<KernelResult.Ok<TrainRunId>>(kernel.trainStart(byteArrayOf(1), ByteArray(128))).value
        assertEquals("000102030405060708090a0b0c0d0e0f", id.hex())
        val s = assertIs<KernelResult.Ok<TrainStatus>>(kernel.trainStatus(id)).value
        assertEquals(TrainStatus(running = false, step = 12, outcomeCode = 1, epochsDone = 44, bestEpoch = 30, maxEpochs = 300), s)
    }

    @Test
    fun collectGivesTheModelOnlyForOk() {
        val native = FakeNative().apply { collectSizes = intArrayOf(5, 3) }
        val kernel = NativeAimiMlKernel(native)
        val id = TrainRunId(ByteArray(16))
        val out = assertIs<KernelResult.Ok<TrainRunOutput>>(kernel.trainCollect(id)).value
        assertNull(out.failure)
        assertEquals(5, out.model!!.size)
        assertEquals("{{{", out.journal.decodeToString())
        assertEquals(2, native.collectCalls)
    }

    @Test
    fun collectOfARefusedModelKeepsTheJournalAndGivesNoModel() {
        val native = FakeNative().apply { collectSizes = intArrayOf(0, 4); collectCode = 9; errorText = "training run ended: MONOTONIC_STEPS_VIOLATION" }
        val out = assertIs<KernelResult.Ok<TrainRunOutput>>(NativeAimiMlKernel(native).trainCollect(TrainRunId(ByteArray(16)))).value
        assertEquals(KernelFailure.MODEL_REFUSED, out.failure)
        assertNull(out.model)
        assertEquals(4, out.journal.size)
        assertTrue(out.message.contains("MONOTONIC"))
    }

    @Test
    fun collectWhileRunningTakesNothing() {
        val native = FakeNative().apply { collectQueryCode = 2 }
        val r = assertIs<KernelResult.Failed>(NativeAimiMlKernel(native).trainCollect(TrainRunId(ByteArray(16))))
        assertEquals(KernelFailure.BUSY, r.failure)
        assertEquals(1, native.collectCalls)
    }

    @Test
    fun anOkRunWithoutAModelIsNotASuccess() {
        val native = FakeNative().apply { collectSizes = intArrayOf(0, 2) }
        val out = assertIs<KernelResult.Ok<TrainRunOutput>>(NativeAimiMlKernel(native).trainCollect(TrainRunId(ByteArray(16)))).value
        assertEquals(KernelFailure.INTERNAL, out.failure)
        assertNull(out.model)
    }

    @Test
    fun aCopyOfAnUnknownRunIsAFailureNotAnEmptyJournal() {
        // The run went away between the two calls: the C side copies nothing and sets both lengths to 0.
        val native = FakeNative().apply {
            collectSizes = intArrayOf(5, 3); collectCode = 1; copyWrites = false; copyLengths = intArrayOf(0, 0)
            errorText = "unknown training run id"
        }
        val r = assertIs<KernelResult.Failed>(NativeAimiMlKernel(native).trainCollect(TrainRunId(ByteArray(16))))
        assertEquals(KernelFailure.INVALID_ARGUMENT, r.failure)
        assertEquals("unknown training run id", r.message)
        assertEquals(2, native.collectCalls)
    }

    @Test
    fun aCopyThatWroteNothingIsAFailureEvenWithAnOutcomeCode() {
        // A native error (for example a JNI throw) that left the lengths at the capacities and the
        // arrays empty. INTERNAL is also an outcome code, but no journal was written.
        val native = FakeNative().apply { collectSizes = intArrayOf(5, 3); collectCode = 8; copyWrites = false; copyLengths = null; errorText = "JNI call failed" }
        val r = assertIs<KernelResult.Failed>(NativeAimiMlKernel(native).trainCollect(TrainRunId(ByteArray(16))))
        assertEquals(KernelFailure.INTERNAL, r.failure)
        assertEquals("JNI call failed", r.message)
    }

    @Test
    fun anOkCopyWithNoJournalIsAFailure() {
        val native = FakeNative().apply { collectSizes = intArrayOf(5, 3); copyWrites = false; copyLengths = intArrayOf(0, 0) }
        val r = assertIs<KernelResult.Failed>(NativeAimiMlKernel(native).trainCollect(TrainRunId(ByteArray(16))))
        assertEquals(KernelFailure.INTERNAL, r.failure)
    }

    @Test
    fun aCopyCodeThatComesWithoutAJournalIsAFailure() {
        // BUSY and an unknown code never come with a journal, even when the arrays look written.
        for (code in listOf(2, 4, 7, 42)) {
            val native = FakeNative().apply { collectSizes = intArrayOf(0, 3); collectCode = code }
            val r = assertIs<KernelResult.Failed>(NativeAimiMlKernel(native).trainCollect(TrainRunId(ByteArray(16))), "code $code")
            assertEquals(KernelFailure.ofCode(code), r.failure)
        }
    }

    @Test
    fun anEmptyJournalInTheSizeQueryTakesNothing() {
        val native = FakeNative().apply { collectSizes = intArrayOf(5, 0) }
        val r = assertIs<KernelResult.Failed>(NativeAimiMlKernel(native).trainCollect(TrainRunId(ByteArray(16))))
        assertEquals(KernelFailure.INTERNAL, r.failure)
        assertEquals(1, native.collectCalls)
    }

    @Test
    fun theUnavailableKernelNeverGivesANumber() {
        val kernel = UnavailableAimiMlKernel("no library")
        assertEquals(false, kernel.isAvailable)
        val r = assertIs<KernelResult.Failed>(kernel.predictValue(KernelGoldenFixture.model(), "AIMI", KernelGoldenFixture.features()))
        assertEquals(KernelFailure.LIBRARY_NOT_AVAILABLE, r.failure)
        assertIs<KernelResult.Failed>(kernel.readModelInfo(KernelGoldenFixture.model(), "AIMI"))
        assertIs<KernelResult.Failed>(kernel.trainStart(byteArrayOf(1), ByteArray(128)))
    }
}
