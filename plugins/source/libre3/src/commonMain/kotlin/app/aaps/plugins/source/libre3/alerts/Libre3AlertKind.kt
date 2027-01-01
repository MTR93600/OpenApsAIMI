package app.aaps.plugins.source.libre3.alerts

import app.aaps.core.interfaces.alerts.AlertGroup
import app.aaps.core.interfaces.alerts.AlertKind
import app.aaps.core.interfaces.alerts.AlertOrigin
import app.aaps.core.interfaces.alerts.AlertSeverity
import app.aaps.core.interfaces.alerts.DosingEffect
import app.aaps.core.interfaces.alerts.levels
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.source.libre3.Libre3Strings

/**
 * The kinds of the Libre 3 alerts, as the user sees them in the alert settings (`_docs/ALARMS.md`, section 6), one per
 * title (acceptance A7). The id is the name of the title string, which stays as it is because a renamed string loses
 * its translations.
 *
 * They come from the health messages of the sensor, from the life read over NFC, and from a link that the sensor
 * refuses. The glucose alarms have no kind: AAPS's own BG alarms raise those (A1b). A transmission problem of the sensor
 * often passes by itself and has no kind either: if the readings stop, the core's missed readings alarm rings.
 *
 * Protected when its effect affects dosing ([DosingEffect.affectsDosing], decided 2026-11-24).
 */
class Libre3AlertKind private constructor(
    /** The name of the title string, for the id. */
    name: String,
    override val title: TextRef,
    /** What the problem does to dosing. */
    val effect: DosingEffect
) : AlertKind {

    override val id: String = "$SOURCE.$name"
    override val source: String get() = SOURCE
    override val origin: AlertOrigin get() = AlertOrigin.CGM
    override val isProtected: Boolean = effect.affectsDosing
    override val group: AlertGroup = AlertGroup.of(origin, listOf(effect))
    override val levels: Set<AlertSeverity> = listOf(effect).levels()

    /** The severity of an alert of this kind. */
    val severity: AlertSeverity get() = checkNotNull(effect.severity)

    companion object {

        /** The source of every Libre 3 alert. */
        const val SOURCE = "libre3"

        /** The sensor reports a fault: it never started properly, or it sends a code this driver does not know. No reading. */
        val SENSOR_ERROR = Libre3AlertKind("libre3_alert_sensor_error", Libre3Strings.libre3_alert_sensor_error, DosingEffect.NOW)

        /** The sensor does not accept this phone any more. No reading until the user scans it again. */
        val PAIRING_LOST = Libre3AlertKind("libre3_alert_pairing_lost", Libre3Strings.libre3_alert_pairing_lost, DosingEffect.NOW)

        /** The life read over NFC ends soon. The user has to put on a new sensor. */
        val SENSOR_ENDING = Libre3AlertKind("libre3_alert_sensor_ending", Libre3Strings.libre3_alert_sensor_ending, DosingEffect.SOON)

        /** The life of the sensor is over. No reading. */
        val SENSOR_ENDED = Libre3AlertKind("libre3_alert_sensor_ended", Libre3Strings.libre3_alert_sensor_ended, DosingEffect.NOW)

        /** The sensor says that it has ended, before the end of its life. No reading. */
        val SENSOR_ENDED_EARLY = Libre3AlertKind("libre3_alert_sensor_ended_early", Libre3Strings.libre3_alert_sensor_ended_early, DosingEffect.NOW)

        /** The automatic switch took the second sensor into use. A message to read: it does not affect dosing. */
        val SENSOR_SWITCHED = Libre3AlertKind("libre3_alert_sensor_switched", Libre3Strings.libre3_alert_sensor_switched, DosingEffect.INFO)

        val all: List<Libre3AlertKind> = listOf(SENSOR_ERROR, PAIRING_LOST, SENSOR_ENDING, SENSOR_ENDED, SENSOR_ENDED_EARLY, SENSOR_SWITCHED)
    }
}
