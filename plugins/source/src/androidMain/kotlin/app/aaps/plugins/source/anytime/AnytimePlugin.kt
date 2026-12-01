package app.aaps.plugins.source.anytime

import android.Manifest
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.PermissionGroup
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.source.BgSource
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.keys.interfaces.withClick
import app.aaps.core.ui.compose.icons.IcGenericCgm
import app.aaps.core.ui.compose.preference.PreferenceSubScreenDef
import app.aaps.plugins.source.AbstractBgSourcePlugin
import app.aaps.plugins.source.R
import app.aaps.plugins.source.keys.AnytimeIntentKey
import app.aaps.plugins.source.keys.AnytimeStringKey
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.IntKey
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

enum class AnytimeSensorModelOption(
    val family: AnytimeConstants.Family,
    val title: String,
    val subtitle: String,
    val defaultPrefix: String,
) {
    AUTO(
        family = AnytimeConstants.Family.UNKNOWN,
        title = "Automático (BLE / QR)",
        subtitle = "Detecta a família pelo anúncio Bluetooth ou pelo QR Code",
        defaultPrefix = "",
    ),
    CT5(
        family = AnytimeConstants.Family.CT5,
        title = "Anytime CT5",
        subtitle = "Série Anytime (40 min aquecimento • 15–16 dias)",
        defaultPrefix = "Anytime",
    ),
    CT4(
        family = AnytimeConstants.Family.CT4,
        title = "Anytime CT4",
        subtitle = "Prefixo SN72–SN90 (60 min aquecimento • 15 dias)",
        defaultPrefix = "SN72",
    ),
    CT3_PLUS(
        family = AnytimeConstants.Family.CT3_PLUS,
        title = "Anytime CT3-Plus",
        subtitle = "Prefixo SN56–SN70 (60 min aquecimento • 14 dias)",
        defaultPrefix = "SN56",
    ),
    CT3(
        family = AnytimeConstants.Family.CT3,
        title = "Anytime CT3",
        subtitle = "Prefixo SN16 (60 min aquecimento • 14 dias)",
        defaultPrefix = "SN16",
    ),
    CT3_YUWELL(
        family = AnytimeConstants.Family.CT3_YUWELL,
        title = "Anytime CT3-Yuwell",
        subtitle = "Prefixo SN26–SN46 (60 min aquecimento • 14 dias)",
        defaultPrefix = "SN26",
    ),
    CT3_ULTRASONIC(
        family = AnytimeConstants.Family.CT3_ULTRASONIC,
        title = "Anytime CT3-Ultrasonic",
        subtitle = "Prefixo SN17–SN98 (60 min aquecimento • 14 dias)",
        defaultPrefix = "SN17",
    ),
    CT2_5(
        family = AnytimeConstants.Family.CT2_5,
        title = "Anytime CT2.5",
        subtitle = "Prefixo SN30–SN40 (60 min aquecimento • 14 dias)",
        defaultPrefix = "SN30",
    ),
    CT2(
        family = AnytimeConstants.Family.CT2,
        title = "Anytime CT2 (Legado)",
        subtitle = "Prefixo SN04–SN52 • Protocolo legado 0xFFF0",
        defaultPrefix = "SN04",
    ),
}

@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@IntKey(486)
@SingleIn(AppScope::class)
@Inject
class AnytimePlugin(
    rh: ResourceHelper,
    private val logger: AAPSLogger,
    preferences: Preferences,
    config: Config,
    private val context: Context,
    rxBus: RxBus,
    notificationManager: NotificationManager,
) : AbstractBgSourcePlugin(
    PluginDescription()
        .mainType(PluginType.BGSOURCE)
        .icon(IcGenericCgm)
        .pluginName(TextRef.AndroidRes(R.string.anytime))
        .preferencesVisibleInSimpleMode(true)
        .description(TextRef.AndroidRes(R.string.description_source_anytime)),
    ownPreferences = listOf(AnytimeIntentKey.Status),
    logger, rh, preferences, config, notificationManager
), BgSource {

    var snapshotState by mutableStateOf(AnytimeDriverSnapshot())
        private set

    var uiTick by mutableIntStateOf(0)
        private set

    var selectedModel by mutableStateOf(AnytimeSensorModelOption.AUTO)
        private set

    var isStartScreenOpen by mutableStateOf(false)
        private set

    var isQrScannerOpen by mutableStateOf(false)
        private set

    var lastQrStatusMessage by mutableStateOf<String?>(null)
        private set

    init {
        pluginDescription.composeContent { _ ->
            AnytimePluginComposeContent(
                title = rh.gs(R.string.anytime),
                plugin = this@AnytimePlugin,
            )
        }
    }

    private val bleManager = AnytimeBleManager(
        context = context,
        onReading = { reading ->
            logger.debug(
                LTag.CORE,
                "Anytime reading sensor=${reading.sensorId} id=${reading.glucoseId} mgdl=${reading.glucoseMgdl} backfill=${reading.isBackfill}"
            )
            runCatching {
                val sendMethod = rxBus.javaClass.methods.firstOrNull { method ->
                    method.name == "send" && method.parameterCount == 1
                }
                val paramType = sendMethod?.parameterTypes?.firstOrNull()
                if (paramType != null && paramType.isInstance(reading)) {
                    sendMethod.invoke(rxBus, reading)
                }
            }
        },
        onStateChanged = { snap ->
            snapshotState = snap
            uiTick++
        },
    )

    override fun requiredPermissions(): List<PermissionGroup> = listOf(
        PermissionGroup(
            permissions = listOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
            ),
            rationaleTitle = TextRef.AndroidRes(R.string.anytime_bt_permission_title),
            rationaleDescription = TextRef.AndroidRes(R.string.anytime_bt_permission_description),
        )
    )

    override fun getPreferenceScreenContent() = PreferenceSubScreenDef(
        key = "anytime_settings",
        title = TextRef.AndroidRes(R.string.anytime),
        summary = TextRef.AndroidRes(R.string.description_source_anytime),
        items = listOf(
            AnytimeIntentKey.Status.withClick {
                context.startActivity(
                    Intent(context, AnytimeStatusActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        ),
        icon = pluginDescription.icon,
    )

    fun savedSensorId(): String =
        preferences.get(AnytimeStringKey.SensorId).trim().uppercase()

    fun savedQrCode(): String =
        preferences.get(AnytimeStringKey.QrCode).trim()

    fun getConnectionLogText(): String = bleManager.getConnectionLogText()

    fun clearConnectionLog() {
        bleManager.clearConnectionLog()
        uiTick++
    }

    fun startDiscoveryScan() {
        bleManager.startDiscoveryScan()
    }

    fun stopDiscoveryScan() {
        bleManager.stopDiscoveryScan()
    }

    fun connectDiscoveredDevice(device: AnytimeDiscoveredDevice, skipWarmup: Boolean) {
        val target = device.address.ifBlank { device.canonicalId }
        if (target.isNotBlank()) {
            preferences.put(AnytimeStringKey.SensorId, device.canonicalId.ifBlank { target })
        }
        if (skipWarmup) {
            bleManager.connectWithoutWarmup(target)
        } else {
            bleManager.start(target)
        }
        snapshotState = bleManager.snapshot()
        isQrScannerOpen = false
        isStartScreenOpen = false
    }

    fun connectWithoutWarmup(sensorInput: String = "") {
        val cleaned = sensorInput.trim().uppercase().ifBlank {
            savedSensorId().ifBlank { snapshotState.activeSensorId }
        }
        if (cleaned.isNotBlank()) {
            preferences.put(AnytimeStringKey.SensorId, cleaned)
        }
        bleManager.connectWithoutWarmup(cleaned.ifBlank { null })
        snapshotState = bleManager.snapshot()
        isQrScannerOpen = false
        isStartScreenOpen = false
    }

    fun selectModel(model: AnytimeSensorModelOption) {
        selectedModel = model
    }

    fun openStartScreen() {
        lastQrStatusMessage = null
        isQrScannerOpen = false
        isStartScreenOpen = true
    }

    fun closeStartScreen() {
        bleManager.stopDiscoveryScan()
        isQrScannerOpen = false
        isStartScreenOpen = false
    }

    fun openQrScanner() {
        lastQrStatusMessage = null
        isQrScannerOpen = true
    }

    fun closeQrScanner() {
        isQrScannerOpen = false
    }

    fun startNewSensor(
        sensorInput: String,
        qrOrManualCode: String,
        model: AnytimeSensorModelOption = selectedModel,
    ) {
        selectedModel = model
        val normalizedSensor = resolveSensorInput(sensorInput, qrOrManualCode, model)
        if (normalizedSensor.isNotBlank()) {
            preferences.put(AnytimeStringKey.SensorId, normalizedSensor)
        }

        val cleanedCode = qrOrManualCode.trim()
        if (cleanedCode.isNotBlank()) {
            preferences.put(AnytimeStringKey.QrCode, cleanedCode)
            val parsed = AnytimeQr.parse(cleanedCode)
            if (parsed != null) {
                lastQrStatusMessage = "Código válido (${parsed.format.name} • K=${parsed.k} R=${parsed.r} • ${parsed.lifeTime}d)"
            }
            if (normalizedSensor.isNotBlank()) {
                bleManager.registerQr(normalizedSensor, cleanedCode)
            }
        }
        if (normalizedSensor.isNotBlank()) {
            bleManager.start(normalizedSensor)
        } else {
            bleManager.start(null)
        }
        snapshotState = bleManager.snapshot()
        isQrScannerOpen = false
        isStartScreenOpen = false
    }
    fun onQrScanned(rawCode: String): Boolean {
        val cleaned = rawCode.trim()
        if (cleaned.isEmpty()) return false
        val parsed = AnytimeQr.parse(cleaned)
        preferences.put(AnytimeStringKey.QrCode, cleaned)
        val currentSensorId = savedSensorId().ifBlank { snapshotState.activeSensorId }
        val resolvedSensorId = resolveSensorInput(currentSensorId, cleaned, selectedModel)
        if (resolvedSensorId.isNotBlank()) {
            preferences.put(AnytimeStringKey.SensorId, resolvedSensorId)
            bleManager.registerQr(resolvedSensorId, cleaned)
        }
        lastQrStatusMessage = if (parsed != null) {
            "QR lido (${parsed.format.name} • K=${parsed.k} R=${parsed.r} • ${parsed.lifeTime}d)"
        } else {
            "QR capturado: $cleaned"
        }
        snapshotState = bleManager.snapshot()
        isQrScannerOpen = false
        return true
    }
    fun triggerReconnect() {
        bleManager.reconnect()
        snapshotState = bleManager.snapshot()
    }
    fun triggerCalibrate(bgMgdl: Int) {
        if (bgMgdl in 20..600) {
            bleManager.calibrateReferenceBg(bgMgdl.toFloat())
            preferences.put(AnytimeStringKey.CalibrationBg, "")
            snapshotState = bleManager.snapshot()
        }
    }
    fun triggerHistoryBackfill() {
        bleManager.triggerHistoryBackfill()
        snapshotState = bleManager.snapshot()
    }
    fun triggerResetSession() {
        bleManager.resetSession()
        snapshotState = bleManager.snapshot()
    }
    override suspend fun onStart() {
        super.onStart()
        val savedId = savedSensorId()
            .ifBlank { AnytimeRegistry(context).sensors().firstOrNull().orEmpty() }
        if (savedId.isNotBlank()) {
            val resolved = AnytimeConstants.resolveFamily(savedId).family
            AnytimeSensorModelOption.entries.firstOrNull { it.family == resolved }?.let {
                selectedModel = it
            }
            bleManager.start(savedId)
        }
        snapshotState = bleManager.snapshot()
    }
    override suspend fun onStop() {
        super.onStop()
        isQrScannerOpen = false
        isStartScreenOpen = false
        bleManager.stop()
        snapshotState = bleManager.snapshot()
    }
    override fun hasSensorError(): Boolean =
        snapshotState.connectionState == AnytimeBleManager.Phase.ERROR.name ||
            snapshotState.lastError?.contains("REJECTED", ignoreCase = true) == true
    private fun resolveSensorInput(
        sensorInput: String,
        qrCode: String,
        model: AnytimeSensorModelOption,
    ): String {
        val cleanedInput = sensorInput.trim().uppercase()
        if (cleanedInput.isNotBlank()) {
            val mac = AnytimeConstants.macAddressFromSensorId(cleanedInput)
            if (mac != null) return AnytimeConstants.canonicalSensorId(mac)
            if (model.defaultPrefix.isNotBlank() &&
                AnytimeConstants.resolveFamily(cleanedInput).family == AnytimeConstants.Family.UNKNOWN &&
                !AnytimeConstants.isLikelyPersistedSensorName(cleanedInput)
            ) {
                return "${model.defaultPrefix}$cleanedInput"
            }
            return AnytimeConstants.canonicalSensorId(cleanedInput)
        }
        val parsedQr = AnytimeQr.parse(qrCode)
        if (parsedQr != null) {
            if (parsedQr.serialNo.isNotBlank()) {
                return if (model.defaultPrefix.isNotBlank() &&
                    AnytimeConstants.resolveFamily(parsedQr.serialNo).family == AnytimeConstants.Family.UNKNOWN
                ) {
                    "${model.defaultPrefix}${parsedQr.serialNo}"
                } else {
                    AnytimeConstants.canonicalSensorId(parsedQr.serialNo)
                }
            }
            if (parsedQr.sensorNo.isNotBlank()) {
                return AnytimeConstants.canonicalSensorId(parsedQr.sensorNo)
            }
        }
        return model.defaultPrefix
    }
}
