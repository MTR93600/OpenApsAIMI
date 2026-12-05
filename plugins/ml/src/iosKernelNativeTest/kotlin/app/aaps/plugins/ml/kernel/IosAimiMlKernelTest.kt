// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.kernel

import app.aaps.plugins.aimilearning.registry.HeadMode
import app.aaps.plugins.aimilearning.schema.AimiUamFeatureSchemaV1
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The real Rust kernel (libaimi_kernel.a) called through cinterop on the simulator. The model and the
 * expected value come from [KernelGoldenFixture], which the Rust test `kotlin_kernel_golden.rs`
 * checks against the Rust forward. So this test proves that iOS gives the same bits as Rust.
 */
class IosAimiMlKernelTest {

    private val kernel = platformAimiMlKernel()

    @Test
    fun theKernelIsLinkedWithTheExpectedAbi() {
        assertTrue(kernel.isAvailable)
        assertEquals(KernelAbi.VERSION, IosAimiMlNative().abiVersion())
    }

    @Test
    fun predictValueGivesTheBitsOfTheRustForward() {
        val r = kernel.predictValue(KernelGoldenFixture.model(), KernelGoldenFixture.HOST, KernelGoldenFixture.features())
        val value = assertIs<KernelResult.Ok<Float>>(r).value
        assertEquals(KernelGoldenFixture.VALUE_BITS, value.toRawBits(), "got $value, expected ${KernelGoldenFixture.value()}")
    }

    @Test
    fun anotherHostIsRefusedWithTheSpecCode() {
        val r = assertIs<KernelResult.Failed>(kernel.predictValue(KernelGoldenFixture.model(), "OPENAPS_SMB", KernelGoldenFixture.features()))
        assertEquals(KernelFailure.INVALID_ARGUMENT, r.failure)
        assertTrue(r.message.contains("E_HOST_MISMATCH"), r.message)
    }

    @Test
    fun aValueModelIsRefusedByTheResidualCall() {
        val r = assertIs<KernelResult.Failed>(kernel.predictResidual(KernelGoldenFixture.model(), KernelGoldenFixture.HOST, KernelGoldenFixture.features()))
        assertEquals(KernelFailure.INVALID_ARGUMENT, r.failure)
        assertTrue(r.message.contains("E_HEAD_MODE_MISMATCH"), r.message)
    }

    @Test
    fun aChangedByteIsRefusedByTheCrc() {
        val model = KernelGoldenFixture.model()
        model[200] = (model[200].toInt() xor 1).toByte()
        val r = assertIs<KernelResult.Failed>(kernel.predictValue(model, KernelGoldenFixture.HOST, KernelGoldenFixture.features()))
        assertEquals(KernelFailure.INVALID_ARGUMENT, r.failure)
        assertTrue(r.message.contains("E_CRC_MISMATCH"), r.message)
    }

    @Test
    fun aNonFiniteInputIsRefused() {
        val features = KernelGoldenFixture.features()
        features[3] = Float.NaN
        val r = assertIs<KernelResult.Failed>(kernel.predictValue(KernelGoldenFixture.model(), KernelGoldenFixture.HOST, features))
        assertEquals(KernelFailure.INVALID_ARGUMENT, r.failure)
    }

    @Test
    fun readModelInfoIsAcceptedByTheRealKernel() {
        val info = assertIs<KernelResult.Ok<ModelInfo>>(kernel.readModelInfo(KernelGoldenFixture.model(), KernelGoldenFixture.HOST)).value
        assertEquals(HeadMode.VALUE, info.headMode)
        assertEquals(AimiUamFeatureSchemaV1.SCHEMA_ID, info.schemaId)
        assertEquals(KernelGoldenFixture.BLOCK_MASK, info.blockMask)
    }

    @Test
    fun anUnknownRunIsInvalidArgument() {
        val id = TrainRunId(ByteArray(KernelAbi.RUN_ID_LEN) { 0x5A })
        assertEquals(KernelFailure.INVALID_ARGUMENT, assertIs<KernelResult.Failed>(kernel.trainStatus(id)).failure)
        assertEquals(KernelFailure.INVALID_ARGUMENT, assertIs<KernelResult.Failed>(kernel.trainCollect(id)).failure)
        assertEquals(KernelFailure.INVALID_ARGUMENT, assertIs<KernelResult.Failed>(kernel.trainCancel(id)).failure)
    }

    @Test
    fun aCopyOfAnUnknownRunWritesNothingAndZeroLengths() {
        val native = IosAimiMlNative()
        val model = ByteArray(4) { 0x55 }
        val journal = ByteArray(8) { 0x55 }
        val lengths = intArrayOf(4, 8)
        val code = native.trainCollect(ByteArray(KernelAbi.RUN_ID_LEN) { 0x5A }, model, journal, lengths)
        assertEquals(KernelFailure.INVALID_ARGUMENT.code, code)
        assertContentEquals(intArrayOf(0, 0), lengths)
        assertContentEquals(ByteArray(4) { 0x55 }, model)
        assertContentEquals(ByteArray(8) { 0x55 }, journal)
        assertEquals("unknown training run id", native.lastError())
    }

    @Test
    fun aGlueFailureNeverShowsTheMessageOfAnEarlierCall() {
        val native = IosAimiMlNative()
        val out = floatArrayOf(0f)
        // 1. A kernel failure leaves E_HOST_MISMATCH in the last error.
        val host = "OPENAPS_SMB".encodeToByteArray()
        assertEquals(KernelFailure.INVALID_ARGUMENT.code, native.predictValue(KernelGoldenFixture.model(), host, KernelGoldenFixture.features(), out))
        assertTrue(native.lastError().contains("E_HOST_MISMATCH"), native.lastError())
        // 2. Glue failures (before the C function) give their own message.
        assertEquals(KernelFailure.INVALID_ARGUMENT.code, native.trainCancel(ByteArray(3)))
        assertEquals("cinterop: run id is not 16 bytes", native.lastError())
        val lengths = intArrayOf(4, 8)
        assertEquals(KernelFailure.INVALID_ARGUMENT.code, native.trainCollect(ByteArray(3), ByteArray(4), ByteArray(8), lengths))
        assertContentEquals(intArrayOf(0, 0), lengths)
        assertEquals("cinterop: run id is not 16 bytes", native.lastError())
        // 3. A call that works after a glue failure leaves no message.
        val aimi = KernelGoldenFixture.HOST.encodeToByteArray()
        assertEquals(KernelAbi.OK, native.predictValue(KernelGoldenFixture.model(), aimi, KernelGoldenFixture.features(), out))
        assertEquals("", native.lastError())
    }

    @Test
    fun aBadConfigurationStartsNoRun() {
        val r = assertIs<KernelResult.Failed>(kernel.trainStart(byteArrayOf(1, 2, 3), ByteArray(KernelAbi.CONFIG_LEN)))
        assertEquals(KernelFailure.INVALID_ARGUMENT, r.failure)
    }
}
