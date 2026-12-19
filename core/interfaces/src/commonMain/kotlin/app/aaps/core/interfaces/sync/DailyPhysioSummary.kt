package app.aaps.core.interfaces.sync

/**
 * The physiology summary of one local day, sent to Nightscout once a day as a treatment of type
 * `AIMI Daily Physio` ([NsClient.uploadDailyPhysio]). It is meant for a person who follows the
 * data outside the loop, for example a pregnancy follow-up. The loop never reads it back.
 *
 * Every value is null when it is not known. A missing value is never sent as 0.
 *
 * @property localDate the day, as `2026-12-09`
 * @property timestampMs when the document is dated in Nightscout: noon local time of [localDate],
 *   so its `created_at` falls in that day. One document per day: Nightscout finds it again by this
 *   time and the event type, and a second upload updates it.
 * @property utcOffsetMs offset of the local time at [timestampMs]
 * @property nightStartMs start of the night used for the heart rate (the night that ended on the
 *   morning of [localDate])
 * @property nightEndMs end of that night
 * @property nightFromSleep true when the night is the sleep the health store recorded; false when
 *   it is the fixed window 23:00 - 07:00
 * @property nightHeartRateMean mean heart rate of the night, beats per minute
 * @property nightHeartRateMin lowest 10-minute median of the night, beats per minute
 * @property nightHeartRateMax highest 10-minute median of the night, beats per minute
 * @property nightHeartRateMinutes minutes of the night with a heart rate reading
 * @property steps steps of the whole day, 00:00 - 24:00
 * @property sleepMinutes minutes really asleep in the night
 * @property hrvMs mean HRV of the day in milliseconds, of the kind [hrvMetric] names
 * @property hrvMetric `RMSSD` or `SDNN`; null when [hrvMs] is null
 * @property restingHeartRate resting heart rate of the day, beats per minute, as the health store gives it
 * @property dayHeartRateMean mean heart rate of the whole day, beats per minute, over the hours that have a
 *   reading. It says something the night value does not: a day of effort, or an illness.
 * @property contextMinutes what the person declared on that day, as `KIND=minutes` pairs separated by commas and
 *   ordered by kind, for example `ACTIVITY=95,STRESS=240`. Only the minutes that fall inside the day are counted.
 *   Null when the contexts could not be read; an empty string means "read, and none declared". The free text of a
 *   context never leaves the phone, and the menstrual cycle is not in it.
 */
data class DailyPhysioSummary(
    val localDate: String,
    val timestampMs: Long,
    val utcOffsetMs: Long,
    val nightStartMs: Long?,
    val nightEndMs: Long?,
    val nightFromSleep: Boolean,
    val nightHeartRateMean: Double?,
    val nightHeartRateMin: Double?,
    val nightHeartRateMax: Double?,
    val nightHeartRateMinutes: Int,
    val steps: Long?,
    val sleepMinutes: Int?,
    val hrvMs: Double?,
    val hrvMetric: String?,
    val restingHeartRate: Double? = null,
    val dayHeartRateMean: Double? = null,
    val contextMinutes: String? = null,
)
