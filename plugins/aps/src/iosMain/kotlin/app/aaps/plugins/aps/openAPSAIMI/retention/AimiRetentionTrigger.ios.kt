package app.aaps.plugins.aps.openAPSAIMI.retention

import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorage

/**
 * iOS: the janitor the `BGProcessingTask` handler runs. Going through [IosRetentionScheduler] rather
 * than building the janitor here keeps the manual run and the scheduled run on one code path.
 */
internal actual fun aimiRunRetentionPassNow(
    storage: AimiStorage,
    log: (String) -> Unit,
    warn: (String) -> Unit,
): Int {
    IosRetentionScheduler.configure(storage.directory().value, log)
    return IosRetentionScheduler.runOnce()
}
