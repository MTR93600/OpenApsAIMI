package app.aaps.plugins.aps.openAPSAIMI.retention

import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorage

/**
 * Runs one retention pass now, on the calling thread, and answers how many files changed.
 *
 * This is the hand crank behind `BooleanKey.OApsAIMIRetentionRunNow`. Each platform delegates to the
 * code its own scheduled pass already uses - `AimiRetentionManager` on Android and the JVM,
 * `IosRetentionJanitor` on iOS - because those are the paths that have been run against real files.
 * `AimiRetentionManager` compiles for iOS too, but nothing on iOS has ever called it, so a manual
 * trigger is the wrong place to find out how it behaves on a corpus of several hundred megabytes.
 *
 * **Never call this on the dosing thread.** A first pass over a large journal reads and rewrites the
 * whole file and can take minutes.
 */
internal expect fun aimiRunRetentionPassNow(
    storage: AimiStorage,
    log: (String) -> Unit,
    warn: (String) -> Unit,
): Int
