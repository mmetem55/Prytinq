use jni::objects::{GlobalRef, JByteArray, JMethodID, JObject, JValue};
use jni::signature::{Primitive, ReturnType};
use jni::JNIEnv;

use crate::engine::jvm;

pub const SINK_CHUNK_SIZE: usize = 256 * 1024;

/// Batches native output chunks into a reusable 256 KB Java byte array to minimize JNI upcalls.
pub struct BatchedJniSink {
    sink_ref: GlobalRef,
    write_method: JMethodID,
    buf_ref: GlobalRef,
    staging: Vec<u8>,
    failed: bool,
}

unsafe impl Send for BatchedJniSink {}

impl BatchedJniSink {
    pub fn new(env: &mut JNIEnv, sink_obj: JObject) -> Option<Self> {
        if sink_obj.is_null() {
            return None;
        }
        let cls = env.get_object_class(&sink_obj).ok()?;
        let write_method = env.get_method_id(cls, "write", "([BI)Z").ok()?;
        let sink_ref = env.new_global_ref(sink_obj).ok()?;
        let local_arr = env.new_byte_array(SINK_CHUNK_SIZE as i32).ok()?;
        let buf_ref = env.new_global_ref(local_arr).ok()?;
        Some(Self {
            sink_ref,
            write_method,
            buf_ref,
            staging: Vec::with_capacity(SINK_CHUNK_SIZE),
            failed: false,
        })
    }

    pub fn is_failed(&self) -> bool {
        self.failed
    }

    pub fn push_with_env(&mut self, env: &mut JNIEnv, mut data: &[u8]) -> bool {
        if self.failed {
            return false;
        }
        while !data.is_empty() {
            let space = SINK_CHUNK_SIZE - self.staging.len();
            let take = space.min(data.len());
            self.staging.extend_from_slice(&data[..take]);
            data = &data[take..];
            if self.staging.len() >= SINK_CHUNK_SIZE && !self.flush_with_env(env) {
                return false;
            }
        }
        true
    }

    pub fn push_attached(&mut self, data: &[u8]) -> bool {
        if self.failed {
            return false;
        }
        let Some(vm) = jvm() else {
            self.failed = true;
            return false;
        };
        let Ok(mut guard) = vm.attach_current_thread_permanently() else {
            self.failed = true;
            return false;
        };
        self.push_with_env(&mut guard, data)
    }

    pub fn flush_with_env(&mut self, env: &mut JNIEnv) -> bool {
        if self.staging.is_empty() {
            return !self.failed;
        }
        let len = self.staging.len() as i32;
        let arr: &JByteArray = self.buf_ref.as_obj().into();
        let src: &[i8] = unsafe {
            std::slice::from_raw_parts(self.staging.as_ptr() as *const i8, self.staging.len())
        };
        let set_res = env.set_byte_array_region(arr, 0, src);
        self.staging.clear();
        if set_res.is_err() {
            let _ = env.exception_clear();
            self.failed = true;
            return false;
        }
        let args = [
            JValue::Object(self.buf_ref.as_obj()).as_jni(),
            JValue::Int(len).as_jni(),
        ];
        let call_res = unsafe {
            env.call_method_unchecked(
                self.sink_ref.as_obj(),
                self.write_method,
                ReturnType::Primitive(Primitive::Boolean),
                &args,
            )
        };
        match call_res {
            Ok(v) => {
                if env.exception_check().unwrap_or(false) {
                    let _ = env.exception_clear();
                    self.failed = true;
                    return false;
                }
                let ok = v.z().unwrap_or(false);
                if !ok {
                    self.failed = true;
                }
                ok
            }
            Err(_) => {
                let _ = env.exception_clear();
                self.failed = true;
                false
            }
        }
    }

    pub fn flush_attached(&mut self) -> bool {
        if self.staging.is_empty() {
            return !self.failed;
        }
        let Some(vm) = jvm() else {
            self.failed = true;
            return false;
        };
        let Ok(mut guard) = vm.attach_current_thread_permanently() else {
            self.failed = true;
            return false;
        };
        self.flush_with_env(&mut guard)
    }
}
