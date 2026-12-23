package app.aaps.plugins.aps.openAPSAIMI.retention

import app.aaps.plugins.aps.openAPSAIMI.aimiWallClockMs
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorage

/** Desktop: the shared manager, as on Android. */
internal actual fun aimiRunRetentionPassNow(
    storage: AimiStorage,
    log: (String) -> Unit,
    warn: (String) -> Unit,
): Int = AimiRetentionManager(
    aimiDir = storage.directory(),
    storage = storage,
    logger = log,
    now = ::aimiWallClockMs,
    warn = warn,
).runOnce()
