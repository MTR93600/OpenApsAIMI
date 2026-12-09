package app.aaps.plugins.aps.openAPSAIMI.parity

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * What the tick still writes by itself, see section 12 decies of
 * `docs/aimi-ml-plugin/plan-coeur-rust-et-montre.md`.
 *
 * The aim is a tick that writes nothing: it gives effects back and the shell applies them. The rig
 * tells the writes the tick thread made before the tick gave its result back (`AimiRigWrites.byTick`)
 * from the writes the shell made after it. This test holds the list of what the tick itself still
 * writes ([STILL_WRITTEN_BY_THE_TICK]). The list may only get shorter.
 *
 * What the rig cannot see, and this test does not cover: a write of another thread that the tick
 * started, a write that does not go through the preferences, the storage, the key-value cache or a
 * notification service of the rig, and a part of the tick that no scenario runs.
 *
 * Robolectric is needed because the full tick loads classes that touch Android storage.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AimiTickOwnWritesTest {

    /**
     * Every file, preference, key of the key-value cache and notification the tick itself writes, in
     * any tick of any scenario, is in the list, and every entry of the list is still written.
     *
     * When this test fails because an entry is new: do not add it to the list. Let the tick give an
     * effect back instead (`AimiTickEffect`). A new scenario can show such an entry too: a part of
     * the tick that no scenario ran before. When the test fails because an entry is written no more:
     * take it out of the list.
     *
     * The test also writes what it measured to `build/reports/aimi-dose-lock/tick-own-writes.txt`,
     * with how often each entry was written and in how many scenarios.
     */
    @Test
    fun `the tick itself writes only the known files, preferences and keys`() {
        val writeCounts = sortedMapOf<String, Int>()
        val scenarioCounts = sortedMapOf<String, Int>()
        for (scenario in AimiReplayScenarios.allWithNoModelTwins) {
            val session = AimiReplayRig.record(scenario, recording = true)
            val ofScenario = scenario.ticks.indices.flatMap { tick ->
                session.preferenceWrites[tick].byTick.map { (key, _) -> "$PREFERENCE $key" } +
                    session.fileWrites[tick].byTick.map { "$FILE ${it.split(' ')[1]}" } +
                    session.keyValueWrites[tick].byTick.map { "$KEY_VALUE ${it.substringBefore(' ')}" } +
                    session.notifications[tick].byTick.map { "$NOTIFICATION $it" }
            }
            ofScenario.forEach { writeCounts.merge(it, 1, Int::plus) }
            ofScenario.toSet().forEach { scenarioCounts.merge(it, 1, Int::plus) }
        }
        // The measured list as a file, for the person who has to bring the expected list up to date.
        val file = File("build/reports/aimi-dose-lock/tick-own-writes.txt")
        file.parentFile.mkdirs()
        file.writeText(writeCounts.entries.joinToString("\n") { (entry, count) -> "$count writes in ${scenarioCounts[entry]} scenarios: $entry" })

        val seen = writeCounts.keys.toSortedSet()
        val known = STILL_WRITTEN_BY_THE_TICK.keys.toSortedSet()
        assertEquals("new entries the tick itself writes", emptyList<String>(), (seen - known).toList())
        assertEquals("entries of the list the tick itself writes no more", emptyList<String>(), (known - seen).toList())
    }

    private companion object {

        const val PREFERENCE = "preference"
        const val FILE = "file"
        const val KEY_VALUE = "keyValue"
        const val NOTIFICATION = "notification"

        const val TPO_OVERLAY = "TPO lays the values of its session over the settings and takes them away again"
        const val PREBOLUS_LATCH = "the prebolus latch keeps its times and its pending amount in preferences"

        /** What the tick itself still writes, each with the reason it is still here. */
        val STILL_WRITTEN_BY_THE_TICK: Map<String, String> = mapOf(
            "$FILE /aimi/tpo/tpo_episode_ledger.json" to "TPO keeps its episode ledger",
            "$FILE /aimi/tpo/tpo_meta.json" to "TPO keeps the end of its last session",
            "$FILE /aimi/tpo/tpo_session.json" to "TPO keeps its session",
            "$KEY_VALUE AimiAdvisorHistory/history_log" to "TPO adds to its action history",
            "$NOTIFICATION TpoNotifications.cancel SESSION_STARTED" to "TPO takes its own notification away",
            "$NOTIFICATION TpoNotifications.show SESSION_ENDED" to "TPO shows its own notification",
            "$NOTIFICATION TpoNotifications.show SESSION_STARTED" to "TPO shows its own notification",
            "$PREFERENCE aimi_context_storage" to "ContextManager saves the list when an intent has run out",
            "$PREFERENCE aimi_pkpd_pace_migrated" to "the PK/PD bounds note a migration in the first tick after a start",
            "$PREFERENCE aimi_pkpd_pragmatic_relief_min_factor" to TPO_OVERLAY,
            "$PREFERENCE aimi_priority_max_iob_extra_u" to TPO_OVERLAY,
            "$PREFERENCE aimi_priority_max_iob_factor" to TPO_OVERLAY,
            "$PREFERENCE aimi_red_carpet_restore_threshold" to TPO_OVERLAY,
            "$PREFERENCE aimi_smb_tail_damping" to TPO_OVERLAY,
            "$PREFERENCE autodrive_max_basal" to TPO_OVERLAY,
            "$PREFERENCE key_aimi_pkpd_pragmatic_relief_enabled" to TPO_OVERLAY,
            "$PREFERENCE key_oaps_aimi_dinner_factor" to TPO_OVERLAY,
            "$PREFERENCE key_oaps_aimi_lunch_factor" to TPO_OVERLAY,
            "$PREFERENCE key_openapsaimi_high_bg_max_smb" to TPO_OVERLAY,
            "$PREFERENCE key_openapsaimi_max_smb" to TPO_OVERLAY,
            "$PREFERENCE oa_aimi_last_legacy_prebolus_time_ms" to PREBOLUS_LATCH,
            "$PREFERENCE oa_aimi_last_legacy_second_prebolus_time_ms" to PREBOLUS_LATCH,
            "$PREFERENCE oa_aimi_last_prebolus_time_ms" to PREBOLUS_LATCH,
            "$PREFERENCE oa_aimi_pending_legacy_prebolus_expiry_ms" to PREBOLUS_LATCH,
            "$PREFERENCE oa_aimi_pending_legacy_prebolus_unit_milli" to PREBOLUS_LATCH,
            "$PREFERENCE openapsma_max_basal" to TPO_OVERLAY,
        )
    }
}
