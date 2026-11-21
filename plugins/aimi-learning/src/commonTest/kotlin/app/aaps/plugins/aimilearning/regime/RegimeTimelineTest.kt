// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.regime

import app.aaps.plugins.aimilearning.corpus.CorpusProvenance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The regime ids of the VALUE corpus (spec 2 step 2, H-F), on SYNTHETIC values only. */
class RegimeTimelineTest {

    private val minute = 60_000L
    private val hour = 60 * minute
    private val t0 = 1_700_000_000_000L

    /** One sample every 5 minutes, [count] samples, from [start]. */
    private fun samples(
        count: Int,
        start: Long = t0,
        host: String? = "AIMI",
        version: Int = 1,
        provenance: CorpusProvenance = CorpusProvenance.NATIVE,
    ) = (0 until count).map {
        RegimeSample(timestampMs = start + it * 5 * minute, hostId = host, baselineVersion = version, provenance = provenance)
    }

    private fun flat(value: Double) = listOf(ScheduleBlock(durationMs = 24 * hour, value = value))

    private fun profile(isf: Double = 50.0, ic: Double = 10.0, basal: Double = 1.0) =
        RegimeProfile(isfBlocks = flat(isf), icBlocks = flat(ic), basalBlocks = flat(basal))

    /** A day profile: basal 0.6 U/h from 00:00 to 06:00, 1.2 U/h after. */
    private fun twoBlockBasal(shiftHours: Int = 0): RegimeProfile {
        val night = (6 + shiftHours) * hour
        return profile().copy(
            basalBlocks = listOf(ScheduleBlock(night, 0.6), ScheduleBlock(24 * hour - night, 1.2)),
        )
    }

    private fun applied(at: Long, p: RegimeProfile) = RegimeEvent.ProfileApplied(timestampMs = at, profile = p)

    private fun idsOf(samples: List<RegimeSample>, events: List<RegimeEvent>) = RegimeTimeline.assign(samples, events).regimeIds

    @Test
    fun noEventGivesOneRegime() {
        assertEquals(List(10) { 0 }, idsOf(samples(10), emptyList()))
    }

    @Test
    fun emptySampleListGivesNothing() {
        val result = RegimeTimeline.assign(emptyList(), listOf(RegimeEvent.SensorChanged(t0)))
        assertTrue(result.regimeIds.isEmpty())
        assertTrue(result.changes.isEmpty())
    }

    @Test
    fun scheduleChangeOfTenPercentStartsANewRegime() {
        val s = samples(6)
        val events = listOf(applied(t0 - hour, profile()), applied(t0 + 12 * minute, profile(isf = 45.0)))
        val result = RegimeTimeline.assign(s, events)
        assertEquals(listOf(0, 0, 0, 1, 1, 1), result.regimeIds)
        assertEquals(listOf(RegimeChange(timestampMs = t0 + 15 * minute, regimeId = 1, causes = setOf(RegimeCause.PROFILE))), result.changes)
    }

    @Test
    fun exactlyTenPercentOnBasalCountsDespiteFloatingPoint() {
        // 1.0 to 0.9 is 0.09999999999999998 in double: still 10 %.
        val events = listOf(applied(t0 - hour, profile(basal = 1.0)), applied(t0 + 2 * minute, profile(basal = 0.9)))
        assertEquals(listOf(0, 1), idsOf(samples(2), events))
    }

    @Test
    fun changeUnderTenPercentKeepsTheRegime() {
        val events = listOf(
            applied(t0 - hour, profile()),
            applied(t0 + 2 * minute, profile(isf = 46.0, ic = 9.2, basal = 1.09)),
        )
        assertEquals(listOf(0, 0), idsOf(samples(2), events))
    }

    @Test
    fun smallStepsAreMeasuredFromTheStartOfTheRegimeNotFromTheLastProfile() {
        // 1.00, 1.05, 1.10: each step is 5 %, the drift from the regime start is 10 %.
        val events = listOf(
            applied(t0 - hour, profile(basal = 1.0)),
            applied(t0 + 2 * minute, profile(basal = 1.05)),
            applied(t0 + 7 * minute, profile(basal = 1.10)),
        )
        assertEquals(listOf(0, 0, 1), idsOf(samples(3), events))
    }

    @Test
    fun theSameProfileSetAgainIsNotARegimeEvent() {
        val events = listOf(applied(t0 - hour, profile()), applied(t0 + 2 * minute, profile()), applied(t0 + 7 * minute, profile()))
        assertEquals(listOf(0, 0, 0), idsOf(samples(3), events))
    }

    @Test
    fun percentageSwitchOfTenPercentOrMoreIsARegimeEventBecauseTheSpecComparesTheValuesInForce() {
        // A 90 % switch: basal x0.9, ISF and IC /0.9. H-F names no exception for a percentage switch.
        val base = profile()
        val ninety = profile(isf = 50.0 / 0.9, ic = 10.0 / 0.9, basal = 0.9)
        val events = listOf(applied(t0 - hour, base), applied(t0 + 2 * minute, ninety))
        assertEquals(listOf(0, 1), idsOf(samples(2), events))
    }

    @Test
    fun percentageSwitchUnderTenPercentIsNotARegimeEvent() {
        val ninetyFive = profile(isf = 50.0 / 0.95, ic = 10.0 / 0.95, basal = 0.95)
        val events = listOf(applied(t0 - hour, profile()), applied(t0 + 2 * minute, ninetyFive))
        assertEquals(listOf(0, 0), idsOf(samples(2), events))
    }

    @Test
    fun timeShiftOfAFlatProfileIsNotARegimeEvent() {
        // A time shift moves the blocks. On flat schedules no value changes at any time of the day.
        val shifted = profile().copy(
            basalBlocks = listOf(ScheduleBlock(3 * hour, 1.0), ScheduleBlock(21 * hour, 1.0)),
        )
        val events = listOf(applied(t0 - hour, profile()), applied(t0 + 2 * minute, shifted))
        assertEquals(listOf(0, 0), idsOf(samples(2), events))
    }

    @Test
    fun timeShiftThatMovesABasalStepIsARegimeEvent() {
        // From 06:00 to 08:00 the basal goes from 1.2 to 0.6 U/h: a change of 50 % at that time of day.
        val events = listOf(applied(t0 - hour, twoBlockBasal()), applied(t0 + 2 * minute, twoBlockBasal(shiftHours = 2)))
        assertEquals(listOf(0, 1), idsOf(samples(2), events))
    }

    @Test
    fun aChangeInOneBlockOnlyIsFound() {
        val reference = twoBlockBasal()
        val changedDay = reference.copy(basalBlocks = listOf(ScheduleBlock(6 * hour, 0.6), ScheduleBlock(18 * hour, 1.4)))
        val events = listOf(applied(t0 - hour, reference), applied(t0 + 2 * minute, changedDay))
        assertEquals(listOf(0, 1), idsOf(samples(2), events))
    }

    @Test
    fun unreadableProfileCountsAsAChange() {
        val empty = profile().copy(icBlocks = emptyList())
        val notFinite = profile().copy(isfBlocks = flat(Double.NaN))
        assertTrue(RegimeTimeline.profileChanged(profile(), empty))
        assertTrue(RegimeTimeline.profileChanged(profile(), notFinite))
        assertTrue(RegimeTimeline.profileChanged(empty, profile()))
        assertFalse(RegimeTimeline.profileChanged(profile(), profile()))
    }

    @Test
    fun zeroBasalToSomeBasalIsAChange() {
        assertTrue(RegimeTimeline.profileChanged(profile(basal = 0.0), profile(basal = 0.05)))
        assertFalse(RegimeTimeline.profileChanged(profile(basal = 0.0), profile(basal = 0.0)))
    }

    @Test
    fun sensorChangeAlwaysStartsANewRegime() {
        val result = RegimeTimeline.assign(samples(4), listOf(RegimeEvent.SensorChanged(t0 + 10 * minute)))
        assertEquals(listOf(0, 0, 1, 1), result.regimeIds)
        assertEquals(setOf(RegimeCause.SENSOR), result.changes.single().causes)
    }

    @Test
    fun anotherPumpModelStartsANewRegimeButTheSameModelDoesNot() {
        val events = listOf(
            RegimeEvent.PumpSeen(t0 - hour, "OMNIPOD_DASH"),
            RegimeEvent.PumpSeen(t0 + 2 * minute, "OMNIPOD_DASH"),
            RegimeEvent.PumpSeen(t0 + 7 * minute, "MEDTRUM_NANO"),
            RegimeEvent.PumpSeen(t0 + 12 * minute, "MEDTRUM_NANO"),
        )
        assertEquals(listOf(0, 0, 1, 1), idsOf(samples(4), events))
    }

    @Test
    fun theFirstProfileAndTheFirstPumpOnlySetTheReference() {
        // No profile and no pump known before: the first ones seen have nothing to be compared with.
        val events = listOf(applied(t0 + 2 * minute, profile()), RegimeEvent.PumpSeen(t0 + 7 * minute, "OMNIPOD_DASH"))
        assertEquals(listOf(0, 0, 0), idsOf(samples(3), events))
    }

    @Test
    fun eventsBeforeTheFirstSampleGiveNoNewRegimeButSetTheReference() {
        val events = listOf(
            applied(t0 - 3 * hour, profile()),
            RegimeEvent.SensorChanged(t0 - 2 * hour),
            applied(t0 - hour, profile(isf = 30.0)),
        )
        // The reference is now ISF 30: a profile with ISF 30 later is no change, ISF 50 is.
        assertEquals(listOf(0, 0, 0), idsOf(samples(3), events))
        assertEquals(listOf(0, 0, 1), idsOf(samples(3), events + applied(t0 + 7 * minute, profile(isf = 50.0))))
        assertEquals(listOf(0, 0, 0), idsOf(samples(3), events + applied(t0 + 7 * minute, profile(isf = 30.0))))
    }

    @Test
    fun eventAtTheSameTimeAsASampleAppliesToThatSample() {
        assertEquals(listOf(0, 1, 1), idsOf(samples(3), listOf(RegimeEvent.SensorChanged(t0 + 5 * minute))))
    }

    @Test
    fun manyEventsInOneMinuteMakeOneNewRegime() {
        val base = t0 + 6 * minute
        val events = listOf(
            applied(t0 - hour, profile()),
            RegimeEvent.PumpSeen(t0 - hour, "OMNIPOD_DASH"),
            RegimeEvent.SensorChanged(base),
            RegimeEvent.SensorChanged(base + 1_000L),
            applied(base + 10_000L, profile(isf = 40.0)),
            applied(base + 20_000L, profile(isf = 40.0)),
            RegimeEvent.PumpSeen(base + 30_000L, "MEDTRUM_NANO"),
            RegimeEvent.SensorChanged(base + 59_000L),
        )
        val result = RegimeTimeline.assign(samples(4), events)
        assertEquals(listOf(0, 0, 1, 1), result.regimeIds)
        assertEquals(
            listOf(RegimeChange(t0 + 10 * minute, 1, setOf(RegimeCause.SENSOR, RegimeCause.PROFILE, RegimeCause.PUMP))),
            result.changes,
        )
    }

    @Test
    fun aProfileThatGoesAndComesBackBetweenTwoSamplesStillStartsANewRegime() {
        // On the safe side: the profile of 50 % may have dosed insulin in the gap, so the old rows are not reused.
        val events = listOf(
            applied(t0 - hour, profile()),
            applied(t0 + 1 * minute, profile(basal = 0.5)),
            applied(t0 + 3 * minute, profile()),
        )
        assertEquals(listOf(0, 1), idsOf(samples(2), events))
    }

    @Test
    fun hostChangeAndBaselineVersionChangeStartNewRegimes() {
        val s = samples(2) + samples(2, start = t0 + 10 * minute, host = "OPENAPS_SMB") +
            samples(2, start = t0 + 20 * minute) + samples(2, start = t0 + 30 * minute, version = 2)
        val result = RegimeTimeline.assign(s, emptyList())
        assertEquals(listOf(0, 0, 1, 1, 2, 2, 3, 3), result.regimeIds)
        assertEquals(
            listOf(setOf(RegimeCause.HOST), setOf(RegimeCause.HOST), setOf(RegimeCause.BASELINE_VERSION)),
            result.changes.map { it.causes },
        )
    }

    @Test
    fun nativeAndBootstrapRowsOfTheSameTicksGiveOneRegime() {
        // 6 ticks: each has a NATIVE row (version 3) and a bootstrap row (version 0, another host) at the same time.
        val native = samples(6, version = 3)
        val bootstrap = samples(6, host = "OPENAPS_SMB", version = 0, provenance = CorpusProvenance.RECONSTRUCTED_BDD)
        val mixed = native.zip(bootstrap).flatMap { (n, b) -> listOf(n, b) }
        val result = RegimeTimeline.assign(mixed, emptyList())
        assertEquals(List(12) { 0 }, result.regimeIds)
        assertTrue(result.changes.isEmpty())
        // The other order inside each tick gives the same result.
        assertEquals(List(12) { 0 }, idsOf(bootstrap.zip(native).flatMap { (b, n) -> listOf(b, n) }, emptyList()))
    }

    @Test
    fun aRealNativeBaselineVersionChangeStillStartsANewRegimeWithBootstrapRowsMixedIn() {
        val native = samples(3, version = 2) + samples(3, start = t0 + 15 * minute, version = 3)
        val bootstrap = samples(6, version = 0, provenance = CorpusProvenance.RECONSTRUCTED_BDD)
        val mixed = native.zip(bootstrap).flatMap { (n, b) -> listOf(n, b) }
        val result = RegimeTimeline.assign(mixed, emptyList())
        assertEquals(listOf(0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 1, 1), result.regimeIds)
        assertEquals(listOf(RegimeChange(t0 + 15 * minute, 1, setOf(RegimeCause.BASELINE_VERSION))), result.changes)
    }

    @Test
    fun theSameUnreadableProfileSetAgainStartsOnlyOneNewRegime() {
        val unreadable = profile().copy(isfBlocks = flat(Double.NaN))
        val events = listOf(
            applied(t0 - hour, profile()),
            applied(t0 + 2 * minute, unreadable),
            applied(t0 + 7 * minute, unreadable),
            applied(t0 + 12 * minute, unreadable.copy()),
        )
        val result = RegimeTimeline.assign(samples(4), events)
        assertEquals(listOf(0, 1, 1, 1), result.regimeIds)
        assertEquals(listOf(RegimeChange(t0 + 5 * minute, 1, setOf(RegimeCause.PROFILE))), result.changes)
        // Another unreadable profile, or a readable one after it, is a change again.
        val emptyIc = profile().copy(icBlocks = emptyList())
        assertEquals(listOf(0, 1, 2, 3), idsOf(samples(4), events.take(2) + applied(t0 + 7 * minute, emptyIc) + applied(t0 + 12 * minute, profile())))
    }

    @Test
    fun regimeEventTypesAreAClosedList() {
        // Insulin type and end of action, cannula, reservoir, tube, battery, temporary target: no RegimeEvent
        // exists for them, so they cannot change the id. This test pins the closed list of event types.
        val kinds = listOf<RegimeEvent>(
            applied(t0, profile()),
            RegimeEvent.PumpSeen(t0, "X"),
            RegimeEvent.SensorChanged(t0),
        ).map {
            when (it) {
                is RegimeEvent.ProfileApplied -> "profile"
                is RegimeEvent.PumpSeen       -> "pump"
                is RegimeEvent.SensorChanged  -> "sensor"
            }
        }
        assertEquals(listOf("profile", "pump", "sensor"), kinds)
    }

    @Test
    fun idsAreInTheOrderOfTheSamplesGivenAndGrowWithTime() {
        val s = samples(6)
        val events = listOf(RegimeEvent.SensorChanged(t0 + 6 * minute), RegimeEvent.SensorChanged(t0 + 16 * minute))
        val inOrder = idsOf(s, events)
        assertEquals(listOf(0, 0, 1, 1, 2, 2), inOrder)
        // Shuffled samples and events: the same id for the same sample.
        val shuffledOrder = listOf(4, 1, 5, 0, 3, 2)
        val shuffled = idsOf(shuffledOrder.map { s[it] }, events.reversed())
        assertEquals(shuffledOrder.map { inOrder[it] }, shuffled)
    }

    @Test
    fun sameInputGivesTheSameResult() {
        val s = samples(50)
        val events = (0 until 10).map { RegimeEvent.SensorChanged(t0 + it * 23 * minute) }
        assertEquals(RegimeTimeline.assign(s, events), RegimeTimeline.assign(s, events))
    }
}
