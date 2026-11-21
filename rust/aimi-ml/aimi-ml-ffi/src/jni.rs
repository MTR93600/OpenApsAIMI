// Plugin ML AIMI - MTRDIAB
//! JNI entry points for Android (cargo feature `jni`, lot L2b).
//!
//! The Kotlin side is `app.aaps.plugins.ml.kernel.AimiMlJni` in `:plugins:ml` (androidMain). Each
//! `Java_..._AimiMlJni_<name>` function below is the `external fun <name>` of that object. They
//! only move bytes between Java arrays and the C ABI of `lib.rs`: no rule and no number is made here.
//!
//! - No outside crate: the few JNI functions needed are read from the `JNIEnv` function table by
//!   their index in the JNI specification (the index is stable since JNI 1.1; the test
//!   `jni_table_indexes_are_the_ones_of_jni_h` below documents them).
//! - Java arrays are copied in and out (`Get/Set<Type>ArrayRegion`), never pinned: Rust never
//!   keeps a pointer into the Java heap.
//! - Every export runs inside `catch_unwind`. A panic gives `INTERNAL`, never an unwind into Java.
//! - A null array, or a JNI exception while copying, gives `INVALID_ARGUMENT`.
//! - The last error message stays in the thread-local buffer of `lib.rs`. The Kotlin side reads it
//!   with `lastError` on the same thread, right after the failed call. Every export (except
//!   `lastError`) clears it first, and a failure of this glue sets its own message, so an old
//!   message of an earlier call is never attached to a new failure.

use core::ffi::c_void;
use std::panic::{catch_unwind, AssertUnwindSafe};

use crate::{clear_error, code, collect_into, set_error};

/// `jint` and `jsize` of the JNI specification.
type JInt = i32;
/// `jobject` and every array type of the JNI specification.
type JObject = *mut c_void;
/// `JNIEnv *`: a pointer to a pointer to the function table.
type JniEnv = *mut *const *const c_void;

/// Index of each JNI function used here in the `JNINativeInterface` table (jni.h).
mod index {
    pub const GET_ARRAY_LENGTH: usize = 171;
    pub const GET_BYTE_ARRAY_REGION: usize = 200;
    pub const GET_INT_ARRAY_REGION: usize = 203;
    pub const GET_FLOAT_ARRAY_REGION: usize = 205;
    pub const SET_BYTE_ARRAY_REGION: usize = 208;
    pub const SET_INT_ARRAY_REGION: usize = 211;
    pub const SET_FLOAT_ARRAY_REGION: usize = 213;
    pub const EXCEPTION_CHECK: usize = 228;
}

type GetArrayLengthFn = unsafe extern "C" fn(JniEnv, JObject) -> JInt;
type GetRegionFn<T> = unsafe extern "C" fn(JniEnv, JObject, JInt, JInt, *mut T);
type SetRegionFn<T> = unsafe extern "C" fn(JniEnv, JObject, JInt, JInt, *const T);
type ExceptionCheckFn = unsafe extern "C" fn(JniEnv) -> u8;

/// The raw function pointer at `idx` of the table, or null.
///
/// # Safety
/// `env` must be the `JNIEnv *` given by the JVM to the current native call.
unsafe fn slot(env: JniEnv, idx: usize) -> *const c_void {
    if env.is_null() {
        return core::ptr::null();
    }
    // SAFETY: a JNIEnv points to a table of at least 229 function pointers (JNI 1.6).
    unsafe {
        let table = *env;
        if table.is_null() {
            return core::ptr::null();
        }
        *table.add(idx)
    }
}

/// Reads a function of the table as the type `F`. None when the slot is null.
///
/// # Safety
/// `F` must be the C type of the JNI function at `idx`.
unsafe fn function<F: Copy>(env: JniEnv, idx: usize) -> Option<F> {
    // SAFETY: the caller's contract.
    let raw = unsafe { slot(env, idx) };
    if raw.is_null() {
        return None;
    }
    // SAFETY: F is a function pointer type of the same size as a data pointer.
    Some(unsafe { core::mem::transmute_copy::<*const c_void, F>(&raw) })
}

/// True when a Java exception is pending (or the check cannot be made).
unsafe fn exception_pending(env: JniEnv) -> bool {
    // SAFETY: the type is the one of jni.h.
    match unsafe { function::<ExceptionCheckFn>(env, index::EXCEPTION_CHECK) } {
        Some(f) => unsafe { f(env) != 0 },
        None => true,
    }
}

/// Length of a Java array, or None for a null array.
unsafe fn array_len(env: JniEnv, array: JObject) -> Option<usize> {
    if array.is_null() {
        return None;
    }
    // SAFETY: the type is the one of jni.h.
    let f = unsafe { function::<GetArrayLengthFn>(env, index::GET_ARRAY_LENGTH) }?;
    let n = unsafe { f(env, array) };
    if unsafe { exception_pending(env) } {
        return None;
    }
    usize::try_from(n).ok()
}

/// Copies a whole Java array of `T` into a new vector. None for a null array or a JNI exception.
unsafe fn read_array<T: Copy + Default>(env: JniEnv, array: JObject, get_idx: usize) -> Option<Vec<T>> {
    // SAFETY: the caller gives the env of this call.
    let n = unsafe { array_len(env, array) }?;
    let mut out = vec![T::default(); n];
    if n > 0 {
        // SAFETY: get_idx is the Get<T>ArrayRegion of jni.h for this T.
        let f = unsafe { function::<GetRegionFn<T>>(env, get_idx) }?;
        unsafe { f(env, array, 0, JInt::try_from(n).ok()?, out.as_mut_ptr()) };
        if unsafe { exception_pending(env) } {
            return None;
        }
    }
    Some(out)
}

/// Copies `values` to the start of a Java array. False for a JNI exception.
unsafe fn write_array<T: Copy>(env: JniEnv, array: JObject, set_idx: usize, values: &[T]) -> bool {
    if values.is_empty() {
        return true;
    }
    let Ok(n) = JInt::try_from(values.len()) else { return false };
    // SAFETY: set_idx is the Set<T>ArrayRegion of jni.h for this T.
    let Some(f) = (unsafe { function::<SetRegionFn<T>>(env, set_idx) }) else { return false };
    unsafe { f(env, array, 0, n, values.as_ptr()) };
    !unsafe { exception_pending(env) }
}

/// Runs the body of an export: the last error is cleared first, and a panic gives INTERNAL.
fn jni_guarded(body: impl FnOnce() -> JInt) -> JInt {
    clear_error();
    catch_unwind(AssertUnwindSafe(body)).unwrap_or_else(|_| {
        set_error("internal error in the JNI glue");
        code::INTERNAL
    })
}

/// A failure of this glue, before or after the C function: sets the message, gives `rc`.
fn glue_failure(rc: JInt, message: &str) -> JInt {
    set_error(message);
    rc
}

/// `AimiMlJni.abiVersion(): Int`.
#[no_mangle]
pub extern "C" fn Java_app_aaps_plugins_ml_kernel_AimiMlJni_abiVersion(_env: JniEnv, _class: JObject) -> JInt {
    catch_unwind(|| JInt::try_from(crate::aimi_ml_abi_version()).unwrap_or(0)).unwrap_or(0)
}

/// `AimiMlJni.lastError(buf: ByteArray?): Int`. Same contract as `aimi_ml_last_error`.
///
/// # Safety
/// Called by the JVM only.
#[no_mangle]
pub unsafe extern "C" fn Java_app_aaps_plugins_ml_kernel_AimiMlJni_lastError(env: JniEnv, _class: JObject, buf: JObject) -> JInt {
    // Not `jni_guarded`: that one clears the message this call must read.
    catch_unwind(AssertUnwindSafe(|| {
        // Read the length first: the call itself does not clear the message.
        let n = unsafe { crate::aimi_ml_last_error(core::ptr::null_mut(), 0) };
        let Some(cap) = (unsafe { array_len(env, buf) }) else { return n };
        let mut tmp = vec![0u8; cap.min(crate::MAX_ERROR_LEN)];
        let copied = unsafe { crate::aimi_ml_last_error(tmp.as_mut_ptr(), tmp.len()) };
        let used = usize::try_from(copied).unwrap_or(0).min(tmp.len());
        let bytes: Vec<i8> = tmp.iter().take(used).map(|&b| b as i8).collect();
        unsafe { write_array(env, buf, index::SET_BYTE_ARRAY_REGION, &bytes) };
        copied
    }))
    .unwrap_or(0)
}

fn to_u8(v: Vec<i8>) -> Vec<u8> {
    v.into_iter().map(|b| b as u8).collect()
}

fn to_i8(v: &[u8]) -> Vec<i8> {
    v.iter().map(|&b| b as i8).collect()
}

type CPredict = unsafe extern "C" fn(*const u8, usize, *const u8, usize, *const f32, usize, *mut f32) -> i32;

/// Shared body of the two predict exports. `out` must be a FloatArray of size 1 or more; it
/// receives NaN on every failure, as in the C ABI.
unsafe fn jni_predict(env: JniEnv, predict: CPredict, model: JObject, host: JObject, features: JObject, out: JObject) -> JInt {
    jni_guarded(|| {
        // Write NaN first, so a caller that forgets the code still cannot use a number.
        match unsafe { array_len(env, out) } {
            Some(n) if n >= 1 => {
                if !unsafe { write_array(env, out, index::SET_FLOAT_ARRAY_REGION, &[f32::NAN]) } {
                    return glue_failure(code::INVALID_ARGUMENT, "jni: cannot write the output array");
                }
            }
            _ => return glue_failure(code::INVALID_ARGUMENT, "jni: output array is null or empty"),
        }
        let (Some(model), Some(host), Some(features)) = (
            unsafe { read_array::<i8>(env, model, index::GET_BYTE_ARRAY_REGION) }.map(to_u8),
            unsafe { read_array::<i8>(env, host, index::GET_BYTE_ARRAY_REGION) }.map(to_u8),
            unsafe { read_array::<f32>(env, features, index::GET_FLOAT_ARRAY_REGION) },
        ) else {
            return glue_failure(code::INVALID_ARGUMENT, "jni: an input array is null or cannot be read");
        };
        let mut y = f32::NAN;
        // SAFETY: the vectors live for the whole call; `y` is a valid f32.
        let rc = unsafe { predict(model.as_ptr(), model.len(), host.as_ptr(), host.len(), features.as_ptr(), features.len(), &mut y) };
        if rc == code::OK && !unsafe { write_array(env, out, index::SET_FLOAT_ARRAY_REGION, &[y]) } {
            return glue_failure(code::INVALID_ARGUMENT, "jni: cannot write the output array");
        }
        rc
    })
}

/// `AimiMlJni.predictValue(model: ByteArray, host: ByteArray, features: FloatArray, out: FloatArray): Int`.
///
/// # Safety
/// Called by the JVM only.
#[no_mangle]
pub unsafe extern "C" fn Java_app_aaps_plugins_ml_kernel_AimiMlJni_predictValue(
    env: JniEnv,
    _class: JObject,
    model: JObject,
    host: JObject,
    features: JObject,
    out: JObject,
) -> JInt {
    unsafe { jni_predict(env, crate::aimi_ml_predict_value, model, host, features, out) }
}

/// `AimiMlJni.predictResidual(model: ByteArray, host: ByteArray, features: FloatArray, out: FloatArray): Int`.
///
/// # Safety
/// Called by the JVM only.
#[no_mangle]
pub unsafe extern "C" fn Java_app_aaps_plugins_ml_kernel_AimiMlJni_predictResidual(
    env: JniEnv,
    _class: JObject,
    model: JObject,
    host: JObject,
    features: JObject,
    out: JObject,
) -> JInt {
    unsafe { jni_predict(env, crate::aimi_ml_predict_residual, model, host, features, out) }
}

/// `AimiMlJni.trainStart(corpus: ByteArray, config: ByteArray, outRunId: ByteArray): Int`.
/// `outRunId` must hold 16 bytes or more.
///
/// # Safety
/// Called by the JVM only.
#[no_mangle]
pub unsafe extern "C" fn Java_app_aaps_plugins_ml_kernel_AimiMlJni_trainStart(
    env: JniEnv,
    _class: JObject,
    corpus: JObject,
    config: JObject,
    out_run_id: JObject,
) -> JInt {
    jni_guarded(|| {
        if !matches!(unsafe { array_len(env, out_run_id) }, Some(n) if n >= 16) {
            return glue_failure(code::INVALID_ARGUMENT, "jni: run id array is null or shorter than 16 bytes");
        }
        let (Some(corpus), Some(config)) = (
            unsafe { read_array::<i8>(env, corpus, index::GET_BYTE_ARRAY_REGION) }.map(to_u8),
            unsafe { read_array::<i8>(env, config, index::GET_BYTE_ARRAY_REGION) }.map(to_u8),
        ) else {
            return glue_failure(code::INVALID_ARGUMENT, "jni: corpus or configuration array is null or cannot be read");
        };
        let mut id = [0u8; 16];
        let rc = unsafe { crate::aimi_ml_train_start(corpus.as_ptr(), corpus.len(), config.as_ptr(), config.len(), id.as_mut_ptr()) };
        if rc == code::OK && !unsafe { write_array(env, out_run_id, index::SET_BYTE_ARRAY_REGION, &to_i8(&id)) } {
            return glue_failure(code::INTERNAL, "jni: cannot write the run id array");
        }
        rc
    })
}

/// The glue failure of a run id array that is null, cannot be read or is not 16 bytes.
fn bad_run_id() -> JInt {
    glue_failure(code::INVALID_ARGUMENT, "jni: run id array is null or not 16 bytes")
}

/// Reads the 16-byte run id from a Java array.
unsafe fn read_run_id(env: JniEnv, run_id: JObject) -> Option<[u8; 16]> {
    let v = unsafe { read_array::<i8>(env, run_id, index::GET_BYTE_ARRAY_REGION) }?;
    if v.len() != 16 {
        return None;
    }
    let mut id = [0u8; 16];
    for (dst, src) in id.iter_mut().zip(v) {
        *dst = src as u8;
    }
    Some(id)
}

/// `AimiMlJni.trainStatus(runId: ByteArray, outStatus: ByteArray): Int`. `outStatus` holds 16 bytes or more.
///
/// # Safety
/// Called by the JVM only.
#[no_mangle]
pub unsafe extern "C" fn Java_app_aaps_plugins_ml_kernel_AimiMlJni_trainStatus(
    env: JniEnv,
    _class: JObject,
    run_id: JObject,
    out_status: JObject,
) -> JInt {
    jni_guarded(|| {
        let Some(id) = (unsafe { read_run_id(env, run_id) }) else { return bad_run_id() };
        if !matches!(unsafe { array_len(env, out_status) }, Some(n) if n >= 16) {
            return glue_failure(code::INVALID_ARGUMENT, "jni: status array is null or shorter than 16 bytes");
        }
        let mut status = [0u8; 16];
        let rc = unsafe { crate::aimi_ml_train_status(id.as_ptr(), status.as_mut_ptr(), status.len()) };
        if rc == code::OK && !unsafe { write_array(env, out_status, index::SET_BYTE_ARRAY_REGION, &to_i8(&status)) } {
            return glue_failure(code::INTERNAL, "jni: cannot write the status array");
        }
        rc
    })
}

/// `AimiMlJni.trainCollect(runId: ByteArray, outModel: ByteArray?, outJournal: ByteArray?, lengths: IntArray): Int`.
///
/// `lengths` has 2 entries, in/out like the C lengths: on input the capacity of `outModel` and of
/// `outJournal` (both 0 = size query), on output the sizes (see `aimi_ml_train_collect`). A
/// capacity larger than its array is refused.
///
/// It runs the same Rust body as the C export (`collect_into`), so it knows whether the run was
/// really taken. The Java arrays are written only then; on every other path they are not touched.
/// On every failure where nothing was copied (also a failure of this glue), `lengths` is set to
/// `[0, 0]` when it can be written, so the Kotlin side never reads a journal that was not copied.
///
/// # Safety
/// Called by the JVM only.
#[no_mangle]
pub unsafe extern "C" fn Java_app_aaps_plugins_ml_kernel_AimiMlJni_trainCollect(
    env: JniEnv,
    _class: JObject,
    run_id: JObject,
    out_model: JObject,
    out_journal: JObject,
    lengths: JObject,
) -> JInt {
    jni_guarded(|| {
        // Best effort: a glue failure leaves `lengths` at 0, never at the capacities.
        let fail = |rc: JInt, message: &str| -> JInt {
            unsafe { write_array(env, lengths, index::SET_INT_ARRAY_REGION, &[0i32, 0i32]) };
            glue_failure(rc, message)
        };
        let Some(lens) = (unsafe { read_array::<i32>(env, lengths, index::GET_INT_ARRAY_REGION) }) else {
            return glue_failure(code::INVALID_ARGUMENT, "jni: lengths array is null or cannot be read");
        };
        let (Some(&model_cap), Some(&journal_cap)) = (lens.first(), lens.get(1)) else {
            return glue_failure(code::INVALID_ARGUMENT, "jni: lengths array has fewer than 2 entries");
        };
        let Some(id) = (unsafe { read_run_id(env, run_id) }) else {
            return fail(code::INVALID_ARGUMENT, "jni: run id array is null or not 16 bytes");
        };
        let (Ok(model_cap), Ok(journal_cap)) = (usize::try_from(model_cap), usize::try_from(journal_cap)) else {
            return fail(code::INVALID_ARGUMENT, "jni: a collect capacity is negative");
        };
        let model_room = unsafe { array_len(env, out_model) }.unwrap_or(0);
        let journal_room = unsafe { array_len(env, out_journal) }.unwrap_or(0);
        if model_cap > model_room || journal_cap > journal_room {
            return fail(code::INVALID_ARGUMENT, "jni: a collect capacity is larger than its array");
        }
        let mut model = vec![0u8; model_cap];
        let mut journal = vec![0u8; journal_cap];
        let model_out = (model_cap > 0).then_some(model.as_mut_slice());
        let journal_out = (journal_cap > 0).then_some(journal.as_mut_slice());
        let done = collect_into(&id, model_out, journal_out);
        let sizes = [i32::try_from(done.model_len).unwrap_or(i32::MAX), i32::try_from(done.journal_len).unwrap_or(i32::MAX)];
        // The lengths first: if they cannot be written, the Java arrays are not touched either.
        if !unsafe { write_array(env, lengths, index::SET_INT_ARRAY_REGION, &sizes) } {
            return glue_failure(code::INTERNAL, "jni: cannot write the lengths array");
        }
        if done.copied {
            let model_out = to_i8(model.get(..done.model_len).unwrap_or(&[]));
            let journal_out = to_i8(journal.get(..done.journal_len).unwrap_or(&[]));
            let ok = unsafe { write_array(env, out_model, index::SET_BYTE_ARRAY_REGION, &model_out) }
                && unsafe { write_array(env, out_journal, index::SET_BYTE_ARRAY_REGION, &journal_out) };
            if !ok {
                // The run is gone and its journal could not reach Java: a failure, with no size.
                return fail(code::INTERNAL, "jni: cannot write the collect arrays");
            }
        }
        done.rc
    })
}

/// `AimiMlJni.trainCancel(runId: ByteArray): Int`.
///
/// # Safety
/// Called by the JVM only.
#[no_mangle]
pub unsafe extern "C" fn Java_app_aaps_plugins_ml_kernel_AimiMlJni_trainCancel(env: JniEnv, _class: JObject, run_id: JObject) -> JInt {
    jni_guarded(|| {
        let Some(id) = (unsafe { read_run_id(env, run_id) }) else { return bad_run_id() };
        unsafe { crate::aimi_ml_train_cancel(id.as_ptr()) }
    })
}

/// Tests with a fake `JNIEnv`: a table where only the functions used above are filled, and Java
/// arrays modelled as boxed byte vectors. They check the glue, not the JVM.
#[cfg(test)]
mod tests {
    use super::*;
    use aimi_ml_core::format::HeadMode;
    use aimi_ml_core::schema::KnownSchema;
    use aimi_ml_core::writer::sample_teacher;

    /// A fake Java array: raw little-endian bytes and the element size.
    struct FakeArray {
        bytes: Vec<u8>,
        elem: usize,
    }

    unsafe fn arr<'a>(o: JObject) -> &'a mut FakeArray {
        unsafe { &mut *(o as *mut FakeArray) }
    }

    unsafe extern "C" fn get_len(_e: JniEnv, a: JObject) -> JInt {
        let a = unsafe { arr(a) };
        (a.bytes.len() / a.elem) as JInt
    }

    unsafe extern "C" fn get_region(_e: JniEnv, a: JObject, start: JInt, len: JInt, buf: *mut u8) {
        let a = unsafe { arr(a) };
        let (s, n) = (start as usize * a.elem, len as usize * a.elem);
        unsafe { core::ptr::copy_nonoverlapping(a.bytes[s..s + n].as_ptr(), buf, n) };
    }

    unsafe extern "C" fn set_region(_e: JniEnv, a: JObject, start: JInt, len: JInt, buf: *const u8) {
        let a = unsafe { arr(a) };
        let (s, n) = (start as usize * a.elem, len as usize * a.elem);
        unsafe { core::ptr::copy_nonoverlapping(buf, a.bytes[s..s + n].as_mut_ptr(), n) };
    }

    unsafe extern "C" fn no_exception(_e: JniEnv) -> u8 {
        0
    }

    fn fake_table() -> Vec<*const c_void> {
        let mut t = vec![core::ptr::null::<c_void>(); 233];
        t[index::GET_ARRAY_LENGTH] = get_len as *const c_void;
        for i in [index::GET_BYTE_ARRAY_REGION, index::GET_INT_ARRAY_REGION, index::GET_FLOAT_ARRAY_REGION] {
            t[i] = get_region as *const c_void;
        }
        for i in [index::SET_BYTE_ARRAY_REGION, index::SET_INT_ARRAY_REGION, index::SET_FLOAT_ARRAY_REGION] {
            t[i] = set_region as *const c_void;
        }
        t[index::EXCEPTION_CHECK] = no_exception as *const c_void;
        t
    }

    fn bytes(v: &[u8]) -> Box<FakeArray> {
        Box::new(FakeArray { bytes: v.to_vec(), elem: 1 })
    }

    fn floats(v: &[f32]) -> Box<FakeArray> {
        Box::new(FakeArray { bytes: v.iter().flat_map(|f| f.to_ne_bytes()).collect(), elem: 4 })
    }

    fn obj(a: &mut FakeArray) -> JObject {
        a as *mut FakeArray as JObject
    }

    fn uam_features() -> Vec<f32> {
        KnownSchema::AimiUamV1.features().iter().map(|f| f.neutral).collect()
    }

    #[test]
    fn jni_table_indexes_are_the_ones_of_jni_h() {
        // Counted in the NDK r28 jni.h (struct JNINativeInterface, reserved0..3 included).
        assert_eq!(
            (index::GET_ARRAY_LENGTH, index::GET_BYTE_ARRAY_REGION, index::SET_FLOAT_ARRAY_REGION, index::EXCEPTION_CHECK),
            (171, 200, 213, 228)
        );
    }

    #[test]
    fn predict_value_through_jni_matches_the_c_abi() {
        let table = fake_table();
        let mut table_ptr = table.as_ptr();
        let env: JniEnv = &mut table_ptr;
        let model = sample_teacher("AIMI", 11, KnownSchema::AimiUamV1, HeadMode::Value).encode();
        let features = uam_features();
        let (mut m, mut h, mut f, mut out) = (bytes(&model), bytes(b"AIMI"), floats(&features), floats(&[7.0]));
        let rc = unsafe { Java_app_aaps_plugins_ml_kernel_AimiMlJni_predictValue(env, core::ptr::null_mut(), obj(&mut m), obj(&mut h), obj(&mut f), obj(&mut out)) };
        assert_eq!(rc, code::OK);
        let y = f32::from_ne_bytes(out.bytes[..4].try_into().unwrap());
        let expected = aimi_ml_core::predict_value(&model, b"AIMI", &features).unwrap();
        assert_eq!(y.to_bits(), expected.to_bits());
    }

    #[test]
    fn a_failed_predict_writes_nan_and_a_message() {
        let table = fake_table();
        let mut table_ptr = table.as_ptr();
        let env: JniEnv = &mut table_ptr;
        let model = sample_teacher("AIMI", 11, KnownSchema::AimiUamV1, HeadMode::Value).encode();
        let (mut m, mut h, mut f, mut out) = (bytes(&model), bytes(b"OPENAPS_SMB"), floats(&uam_features()), floats(&[7.0]));
        let rc = unsafe { Java_app_aaps_plugins_ml_kernel_AimiMlJni_predictValue(env, core::ptr::null_mut(), obj(&mut m), obj(&mut h), obj(&mut f), obj(&mut out)) };
        assert_eq!(rc, code::INVALID_ARGUMENT);
        assert!(f32::from_ne_bytes(out.bytes[..4].try_into().unwrap()).is_nan());
        let mut buf = bytes(&[0u8; 256]);
        let n = unsafe { Java_app_aaps_plugins_ml_kernel_AimiMlJni_lastError(env, core::ptr::null_mut(), obj(&mut buf)) };
        let text = String::from_utf8(buf.bytes[..n as usize].to_vec()).unwrap();
        assert!(text.contains("E_HOST_MISMATCH"), "{text}");
    }

    #[test]
    fn null_arrays_are_invalid_argument() {
        let table = fake_table();
        let mut table_ptr = table.as_ptr();
        let env: JniEnv = &mut table_ptr;
        let mut out = floats(&[7.0]);
        let null = core::ptr::null_mut();
        let rc = unsafe { Java_app_aaps_plugins_ml_kernel_AimiMlJni_predictValue(env, null, null, null, null, obj(&mut out)) };
        assert_eq!(rc, code::INVALID_ARGUMENT);
        assert!(f32::from_ne_bytes(out.bytes[..4].try_into().unwrap()).is_nan());
        let rc = unsafe { Java_app_aaps_plugins_ml_kernel_AimiMlJni_predictValue(env, null, null, null, null, null) };
        assert_eq!(rc, code::INVALID_ARGUMENT);
        let rc = unsafe { Java_app_aaps_plugins_ml_kernel_AimiMlJni_trainCancel(env, null, null) };
        assert_eq!(rc, code::INVALID_ARGUMENT);
    }

    #[test]
    fn unknown_run_id_is_invalid_argument() {
        let table = fake_table();
        let mut table_ptr = table.as_ptr();
        let env: JniEnv = &mut table_ptr;
        let mut id = bytes(&[0xAB; 16]);
        let mut status = bytes(&[0u8; 16]);
        let rc = unsafe { Java_app_aaps_plugins_ml_kernel_AimiMlJni_trainStatus(env, core::ptr::null_mut(), obj(&mut id), obj(&mut status)) };
        assert_eq!(rc, code::INVALID_ARGUMENT);
        let mut lens = Box::new(FakeArray { bytes: vec![0u8; 8], elem: 4 });
        let null = core::ptr::null_mut();
        let rc = unsafe { Java_app_aaps_plugins_ml_kernel_AimiMlJni_trainCollect(env, null, obj(&mut id), null, null, obj(&mut lens)) };
        assert_eq!(rc, code::INVALID_ARGUMENT);
    }

    fn ints(v: &[i32]) -> Box<FakeArray> {
        Box::new(FakeArray { bytes: v.iter().flat_map(|i| i.to_ne_bytes()).collect(), elem: 4 })
    }

    fn read_ints(a: &FakeArray) -> Vec<i32> {
        a.bytes.chunks(4).map(|c| i32::from_ne_bytes(c.try_into().unwrap())).collect()
    }

    fn last_error_text(env: JniEnv) -> String {
        let mut buf = bytes(&[0u8; 256]);
        let n = unsafe { Java_app_aaps_plugins_ml_kernel_AimiMlJni_lastError(env, core::ptr::null_mut(), obj(&mut buf)) };
        String::from_utf8(buf.bytes[..n as usize].to_vec()).unwrap()
    }

    #[test]
    fn a_collect_of_an_unknown_run_copies_nothing_to_java() {
        let table = fake_table();
        let mut table_ptr = table.as_ptr();
        let env: JniEnv = &mut table_ptr;
        let mut id = bytes(&[0xAB; 16]);
        let (mut model, mut journal) = (bytes(&[0x55; 8]), bytes(&[0x55; 16]));
        let mut lens = ints(&[8, 16]);
        let rc = unsafe {
            Java_app_aaps_plugins_ml_kernel_AimiMlJni_trainCollect(env, core::ptr::null_mut(), obj(&mut id), obj(&mut model), obj(&mut journal), obj(&mut lens))
        };
        assert_eq!(rc, code::INVALID_ARGUMENT);
        // The Java arrays are not touched, and the lengths say "nothing copied".
        assert_eq!(model.bytes, vec![0x55; 8]);
        assert_eq!(journal.bytes, vec![0x55; 16]);
        assert_eq!(read_ints(&lens), vec![0, 0]);
        assert_eq!(last_error_text(env), "unknown training run id");
    }

    #[test]
    fn a_glue_failure_of_collect_sets_the_lengths_to_0() {
        let table = fake_table();
        let mut table_ptr = table.as_ptr();
        let env: JniEnv = &mut table_ptr;
        let mut short_id = bytes(&[0xAB; 15]);
        let mut journal = bytes(&[0x55; 16]);
        let mut lens = ints(&[0, 16]);
        let null = core::ptr::null_mut();
        let rc = unsafe { Java_app_aaps_plugins_ml_kernel_AimiMlJni_trainCollect(env, null, obj(&mut short_id), null, obj(&mut journal), obj(&mut lens)) };
        assert_eq!(rc, code::INVALID_ARGUMENT);
        assert_eq!(read_ints(&lens), vec![0, 0]);
        assert_eq!(journal.bytes, vec![0x55; 16]);
        assert_eq!(last_error_text(env), "jni: run id array is null or not 16 bytes");
    }

    #[test]
    fn a_glue_failure_never_shows_the_message_of_an_earlier_call() {
        let table = fake_table();
        let mut table_ptr = table.as_ptr();
        let env: JniEnv = &mut table_ptr;
        let null = core::ptr::null_mut();
        // 1. A kernel failure leaves "E_HOST_MISMATCH" in the last error.
        let model = sample_teacher("AIMI", 11, KnownSchema::AimiUamV1, HeadMode::Value).encode();
        let (mut m, mut h, mut f, mut out) = (bytes(&model), bytes(b"OPENAPS_SMB"), floats(&uam_features()), floats(&[7.0]));
        let rc = unsafe { Java_app_aaps_plugins_ml_kernel_AimiMlJni_predictValue(env, null, obj(&mut m), obj(&mut h), obj(&mut f), obj(&mut out)) };
        assert_eq!(rc, code::INVALID_ARGUMENT);
        assert!(last_error_text(env).contains("E_HOST_MISMATCH"));
        // 2. Reading the message does not clear it.
        assert!(last_error_text(env).contains("E_HOST_MISMATCH"));
        // 3. Glue failures (before the C function runs) give their own message, every time.
        let rc = unsafe { Java_app_aaps_plugins_ml_kernel_AimiMlJni_trainCancel(env, null, null) };
        assert_eq!(rc, code::INVALID_ARGUMENT);
        assert_eq!(last_error_text(env), "jni: run id array is null or not 16 bytes");
        let rc = unsafe { Java_app_aaps_plugins_ml_kernel_AimiMlJni_predictValue(env, null, obj(&mut m), obj(&mut h), obj(&mut f), null) };
        assert_eq!(rc, code::INVALID_ARGUMENT);
        assert_eq!(last_error_text(env), "jni: output array is null or empty");
        let rc = unsafe { Java_app_aaps_plugins_ml_kernel_AimiMlJni_trainStart(env, null, null, null, null) };
        assert_eq!(rc, code::INVALID_ARGUMENT);
        assert_eq!(last_error_text(env), "jni: run id array is null or shorter than 16 bytes");
        // 4. A call that works leaves no message.
        let (mut h_ok, mut out_ok) = (bytes(b"AIMI"), floats(&[7.0]));
        let rc = unsafe { Java_app_aaps_plugins_ml_kernel_AimiMlJni_predictValue(env, null, obj(&mut m), obj(&mut h_ok), obj(&mut f), obj(&mut out_ok)) };
        assert_eq!(rc, code::OK);
        assert_eq!(last_error_text(env), "");
    }
}
