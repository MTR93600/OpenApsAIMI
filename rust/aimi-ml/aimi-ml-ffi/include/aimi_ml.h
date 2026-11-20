/* Plugin ML AIMI - MTRDIAB
 *
 * C ABI of the AIMI ML kernel (libaimi_kernel), ABI version 1.
 * Spec 2, section 2 (b). Written by hand: keep it in step with aimi-ml-ffi/src/lib.rs.
 *
 * Every function returns an int32_t code:
 *   0 OK, 1 INVALID_ARGUMENT, 2 BUSY, 3 INSUFFICIENT_DATA, 4 IO_ERROR,
 *   5 NUMERIC_FAILURE, 6 BUDGET_EXCEEDED, 7 NOT_IMPLEMENTED, 8 INTERNAL.
 * No function calls back into the caller. No function keeps state between calls,
 * except the last error message of the calling thread.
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

/* ABI version (1). The shell stops if it is not the one it expects. */
uint32_t aimi_ml_abi_version(void);

/* Copies the message of the last failed call of this thread (UTF-8, at most 256 bytes,
 * no terminating zero). Returns the full message length; 0 when the last call did not fail.
 * Call with len = 0 to get the length first. */
int32_t aimi_ml_last_error(uint8_t *buf, size_t len);

/* Residual of the SMB head for one tick, in insulin units, before any cap.
 * model: bytes of a teacher artifact (spec 3), validated in full at each call.
 * host: ASCII host id of the caller, e.g. "OPENAPS_SMB" (1 to 16 bytes, no zero byte).
 * features: features_len raw f32 values in the model's schema order, all finite.
 * out_residual: the result; NaN when the call fails. */
int32_t aimi_ml_predict_residual(const uint8_t *model_ptr, size_t model_len,
                                 const uint8_t *host_ptr, size_t host_len,
                                 const float *features_ptr, size_t features_len,
                                 float *out_residual);

/* int8 student simulator: NOT_IMPLEMENTED in V1 (lot L9). */
int32_t aimi_ml_simulate_int8(const uint8_t *teacher_ptr, size_t teacher_len,
                              const uint8_t *student_ptr, size_t student_len,
                              const uint8_t *ticks_ptr, size_t ticks_len,
                              uint8_t *out_metrics_ptr, size_t out_metrics_len);

/* Training (spec 2): NOT_IMPLEMENTED until lot L8. run_id is 16 bytes. */
int32_t aimi_ml_train_start(const uint8_t *corpus_ptr, size_t corpus_len,
                            const uint8_t *config_ptr, size_t config_len,
                            uint8_t *out_run_id);
int32_t aimi_ml_train_status(const uint8_t *run_id, uint8_t *out_status_ptr, size_t out_status_len);
int32_t aimi_ml_train_collect(const uint8_t *run_id,
                              uint8_t *out_model_ptr, size_t *out_model_len,
                              uint8_t *out_journal_ptr, size_t *out_journal_len);
int32_t aimi_ml_train_cancel(const uint8_t *run_id);

#ifdef __cplusplus
}
#endif

#endif /* AIMI_ML_H */
