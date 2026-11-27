/* Plugin ML AIMI - MTRDIAB
 *
 * C ABI of the AIMI ML kernel (libaimi_kernel), ABI version 2.
 * Spec 2, section 2 (b). Written by hand: keep it in step with aimi-ml-ffi/src/lib.rs.
 *
 * Every function returns an int32_t code:
 *   0 OK, 1 INVALID_ARGUMENT, 2 BUSY, 3 INSUFFICIENT_DATA, 4 IO_ERROR,
 *   5 NUMERIC_FAILURE, 6 BUDGET_EXCEEDED, 7 NOT_IMPLEMENTED, 8 INTERNAL,
 *   9 MODEL_REFUSED (spec 7 section 7.1, aimi_ml_train_collect only;
 *     accepted by the author on 21 November 2026 (go-ahead after the stateless design was explained)).
 * No function calls back into the caller. No function keeps state between calls,
 * except the last error message of the calling thread and the single training run slot.
 *
 * Lot L8 (see rust/aimi-ml/SPEC_NOTES.md points 17 to 22, and point 27 for what was
 * accepted by the author on 21 November 2026 (go-ahead after the stateless design was explained)):
 * aimi_ml_predict_value is new, and the four training functions are implemented. The Kotlin
 * binding (Android JNI, iOS cinterop) is in :plugins:ml. ABI version 2 since lot L2b: the
 * signatures changed, and aimi_ml_train_collect sets both lengths to 0 when it copies nothing.
 */
#ifndef AIMI_ML_H
#define AIMI_ML_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define AIMI_ML_OK 0
#define AIMI_ML_INVALID_ARGUMENT 1
#define AIMI_ML_BUSY 2
#define AIMI_ML_INSUFFICIENT_DATA 3
#define AIMI_ML_IO_ERROR 4
#define AIMI_ML_NUMERIC_FAILURE 5
#define AIMI_ML_BUDGET_EXCEEDED 6
#define AIMI_ML_NOT_IMPLEMENTED 7
#define AIMI_ML_INTERNAL 8
/* Spec 7 section 7.1: a mandatory gate refused the trained model (more steps raised the
 * dose by more than 0.01 U). No model is copied; the journal is. */
#define AIMI_ML_MODEL_REFUSED 9

/* Outcome code of the training status record (byte 2), SPEC_NOTES.md point 22. */
#define AIMI_ML_OUTCOME_NONE 0
#define AIMI_ML_OUTCOME_CANDIDAT_PRODUIT 1
#define AIMI_ML_OUTCOME_DONNEES_INSUFFISANTES 2
#define AIMI_ML_OUTCOME_CORPUS_ILLISIBLE 3
#define AIMI_ML_OUTCOME_NON_CONVERGENCE 4
#define AIMI_ML_OUTCOME_NAN_ENTRAINEMENT 5
#define AIMI_ML_OUTCOME_AVORTE_BUDGET 6
#define AIMI_ML_OUTCOME_ERREUR_INTERNE 7
#define AIMI_ML_OUTCOME_MONOTONIC_STEPS_VIOLATION 8

/* ABI version (2). The shell stops if it is not the one it expects. */
uint32_t aimi_ml_abi_version(void);

/* Copies the message of the last failed call of this thread (UTF-8, at most 256 bytes,
 * no terminating zero). Returns the full message length; 0 when the last call did not fail.
 * Call with len = 0 to get the length first. */
int32_t aimi_ml_last_error(uint8_t *buf, size_t len);

/* Residual of the SMB head for one tick, in insulin units, before any cap.
 * model: bytes of a teacher artifact (spec 3), validated in full at each call.
 * host: ASCII host id of the caller, e.g. "OPENAPS_SMB" (1 to 16 bytes, no zero byte).
 * features: features_len raw f32 values in the model's schema order, all finite.
 * out_residual: the result; NaN when the call fails.
 * A VALUE model (spec 7) is refused: E_HEAD_MODE_MISMATCH in aimi_ml_last_error. */
int32_t aimi_ml_predict_residual(const uint8_t *model_ptr, size_t model_len,
                                 const uint8_t *host_ptr, size_t host_len,
                                 const float *features_ptr, size_t features_len,
                                 float *out_residual);

/* Full SMB dose of the VALUE head (spec 7, AIMI host) for one tick, in insulin units,
 * before any cap. Same arguments, checks and codes as aimi_ml_predict_residual.
 * A RESIDUAL model is refused (E_HEAD_MODE_MISMATCH). out_value is NaN on failure. */
int32_t aimi_ml_predict_value(const uint8_t *model_ptr, size_t model_len,
                              const uint8_t *host_ptr, size_t host_len,
                              const float *features_ptr, size_t features_len,
                              float *out_value);

/* int8 student simulator: NOT_IMPLEMENTED in V1 (lot L9). */
int32_t aimi_ml_simulate_int8(const uint8_t *teacher_ptr, size_t teacher_len,
                              const uint8_t *student_ptr, size_t student_len,
                              const uint8_t *ticks_ptr, size_t ticks_len,
                              uint8_t *out_metrics_ptr, size_t out_metrics_len);

/* Training (spec 2, lot L8). run_id is 16 bytes.
 *
 * train_start: corpus (SPEC_NOTES.md point 18, copied) and the 128-byte configuration
 *   (point 19). Starts the run on its own thread and returns at once. BUSY while a run is
 *   still running; INVALID_ARGUMENT for a bad pointer or configuration. A corpus that cannot
 *   be read is not refused here: the run ends with CORPUS_ILLISIBLE and a journal.
 * train_status: writes 16 bytes (point 22): state (1 running, 2 finished), step, outcome
 *   code (0 none yet), reserved, epochs done u32, best epoch u32, max epochs u32.
 * train_collect: lengths are in/out. Both capacities 0 = size query (OK, sizes written,
 *   run kept). Capacities big enough = copy, run freed, sizes copied written, return code of
 *   the outcome (OK only for CANDIDAT_PRODUIT; MODEL_REFUSED for MONOTONIC_STEPS_VIOLATION,
 *   with no model); the journal (JSON, never empty) is copied for every outcome. Too small =
 *   INVALID_ARGUMENT, sizes needed written, run kept. Every other failure (null or unknown
 *   run id, still running = BUSY) copies nothing and sets BOTH lengths to 0: a journal length
 *   of 0 always means that nothing was copied.
 * train_cancel: the run stops at its next epoch and ends with AVORTE_BUDGET (BUDGET_EXCEEDED
 *   at collect). */
int32_t aimi_ml_train_start(const uint8_t *corpus_ptr, size_t corpus_len,
                            const uint8_t *config_ptr, size_t config_len,
                            uint8_t *out_run_id);
int32_t aimi_ml_train_status(const uint8_t *run_id, uint8_t *out_status_ptr, size_t out_status_len);
int32_t aimi_ml_train_collect(const uint8_t *run_id,
                              uint8_t *out_model_ptr, size_t *out_model_len,
                              uint8_t *out_journal_ptr, size_t *out_journal_len);
int32_t aimi_ml_train_cancel(const uint8_t *run_id);

/* Maths functions of the AIMI dose path (crate aimi-num, aimi-ml-ffi/src/num.rs).
 * Kotlin/Native calls the maths library of the operating system, which does not give the same
 * last bit as Java. The Kotlin dose path on iOS calls these instead. Pure functions: no state,
 * no error code. aimi_num_pow follows Java where Java and C differ: a NaN exponent gives NaN,
 * and a base of 1 or -1 with an infinite exponent gives NaN.
 * Added without a new ABI version: no older function changed. */
double aimi_num_exp(double x);
double aimi_num_ln(double x);
double aimi_num_pow(double base, double exponent);
double aimi_num_acos(double x);

#ifdef __cplusplus
}
#endif

#endif /* AIMI_ML_H */
