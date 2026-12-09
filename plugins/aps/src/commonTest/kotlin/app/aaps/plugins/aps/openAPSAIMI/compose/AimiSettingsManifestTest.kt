package app.aaps.plugins.aps.openAPSAIMI.compose

import app.aaps.core.keys.AimiRetiredSettings
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.StringKey
import app.aaps.core.keys.interfaces.PreferenceKey
import app.aaps.core.keys.interfaces.StringPreferenceKey
import app.aaps.plugins.aps.openAPSAIMI.keys.AimiLongKey
import app.aaps.plugins.aps.openAPSAIMI.keys.AimiStringKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The tests that keep the AIMI settings honest.
 *
 * They exist because of one real defect: `aimi_isf_fusion_max_change_per_tick` had a slider in
 * `PkpdExpertSettingsContent`, that function was called from nowhere, and nothing in the build
 * complained. Four rules now break the build instead:
 *
 * 1. completeness: every AIMI key is in the manifest, exactly once.
 * 2. reachability: every classified key is in a section of a content the navigation reaches.
 * 3. consistency: a key's level is the lowest level that offers it, and a field list holds only
 *    keys of its own level.
 * 4. the exemption lists never grow.
 *
 * A fifth rule sits beside these: exactly the keys holding a credential or a phone number are
 * marked [AimiSettingEntry.secret], so the future audit screen never prints one.
 */
class AimiSettingsManifestTest {

    /**
     * Size the [AimiSettingsManifest.UNCLASSIFIED] set may never pass.
     *
     * Lower it when keys leave the set. Never raise it.
     */
    private val unclassifiedCeiling = 0

    /**
     * The exact keys [AimiSettingsManifest.REACHABILITY_DEBT] may hold.
     *
     * A ceiling on the size alone lets one key be swapped for another without the test noticing:
     * a key could leave the list while an unrelated one quietly entered it, keeping the count the
     * same. Pinning the membership means any change to the list shows up as a diff here. Lower it
     * (remove the key below too) when a key is put on a screen. Never add a key that is not
     * already unreachable: a new key must be reachable on the day it is written.
     */
    private val expectedReachabilityDebt: Set<String> = setOf(
        // Step S2 took 19 keys out: 11 nothing reads (now in DEAD_KEYS) and 8 that got a row.
        BooleanKey.OApsAIMIEffectiveIobReleaseEnabled.key,
        BooleanKey.OApsAIMIEnableStepsFromWatch.key,
        BooleanKey.AimiPhoneStepsSyncEnable.key,
        BooleanKey.AimiHealthConnectStepsEnable.key,
        BooleanKey.OApsAIMIHyperDroppingExemptEnabled.key,
        BooleanKey.OApsAIMILoopExclusiveInvocationEnabled.key,
        BooleanKey.OApsAIMIMealHyperBypassEnabled.key,
        BooleanKey.OApsAIMIPredictionAuthorityEnabled.key,
        BooleanKey.OApsAIMIT3cPhysioInformedEnabled.key,
        BooleanKey.AimiCosineGateEnabled.key,
        DoubleKey.AimiCosineGateAlpha.key,
        DoubleKey.AimiCosineGateMinDataQuality.key,
        DoubleKey.AimiCosineGateMinSensitivity.key,
        DoubleKey.AimiCosineGateMaxSensitivity.key,
        IntKey.AimiCosineGateMaxPeakShift.key,
        DoubleKey.AimiUamConfidence.key,
        StringKey.AimiTuningContextSelection.key,
        // The context module's own setting. It came into scope when `isAimiScoped` was taught to read
        // its named list, and its screen is a standalone activity outside the settings tree this
        // manifest models. Listed here on purpose: the debt is pinned name by name, so nothing joins
        // it without being written down. Step S3 deleted the five context credential keys that were
        // here too (nothing read them).
        StringKey.ContextMode.key,
    )

    // ---------------------------------------------------------------- 1. completeness

    @Test
    fun `every AIMI key is in the manifest exactly once`() {
        val scoped = AimiSettingsManifest.scopedKeys.map { it.key }
        val declared = AimiSettingsManifest.entries.map { it.key.key }

        assertEquals(declared.size, declared.toSet().size, "duplicates in " + declared)

        val missing = scoped - declared.toSet() - AimiSettingsManifest.UNCLASSIFIED - AimiSettingsManifest.DEAD_KEYS -
            AimiSettingsManifest.INTERNAL_STATE
        assertEquals(emptyList<Any>(), missing.toList())

        val unknown = declared.toSet() - scoped.toSet()
        assertEquals(emptyList<Any>(), unknown.toList())
    }

    @Test
    fun `the manifest holds no key that is also exempt as unclassified`() {
        val declared = AimiSettingsManifest.entries.map { it.key.key }.toSet()
        assertEquals(emptyList<Any>(), declared.intersect(AimiSettingsManifest.UNCLASSIFIED).toList())
    }

    @Test
    fun `the manifest holds no key that is also marked dead`() {
        val declared = AimiSettingsManifest.entries.map { it.key.key }.toSet()
        assertEquals(emptyList<Any>(), declared.intersect(AimiSettingsManifest.DEAD_KEYS).toList())
    }

    // ---------------------------------------------------------------- 2. reachability

    @Test
    fun `every classified key is reachable from a routed screen`() {
        val unreachable = AimiSettingsManifest.entries
            // A key only USER, SLIDER or PRESET may write is the one kind of value a person can
            // own. A key only the loop writes, or only bookkeeping, is runtime state and needs no
            // screen. A key the loop rewrites AND the person owns — max SMB is the example — stays
            // in scope: losing its screen is exactly the failure this test exists to catch.
            .filter { it.userOwned }
            .map { it.key.key }
            .filterNot { it in AimiSettingsManifest.REACHABILITY_DEBT }
            .filterNot { it in reachableKeyStrings() }

        assertEquals(emptyList<Any>(), unreachable.toList())
    }

    @Test
    fun `no SIMPLE key sits in the reachability debt`() {
        // A SIMPLE key is the person's own therapy value or a hard safety limit. If it has no
        // screen, it is not "debt to pay down later" — it is the exact defect this manifest exists
        // to catch, so it must be fixed in the same change that classifies it SIMPLE.
        val simpleInDebt = AimiSettingsManifest.REACHABILITY_DEBT
            .mapNotNull { AimiSettingsManifest.entryForKeyString(it) }
            .filter { it.level == AimiSettingsLevel.SIMPLE }
            .map { it.key.key }

        assertEquals(emptyList<Any>(), simpleInDebt.toList())
    }

    @Test
    fun `isf fusion keys are reachable regression for the unrouted expert content`() {
        // The defect: PkpdExpertSettingsContent was never called, so these three keys were
        // stored but could not be corrected. If EXPERT stops being routed, this test fails.
        val isfFusionKeys = listOf(
            DoubleKey.OApsAIMIIsfFusionMinFactor.key,
            DoubleKey.OApsAIMIIsfFusionMaxFactor.key,
            DoubleKey.OApsAIMIIsfFusionMaxChangePerTick.key,
        )
        val reachable = reachableKeyStrings()
        assertTrue(reachable.containsAll(isfFusionKeys), "not reachable: " + (isfFusionKeys - reachable))
    }

    @Test
    fun `the expert level of the guided PK PD screen is routed`() {
        assertTrue(PkpdSettingsLevel.EXPERT in AimiSettingsScreens.pkpdLevels)
        assertTrue(AimiSettingsContentId.PkpdExpert in AimiSettingsScreens.routedContents)
    }

    @Test
    fun `each PK PD level draws its own content and not another one`() {
        // This is the defect the whole manifest exists for: the screen used to send EXPERT to the
        // advanced content, and nothing could see it. `AimiPkpdSettingsScreen` now reads this map to
        // choose what to draw, so sending a level to the wrong content fails here AND changes the
        // screen. A test that only checked "EXPERT appears somewhere" passed while the bug was live.
        assertEquals(
            mapOf(
                PkpdSettingsLevel.SIMPLE to AimiSettingsContentId.PkpdSimple,
                PkpdSettingsLevel.ADVANCED to AimiSettingsContentId.PkpdAdvanced,
                PkpdSettingsLevel.EXPERT to AimiSettingsContentId.PkpdExpert,
            ),
            AimiSettingsScreens.pkpdContentByLevel,
        )
    }

    @Test
    fun `every PK PD level the tab row offers has a content to draw`() {
        // The tab row is built from `pkpdLevels`. A level offered with no content would draw an empty
        // screen, which is how an orphaned content hides.
        val missing = AimiSettingsScreens.pkpdLevels
            .filterNot { AimiSettingsScreens.pkpdContentByLevel.containsKey(it) }
        assertEquals(emptyList<Any>(), missing.toList())
    }

    @Test
    fun `every section names a content the navigation reaches`() {
        val orphans = AimiSettingsScreens.sections
            .filterNot { it.content in AimiSettingsScreens.routedContents }
            .map { it.id }

        assertEquals(emptyList<Any>(), orphans.toList())
    }

    // ---------------------------------------------------------------- 3. consistency

    @Test
    fun `a key level is the lowest level that offers it`() {
        val wrong = mutableListOf<String>()
        sectionLevelsByKeyString().forEach { (keyString, levels) ->
            val entry = AimiSettingsManifest.entryForKeyString(keyString) ?: return@forEach
            val lowest = levels.min()
            if (lowest != entry.level) {
                wrong += "$keyString is ${entry.level} but its lowest section is $lowest"
            }
        }
        assertEquals(emptyList<Any>(), wrong.toList())
    }

    @Test
    fun `a field list holds only keys of its own level`() {
        val wrong = mutableListOf<String>()
        AimiSettingsScreens.sections
            .filter { it.kind == AimiSettingsSectionKind.FIELDS }
            .forEach { section ->
                section.keys.forEach { key ->
                    val level = AimiSettingsManifest.levelOf(key)
                    if (level != section.level) {
                        wrong += "${section.id} is ${section.level} but ${key.key} is $level"
                    }
                }
            }
        assertEquals(emptyList<Any>(), wrong.toList())
    }

    @Test
    fun `a field list holds only keys a preference screen can show`() {
        val wrong = AimiSettingsScreens.sections
            .filter { it.kind == AimiSettingsSectionKind.FIELDS }
            .flatMap { section -> section.keys.map { section.id to it } }
            .filterNot { (_, key) -> key is PreferenceKey }
            .map { (sectionId, key) -> "$sectionId holds ${key.key}" }

        assertEquals(emptyList<Any>(), wrong.toList())
    }

    @Test
    fun `every key of a section is in the manifest`() {
        val unknown = AimiSettingsScreens.sections
            .flatMap { it.keys }
            .filter { AimiSettingsManifest.entryFor(it) == null }
            .map { it.key }

        assertEquals(emptyList<Any>(), unknown.toList())
    }

    @Test
    fun `section ids are unique`() {
        val ids = AimiSettingsScreens.sections.map { it.id }
        assertEquals(ids.size, ids.toSet().size, "duplicates in " + ids)
    }

    // ---------------------------------------------------------------- internal state (step P3)

    /**
     * The learned PK/PD DIA and peak are what the learner found, not settings. Step P3 took them out
     * of the settings tiers: they stay keys (so a backup still restores them and the stored value is
     * kept), but no entry gives them a level and no screen or audit row shows them.
     */
    @Test
    fun `the learned PK PD state is internal and has no settings entry`() {
        val learned = setOf(DoubleKey.OApsAIMIPkpdStateDiaH.key, DoubleKey.OApsAIMIPkpdStatePeakMin.key)
        assertTrue(AimiSettingsManifest.INTERNAL_STATE.containsAll(learned))
        val declared = AimiSettingsManifest.entries.map { it.key.key }.toSet()
        assertEquals(emptyList<Any>(), declared.intersect(AimiSettingsManifest.INTERNAL_STATE).toList())
    }

    /**
     * Step S3: the values the loop and the meal advisor keep for themselves are internal state too. They
     * keep their storage names (the 20-minute SMB spacing and the carry-forward prebolus survive a
     * restart), but no settings page, no Expert page and no audit row shows them.
     */
    @Test
    fun `the runtime state of the loop and the meal advisor is internal state`() {
        assertEquals(
            setOf(
                DoubleKey.OApsAIMIPkpdStateDiaH.key,
                DoubleKey.OApsAIMIPkpdStatePeakMin.key,
                BooleanKey.OApsAIMIMealAdvisorTrigger.key,
                DoubleKey.OApsAIMILastEstimatedCarbs.key,
                DoubleKey.OApsAIMILastEstimatedCarbTime.key,
                AimiLongKey.LastPrebolusTime.key,
                AimiLongKey.LastLegacyPrebolusTime.key,
                AimiLongKey.LastLegacySecondPrebolusTime.key,
                AimiLongKey.PendingLegacyPrebolusUnitMilli.key,
                AimiLongKey.PendingLegacyPrebolusExpiry.key,
                StringKey.OApsAIMIContextStorage.key,
                AimiLongKey.EndometriosisFlareStartedAt.key,
            ),
            AimiSettingsManifest.INTERNAL_STATE,
        )
    }

    @Test
    fun `no setting is written by the loop alone`() {
        // A value only code writes is internal state, not a setting: it belongs in INTERNAL_STATE, with
        // no entry, so it can never get a row or a reset button.
        val loopOnly = AimiSettingsManifest.entries.filter { it.writers == setOf(AimiSettingsWriter.LOOP) }.map { it.key.key }
        assertEquals(emptyList<Any>(), loopOnly)
    }

    // ---------------------------------------------------------------- dead keys (step S3)

    @Test
    fun `no dead key is left`() {
        // Step S3 deleted every other dead key, step S3b wired or deleted the seven of the protected
        // families, and step D1 deleted the xDrip one minute switch (owner decisions 2026-11-15).
        assertEquals(emptySet<String>(), AimiSettingsManifest.DEAD_KEYS)
    }

    @Test
    fun `the xDrip one minute switch is retired under its storage name`() {
        // Owner decision of step D1: its reader was lost in the port and every xDrip user keeps all
        // readings, so the key is deleted and its stored value is removed.
        assertTrue("key_use_Aimi_xdripOM" in AimiRetiredSettings.storageNames)
    }

    @Test
    fun `the wired protected keys are user settings`() {
        listOf(BooleanKey.AimiPhysioSleepDataEnable, BooleanKey.AimiPhysioHRVDataEnable, IntKey.AimiEndometriosisFlareDuration).forEach {
            assertEquals(setOf(AimiSettingsWriter.USER), AimiSettingsManifest.entries.single { entry -> entry.key.key == it.key }.writers, it.key)
        }
    }

    @Test
    fun `the flare start time is internal state`() {
        assertTrue(AimiLongKey.EndometriosisFlareStartedAt.key in AimiSettingsManifest.INTERNAL_STATE)
    }

    @Test
    fun `the deleted protected keys are retired under their storage names`() {
        listOf("aimi_physio_debug_logs", "aimi_physio_llm_provider", "aimi_endo_suppression", "oa_aimi_pregnancy_due_date_ms")
            .forEach { assertTrue(it in AimiRetiredSettings.storageNames, it) }
        // The copy of the old due date writes this name: it must stay the due date text key.
        assertEquals(AimiStringKey.PregnancyDueDateString.key, AimiRetiredSettings.PREGNANCY_DUE_DATE_TEXT)
    }

    @Test
    fun `a deleted key does not come back under its storage name`() {
        val current = (BooleanKey.entries + DoubleKey.entries + IntKey.entries + StringKey.entries).map { it.key }.toSet() +
            AimiStringKey.entries.map { it.key } + AimiLongKey.entries.map { it.key }
        assertEquals(emptyList<Any>(), AimiRetiredSettings.storageNames.filter { it in current })
        assertEquals(AimiRetiredSettings.storageNames.size, AimiRetiredSettings.storageNames.toSet().size)
    }

    // ---------------------------------------------------------------- levels (owner decision, S1 review)

    @Test
    fun `age and due date are SIMPLE because they are on the Essentials page`() {
        assertEquals(AimiSettingsLevel.SIMPLE, AimiSettingsManifest.levelOf(IntKey.OApsAIMINightGrowthAgeYears))
        assertEquals(AimiSettingsLevel.SIMPLE, AimiSettingsManifest.levelOf(AimiStringKey.PregnancyDueDateString))
    }

    @Test
    fun `internal state is in scope and is on no screen`() {
        val scoped = AimiSettingsManifest.scopedKeys.map { it.key }.toSet()
        assertTrue(scoped.containsAll(AimiSettingsManifest.INTERNAL_STATE))
        val onScreen = AimiSettingsScreens.sections.flatMap { section -> section.keys.map { it.key } }.toSet()
        assertEquals(emptyList<Any>(), onScreen.intersect(AimiSettingsManifest.INTERNAL_STATE).toList())
    }

    @Test
    fun `internal state is neither dead nor unclassified nor debt`() {
        val other = AimiSettingsManifest.DEAD_KEYS + AimiSettingsManifest.UNCLASSIFIED + AimiSettingsManifest.REACHABILITY_DEBT
        assertEquals(emptyList<Any>(), other.intersect(AimiSettingsManifest.INTERNAL_STATE).toList())
    }

    // ---------------------------------------------------------------- 4. the lists only shrink

    @Test
    fun `the exemption lists never grow`() {
        assertTrue(AimiSettingsManifest.UNCLASSIFIED.size <= unclassifiedCeiling)
        assertEquals(expectedReachabilityDebt, AimiSettingsManifest.REACHABILITY_DEBT)
    }

    @Test
    fun `no loop written key sits in the reachability debt`() {
        // A key NOTHING but the loop writes is runtime state. It is exempt by its writer, not by the
        // list, so putting it in the list would hide the list's real size.
        val loopKeys = AimiSettingsManifest.entries
            .filter { it.writers == setOf(AimiSettingsWriter.LOOP) }
            .map { it.key.key }
            .filter { it in AimiSettingsManifest.REACHABILITY_DEBT }

        assertEquals(emptyList<Any>(), loopKeys.toList())
    }

    @Test
    fun `every key in the reachability debt is really unreachable`() {
        val reachable = reachableKeyStrings()
        val stale = AimiSettingsManifest.REACHABILITY_DEBT.filter { it in reachable }

        assertEquals(emptyList<Any>(), stale.toList())
    }

    // ---------------------------------------------------------------- secret keys

    @Test
    fun `every password key in scope is marked secret`() {
        // Derived, not copied. `isPassword` and `isPin` are the platform's own statement that a value
        // must never be shown, and the manifest must agree with them rather than keep a second list
        // that can drift. The first version of this test read only `StringKey` and only `isPassword`,
        // so it passed while the remote-control PIN (an `AimiStringKey`, `isPin = true`) and the Oura
        // token were rendered in clear on the audit screen. It now reads the INTERFACE, which covers
        // every string key enum, present and future.
        val passwordKeys = AimiSettingsManifest.scopedKeys
            .filterIsInstance<StringPreferenceKey>()
            .filter { it.isPassword || it.isPin }
            .map { it.key }
            .toSet()
        val notMarked = passwordKeys.filterNot { AimiSettingsManifest.entryForKeyString(it)?.secret == true }

        assertEquals(emptyList<Any>(), notMarked.toList())
    }

    @Test
    fun `only the keys holding a credential or a phone number are marked secret`() {
        val expectedSecretKeys = setOf(
            StringKey.AimiAdvisorOpenAIKey.key,
            StringKey.AimiAdvisorGeminiKey.key,
            StringKey.AimiAdvisorDeepSeekKey.key,
            StringKey.AimiAdvisorClaudeKey.key,
            StringKey.AimiEmergencySosPhone.key,
            StringKey.AimiEmergencySosPhone2.key,
            // Declared by the keys themselves (`isPin` / `isPassword`), not by the manifest.
            AimiStringKey.RemoteControlPin.key,
            AimiStringKey.OuraPersonalAccessToken.key,
        )
        val actualSecretKeys = AimiSettingsManifest.entries
            .filter { it.secret }
            .map { it.key.key }
            .toSet()

        assertEquals(expectedSecretKeys, actualSecretKeys)
    }

    // ---------------------------------------------------------------- helpers

    private fun reachableKeyStrings(): Set<String> =
        AimiSettingsScreens.sections
            .filter { it.content in AimiSettingsScreens.routedContents }
            .flatMap { section -> section.keys.map { it.key } }
            .toSet()

    private fun sectionLevelsByKeyString(): Map<String, List<AimiSettingsLevel>> {
        val levels = mutableMapOf<String, MutableList<AimiSettingsLevel>>()
        AimiSettingsScreens.sections.forEach { section ->
            section.keys.forEach { key ->
                levels.getOrPut(key.key) { mutableListOf() } += section.level
            }
        }
        return levels
    }
}
