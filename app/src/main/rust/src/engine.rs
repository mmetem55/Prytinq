use std::sync::{Mutex, MutexGuard, OnceLock};

use jni::objects::JString;
use jni::{JNIEnv, JavaVM};

pub const ERR_NONE: i32 = 0;
pub const ERR_BUSY: i32 = -9001;
pub const ERR_BAD_STATE: i32 = -9002;
pub const ERR_BAD_ARG: i32 = -9003;
#[allow(dead_code)]
pub const ERR_UNSUPPORTED: i32 = -9004;
pub const ERR_IO: i32 = -9005;
pub const ERR_NOT_INIT: i32 = -9006;

static JAVA_VM: OnceLock<JavaVM> = OnceLock::new();
static ENGINE_LOCK: Mutex<()> = Mutex::new(());

pub fn set_jvm(vm: JavaVM) {
    let _ = JAVA_VM.set(vm);
}

pub fn jvm() -> Option<&'static JavaVM> {
    JAVA_VM.get()
}

pub fn try_acquire_engine() -> Option<MutexGuard<'static, ()>> {
    ENGINE_LOCK.try_lock().ok()
}

pub fn jstring_to_string(env: &mut JNIEnv, s: &JString) -> String {
    if s.is_null() {
        return String::new();
    }
    match env.get_string(s) {
        Ok(jstr) => jstr.to_string_lossy().into_owned(),
        Err(_) => {
            let _ = env.exception_clear();
            String::new()
        }
    }
}
