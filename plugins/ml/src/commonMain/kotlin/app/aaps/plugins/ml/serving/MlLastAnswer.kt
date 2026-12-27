// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.serving

/**
 * Which model gave the value on a loop run, and when. Written by the serving path itself, on the
 * tick, so it is evidence and not a guess.
 *
 * ## Why it exists
 *
 * The status screen used to work out whether a model was in production from settings: the switch is
 * on, the registry says ACTIVE, a direct trial names a model. Every one of those can be true while
 * the model never answers - the file is not loaded, the holder stopped serving it, the tick returned
 * earlier for a reason of its own. The screen then told the user a model was setting their SMB when
 * nothing of the kind was happening.
 *
 * This says what actually happened: [modelId] answered with [outcome] on the run of [atMs]. Compared
 * against the path's own last tick, it answers the only question that matters - **is this model in
 * production right now** - with no guessing and no time window to tune: the model is in production
 * when it answered the LAST run, not a run some minutes ago.
 *
 * @param modelId the full id of the model that gave the value.
 * @param outcome the outcome code of that run, for example `MlAimiPath.OUTCOME_TRIAL` or
 *   `OUTCOME_ACTIVE`. It says in which role the model answered, because the same model can answer as
 *   a trial, as the active model, or in silent evaluation, and only the first two reach the pump.
 * @param atMs the tick this answer belongs to (`MlSmbRequest.timestamp`), to compare with the last
 *   tick the path saw.
 */
data class MlLastAnswer(val modelId: String, val outcome: String, val atMs: Long)
