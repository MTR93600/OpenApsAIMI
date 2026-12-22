package app.aaps.plugins.source

import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TE
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.maintenance.StopsWithAaps
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.source.BgSource
import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.aapsIoDispatcher
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.BooleanNonKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.compose.preference.PreferenceSubScreenDef
import app.aaps.plugins.dexcomg6.G6GlucosePoint
import app.aaps.plugins.dexcomg6.G6ReadingListener
import app.aaps.core.interfaces.source.SensorCalibrationResult
import app.aaps.plugins.dexcomg6.G6Command
import app.aaps.plugins.dexcomg6.G6CommandOutcome
import app.aaps.plugins.dexcomg6.G6SensorCode
import app.aaps.plugins.dexcomg6.G6StatusSnapshot
import app.aaps.plugins.source.compose.DexcomG6ComposeContent
import app.aaps.plugins.source.keys.DexcomG6BooleanKey
import app.aaps.plugins.source.keys.DexcomG6LongKey
import app.aaps.plugins.source.keys.DexcomG6StringKey
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.IntKey
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Native Dexcom G6, Dexcom ONE, and Anubis BG source.
 *
 * Off unless the person turns it on. [dexcomG6Description] does not mark it as the default source.
 * The radio stays off until a 6-character transmitter id is saved.
 *
 * ⚠️ ASYNC IMPACT: [G6CgmDriver.run][app.aaps.plugins.dexcomg6.G6CgmDriver.run] blocks on a worker
 * thread started from [onStart]. [onStop] stops that driver and joins the worker. Readings are
 * inserted on [aapsIoDispatcher], not on the driver thread and not on the main thread.
 *
 * On iPhone, [DexcomG6Host.openDriver] is the first use of `G6IosPlatform`. This constructor does
 * not call it, so creating the app graph does not create `CBCentralManager`.
 *
 * On Android the radio runs under a `connectedDevice` foreground service while it is on
 * ([DexcomG6Host.setSessionServiceWanted]), and a missing Bluetooth permission is said in a
 * notification instead of failing silently.
 *
 * Display-only values (made by a calibration) are not stored, and the sensor start is written
 * once per session as a `SENSOR_CHANGE` ([DexcomG6SensorChange]).
 */
@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@IntKey(DEXCOM_G6_PLUGIN_ORDER)
@SingleIn(AppScope::class)
@Inject
class DexcomG6Plugin(
    aapsLogger: AAPSLogger,
    rh: TextResolver,
    preferences: Preferences,
    config: Config,
    notificationManager: NotificationManager,
    private val host: DexcomG6Host,
    private val persistenceLayer: PersistenceLayer,
) : AbstractBgSourcePlugin(
    pluginDescription = dexcomG6Description()
        .composeContent { _ ->
            DexcomG6ComposeContent(title = rh.gs(SourceStrings.dexcom_g6_native))
        },
    ownPreferences = DexcomG6StringKey.entries + DexcomG6BooleanKey.entries + DexcomG6LongKey.entries,
    aapsLogger,
    rh,
    preferences,
    config,
    notificationManager,
), BgSource, StopsWithAaps {

    private val life = AapsLock()
    private val scopeLock = AapsLock()

    @Volatile
    private var stopped = true

    @Volatile
    private var lastSnapshot: G6StatusSnapshot? = null

    /** Phone time of the last snapshot that carried a transmitter clock. Null when never heard. */
    private var lastHeardAtMs: Long? = null

    /** The outcome already announced, so one command never raises two notifications. */
    private var lastAnnouncedOutcome: G6CommandOutcome? = null

    @Volatile
    private var transmitterId: String = ""

    private val notices = DexcomG6NoticeGate()

    private var lastAppliedId: String? = null

    /** The sensor start being written now, so a live reading and its backfill do not both write it. */
    @Volatile
    private var sensorChangeInFlightMs: Long = 0L
    private var starting = false
    private var session: DexcomG6Session? = null
    private var scope: CoroutineScope? = null
    private var idJob: Job? = null

    private val _screen = MutableStateFlow(
        dexcomG6Screen(snapshot = null, transmitterId = "", running = false),
    )
    val screen: StateFlow<DexcomG6ScreenState> = _screen.asStateFlow()

    private val listener = object : G6ReadingListener {
        override fun onStatus(snapshot: G6StatusSnapshot) {
            lastSnapshot = snapshot
            // The phone time of the last snapshot that carried a transmitter clock. A command can
            // only be stamped from that clock, so this is the honest answer to "why is it still
            // waiting", and the screen shows it before the person presses.
            if (snapshot.transmitterTimeDexSeconds != null) lastHeardAtMs = Clock.System.now().toEpochMilliseconds()
            publishScreen()
        }

        override fun onLive(point: G6GlucosePoint, snapshot: G6StatusSnapshot) {
            lastSnapshot = snapshot
            publishScreen()
            offer(listOf(point), snapshot)
            logSensorChangeOnce(snapshot)
        }

        override fun onBackfill(points: List<G6GlucosePoint>, snapshot: G6StatusSnapshot) {
            lastSnapshot = snapshot
            publishScreen()
            offer(points, snapshot)
        }
    }

    override fun getPreferenceScreenContent(): PreferenceSubScreenDef {
        // The base screen is a PreferenceItem: only a sub-screen has items to take over.
        val base = super.getPreferenceScreenContent() as? PreferenceSubScreenDef
        return PreferenceSubScreenDef(
            key = "dexcom_g6_settings",
            title = SourceStrings.dexcom_g6_native,
            summary = SourceStrings.dexcom_g6_plugin_summary,
            items = listOf(DexcomG6StringKey.TransmitterId, DexcomG6BooleanKey.ListenOnly) + base?.items.orEmpty(),
        )
    }

    /**
     * ⚠️ ASYNC IMPACT: seeds dedup, then starts [DexcomG6Session] when the id is usable.
     * The worker is not the main thread.
     */
    override suspend fun onStart() {
        super.onStart()
        if (preferences.get(BooleanNonKey.AapsStoppedByUser)) {
            aapsLogger.info(LTag.BGSOURCE, "DEXCOM_G6_SESSION: plugin start skipped, AAPS is stopped by the user")
            return
        }
        life.withLock { stopped = false }
        seedIngest()
        watchId()
        aapsLogger.info(LTag.BGSOURCE, "DEXCOM_G6_SESSION: plugin start")
    }

    /** ⚠️ ASYNC IMPACT: stops the driver and joins the worker before this returns. */
    override suspend fun onStop() {
        life.withLock { stopped = true }
        lastHeardAtMs = null
        idJob?.cancel()
        idJob = null
        val finished = session?.stop() ?: true
        if (!finished) aapsLogger.error(LTag.BGSOURCE, "DEXCOM_G6_SESSION: driver thread did not stop")
        cancelScope()
        host.setSessionServiceWanted(false)
        notificationManager.dismiss(NotificationId.DEXCOM_G6_WARMUP)
        notificationManager.dismiss(NotificationId.DEXCOM_G6_ALERT)
        notices.clear()
        publishScreen()
        aapsLogger.info(LTag.BGSOURCE, "DEXCOM_G6_SESSION: plugin stop")
        super.onStop()
    }

    override suspend fun onAapsStop() = onStop()

    override suspend fun onAapsResume() = onStart()

    private suspend fun seedIngest() {
        val now = Clock.System.now().toEpochMilliseconds()
        val recent = try {
            persistenceLayer.getBgReadingsDataFromTime(now - DexcomG6Ingest.SEED_WINDOW_MS, true)
                .filter { it.sourceSensor == SourceSensor.DEXCOM_G6_NATIVE }
                .map { it.timestamp }
        } catch (t: Throwable) {
            aapsLogger.error(LTag.BGSOURCE, "DEXCOM_G6_BG: ingest seed query failed: ${t.message}", t)
            emptyList()
        }
        DexcomG6Ingest.seed(recent)
    }

    private fun watchId() {
        idJob?.cancel()
        idJob = ioScope()?.launch {
            preferences.observe(DexcomG6StringKey.TransmitterId).collect { raw ->
                applyTransmitterId(raw)
            }
        }
    }

    /**
     * ⚠️ ASYNC IMPACT: a changed id stops the worker and starts it again. That is on purpose.
     * Writing the new id into the store while a cycle is still committing the old Dex clock
     * would store the old transmitter's time under the new id.
     * After [DexcomG6Session.start], a stop that won the race is applied again.
     */
    private fun applyTransmitterId(raw: String) {
        val id = normalizedG6TransmitterId(raw)
        var stopRadio = false
        var startId: String? = null
        var restartId: String? = null
        life.withLock {
            if (stopped) return
            transmitterId = id
            val live = session?.isRunning() == true || starting
            if (id == lastAppliedId && (id.length != 6 || live)) return
            lastAppliedId = id
            when {
                id.length != 6 -> stopRadio = true
                live -> restartId = id
                else -> {
                    starting = true
                    startId = id
                }
            }
        }
        if (stopRadio) {
            aapsLogger.info(LTag.BGSOURCE, "DEXCOM_G6_SESSION: transmitter id is missing, radio stays off")
            session?.stop()
            host.setSessionServiceWanted(false)
            lastSnapshot = null
            lastHeardAtMs = null
        }
        val replacing = restartId
        if (replacing != null) {
            val finished = session?.stop() ?: true
            if (!finished) {
                aapsLogger.error(LTag.BGSOURCE, "DEXCOM_G6_SESSION: driver thread did not stop for the new transmitter id")
            } else if (!stopped) {
                aapsLogger.info(LTag.BGSOURCE, "DEXCOM_G6_SESSION: transmitter id changed, radio starting")
                lastSnapshot = null
                // A new transmitter has never been heard. Keeping the old contact time would keep
                // NO_CONTACT_YET from firing and offer a start before the phone has met it.
                lastHeardAtMs = null
                beforeRadioStart()
                session().start(listener, replacing)
                if (stopped) session?.stop()
            }
        }
        val toStart = startId
        if (toStart != null) {
            try {
                aapsLogger.info(LTag.BGSOURCE, "DEXCOM_G6_SESSION: radio starting")
                beforeRadioStart()
                session().start(listener, toStart)
            } finally {
                life.withLock { starting = false }
            }
            if (stopped) session?.stop()
        }
        publishScreen()
    }

    /**
     * Android: the foreground service, and a notification when the Bluetooth permission is
     * missing (the driver would only log a SecurityException on every window). iOS: nothing.
     */
    private fun beforeRadioStart() {
        host.setSessionServiceWanted(true)
        if (host.bluetoothPermissionMissing()) {
            aapsLogger.error(LTag.BGSOURCE, "DEXCOM_G6_ERROR: Bluetooth permission is missing")
            ioScope()?.launch {
                notificationManager.post(NotificationId.DEXCOM_G6_ALERT, rh.gs(SourceStrings.dexcom_g6_bluetooth_permission))
            }
        }
    }

    private fun session(): DexcomG6Session = session ?: DexcomG6Session(
        openDriver = { host.openDriver { preferences.get(DexcomG6BooleanKey.ListenOnly) } },
        onCrashed = { t ->
            aapsLogger.error(LTag.BGSOURCE, "DEXCOM_G6_ERROR: driver stopped: ${t.message}", t)
            // Without this the screen keeps radioRunning = true for ever: no callback will ever
            // run again, so RADIO_OFF could not fire and every button stayed live for a worker
            // that had died.
            publishScreen()
        },
    ).also { session = it }

    private fun offer(points: List<G6GlucosePoint>, snapshot: G6StatusSnapshot) {
        if (stopped) return
        val now = Clock.System.now().toEpochMilliseconds()
        points.filter { DexcomG6Ingest.isDisplayOnlyValue(it) }.forEach { point ->
            aapsLogger.info(
                LTag.BGSOURCE,
                "DEXCOM_G6_BG: FAIL display-only value ${point.mgDl} mg/dL not sent to AAPS (made by a calibration)",
            )
        }
        val pending = points.mapNotNull { DexcomG6Ingest.hold(it, snapshot, now) }
        if (pending.isEmpty()) return
        ioScope()?.launch {
            if (stopped) {
                pending.forEach { DexcomG6Ingest.release(it) }
                return@launch
            }
            try {
                persistenceLayer.insertCgmSourceData(Sources.Dexcom, pending.map { it.reading }, emptyList(), null)
            } catch (t: Throwable) {
                pending.forEach { DexcomG6Ingest.release(it) }
                aapsLogger.error(LTag.BGSOURCE, "DEXCOM_G6_BG: insert failed: ${t.message}", t)
            }
        }
    }

    /**
     * Writes the `SENSOR_CHANGE` of the running session once. Follows
     * [BooleanKey.BgSourceCreateSensorChange] like every other source. An event already in the
     * database near that start (for example entered by hand) is kept, and nothing is written.
     */
    private fun logSensorChangeOnce(snapshot: G6StatusSnapshot) {
        if (stopped || !preferences.get(BooleanKey.BgSourceCreateSensorChange)) return
        val now = Clock.System.now().toEpochMilliseconds()
        val logged = maxOf(preferences.get(DexcomG6LongKey.SensorChangeLoggedAt), sensorChangeInFlightMs)
        val startMs = DexcomG6SensorChange.startToLog(snapshot, now, logged) ?: return
        sensorChangeInFlightMs = startMs
        ioScope()?.launch {
            try {
                val near = persistenceLayer.getTherapyEventDataFromToTime(
                    startMs - DexcomG6SensorChange.SAME_SESSION_MS,
                    startMs + DexcomG6SensorChange.SAME_SESSION_MS,
                ).firstOrNull { it.type == TE.Type.SENSOR_CHANGE }
                if (near != null) {
                    preferences.put(DexcomG6LongKey.SensorChangeLoggedAt, startMs)
                    aapsLogger.info(LTag.BGSOURCE, "DEXCOM_G6_SESSION: sensor change already in the database, none written")
                    return@launch
                }
                val result = persistenceLayer.insertCgmSourceData(Sources.Dexcom, emptyList(), emptyList(), sensorInsertionTime = startMs)
                preferences.put(DexcomG6LongKey.SensorChangeLoggedAt, startMs)
                aapsLogger.info(
                    LTag.BGSOURCE,
                    "DEXCOM_G6_SESSION: sensor change written startMs=$startMs inserted=${result.sensorInsertionsInserted.size}",
                )
            } catch (t: Throwable) {
                sensorChangeInFlightMs = 0L
                aapsLogger.error(LTag.BGSOURCE, "DEXCOM_G6_ERROR: sensor change not written: ${t.message}", t)
            }
        }
    }

    /**
     * Asks the transmitter to start a session, with [code] from the applicator.
     *
     * The refusal is checked AGAIN here. The person saw the state of the screen, then read a
     * dialogue, then pressed: time has passed and the radio may have stopped meanwhile. This is
     * the same reason `DexcomOnePlusPlugin.calibrateSensor` re-checks its own gate.
     *
     * The command is stamped [G6Command.AT_SEND_TIME]: only the cycle that sends it knows the
     * transmitter clock.
     *
     * No SENSOR_CHANGE is written here, and none ever should be. `logSensorChangeOnce` derives it
     * from `hasSensorSession` and `sessionStartDexSeconds` of the transmitter itself. Writing one
     * from a button is the ONE+ shape, where the applicator starts the sensor and the plugin only
     * records it - transposed here it would reset a sensor age for a transmitter that received
     * nothing.
     */
    fun startSensor(code: G6SensorCode): DexcomG6CommandRequest =
        request(DexcomG6CommandAction.START) {
            G6Command.StartSensor(
                startDexSeconds = G6Command.AT_SEND_TIME,
                unixSeconds = Clock.System.now().toEpochMilliseconds() / 1000L,
                sensorCode = code,
            )
        }

    /** Asks the transmitter to stop the running session. */
    fun stopSensor(): DexcomG6CommandRequest =
        request(DexcomG6CommandAction.STOP) { G6Command.StopSensor(stopDexSeconds = G6Command.AT_SEND_TIME) }

    /**
     * The transmitter holds the calibrations, so AAPS can hand one over - the same contract the
     * Dexcom ONE+ plugin implements.
     *
     * Only true while the radio may write: in listen-only mode nothing is ever sent, so offering a
     * calibration the person believes went out would be worse than not offering it at all.
     */
    override fun calibratesInSensor(): Boolean = !preferences.get(DexcomG6BooleanKey.ListenOnly)

    /**
     * Why a calibration cannot be handed over now, already user readable, or null when it can.
     *
     * Both parameters are read. The shared calibration dialogue calls this BEFORE the person
     * confirms, so an out of range value or a prick the queue would throw away is named while it
     * can still be corrected.
     */
    override fun sensorCalibrationRefusal(glucoseMgdl: Int, bloodAtMs: Long): String? {
        val state = _screen.value
        val now = Clock.System.now().toEpochMilliseconds()
        dexcomG6CommandRefusal(state, DexcomG6CommandAction.STOP, now)
            ?.let { return rh.gs(DexcomG6CommandText.refusal(it)) }
        return dexcomG6CalibrationRefusal(state, glucoseMgdl, bloodAtMs, now)
            ?.let { rh.gs(DexcomG6CommandText.calibrationRefusal(it)) }
    }

    /**
     * Hands a fingerstick to the transmitter's own algorithm.
     *
     * [bloodAtMs] is the time of the PRICK, not of the press: `G6CommandQueue` drops a calibration
     * older than five minutes rather than send a stale one to the sensor, which would keep it for
     * the rest of its life.
     *
     * The refusal is checked again here, as `DexcomOnePlusPlugin.calibrateSensor` does: time has
     * passed since the person saw the confirmation.
     *
     * It is gated as a STOP, for one reason: a calibration needs a running session, exactly as a
     * stop does. Every other stop in the way is the same for all three commands, so a third action
     * would only duplicate the list.
     */
    override fun calibrateSensor(glucoseMgdl: Int, bloodAtMs: Long): SensorCalibrationResult {
        if (!calibratesInSensor()) return SensorCalibrationResult.NotSupported
        val state = _screen.value
        val now = Clock.System.now().toEpochMilliseconds()
        val refusal = dexcomG6CommandRefusal(state, DexcomG6CommandAction.STOP, now)
        if (refusal != null) {
            aapsLogger.debug(LTag.BGSOURCE, "DEXCOM_G6_SESSION: refused CALIBRATE ${refusal.name}")
            return SensorCalibrationResult.Refused(rh.gs(DexcomG6CommandText.refusal(refusal)))
        }
        val badValue = dexcomG6CalibrationRefusal(state, glucoseMgdl, bloodAtMs, now)
        if (badValue != null) {
            aapsLogger.debug(LTag.BGSOURCE, "DEXCOM_G6_SESSION: refused CALIBRATE ${badValue.name}")
            return SensorCalibrationResult.Refused(rh.gs(DexcomG6CommandText.calibrationRefusal(badValue)))
        }
        val queued = session?.enqueue(
            G6Command.Calibrate(
                glucoseMgDl = glucoseMgdl,
                atDexSeconds = G6Command.AT_SEND_TIME,
                measuredAtMs = bloodAtMs,
            ),
            notifyIfUndelivered = true,
        ) == true
        if (!queued) {
            aapsLogger.debug(LTag.BGSOURCE, "DEXCOM_G6_SESSION: refused CALIBRATE no driver")
            return SensorCalibrationResult.Refused(rh.gs(DexcomG6CommandText.refusal(DexcomG6CommandRefusal.RADIO_OFF)))
        }
        aapsLogger.debug(LTag.BGSOURCE, "DEXCOM_G6_SESSION: queued CALIBRATE")
        publishScreen()
        return SensorCalibrationResult.Queued
    }

    private fun request(action: DexcomG6CommandAction, build: () -> G6Command): DexcomG6CommandRequest {
        // The preference, not the cached state. publishScreen only runs on a radio callback, so
        // _screen.value can still say listen-only is off for up to a whole radio window after the
        // person switched it on, and the command would then be written to the store and never sent.
        if (preferences.get(DexcomG6BooleanKey.ListenOnly)) {
            aapsLogger.debug(LTag.BGSOURCE, "DEXCOM_G6_SESSION: refused ${action.name} LISTEN_ONLY")
            return DexcomG6CommandRequest.Refused(DexcomG6CommandRefusal.LISTEN_ONLY)
        }
        val refusal = dexcomG6CommandRefusal(_screen.value, action, Clock.System.now().toEpochMilliseconds())
        if (refusal != null) {
            aapsLogger.debug(LTag.BGSOURCE, "DEXCOM_G6_SESSION: refused ${action.name} ${refusal.name}")
            return DexcomG6CommandRequest.Refused(refusal)
        }
        val command = build()
        val queued = session?.enqueue(command, notifyIfUndelivered = true) == true
        if (!queued) {
            aapsLogger.debug(LTag.BGSOURCE, "DEXCOM_G6_SESSION: refused ${action.name} no driver")
            return DexcomG6CommandRequest.Refused(DexcomG6CommandRefusal.RADIO_OFF)
        }
        aapsLogger.debug(LTag.BGSOURCE, "DEXCOM_G6_SESSION: queued ${command.kind().name}")
        publishScreen()
        return DexcomG6CommandRequest.Queued
    }

    private fun publishScreen() {
        val state = dexcomG6Screen(
            snapshot = lastSnapshot,
            transmitterId = transmitterId,
            running = session?.isRunning() == true,
            previous = _screen.value,
            pluginStopped = stopped,
            listenOnly = preferences.get(DexcomG6BooleanKey.ListenOnly),
            commandOutcome = session?.commandOutcome() ?: G6CommandOutcome.None,
            pendingCommandKind = session?.pendingCommands()?.firstOrNull()?.kind(),
            lastHeardAtMs = lastHeardAtMs,
        )
        _screen.value = state
        if (stopped) return
        announceCommandEnd(state.commandOutcome)
        val notice = notices.onReading(state.warmup.phase, lastSnapshot?.sensorFailed == true)
        if (notice != null) ioScope()?.launch { announce(notice) }
    }

    /**
     * Posts a notification when a command ends badly, once per command.
     *
     * The shared calibration dialogue writes "Sent to the sensor" and returns as soon as the
     * command is queued, because that is all the app knows at the time. If the command is then
     * thrown away, or its answer is lost, the only trace used to be one line on the driver log
     * screen, while the user entry log still said it had been sent. A person who is told their
     * fingerstick went to the sensor, and whose fingerstick did not, cannot know to repeat it.
     */
    private fun announceCommandEnd(outcome: G6CommandOutcome) {
        if (outcome === lastAnnouncedOutcome) return
        val text = when (outcome) {
            is G6CommandOutcome.NotSent -> rh.gs(
                SourceStrings.dexcom_g6_command_not_sent,
                rh.gs(DexcomG6CommandText.waitReason(outcome.reason)),
            )

            is G6CommandOutcome.Unknown -> rh.gs(SourceStrings.dexcom_g6_command_unknown)
            else                        -> null
        }
        lastAnnouncedOutcome = outcome
        if (text == null) return
        ioScope()?.launch { notificationManager.post(NotificationId.DEXCOM_G6_ALERT, text) }
    }

    private fun announce(notice: DexcomG6Notice) {
        when (notice) {
            DexcomG6Notice.WARMUP -> {
                notificationManager.dismiss(NotificationId.DEXCOM_G6_ALERT)
                notificationManager.post(
                    NotificationId.DEXCOM_G6_WARMUP,
                    rh.gs(SourceStrings.dexcom_g6_warmup_notice),
                )
            }
            DexcomG6Notice.READY -> {
                notificationManager.dismiss(NotificationId.DEXCOM_G6_WARMUP)
                notificationManager.dismiss(NotificationId.DEXCOM_G6_ALERT)
            }
            DexcomG6Notice.SENSOR_FAILED -> {
                notificationManager.dismiss(NotificationId.DEXCOM_G6_WARMUP)
                notificationManager.post(
                    NotificationId.DEXCOM_G6_ALERT,
                    rh.gs(SourceStrings.dexcom_g6_alert_failed),
                )
            }
        }
    }

    private fun ioScope(): CoroutineScope? = scopeLock.withLock {
        if (stopped) null
        else scope ?: CoroutineScope(SupervisorJob() + aapsIoDispatcher).also { scope = it }
    }

    private fun cancelScope() {
        val current = scopeLock.withLock {
            val value = scope
            scope = null
            value
        }
        current?.cancel()
    }
}
