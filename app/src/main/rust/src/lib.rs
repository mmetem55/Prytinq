mod drivers;
mod engine;
mod pipe;
mod sink;

use std::ffi::c_void;

use jni::objects::{JByteArray, JClass, JObject, JString};
use jni::sys::{jboolean, jint, jlong, jstring, JNI_VERSION_1_6};
use jni::{JNIEnv, JavaVM};

#[no_mangle]
pub extern "system" fn JNI_OnLoad(vm: JavaVM, _reserved: *mut c_void) -> jint {
    engine::set_jvm(vm);
    JNI_VERSION_1_6
}

// --- PrytinqCoreNative ---

#[no_mangle]
pub extern "system" fn Java_com_mmetem55_prytinq_driver_core_PrytinqCoreNative_nativeEngineVersion(
    env: JNIEnv,
    _cls: JClass,
) -> jstring {
    env.new_string("prytinq-core-rust-0.2.3")
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

// --- EscprNative ---

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_mmetem55_prytinq_driver_epson_EscprNative_open(
    mut env: JNIEnv,
    _obj: JObject,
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
    sink: JObject,
) -> jlong {
    drivers::escpr::open(
        &mut env, model, width_px, height_px, dpi, color, media, quality, duplex, input_slot,
        brightness, contrast, saturation, quiet, sink,
    )
}

#[no_mangle]
pub extern "system" fn Java_com_mmetem55_prytinq_driver_epson_EscprNative_lastError(
    _env: JNIEnv,
    _obj: JObject,
) -> jint {
    drivers::escpr::last_error()
}

#[no_mangle]
pub extern "system" fn Java_com_mmetem55_prytinq_driver_epson_EscprNative_startPageN(
    mut env: JNIEnv,
    _obj: JObject,
    h: jlong,
    remaining: jint,
) -> jint {
    drivers::escpr::start_page(&mut env, h, remaining)
}

#[no_mangle]
pub extern "system" fn Java_com_mmetem55_prytinq_driver_epson_EscprNative_writeLine(
    mut env: JNIEnv,
    _obj: JObject,
    h: jlong,
    line: JByteArray,
) -> jint {
    drivers::escpr::write_line(&mut env, h, line)
}

#[no_mangle]
pub extern "system" fn Java_com_mmetem55_prytinq_driver_epson_EscprNative_endPage(
    mut env: JNIEnv,
    _obj: JObject,
    h: jlong,
    last: jboolean,
) -> jint {
    drivers::escpr::end_page(&mut env, h, last)
}

#[no_mangle]
pub extern "system" fn Java_com_mmetem55_prytinq_driver_epson_EscprNative_endJob(
    mut env: JNIEnv,
    _obj: JObject,
    h: jlong,
) -> jint {
    drivers::escpr::end_job(&mut env, h)
}

#[no_mangle]
pub extern "system" fn Java_com_mmetem55_prytinq_driver_epson_EscprNative_cancel(
    mut env: JNIEnv,
    _obj: JObject,
    h: jlong,
) {
    drivers::escpr::cancel(&mut env, h);
}

#[no_mangle]
pub extern "system" fn Java_com_mmetem55_prytinq_driver_epson_EscprNative_close(
    mut env: JNIEnv,
    _obj: JObject,
    h: jlong,
) {
    drivers::escpr::close(&mut env, h);
}

// --- GutenprintNative ---

#[no_mangle]
pub extern "system" fn Java_com_mmetem55_prytinq_driver_gutenprint_GutenprintNative_init(
    mut env: JNIEnv,
    _obj: JObject,
    data_dir: JString,
) -> jint {
    drivers::gutenprint::init(&mut env, data_dir)
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_mmetem55_prytinq_driver_gutenprint_GutenprintNative_open(
    mut env: JNIEnv,
    _obj: JObject,
    driver: JString,
    page_size: JString,
    page_w_pt: jint,
    page_h_pt: jint,
    width_px: jint,
    height_px: jint,
    dpi: jint,
    color: jboolean,
    resolution_idx: jint,
    quality_idx: jint,
    media_type: JString,
    input_slot: JString,
    duplex: jint,
    options: JString,
    ppd_path: JString,
    sink: JObject,
) -> jlong {
    drivers::gutenprint::open(
        &mut env,
        driver,
        page_size,
        page_w_pt,
        page_h_pt,
        width_px,
        height_px,
        dpi,
        color,
        resolution_idx,
        quality_idx,
        media_type,
        input_slot,
        duplex,
        options,
        ppd_path,
        sink,
    )
}

#[no_mangle]
pub extern "system" fn Java_com_mmetem55_prytinq_driver_gutenprint_GutenprintNative_startPage(
    _env: JNIEnv,
    _obj: JObject,
    h: jlong,
) -> jint {
    drivers::gutenprint::start_page(h)
}

#[no_mangle]
pub extern "system" fn Java_com_mmetem55_prytinq_driver_gutenprint_GutenprintNative_writeRow(
    mut env: JNIEnv,
    _obj: JObject,
    h: jlong,
    row: JByteArray,
) -> jint {
    drivers::gutenprint::write_row(&mut env, h, row)
}

#[no_mangle]
pub extern "system" fn Java_com_mmetem55_prytinq_driver_gutenprint_GutenprintNative_cancel(
    _env: JNIEnv,
    _obj: JObject,
    h: jlong,
) {
    drivers::gutenprint::cancel(h);
}

#[no_mangle]
pub extern "system" fn Java_com_mmetem55_prytinq_driver_gutenprint_GutenprintNative_finish(
    _env: JNIEnv,
    _obj: JObject,
    h: jlong,
) -> jint {
    drivers::gutenprint::finish(h)
}

#[no_mangle]
pub extern "system" fn Java_com_mmetem55_prytinq_driver_gutenprint_GutenprintNative_close(
    _env: JNIEnv,
    _obj: JObject,
    h: jlong,
) {
    drivers::gutenprint::close(h);
}

#[no_mangle]
pub extern "system" fn Java_com_mmetem55_prytinq_driver_gutenprint_GutenprintNative_lastError(
    _env: JNIEnv,
    _obj: JObject,
) -> jint {
    drivers::gutenprint::last_error()
}

// --- HpcupsNative ---

#[no_mangle]
pub extern "system" fn Java_com_mmetem55_prytinq_driver_hp_HpcupsNative_nativeFilterOpen(
    mut env: JNIEnv,
    _obj: JObject,
    ppd_file: JString,
    options: JString,
    tmp_dir: JString,
) -> jlong {
    drivers::hpcups::open(&mut env, ppd_file, options, tmp_dir)
}

#[no_mangle]
pub extern "system" fn Java_com_mmetem55_prytinq_driver_hp_HpcupsNative_nativeFilterWrite(
    mut env: JNIEnv,
    _obj: JObject,
    handle: jlong,
    data: JByteArray,
    off: jint,
    len: jint,
) -> jboolean {
    drivers::hpcups::write(&mut env, handle, data, off, len)
}

#[no_mangle]
pub extern "system" fn Java_com_mmetem55_prytinq_driver_hp_HpcupsNative_nativeFilterDrain<'local>(
    mut env: JNIEnv<'local>,
    _obj: JObject,
    handle: jlong,
) -> JByteArray<'local> {
    drivers::hpcups::drain(&mut env, handle)
}

#[no_mangle]
pub extern "system" fn Java_com_mmetem55_prytinq_driver_hp_HpcupsNative_nativeFilterResult(
    _env: JNIEnv,
    _obj: JObject,
    handle: jlong,
) -> jint {
    drivers::hpcups::result(handle)
}

#[no_mangle]
pub extern "system" fn Java_com_mmetem55_prytinq_driver_hp_HpcupsNative_nativeFilterLastResult(
    _env: JNIEnv,
    _obj: JObject,
) -> jint {
    drivers::hpcups::last_result()
}

#[no_mangle]
pub extern "system" fn Java_com_mmetem55_prytinq_driver_hp_HpcupsNative_nativeFilterClose<'local>(
    mut env: JNIEnv<'local>,
    _obj: JObject,
    handle: jlong,
) -> JByteArray<'local> {
    drivers::hpcups::close(&mut env, handle)
}
