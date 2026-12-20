use std::ffi::{c_char, c_int, c_uchar, CString};
use std::ptr;
use std::sync::atomic::{AtomicBool, AtomicI32, AtomicPtr, Ordering};
use std::sync::Mutex;
use std::thread::{self, JoinHandle};

use jni::objects::{JByteArray, JString};
use jni::sys::{jboolean, jint, jlong, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;

use crate::engine::{jstring_to_string, try_acquire_engine};
use crate::pipe::{ignore_sigpipe, RasterPipe};

extern "C" {
    fn prytinq_hpcups_run_filter(
        ppd_path: *const c_char,
        raster_path: *const c_char,
        options: *const c_char,
        user: *const c_char,
        title: *const c_char,
    ) -> c_int;
    static mut g_prytinqSink: Option<extern "C" fn(data: *const c_uchar, len: c_int)>;
}

static ACTIVE_JOB: AtomicPtr<JobState> = AtomicPtr::new(ptr::null_mut());
static LAST_RC: AtomicI32 = AtomicI32::new(-1);

struct JobState {
    pipe: RasterPipe,
    worker: Option<JoinHandle<()>>,
    out: Mutex<Vec<u8>>,
    rc: AtomicI32,
    done: AtomicBool,
    write_buf: Mutex<Vec<i8>>,
    _lock: std::sync::MutexGuard<'static, ()>,
}

struct WorkerCtx {
    job: *mut JobState,
    read_fd: c_int,
    ppd: CString,
    options: CString,
}

unsafe impl Send for WorkerCtx {}

extern "C" fn hpcups_sink_thunk(data: *const c_uchar, len: c_int) {
    let ptr = ACTIVE_JOB.load(Ordering::Acquire);
    if ptr.is_null() || data.is_null() || len <= 0 {
        return;
    }
    let job = unsafe { &*ptr };
    let slice = unsafe { std::slice::from_raw_parts(data, len as usize) };
    if let Ok(mut buf) = job.out.lock() {
        buf.extend_from_slice(slice);
    }
}

fn cstr(s: &str) -> CString {
    CString::new(s.replace('\0', "")).unwrap_or_else(|_| CString::new("").unwrap())
}

fn take_output<'local>(env: &mut JNIEnv<'local>, job: &JobState) -> JByteArray<'local> {
    let chunk = if let Ok(mut buf) = job.out.lock() {
        std::mem::take(&mut *buf)
    } else {
        Vec::new()
    };
    let arr = match env.new_byte_array(chunk.len() as i32) {
        Ok(a) => a,
        Err(_) => return JByteArray::default(),
    };
    if !chunk.is_empty() {
        let src: &[i8] =
            unsafe { std::slice::from_raw_parts(chunk.as_ptr() as *const i8, chunk.len()) };
        let _ = env.set_byte_array_region(&arr, 0, src);
    }
    arr
}

pub fn open(env: &mut JNIEnv, ppd_file: JString, options: JString, tmp_dir: JString) -> jlong {
    let Some(lock) = try_acquire_engine() else {
        return 0;
    };
    let ppd = cstr(&jstring_to_string(env, &ppd_file));
    let opts = cstr(&jstring_to_string(env, &options));
    let tmp = cstr(&jstring_to_string(env, &tmp_dir));
    unsafe {
        libc::setenv(b"TMPDIR\0".as_ptr() as *const c_char, tmp.as_ptr(), 1);
    }
    let Some(mut pipe) = RasterPipe::create() else {
        return 0;
    };
    ignore_sigpipe();
    let read_fd = pipe.take_read_fd();

    let job = Box::new(JobState {
        pipe,
        worker: None,
        out: Mutex::new(Vec::with_capacity(256 * 1024)),
        rc: AtomicI32::new(-1),
        done: AtomicBool::new(false),
        write_buf: Mutex::new(Vec::new()),
        _lock: lock,
    });
    let job_ptr = Box::into_raw(job);
    ACTIVE_JOB.store(job_ptr, Ordering::Release);
    unsafe { g_prytinqSink = Some(hpcups_sink_thunk) };

    let ctx = WorkerCtx {
        job: job_ptr,
        read_fd,
        ppd,
        options: opts,
    };
    let spawned = thread::Builder::new()
        .name("prytinq-hp".to_string())
        .spawn(move || {
            let ctx = ctx;
            let WorkerCtx {
                job,
                read_fd,
                ppd,
                options,
            } = ctx;
            let path = cstr(&format!("fd:{read_fd}"));
            let user = cstr("android");
            let title = cstr("Prytinq");
            let rc = unsafe {
                prytinq_hpcups_run_filter(
                    ppd.as_ptr(),
                    path.as_ptr(),
                    options.as_ptr(),
                    user.as_ptr(),
                    title.as_ptr(),
                )
            };
            unsafe { libc::close(read_fd) };
            let job_ref = unsafe { &*job };
            job_ref.rc.store(rc, Ordering::Release);
            job_ref.done.store(true, Ordering::Release);
        });

    match spawned {
        Ok(handle) => {
            unsafe { (*job_ptr).worker = Some(handle) };
            job_ptr as jlong
        }
        Err(_) => {
            unsafe {
                g_prytinqSink = None;
                libc::close(read_fd);
                ACTIVE_JOB.store(ptr::null_mut(), Ordering::Release);
                drop(Box::from_raw(job_ptr));
            }
            0
        }
    }
}

pub fn write(env: &mut JNIEnv, handle: jlong, data: JByteArray, off: jint, len: jint) -> jboolean {
    if handle == 0 || data.is_null() || off < 0 || len < 0 {
        return JNI_FALSE;
    }
    let job = unsafe { &*(handle as *const JobState) };
    let Ok(mut tmp) = job.write_buf.lock() else {
        return JNI_FALSE;
    };
    let n = len as usize;
    if tmp.len() < n {
        tmp.resize(n, 0);
    }
    if env.get_byte_array_region(&data, off, &mut tmp[..n]).is_err() {
        let _ = env.exception_clear();
        return JNI_FALSE;
    }
    let bytes: &[u8] = unsafe { std::slice::from_raw_parts(tmp.as_ptr() as *const u8, n) };
    if job.pipe.write_all(bytes) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

pub fn drain<'local>(env: &mut JNIEnv<'local>, handle: jlong) -> JByteArray<'local> {
    if handle == 0 {
        return JByteArray::default();
    }
    let job = unsafe { &*(handle as *const JobState) };
    take_output(env, job)
}

pub fn result(handle: jlong) -> jint {
    if handle == 0 {
        return -1;
    }
    let job = unsafe { &*(handle as *const JobState) };
    if job.done.load(Ordering::Acquire) {
        job.rc.load(Ordering::Acquire)
    } else {
        -1
    }
}

pub fn last_result() -> jint {
    LAST_RC.load(Ordering::Acquire)
}

pub fn close<'local>(env: &mut JNIEnv<'local>, handle: jlong) -> JByteArray<'local> {
    if handle == 0 {
        return JByteArray::default();
    }
    let mut job = unsafe { Box::from_raw(handle as *mut JobState) };
    job.pipe.close_write();
    if let Some(worker) = job.worker.take() {
        let _ = worker.join();
    }
    let remaining = take_output(env, &job);
    ACTIVE_JOB.store(ptr::null_mut(), Ordering::Release);
    unsafe { g_prytinqSink = None };
    LAST_RC.store(job.rc.load(Ordering::Acquire), Ordering::Release);
    remaining
}
