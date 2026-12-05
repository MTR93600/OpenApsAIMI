package app.aaps.pump.omnipod.dashctl.comm

/**
 * The pod ids an Omnipod 5 controller gives its pods. The low 2 bits of the controller id are
 * free; each new pod gets the next of the three ids controller+1, controller+2, controller+3, then
 * the rotation starts again at controller+1.
 *
 * Ported from milos/o5 `pump/omnipod/omnipod5/.../comm/O5IdRotation.kt`, unchanged. It is in
 * `dashctl`, not in `o5ctl`, because the pod state needs it when a pod is reset
 * ([app.aaps.pump.omnipod.dashctl.session.DashPodStateManager.reset]), as milos/o5
 * `O5PodStateManager.reset` does.
 */
object O5IdRotation {

    private const val CONTROLLER_ID_BIT_MASK: Long = 0b11L

    /** The controller id of [podId]: the pod id with its low 2 bits cleared. */
    fun controllerIdForPodId(podId: Long): Long =
        podId and (CONTROLLER_ID_BIT_MASK.inv())

    /** The id of the first pod of [controllerId] (whatever its low 2 bits are). */
    fun firstPodId(controllerId: Long): Long =
        controllerIdForPodId(controllerId) + 1

    /** The id of the pod after [lastPodId]: +1, or back to controller+1 after controller+3. */
    fun nextPodId(lastPodId: Long): Long {
        val low2Bits = lastPodId and CONTROLLER_ID_BIT_MASK
        return if (low2Bits == CONTROLLER_ID_BIT_MASK) {
            controllerIdForPodId(lastPodId) + 1
        } else {
            lastPodId + 1
        }
    }
}
