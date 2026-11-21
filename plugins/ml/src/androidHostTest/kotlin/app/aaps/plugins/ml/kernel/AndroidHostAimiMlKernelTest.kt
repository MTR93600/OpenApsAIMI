// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.kernel

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The Android code on the host JVM: there is no libaimi_kernel.so here, so the JNI kernel must
 * report "not available" and never throw. (The JNI calls themselves are checked by the Rust tests
 * of `jni.rs` with a fake JNIEnv; no instrumented test runs here.)
 */
class AndroidHostAimiMlKernelTest {

    @Test
    fun withoutTheLibraryTheKernelIsNotAvailable() {
        val kernel = platformAimiMlKernel()
        assertFalse(kernel.isAvailable)
        val r = assertIs<KernelResult.Failed>(kernel.predictValue(KernelGoldenFixture.model(), KernelGoldenFixture.HOST, KernelGoldenFixture.features()))
        assertEquals(KernelFailure.LIBRARY_NOT_AVAILABLE, r.failure)
    }

    @Test
    fun aJniCallThatThrowsGivesInternalAndNeverThrows() {
        // The library is not loaded, so every external call throws UnsatisfiedLinkError.
        val native = JniAimiMlNative()
        assertEquals(0, native.abiVersion())
        val out = floatArrayOf(7f)
        assertEquals(KernelFailure.INTERNAL.code, native.predictValue(byteArrayOf(1), byteArrayOf(65), FloatArray(1), out))
        assertTrue(out[0].isNaN())
        assertTrue(native.lastError().contains("UnsatisfiedLinkError"), native.lastError())
        assertEquals(KernelFailure.INTERNAL.code, native.predictResidual(byteArrayOf(1), byteArrayOf(65), FloatArray(1), out))
        assertEquals(KernelFailure.INTERNAL.code, native.trainStart(byteArrayOf(1), ByteArray(KernelAbi.CONFIG_LEN), ByteArray(KernelAbi.RUN_ID_LEN)))
        assertEquals(KernelFailure.INTERNAL.code, native.trainStatus(ByteArray(KernelAbi.RUN_ID_LEN), ByteArray(KernelAbi.STATUS_LEN)))
        assertEquals(KernelFailure.INTERNAL.code, native.trainCancel(ByteArray(KernelAbi.RUN_ID_LEN)))
        val lengths = intArrayOf(5, 9)
        assertEquals(KernelFailure.INTERNAL.code, native.trainCollect(ByteArray(KernelAbi.RUN_ID_LEN), ByteArray(5), ByteArray(9), lengths))
        assertContentEquals(intArrayOf(0, 0), lengths)
    }

    @Test
    fun theKernelOnAThrowingNativeGivesFailuresOnly() {
        val kernel = NativeAimiMlKernel(JniAimiMlNative())
        val r = assertIs<KernelResult.Failed>(kernel.predictValue(KernelGoldenFixture.model(), KernelGoldenFixture.HOST, KernelGoldenFixture.features()))
        assertEquals(KernelFailure.INTERNAL, r.failure)
        assertTrue(r.message.contains("UnsatisfiedLinkError"), r.message)
        assertIs<KernelResult.Failed>(kernel.trainCollect(TrainRunId(ByteArray(KernelAbi.RUN_ID_LEN))))
        assertIs<KernelResult.Failed>(kernel.readModelInfo(KernelGoldenFixture.model(), KernelGoldenFixture.HOST))
        // The ABI check reads 0 and refuses the kernel.
        assertEquals(KernelFailure.ABI_MISMATCH, assertIs<KernelResult.Failed>(kernelOf(JniAimiMlNative()).trainCancel(TrainRunId(ByteArray(KernelAbi.RUN_ID_LEN)))).failure)
    }
}
