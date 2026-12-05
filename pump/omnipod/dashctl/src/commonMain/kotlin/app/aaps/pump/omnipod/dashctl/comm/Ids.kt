package app.aaps.pump.omnipod.dashctl.comm

import app.aaps.pump.omnipod.dashctl.comm.io.DashBleLink

/**
 * The two BLE node ids of a link: ours ([myId]) and the pod's ([podId]).
 *
 * Port of the Android `app.aaps.pump.omnipod.common.bledriver.comm.Ids`.
 * Difference from Android: the constructor takes the pod unique id itself, not the Android
 * `OmnipodDashPodStateManager` (it only reads `uniqueId` from it). The `dashctl` state manager is
 * a different class. The ids are the same: `Id.fromLong(uniqueId)`, or `myId.increment()` when the
 * pod has no unique id yet.
 *
 * Omnipod 5 (milos/o5 `Ids.kt`): [forController] makes the pair from any two ids. O5 takes its
 * controller id from its certificate, not from the fixed Dash [DashBleLink.CONTROLLER_ID]. The
 * constructor from the unique id is unchanged.
 */
class Ids private constructor(val myId: Id, val podId: Id) {

    constructor(uniqueId: Long?) : this(
        myId = Id.fromInt(DashBleLink.CONTROLLER_ID),
        podId = uniqueId?.let(Id::fromLong)
            ?: Id.fromInt(DashBleLink.CONTROLLER_ID).increment() // pod not activated
    )

    companion object {

        /** For a pod type that does not use the Dash controller id (Omnipod 5). */
        fun forController(myId: Id, podId: Id): Ids = Ids(myId, podId)

        /** Android `PodScanner.POD_ID_NOT_ACTIVATED`: the address of a pod that is not paired yet. */
        const val POD_ID_NOT_ACTIVATED = 0xFFFFFFFEL

        fun notActivated(): Id {
            return Id.fromLong(
                POD_ID_NOT_ACTIVATED
            )
        }
    }
}
