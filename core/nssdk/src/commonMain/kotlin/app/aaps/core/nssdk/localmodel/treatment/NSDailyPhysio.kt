package app.aaps.core.nssdk.localmodel.treatment

import app.aaps.core.nssdk.localmodel.entry.NsUnits
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The physiology summary of one local day (`AIMI Daily Physio`). The phone only sends it, for a
 * person who reads Nightscout outside the loop; a download of it gives no treatment (see
 * `RemoteTreatment.toTreatment`), so it never reaches the database of a phone.
 *
 * Every value is null when it is not known. The fields are described in
 * `app.aaps.core.interfaces.sync.DailyPhysioSummary`.
 */
@Serializable
@SerialName("NSDailyPhysio")
data class NSDailyPhysio(
    override var date: Long?,
    override val device: String? = null,
    override val identifier: String? = null,
    override val units: NsUnits? = null,
    override val srvModified: Long? = null,
    override val srvCreated: Long? = null,
    override var utcOffset: Long?,
    override val subject: String? = null,
    override var isReadOnly: Boolean = false,
    override val isValid: Boolean = true,
    override val eventType: EventType = EventType.AIMI_DAILY_PHYSIO,
    override val notes: String? = null,
    override val pumpId: Long? = null,
    override val endId: Long? = null,
    override val pumpType: String? = null,
    override val pumpSerial: String? = null,
    override var app: String? = null,
    val enteredBy: String? = null,
    val localDate: String,
    val nightStart: Long?,
    val nightEnd: Long?,
    val nightFromSleep: Boolean,
    val nightHrMean: Double?,
    val nightHrMin: Double?,
    val nightHrMax: Double?,
    val nightHrMinutes: Int,
    val steps: Long?,
    val sleepMinutes: Int?,
    val hrvMs: Double?,
    val hrvMetric: String?,
    val restingHr: Double? = null,
    val dayHrMean: Double? = null,
    val contexts: String? = null,
) : NSTreatment
