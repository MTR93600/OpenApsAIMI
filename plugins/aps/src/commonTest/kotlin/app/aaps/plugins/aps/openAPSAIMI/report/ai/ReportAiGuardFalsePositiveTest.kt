package app.aaps.plugins.aps.openAPSAIMI.report.ai

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The guard must refuse an invented number and nothing else.
 *
 * On 2026-12-22 the report card on a phone showed only "the AI text is hidden: it used numbers
 * that are not in the report". Two causes were found, both in this code and neither in the model:
 *
 * 1. The prompt writes evidence paths as `INPUT.derived.x` fifteen times, while
 *    `ReportNumberGuard.valueAt` resolves the first segment against the root of the input, which
 *    has no `INPUT` key. Every prefixed path failed. `ReportPlanGuard.section` also read `INPUT`
 *    as the section of all of them, so two correct causes collided as well, and the refusal text
 *    of `ReportPlanGuard` ordered the model to use that same spelling on the retry.
 * 2. Any number followed by "hours" or "heures" was read as an hour of the day, although the
 *    input carries five counts of hours. A true sentence was refused with "the number is not in
 *    the input" while the number was in the input.
 *
 * Hand-made inputs only: no real person's data.
 */
class ReportAiGuardFalsePositiveTest {

    private val input: JsonObject = buildJsonObject {
        putJsonObject("thresholds") {
            put("low_mgdl", 70)
            put("high_mgdl", 180)
        }
        putJsonObject("glucose") {
            put("time_in_range_pct", 68.4)
            put("time_low_pct", 2.5)
        }
        putJsonObject("derived") {
            put("smb_share_of_total_pct", 41.0)
        }
        putJsonObject("body") {
            putJsonObject("declared_stress") {
                put("stress_hours", 12)
                put("stress_hours_above_180", 7)
            }
            putJsonObject("sleep") {
                put("short_nights", 10)
            }
        }
    }

    private val allowed = ReportNumberGuard.allowed(input)

    // ----- the `INPUT.` prefix -----

    @Test
    fun a_prefixed_evidence_path_resolves_exactly_like_a_bare_one() {
        val bare = ReportNumberGuard.checkEvidence(
            "causes[0]",
            ReportAiCause("time in range", 68.4, "glucose.time_in_range_pct"),
            input,
        )
        val prefixed = ReportNumberGuard.checkEvidence(
            "causes[0]",
            ReportAiCause("time in range", 68.4, ReportAiPrompt.normalizePath("INPUT.glucose.time_in_range_pct")),
            input,
        )
        assertNull(bare, "the bare path must pass")
        assertNull(prefixed, "the prefixed path must pass the same way")
    }

    @Test
    fun a_prefixed_path_keeps_its_own_section() {
        assertEquals("derived", ReportPlanGuard.section(ReportAiPrompt.normalizePath("INPUT.derived.smb_share_of_total_pct")))
        assertEquals("body.sleep", ReportPlanGuard.section(ReportAiPrompt.normalizePath("INPUT.body.sleep.short_nights")))
    }

    @Test
    fun two_prefixed_causes_on_two_sections_do_not_collide() {
        val a = ReportPlanGuard.section(ReportAiPrompt.normalizePath("INPUT.derived.smb_share_of_total_pct"))
        val b = ReportPlanGuard.section(ReportAiPrompt.normalizePath("INPUT.glucose.time_low_pct"))
        assertTrue(a != b, "both read as '$a', which is the collision that masked the card")
    }

    @Test
    fun an_invented_path_is_still_refused_with_or_without_the_prefix() {
        assertNotNull(
            ReportNumberGuard.checkEvidence(
                "causes[0]",
                ReportAiCause("made up", 1.0, "glucose.no_such_key"),
                input,
            ),
        )
        assertNotNull(
            ReportNumberGuard.checkEvidence(
                "causes[0]",
                ReportAiCause("made up", 1.0, ReportAiPrompt.normalizePath("INPUT.glucose.no_such_key")),
                input,
            ),
            "stripping the prefix must not let an invented path through",
        )
    }

    // ----- counts of hours -----

    @Test
    fun a_count_of_hours_the_input_holds_is_accepted() {
        val issues = ReportNumberGuard.checkText("summary", "7 heures sur 12 au-dessus de 180 mg/dL.", allowed)
        assertTrue(issues.isEmpty(), "was $issues")
    }

    @Test
    fun an_hour_of_the_day_that_is_not_in_the_input_is_still_refused() {
        val issues = ReportNumberGuard.checkText("summary", "A 21 heures.", allowed)
        assertTrue(issues.isNotEmpty(), "21 is neither an hour of the input nor a count of hours")
    }

    @Test
    fun a_count_of_hours_the_input_does_not_hold_is_still_refused() {
        val issues = ReportNumberGuard.checkText("summary", "9 heures au-dessus de 180.", allowed)
        assertTrue(issues.isNotEmpty(), "9 is not one of the counts of this input")
    }
}
