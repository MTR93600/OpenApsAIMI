package app.aaps.plugins.sync.nsclientV3.extensions

import app.aaps.core.interfaces.sync.DailyPhysioSummary
import app.aaps.core.nssdk.localmodel.treatment.NSDailyPhysio

/**
 * The Nightscout document of [DailyPhysioSummary]. `enteredBy` is `AIMI`, not `openaps://...`:
 * readers use that prefix to find the loop boluses.
 */
fun DailyPhysioSummary.toNSDailyPhysio(): NSDailyPhysio =
    NSDailyPhysio(
        date = timestampMs,
        utcOffset = utcOffsetMs,
        device = DEVICE,
        enteredBy = DEVICE,
        localDate = localDate,
        nightStart = nightStartMs,
        nightEnd = nightEndMs,
        nightFromSleep = nightFromSleep,
        nightHrMean = nightHeartRateMean,
        nightHrMin = nightHeartRateMin,
        nightHrMax = nightHeartRateMax,
        nightHrMinutes = nightHeartRateMinutes,
        steps = steps,
        sleepMinutes = sleepMinutes,
        hrvMs = hrvMs,
        hrvMetric = hrvMetric,
        restingHr = restingHeartRate,
        dayHrMean = dayHeartRateMean,
        contexts = contextMinutes,
    )

private const val DEVICE = "AIMI"
