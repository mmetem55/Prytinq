use std::ffi::{c_char, c_int, c_long, c_void, CString};
use std::ptr;

use jni::objects::{JByteArray, JObject, JString};
use jni::sys::{jboolean, jint, jlong, JNI_TRUE};
use jni::JNIEnv;

use crate::engine::{jstring_to_string, try_acquire_engine, ERR_BAD_STATE};
use crate::sink::BatchedJniSink;

#[repr(C)]
struct EscprSession {
    _private: [u8; 0],
}

type EscprSinkFn = extern "C" fn(ctx: *mut c_void, data: *const u8, len: u32) -> c_int;

extern "C" {
    fn escpr_open(
        model: *const c_char,
        width_px: c_long,
        height_px: c_long,
        dpi: c_int,
        color: c_int,
        media: *const c_char,
        quality: *const c_char,
        duplex: *const c_char,
        inputslot: *const c_char,
        brightness: c_int,
        contrast: c_int,
        saturation: c_int,
        quiet: c_int,
        sink: EscprSinkFn,
        sink_ctx: *mut c_void,
    ) -> *mut EscprSession;
    fn escpr_start_page(s: *mut EscprSession, pages_remaining: c_int) -> c_int;
    fn escpr_write_line(s: *mut EscprSession, line: *const u8, bytes: c_int) -> c_int;
    fn escpr_end_page(s: *mut EscprSession, last: c_int) -> c_int;
    fn escpr_end_job(s: *mut EscprSession) -> c_int;
    fn escpr_cancel(s: *mut EscprSession) -> c_int;
    fn escpr_close(s: *mut EscprSession);
    fn escpr_last_error() -> c_int;
}

struct SessionState {
    raw: *mut EscprSession,
    sink: BatchedJniSink,
    current_env: *mut jni::sys::JNIEnv,
    line_buf: Vec<u8>,
    line_bytes: usize,
    _lock: std::sync::MutexGuard<'static, ()>,
}

impl SessionState {
    fn refresh_env(&mut self, env: &mut JNIEnv) {
        self.current_env = env.get_raw();
    }

    fn flush(&mut self, env: &mut JNIEnv) -> bool {
        self.sink.flush_with_env(env)
    }
}

impl Drop for SessionState {
    fn drop(&mut self) {
        if !self.raw.is_null() {
            unsafe { escpr_close(self.raw) };
            self.raw = ptr::null_mut();
        }
    }
}

extern "C" fn escpr_sink_thunk(ctx: *mut c_void, data: *const u8, len: u32) -> c_int {
    if ctx.is_null() || data.is_null() || len == 0 {
        return 1;
    }
    let state = unsafe { &mut *(ctx as *mut SessionState) };
    let slice = unsafe { std::slice::from_raw_parts(data, len as usize) };
    let ok = if !state.current_env.is_null() {
        let Ok(mut env) = (unsafe { JNIEnv::from_raw(state.current_env) }) else {
            return 0;
        };
        state.sink.push_with_env(&mut env, slice)
    } else {
        state.sink.push_attached(slice)
    };
    if ok { 1 } else { 0 }
}

fn cstr(s: &str) -> CString {
    CString::new(s.replace('\0', "")).unwrap_or_else(|_| CString::new("").unwrap())
}

#[allow(clippy::too_many_arguments)]
pub fn open(
    env: &mut JNIEnv,
    model: JString,
    width_px: jint,
    height_px: jint,
    dpi: jint,
    color: jboolean,
    media: JString,
    quality: JString,
    duplex: JString,
    input_slot: JString,
    brightness: jint,
    contrast: jint,
    saturation: jint,
    quiet: jboolean,
    sink_obj: JObject,
) -> jlong {
    let Some(lock) = try_acquire_engine() else {
        return 0;
    };
    let Some(sink) = BatchedJniSink::new(env, sink_obj) else {
        return 0;
    };
    let m = cstr(&jstring_to_string(env, &model));
    let md = cstr(&jstring_to_string(env, &media));
    let q = cstr(&jstring_to_string(env, &quality));
    let d = cstr(&jstring_to_string(env, &duplex));
    let slot = cstr(&jstring_to_string(env, &input_slot));

    let is_color = color == JNI_TRUE;
    let line_bytes = (width_px.max(0) as usize) * if is_color { 3 } else { 1 };

    let mut state = Box::new(SessionState {
        raw: ptr::null_mut(),
        sink,
        current_env: env.get_raw(),
        line_buf: vec![0u8; line_bytes.max(1)],
        line_bytes,
        _lock: lock,
    });

    let ctx_ptr: *mut c_void = (&mut *state as *mut SessionState) as *mut c_void;
    let raw = unsafe {
        escpr_open(
            m.as_ptr(),
            width_px as c_long,
            height_px as c_long,
            dpi,
            if is_color { 1 } else { 0 },
            md.as_ptr(),
            q.as_ptr(),
            d.as_ptr(),
            slot.as_ptr(),
            brightness,
            contrast,
            saturation,
            if quiet == JNI_TRUE { 1 } else { 0 },
            escpr_sink_thunk,
            ctx_ptr,
        )
    };
    if raw.is_null() {
        return 0;
    }
    state.raw = raw;
    let _ = state.flush(env);
    Box::into_raw(state) as jlong
}

pub fn last_error() -> jint {
    unsafe { escpr_last_error() }
}

pub fn start_page(env: &mut JNIEnv, handle: jlong, remaining: jint) -> jint {
    if handle == 0 {
        return ERR_BAD_STATE;
    }
    let state = unsafe { &mut *(handle as *mut SessionState) };
    state.refresh_env(env);
    let rc = unsafe { escpr_start_page(state.raw, remaining) };
    if rc == 0 && !state.flush(env) {
        return -9005;
    }
    rc
}

pub fn write_line(env: &mut JNIEnv, handle: jlong, line: JByteArray) -> jint {
    if handle == 0 || line.is_null() {
        return ERR_BAD_STATE;
    }
    let state = unsafe { &mut *(handle as *mut SessionState) };
    state.refresh_env(env);
    let len = match env.get_array_length(&line) {
        Ok(n) => n as usize,
        Err(_) => return ERR_BAD_STATE,
    };
    if len != state.line_bytes {
        return -9003;
    }
    let dst: &mut [i8] =
        unsafe { std::slice::from_raw_parts_mut(state.line_buf.as_mut_ptr() as *mut i8, len) };
    if env.get_byte_array_region(&line, 0, dst).is_err() {
        let _ = env.exception_clear();
        return ERR_BAD_STATE;
    }
    unsafe { escpr_write_line(state.raw, state.line_buf.as_ptr(), len as c_int) }
}

pub fn end_page(env: &mut JNIEnv, handle: jlong, last: jboolean) -> jint {
    if handle == 0 {
        return ERR_BAD_STATE;
    }
    let state = unsafe { &mut *(handle as *mut SessionState) };
    state.refresh_env(env);
    let rc = unsafe { escpr_end_page(state.raw, if last == JNI_TRUE { 1 } else { 0 }) };
    if !state.flush(env) && rc == 0 {
        return -9005;
    }
    rc
}

pub fn end_job(env: &mut JNIEnv, handle: jlong) -> jint {
    if handle == 0 {
        return ERR_BAD_STATE;
    }
    let state = unsafe { &mut *(handle as *mut SessionState) };
    state.refresh_env(env);
    let rc = unsafe { escpr_end_job(state.raw) };
    if !state.flush(env) && rc == 0 {
        return -9005;
    }
    rc
}

pub fn cancel(env: &mut JNIEnv, handle: jlong) {
    if handle == 0 {
        return;
    }
    let state = unsafe { &mut *(handle as *mut SessionState) };
    state.refresh_env(env);
    unsafe { escpr_cancel(state.raw) };
    let _ = state.flush(env);
}

pub fn close(env: &mut JNIEnv, handle: jlong) {
    if handle == 0 {
        return;
    }
    let mut state = unsafe { Box::from_raw(handle as *mut SessionState) };
    state.refresh_env(env);
    if !state.raw.is_null() {
        unsafe { escpr_close(state.raw) };
        state.raw = ptr::null_mut();
    }
    let _ = state.flush(env);
    // Box drops here, releasing GlobalRefs and ENGINE_LOCK.
}
