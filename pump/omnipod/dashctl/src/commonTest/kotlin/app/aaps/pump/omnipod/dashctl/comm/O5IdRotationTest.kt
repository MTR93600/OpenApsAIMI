package app.aaps.pump.omnipod.dashctl.comm

import kotlin.test.Test
import kotlin.test.assertEquals

/** Port of the milos/o5 `O5IdRotationTest`, same cases. */
class O5IdRotationTest {

    @Test
    fun controllerIdForPodIdClearsTheLow2Bits() {
        assertEquals(0b1100L, O5IdRotation.controllerIdForPodId(0b1100L))
        assertEquals(0b1100L, O5IdRotation.controllerIdForPodId(0b1101L))
        assertEquals(0b1100L, O5IdRotation.controllerIdForPodId(0b1110L))
        assertEquals(0b1100L, O5IdRotation.controllerIdForPodId(0b1111L))
    }

    @Test
    fun firstPodIdIsTheSameForEveryControllerIdSuffix() {
        val base = 0xAABBCC00L

        assertEquals(base + 1, O5IdRotation.firstPodId(base))
        assertEquals(base + 1, O5IdRotation.firstPodId(base + 1))
        assertEquals(base + 1, O5IdRotation.firstPodId(base + 2))
        assertEquals(base + 1, O5IdRotation.firstPodId(base + 3))
    }

    @Test
    fun nextPodIdMovesToTheIdOfTheNextPod() {
        val base = 0b1000L

        assertEquals(base + 2, O5IdRotation.nextPodId(base + 1))
        assertEquals(base + 3, O5IdRotation.nextPodId(base + 2))
    }

    @Test
    fun nextPodIdGoesBackToBasePlus1AfterTheThirdPod() {
        val base = 0b10000L

        assertEquals(base + 1, O5IdRotation.nextPodId(base + 3))
    }

    @Test
    fun nextPodIdKeepsTheControllerIdBitsWhenItGoesBack() {
        val base = 0xAABBCC00L

        assertEquals(base, O5IdRotation.controllerIdForPodId(O5IdRotation.nextPodId(base + 3)))
    }

    @Test
    fun aFullRotationVisitsBasePlus1Then2Then3ThenStartsAgain() {
        val base = 0b100L
        var podId = base + 1

        val visited = mutableListOf(podId)
        repeat(3) {
            podId = O5IdRotation.nextPodId(podId)
            visited.add(podId)
        }

        assertEquals(listOf(base + 1, base + 2, base + 3, base + 1), visited)
    }
}
