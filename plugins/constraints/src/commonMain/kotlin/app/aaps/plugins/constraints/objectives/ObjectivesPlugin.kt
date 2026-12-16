package app.aaps.plugins.constraints.objectives

import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.constraints.Constraint
import app.aaps.core.interfaces.constraints.Objectives
import app.aaps.core.interfaces.constraints.Objectives.Companion.AUTOSENS_OBJECTIVE
import app.aaps.core.interfaces.constraints.Objectives.Companion.AUTO_OBJECTIVE
import app.aaps.core.interfaces.constraints.Objectives.Companion.CLOSED_LOOP_OBJECTIVE
import app.aaps.core.interfaces.constraints.Objectives.Companion.EXAM_OBJECTIVE
import app.aaps.core.interfaces.constraints.Objectives.Companion.FIRST_OBJECTIVE
import app.aaps.core.interfaces.constraints.Objectives.Companion.LGS_OBJECTIVE
import app.aaps.core.interfaces.constraints.Objectives.Companion.SMB_OBJECTIVE
import app.aaps.core.interfaces.constraints.PluginConstraints
import app.aaps.core.interfaces.di.APS
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.EnforcedState
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.plugin.PluginBaseWithPreferences
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.keys.BooleanNonKey
import app.aaps.core.keys.IntNonKey
import app.aaps.core.keys.LongNonKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.icons.IcPluginObjectives
import app.aaps.plugins.constraints.ConstraintsStrings
import app.aaps.plugins.constraints.objectives.compose.ObjectivesComposeContent
import app.aaps.plugins.constraints.objectives.keys.ObjectivesBooleanComposedKey
import app.aaps.plugins.constraints.objectives.keys.ObjectivesLongComposedKey
import app.aaps.plugins.constraints.objectives.objectives.Objective
import app.aaps.plugins.constraints.objectives.objectives.Objective3
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.IntKey
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlin.jvm.JvmSuppressWildcards

@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@APS
@IntKey(840)
@SingleIn(AppScope::class)
@Inject
class ObjectivesPlugin(
    aapsLogger: AAPSLogger,
    override val rh: TextResolver,
    preferences: Preferences,
    config: Config,
    val objectives: List<@JvmSuppressWildcards Objective>,
    notificationManager: NotificationManager
) : PluginBaseWithPreferences(
    pluginDescription = PluginDescription()
        .mainType(PluginType.CONSTRAINTS)
        .composeContent { ObjectivesComposeContent() }
        .icon(IcPluginObjectives)
        .pluginName(CoreUiStrings.objectives)
        // Objectives must be present on a master and must not be switchable off. Declared even though a
        // CONSTRAINTS plugin is enabled by registration anyway (see PluginBase.enforcedState): stating the
        // rule keeps it true if the plugin's mainType ever changes, and it is what makes canToggle false so
        // the Config Builder shows a locked switch rather than a live one that does nothing.
        .enforce(EnforcedState.Enabled) { config.APS }
        .description(ConstraintsStrings.description_objectives),
    ownPreferences = ObjectivesBooleanComposedKey.entries + ObjectivesLongComposedKey.entries,
    aapsLogger, rh, preferences, notificationManager
), PluginConstraints, Objectives {

    fun reset() {
        for (objective in objectives) {
            objective.startedOn = 0
            objective.accomplishedOn = 0
        }
        preferences.put(BooleanNonKey.ObjectivesBgIsAvailableInNs, false)
        preferences.put(BooleanNonKey.ObjectivesPumpStatusIsAvailableInNS, false)
        preferences.put(IntNonKey.ObjectivesManualEnacts, 0)
        preferences.put(BooleanNonKey.ObjectivesProfileSwitchUsed, false)
        preferences.put(BooleanNonKey.ObjectivesDisconnectUsed, false)
        preferences.put(BooleanNonKey.ObjectivesReconnectUsed, false)
        preferences.put(BooleanNonKey.ObjectivesTempTargetUsed, false)
        preferences.put(BooleanNonKey.ObjectivesLoopUsed, false)
        preferences.put(BooleanNonKey.ObjectivesScaleUsed, false)
    }

    /**
     * Marks every objective as started and accomplished, for a user who declares they have run AAPS
     * before and does not want to wait out the minimum durations again (more than 76 days in all).
     *
     * This opens all of it at once: looping, closed loop, SMB, autosens, automation, the insulin
     * concentration setting, and it releases the forced low-glucose-suspend mode and its maxIOB clamp.
     * The caller is responsible for asking the user first and for writing the audit entry.
     *
     * Three details decide whether the result survives:
     * - every stored answer is marked, because [app.aaps.plugins.constraints.objectives.objectives.Objective2]
     *   re-reads its 34 exam answers on every app start and clears its own accomplished date when one of
     *   them is false. Writing the date alone would hold until the next start and then fall back.
     * - the milestone flags are set too, so the screen does not show a finished objective made of
     *   unfinished tasks.
     * - the date written is [nowMs] minus a second, because `isAccomplished` wants a date strictly in
     *   the past, and a date more than three hours in the future clears itself.
     */
    fun completeAll(nowMs: Long) {
        for (objective in objectives)
            for (task in objective.tasks)
                when (task) {
                    is Objective.ExamTask -> task.answered = true
                    is Objective.UITask   -> task.answered = true
                    else                  -> Unit
                }
        preferences.put(BooleanNonKey.ObjectivesBgIsAvailableInNs, true)
        preferences.put(BooleanNonKey.ObjectivesPumpStatusIsAvailableInNS, true)
        preferences.put(IntNonKey.ObjectivesManualEnacts, Objective3.MANUAL_ENACTS_NEEDED)
        preferences.put(BooleanNonKey.ObjectivesProfileSwitchUsed, true)
        preferences.put(BooleanNonKey.ObjectivesDisconnectUsed, true)
        preferences.put(BooleanNonKey.ObjectivesReconnectUsed, true)
        preferences.put(BooleanNonKey.ObjectivesTempTargetUsed, true)
        preferences.put(BooleanNonKey.ObjectivesLoopUsed, true)
        preferences.put(BooleanNonKey.ObjectivesScaleUsed, true)
        val stamp = nowMs - 1000
        for (objective in objectives) {
            objective.startedOn = stamp
            objective.accomplishedOn = stamp
        }
        preferences.put(LongNonKey.ObjectivesCompletedManuallyOn, nowMs)
    }

    /** When [completeAll] was used, or null. A [reset] does not clear it: it says what happened, not what is. */
    fun completedManuallyOn(): Long? = preferences.get(LongNonKey.ObjectivesCompletedManuallyOn).takeIf { it != 0L }

    fun allPriorAccomplished(position: Int): Boolean {
        var accomplished = true
        for (i in 0 until position) {
            accomplished = accomplished && objectives[i].isAccomplished
        }
        return accomplished
    }

    /**
     * Constraints interface
     */
    override fun isLoopInvocationAllowed(value: Constraint<Boolean>): Constraint<Boolean> {
        // Check if initialized
        if (objectives.isEmpty()) return value
        if (!objectives[FIRST_OBJECTIVE].isStarted)
            value.set(false, rh.gs(ConstraintsStrings.objectivenotstarted, FIRST_OBJECTIVE + 1), this)
        return value
    }

    override fun isLgsForced(value: Constraint<Boolean>): Constraint<Boolean> {
        // Check if initialized
        if (objectives.isEmpty()) return value
        if (objectives[LGS_OBJECTIVE].isStarted && !objectives[LGS_OBJECTIVE].isAccomplished)
            value.set(true, rh.gs(ConstraintsStrings.objectivenotfinished, LGS_OBJECTIVE + 1), this)
        return value
    }

    override suspend fun isClosedLoopAllowed(value: Constraint<Boolean>): Constraint<Boolean> {
        // Check if initialized
        if (objectives.isEmpty()) return value
        if (!objectives[CLOSED_LOOP_OBJECTIVE].isStarted)
            value.set(false, rh.gs(ConstraintsStrings.objectivenotstarted, CLOSED_LOOP_OBJECTIVE + 1), this)
        return value
    }

    override fun isAutosensModeEnabled(value: Constraint<Boolean>): Constraint<Boolean> {
        // Check if initialized
        if (objectives.isEmpty()) return value
        if (!objectives[AUTOSENS_OBJECTIVE].isStarted)
            value.set(false, rh.gs(ConstraintsStrings.objectivenotstarted, AUTOSENS_OBJECTIVE + 1), this)
        return value
    }

    override suspend fun isSMBModeEnabled(value: Constraint<Boolean>): Constraint<Boolean> {
        // Check if initialized
        if (objectives.isEmpty()) return value
        if (!objectives[SMB_OBJECTIVE].isStarted)
            value.set(false, rh.gs(ConstraintsStrings.objectivenotstarted, SMB_OBJECTIVE + 1), this)
        return value
    }

    override fun isAutomationEnabled(value: Constraint<Boolean>): Constraint<Boolean> {
        // Check if initialized
        if (objectives.isEmpty()) return value
        if (!objectives[AUTO_OBJECTIVE].isStarted)
            value.set(false, rh.gs(ConstraintsStrings.objectivenotstarted, AUTO_OBJECTIVE + 1), this)
        return value
    }

    override fun isConcentrationEnabled(value: Constraint<Boolean>): Constraint<Boolean> {
        if (objectives.isEmpty()) return value
        if (!objectives[EXAM_OBJECTIVE].isAccomplished) {
            value.set(false, rh.gs(ConstraintsStrings.objectivenotfinished, EXAM_OBJECTIVE + 1), this)
        }
        return value
    }

    override val size: Int get() = objectives.size
    override val accomplishedCount: Int get() = objectives.count { it.isAccomplished }

    override fun isAccomplished(index: Int) = objectives[index].isAccomplished
    override fun isStarted(index: Int): Boolean = objectives[index].isStarted
}
