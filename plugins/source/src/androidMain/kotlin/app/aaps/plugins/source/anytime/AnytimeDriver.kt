package app.aaps.plugins.source.anytime

data class AnytimeGlucoseReading(
    val sensorId: String,
    val glucoseId: Int,
    val timestampMs: Long,
    val glucoseMgdl: Float,
    val trendSlopeMmolPerMin: Float? = null,
    val isWarmup: Boolean = false,
    val isBackfill: Boolean = false,
    val temperatureC: Float? = null,
    val rawCurrentNa: Float? = null,
    val backgroundCurrentNa: Float? = null,
)

data class AnytimeDiscoveredDevice(
    val name: String,
    val address: String,
    val rssi: Int,
    val family: AnytimeConstants.Family,
    val canonicalId: String,
)

data class AnytimeDriverSnapshot(
    val activeSensorId: String = "",
    val deviceName: String = "",
    val family: AnytimeConstants.Family = AnytimeConstants.Family.UNKNOWN,
    val connectionState: String = "IDLE",
    val lastGlucoseMgdl: Float? = null,
    val lastTimestampMs: Long = 0L,
    val lastGlucoseId: Int = -1,
    val batteryVolts: Float? = null,
    val batteryPercent: Int? = null,
    val transmitterVersion: String = "",
    val isBound: Boolean = false,
    val isWarmup: Boolean = false,
    val sensorAgeHours: Long = -1L,
    val remainingHours: Long = -1L,
    val lastError: String? = null,
    val diagnostics: String = "",
    val isDiscoveryScanning: Boolean = false,
    val discoveredDevices: List<AnytimeDiscoveredDevice> = emptyList(),
)

interface AnytimeDriver {
    fun start(sensorInput: String? = null)
    fun connectWithoutWarmup(sensorInput: String? = null)
    fun startDiscoveryScan()
    fun stopDiscoveryScan()
    fun stop()
    fun reconnect()
    fun registerQr(sensorId: String, qrOrCode: String): AnytimeQrCalibration?
    fun calibrateReferenceBg(bgMgdl: Float, timestampMs: Long = System.currentTimeMillis())
    fun triggerHistoryBackfill()
    fun unbindSensor()
    fun resetSession()
    fun runSelfTest()
    fun exportCt5Credentials(sensorId: String? = null): String?
    fun importCt5Credentials(jsonContent: String, targetSensorId: String? = null): AnytimeCt5CredentialBackup?
    fun getConnectionLogText(): String
    fun clearConnectionLog()
    fun snapshot(): AnytimeDriverSnapshot
}
