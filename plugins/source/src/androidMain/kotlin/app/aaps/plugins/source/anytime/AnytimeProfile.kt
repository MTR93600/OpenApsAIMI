package app.aaps.plugins.source.anytime

data class AnytimeProfile(
    val family: AnytimeConstants.Family,
    val readingIntervalMinutes: Int,
    val warmupMinutes: Int,
    val ratedLifetimeDays: Int,
    val algorithmId: Int,
    val endNumber: Int,
    val lowBatteryVolts: Float,
) {
    fun ratedLifetimeMs(): Long = ratedLifetimeDays * 24L * 60L * 60L * 1000L

    fun warmupMs(): Long = warmupMinutes * 60L * 1000L

    fun warmupRecords(): Int =
        if (readingIntervalMinutes <= 0) 0 else warmupMinutes / readingIntervalMinutes
}

object AnytimeProfileResolver {

    private val DEFAULT_PROFILE = AnytimeProfile(
        family = AnytimeConstants.Family.UNKNOWN,
        readingIntervalMinutes = AnytimeConstants.DEFAULT_READING_INTERVAL_MINUTES,
        warmupMinutes = AnytimeConstants.DEFAULT_WARMUP_MINUTES,
        ratedLifetimeDays = AnytimeConstants.DEFAULT_RATED_LIFETIME_DAYS,
        algorithmId = 3,
        endNumber = 6740,
        lowBatteryVolts = AnytimeConstants.BATTERY_LOW_VOLTS_CT3,
    )

    @JvmStatic
    @JvmOverloads
    fun resolve(deviceName: String? = null): AnytimeProfile {
        val entry = AnytimeConstants.resolveFamily(deviceName)
        if (entry.family == AnytimeConstants.Family.UNKNOWN) return DEFAULT_PROFILE

        val readingMinutes = when (entry.family) {
            AnytimeConstants.Family.CT4 -> 3
            AnytimeConstants.Family.CT5 -> 3
            else -> AnytimeConstants.DEFAULT_READING_INTERVAL_MINUTES
        }

        val warmupMinutes = when {
            entry.family == AnytimeConstants.Family.CT2 &&
                (entry.prefix == "SN06" || entry.prefix == "SN12") -> 180
            entry.family == AnytimeConstants.Family.CT2 -> 60
            entry.family == AnytimeConstants.Family.CT5 -> AnytimeConstants.CT5_WARMUP_MINUTES
            else -> AnytimeConstants.DEFAULT_WARMUP_MINUTES
        }

        val lowVolts = when {
            entry.family == AnytimeConstants.Family.CT2_5 -> AnytimeConstants.BATTERY_LOW_VOLTS_CT2_5
            entry.family == AnytimeConstants.Family.CT4 -> AnytimeConstants.BATTERY_LOW_VOLTS_CT4
            entry.family == AnytimeConstants.Family.CT3_PLUS ||
                entry.family == AnytimeConstants.Family.CT3_YUWELL ||
                entry.family == AnytimeConstants.Family.CT3_ULTRASONIC -> AnytimeConstants.BATTERY_LOW_VOLTS_CT3_A
            else -> AnytimeConstants.BATTERY_LOW_VOLTS_CT3
        }

        return AnytimeProfile(
            family = entry.family,
            readingIntervalMinutes = readingMinutes,
            warmupMinutes = warmupMinutes,
            ratedLifetimeDays = ((entry.endNumber.toLong() * readingMinutes) / (60L * 24L)).toInt().coerceAtLeast(7),
            algorithmId = entry.algorithm,
            endNumber = entry.endNumber,
            lowBatteryVolts = lowVolts,
        )
    }

    @JvmStatic
    fun familyEntry(deviceName: String?): AnytimeConstants.FamilyEntry =
        AnytimeConstants.resolveFamily(deviceName)
}