// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.kernel

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

/**
 * Compiled only when this iOS build has no Rust kernel (see plugins/ml/build.gradle.kts). Then the
 * kernel must say so and never give a number.
 */
class IosAimiMlKernelMissingTest {

    @Test
    fun theKernelIsNotAvailable() {
        val kernel = platformAimiMlKernel()
        assertFalse(kernel.isAvailable)
        val r = assertIs<KernelResult.Failed>(kernel.predictValue(KernelGoldenFixture.model(), KernelGoldenFixture.HOST, KernelGoldenFixture.features()))
        assertEquals(KernelFailure.LIBRARY_NOT_AVAILABLE, r.failure)
    }
}
