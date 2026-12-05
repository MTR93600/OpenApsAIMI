// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.kernel

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

/** The desktop has no native kernel: every call must fail, never give a number. */
class JvmAimiMlKernelTest {

    @Test
    fun theDesktopKernelIsNotAvailable() {
        val kernel = platformAimiMlKernel()
        assertFalse(kernel.isAvailable)
        val r = assertIs<KernelResult.Failed>(kernel.predictValue(KernelGoldenFixture.model(), KernelGoldenFixture.HOST, KernelGoldenFixture.features()))
        assertEquals(KernelFailure.LIBRARY_NOT_AVAILABLE, r.failure)
        assertIs<KernelResult.Failed>(kernel.predictResidual(KernelGoldenFixture.model(), "OPENAPS_SMB", FloatArray(20)))
        assertIs<KernelResult.Failed>(kernel.readModelInfo(KernelGoldenFixture.model(), KernelGoldenFixture.HOST))
        assertIs<KernelResult.Failed>(kernel.trainStart(byteArrayOf(1), ByteArray(KernelAbi.CONFIG_LEN)))
        assertIs<KernelResult.Failed>(kernel.trainStatus(TrainRunId(ByteArray(KernelAbi.RUN_ID_LEN))))
        assertIs<KernelResult.Failed>(kernel.trainCollect(TrainRunId(ByteArray(KernelAbi.RUN_ID_LEN))))
        assertIs<KernelResult.Failed>(kernel.trainCancel(TrainRunId(ByteArray(KernelAbi.RUN_ID_LEN))))
    }
}
