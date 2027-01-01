package app.aaps.plugins.source.libre3.compose

import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.source.CgmSecondSensor
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.keys.interfaces.TextRef.Companion.withArgs
import app.aaps.core.ui.compose.StatusLevel
import app.aaps.plugins.source.libre3.Libre3Strings
import app.aaps.plugins.source.libre3.identity.Libre3SensorIdentity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The tab of the second sensor: its phase, its values, and the switch only when the rules offer it. */
class Libre3SecondSensorStateTest {

    private object NameResolver : TextResolver {

        override fun gs(ref: TextRef): String = when (ref) {
            is TextRef.Literal    -> ref.text
            is TextRef.Named      -> ref.name + ref.args
            is TextRef.AndroidRes -> "res:${ref.id}" + ref.args
        }

        override fun gs(ref: TextRef, vararg args: Any?): String = gs(ref.withArgs(*args))
        override fun gsNotLocalised(ref: TextRef): String = gs(ref)
    }

    private val format = Libre3StatusFormat(rh = NameResolver, glucose = { "bg$it" }, time = { "time$it" }, dateTime = { "date$it" })
    private val actions = Libre3SecondSensorActions(onSwitch = {}, onGiveUp = {})
    private val identity = Libre3SensorIdentity("0SECOND01", "AA:BB:CC:DD:EE:01", byteArrayOf(1, 2, 3, 4), 42, 1, 60, 21600, 1_777_216_508_000L)

    private fun build(phase: CgmSecondSensor.Phase, readings: Int, offer: CgmSecondSensor.SwitchOffer?, failed: Boolean = false) =
        Libre3SecondSensorState.build(
            Libre3SecondSensorInput(identity, CgmSecondSensor(phase = phase, readings = readings, switchedByUser = true, switchOffer = offer), failed),
            format, actions
        )

    private fun name(ref: TextRef) = NameResolver.gs(ref)

    @Test
    fun aSensorThatCollectsShowsItsCountAndNoSwitch() {
        val screen = build(CgmSecondSensor.Phase.SETTLING, readings = 3, offer = null)
        assertEquals(NameResolver.gs(Libre3Strings.libre3_second_banner_collecting, 3, 5), screen.statusBanner?.text)
        assertEquals(0.6f, screen.statusBanner?.progress)
        assertTrue(screen.primaryActions.isEmpty())
        assertEquals(listOf(name(Libre3Strings.libre3_second_give_up)), screen.managementActions.map { it.label })
    }

    @Test
    fun aReadySensorOffersTheSwitch() {
        val screen = build(CgmSecondSensor.Phase.READY, readings = 5, offer = CgmSecondSensor.SwitchOffer.NORMAL)
        assertEquals(StatusLevel.NORMAL, screen.statusBanner?.level)
        assertEquals(listOf(name(Libre3Strings.libre3_switch)), screen.primaryActions.map { it.label })
    }

    @Test
    fun anEarlyOfferSaysSo() {
        val screen = build(CgmSecondSensor.Phase.SETTLING, readings = 1, offer = CgmSecondSensor.SwitchOffer.EARLY)
        assertEquals(listOf(name(Libre3Strings.libre3_switch_early)), screen.primaryActions.map { it.label })
    }

    @Test
    fun aFailedSensorIsCritical() {
        val screen = build(CgmSecondSensor.Phase.READY, readings = 5, offer = null, failed = true)
        assertEquals(StatusLevel.CRITICAL, screen.statusBanner?.level)
        assertTrue(screen.primaryActions.isEmpty())
    }
}
