use std::ffi::{c_char, c_int, c_uchar, CString};
use std::ptr;
use std::sync::atomic::{AtomicBool, AtomicI32, AtomicPtr, Ordering};
use std::thread::{self, JoinHandle};

use jni::objects::{JByteArray, JObject, JString};
use jni::sys::{jboolean, jint, jlong, JNI_TRUE};
use jni::JNIEnv;

use crate::engine::{
    jstring_to_string, jvm, try_acquire_engine, ERR_BAD_ARG, ERR_BUSY, ERR_IO, ERR_NONE,
    ERR_NOT_INIT,
};
use crate::pipe::{ignore_sigpipe, RasterPipe};
use crate::sink::BatchedJniSink;

extern "C" {
    fn gp_filter_main(argc: c_int, argv: *mut *mut c_char) -> c_int;
    fn gp_filter_cancel();
    static mut gp_sink: Option<extern "C" fn(data: *const c_uchar, len: c_int)>;
    fn gp_write_page_header(
        fd: c_int,
        page_size: *const c_char,
        media_type: *const c_char,
        input_slot: *const c_char,
        page_w_pt: c_int,
        page_h_pt: c_int,
        width_px: c_int,
        height_px: c_int,
        dpi: c_int,
        color: c_int,
        res_idx: c_int,
        q_idx: c_int,
        duplex: c_int,
    ) -> c_int;
}

static INITED: AtomicBool = AtomicBool::new(false);
static LAST_ERROR: AtomicI32 = AtomicI32::new(0);
static ACTIVE_JOB: AtomicPtr<JobState> = AtomicPtr::new(ptr::null_mut());

struct JobState {
    pipe: RasterPipe,
    worker: Option<JoinHandle<()>>,
    sink: BatchedJniSink,
    page_size: CString,
    media_type: CString,
    input_slot: CString,
    page_w: i32,
    page_h: i32,
    width_px: i32,
    height_px: i32,
    dpi: i32,
    res_idx: i32,
    q_idx: i32,
    duplex: i32,
    color: bool,
    header_started: bool,
    rc: AtomicI32,
    cancel_requested: AtomicBool,
    sink_failed: AtomicBool,
    row_buf: Vec<u8>,
    _lock: std::sync::MutexGuard<'static, ()>,
}

struct WorkerCtx {
    job: *mut JobState,
    read_fd: c_int,
    options: CString,
    ppd_path: CString,
}

unsafe impl Send for WorkerCtx {}

extern "C" fn gp_sink_thunk(data: *const c_uchar, len: c_int) {
    let ptr = ACTIVE_JOB.load(Ordering::Acquire);
    if ptr.is_null() || data.is_null() || len <= 0 {
        return;
    }
    let job = unsafe { &mut *ptr };
    if job.sink_failed.load(Ordering::Acquire) {
        return;
    }
    if job.cancel_requested.load(Ordering::Acquire) {
        unsafe { gp_filter_cancel() };
        return;
    }
    let slice = unsafe { std::slice::from_raw_parts(data, len as usize) };
    if !job.sink.push_attached(slice) {
        job.sink_failed.store(true, Ordering::Release);
        unsafe { gp_filter_cancel() };
    }
}

fn cstr(s: &str) -> CString {
    CString::new(s.replace('\0', "")).unwrap_or_else(|_| CString::new("").unwrap())
}

pub fn init(env: &mut JNIEnv, data_dir: JString) -> jint {
    let dir = jstring_to_string(env, &data_dir);
    if dir.is_empty() {
        return ERR_BAD_ARG;
    }
    let c_dir = cstr(&dir);
    unsafe {
        libc::setenv(b"STP_DATA_PATH\0".as_ptr() as *const c_char, c_dir.as_ptr(), 1);
        libc::setenv(
            b"STP_SUPPRESS_MESSAGES\0".as_ptr() as *const c_char,
            b"1\0".as_ptr() as *const c_char,
            1,
        );
        libc::setenv(
            b"STP_SUPPRESS_VERBOSE_MESSAGES\0".as_ptr() as *const c_char,
            b"1\0".as_ptr() as *const c_char,
            1,
        );
    }
    ignore_sigpipe();
    INITED.store(true, Ordering::Release);
    ERR_NONE
}

#[allow(clippy::too_many_arguments)]
pub fn open(
    env: &mut JNIEnv,
    _driver: JString,
    page_size: JString,
    page_w_pt: jint,
    page_h_pt: jint,
    width_px: jint,
    height_px: jint,
    dpi: jint,
    color: jboolean,
    res_idx: jint,
    q_idx: jint,
    media_type: JString,
    input_slot: JString,
    duplex: jint,
    options: JString,
    ppd_path: JString,
    sink_obj: JObject,
) -> jlong {
    LAST_ERROR.store(0, Ordering::Release);
    if !INITED.load(Ordering::Acquire) {
        LAST_ERROR.store(ERR_NOT_INIT, Ordering::Release);
        return 0;
    }
    let Some(lock) = try_acquire_engine() else {
        LAST_ERROR.store(ERR_BUSY, Ordering::Release);
        return 0;
    };
    let ppd = jstring_to_string(env, &ppd_path);
    if width_px <= 0 || height_px <= 0 || dpi <= 0 || ppd.is_empty() {
        LAST_ERROR.store(ERR_BAD_ARG, Ordering::Release);
        return 0;
    }
    let Some(sink) = BatchedJniSink::new(env, sink_obj) else {
        LAST_ERROR.store(ERR_IO, Ordering::Release);
        return 0;
    };
    let Some(mut pipe) = RasterPipe::create() else {
        LAST_ERROR.store(ERR_IO, Ordering::Release);
        return 0;
    };
    let read_fd = pipe.take_read_fd();
    let opts = cstr(&jstring_to_string(env, &options));
    let ppd_c = cstr(&ppd);
    let ps_c = cstr(&jstring_to_string(env, &page_size));
    let mt_c = cstr(&jstring_to_string(env, &media_type));
    let slot_c = cstr(&jstring_to_string(env, &input_slot));

    let job = Box::new(JobState {
        pipe,
        worker: None,
        sink,
        page_size: ps_c,
        media_type: mt_c,
        input_slot: slot_c,
        page_w: page_w_pt,
        page_h: page_h_pt,
        width_px,
        height_px,
        dpi,
        res_idx,
        q_idx,
        duplex,
        color: color == JNI_TRUE,
        header_started: false,
        rc: AtomicI32::new(-1),
        cancel_requested: AtomicBool::new(false),
        sink_failed: AtomicBool::new(false),
        row_buf: Vec::new(),
        _lock: lock,
    });
    let job_ptr = Box::into_raw(job);
    ACTIVE_JOB.store(job_ptr, Ordering::Release);
    unsafe { gp_sink = Some(gp_sink_thunk) };

    let ctx = WorkerCtx {
        job: job_ptr,
        read_fd,
        options: opts,
        ppd_path: ppd_c,
    };

    let spawned = thread::Builder::new()
        .name("prytinq-gp".to_string())
        .spawn(move || {
            let ctx = ctx;
            let WorkerCtx {
                job,
                read_fd,
                options,
                ppd_path,
            } = ctx;
            let fd_arg = cstr(&format!("fd:{read_fd}"));
            let prog = cstr("gp");
            let one = cstr("1");
            let user = cstr("android");
            let title = cstr("Prytinq");
            let mut argv: [*mut c_char; 8] = [
                prog.as_ptr() as *mut c_char,
                one.as_ptr() as *mut c_char,
                user.as_ptr() as *mut c_char,
                title.as_ptr() as *mut c_char,
                one.as_ptr() as *mut c_char,
                options.as_ptr() as *mut c_char,
                fd_arg.as_ptr() as *mut c_char,
                ptr::null_mut(),
            ];
            unsafe {
                libc::setenv(b"PPD\0".as_ptr() as *const c_char, ppd_path.as_ptr(), 1);
            }
            let rc = unsafe { gp_filter_main(7, argv.as_mut_ptr()) };
            let job_ref = unsafe { &mut *job };
            job_ref.rc.store(rc, Ordering::Release);
            if !job_ref.sink_failed.load(Ordering::Acquire)
                && !job_ref.cancel_requested.load(Ordering::Acquire)
            {
                let _ = job_ref.sink.flush_attached();
            }
            if let Some(vm) = jvm() {
                unsafe { vm.detach_current_thread() };
            }
            unsafe { libc::close(read_fd) };
        });

    match spawned {
        Ok(handle) => {
            unsafe { (*job_ptr).worker = Some(handle) };
            job_ptr as jlong
        }
        Err(_) => {
            unsafe {
                gp_sink = None;
                libc::close(read_fd);
                ACTIVE_JOB.store(ptr::null_mut(), Ordering::Release);
                drop(Box::from_raw(job_ptr));
            }
            LAST_ERROR.store(ERR_IO, Ordering::Release);
            0
        }
    }
}

pub fn start_page(handle: jlong) -> jint {
    if handle == 0 {
        return ERR_BAD_ARG;
    }
    let job = unsafe { &mut *(handle as *mut JobState) };
    if !job.header_started {
        if !job.pipe.write_all(b"3SaR") {
            return ERR_IO;
        }
        job.header_started = true;
    }
    let fd = job.pipe.write_fd();
    if fd < 0 {
        return ERR_IO;
    }
    let rc = unsafe {
        gp_write_page_header(
            fd,
            job.page_size.as_ptr(),
            job.media_type.as_ptr(),
            job.input_slot.as_ptr(),
            job.page_w,
            job.page_h,
            job.width_px,
            job.height_px,
            job.dpi,
            if job.color { 1 } else { 0 },
            job.res_idx,
            job.q_idx,
            job.duplex,
        )
    };
    if rc == 0 { ERR_NONE } else { ERR_IO }
}

pub fn write_row(env: &mut JNIEnv, handle: jlong, row: JByteArray) -> jint {
    if handle == 0 || row.is_null() {
        return ERR_BAD_ARG;
    }
    let job = unsafe { &mut *(handle as *mut JobState) };
    let need = (job.width_px.max(0) as usize) * if job.color { 3 } else { 1 };
    let len = match env.get_array_length(&row) {
        Ok(n) => n as usize,
        Err(_) => return ERR_BAD_ARG,
    };
    if len < need {
        return ERR_BAD_ARG;
    }
    if job.row_buf.len() < need {
        job.row_buf.resize(need, 0);
    }
    let dst: &mut [i8] =
        unsafe { std::slice::from_raw_parts_mut(job.row_buf.as_mut_ptr() as *mut i8, need) };
    if env.get_byte_array_region(&row, 0, dst).is_err() {
        let _ = env.exception_clear();
        return ERR_IO;
    }
    if job.pipe.write_all(&job.row_buf[..need]) {
        ERR_NONE
    } else {
        ERR_IO
    }
}

pub fn cancel(handle: jlong) {
    if handle == 0 {
        return;
    }
    let job = unsafe { &mut *(handle as *mut JobState) };
    job.cancel_requested.store(true, Ordering::Release);
    unsafe { gp_filter_cancel() };
    job.pipe.close_write();
}

pub fn finish(handle: jlong) -> jint {
    if handle == 0 {
        return ERR_BAD_ARG;
    }
    let job = unsafe { &mut *(handle as *mut JobState) };
    job.pipe.close_write();
    if let Some(worker) = job.worker.take() {
        let _ = worker.join();
    }
    if job.sink_failed.load(Ordering::Acquire) {
        ERR_IO
    } else {
        job.rc.load(Ordering::Acquire)
    }
}

pub fn close(handle: jlong) {
    if handle == 0 {
        return;
    }
    let mut job = unsafe { Box::from_raw(handle as *mut JobState) };
    job.pipe.close_write();
    if let Some(worker) = job.worker.take() {
        job.cancel_requested.store(true, Ordering::Release);
        unsafe { gp_filter_cancel() };
        let _ = worker.join();
    }
    unsafe { gp_sink = None };
    ACTIVE_JOB.store(ptr::null_mut(), Ordering::Release);
}

pub fn last_error() -> jint {
    LAST_ERROR.load(Ordering::Acquire)
}
