// JNI bridge: com.mmetem55.prytinq.driver.epson.EscprNative -> escpr_session (Epson ESC/P-R, GPL-2.0-or-later).
// The ESC/P-R byte stream is delivered to EscprSink.write(byte[], int) synchronously, on the thread that made the native call, so the JNIEnv of the
// current call is valid inside the sink.
#include <jni.h>
#include <cstdlib>
#include <cstring>

#include "escpr_session.h"

namespace {

constexpr jint kChunk = 16 * 1024;

struct JSession {  // calloc'd: all members start zeroed
    escpr_session* s;
    JNIEnv* env;                   // refreshed on every native entry
    jobject sink;                  // global ref
    jmethodID write;
    jbyteArray buf;                // global ref, kChunk bytes
    uint8_t* line;                 // staging copy of one input row
    int lineBytes;
};

int sinkThunk(void* ctx, const uint8_t* data, uint32_t len) {
    auto* js = static_cast<JSession*>(ctx);
    JNIEnv* env = js->env;
    uint32_t off = 0;
    while (off < len) {
        jint n = static_cast<jint>(len - off > static_cast<uint32_t>(kChunk) ? kChunk : len - off);
        env->SetByteArrayRegion(js->buf, 0, n, reinterpret_cast<const jbyte*>(data + off));
        jboolean ok = env->CallBooleanMethod(js->sink, js->write, js->buf, n);
        if (env->ExceptionCheck()) { env->ExceptionClear(); return 0; }
        if (!ok) return 0;
        off += static_cast<uint32_t>(n);
    }
    return 1;
}

// Owns a malloc'd UTF-8 copy of a Java string ("" for null); no C++ runtime needed.
struct Utf {
    char* p;
    Utf(JNIEnv* env, jstring s) : p(nullptr) {
        const char* c = s ? env->GetStringUTFChars(s, nullptr) : nullptr;
        p = strdup(c ? c : "");
        if (c) env->ReleaseStringUTFChars(s, c);
    }
    ~Utf() { free(p); }
    Utf(const Utf&) = delete;
    Utf& operator=(const Utf&) = delete;
};

JSession* from(JNIEnv* env, jlong h) {
    auto* js = reinterpret_cast<JSession*>(h);
    if (js) js->env = env;
    return js;
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL Java_com_mmetem55_prytinq_driver_epson_EscprNative_open(
    JNIEnv* env, jobject, jstring model, jint widthPx, jint heightPx, jint dpi, jboolean color,
    jstring media, jstring quality, jstring duplex, jstring inputSlot,
    jint brightness, jint contrast, jint saturation, jboolean quiet, jobject sink) {
    if (!sink) return 0;
    auto* js = static_cast<JSession*>(calloc(1, sizeof(JSession)));
    if (!js) return 0;
    js->env = env;
    jclass cls = env->GetObjectClass(sink);
    js->write = env->GetMethodID(cls, "write", "([BI)Z");
    env->DeleteLocalRef(cls);
    if (!js->write) { env->ExceptionClear(); free(js); return 0; }
    js->sink = env->NewGlobalRef(sink);
    jbyteArray local = env->NewByteArray(kChunk);
    js->buf = static_cast<jbyteArray>(env->NewGlobalRef(local));
    env->DeleteLocalRef(local);
    js->lineBytes = widthPx * (color ? 3 : 1);
    js->line = static_cast<uint8_t*>(malloc(static_cast<size_t>(js->lineBytes > 0 ? js->lineBytes : 1)));

    Utf m(env, model), md(env, media), q(env, quality), d(env, duplex), slot(env, inputSlot);
    js->s = escpr_open(m.p, widthPx, heightPx, dpi, color ? 1 : 0, md.p, q.p, d.p, slot.p,
                       brightness, contrast, saturation, quiet ? 1 : 0, sinkThunk, js);
    if (!js->s) {
        env->DeleteGlobalRef(js->sink);
        env->DeleteGlobalRef(js->buf);
        free(js->line);
        free(js);
        return 0;
    }
    return reinterpret_cast<jlong>(js);
}

JNIEXPORT jint JNICALL Java_com_mmetem55_prytinq_driver_epson_EscprNative_lastError(JNIEnv*, jobject) {
    return escpr_last_error();
}

JNIEXPORT jint JNICALL Java_com_mmetem55_prytinq_driver_epson_EscprNative_startPageN(JNIEnv* env, jobject, jlong h, jint remaining) {
    JSession* js = from(env, h);
    return js ? escpr_start_page(js->s, remaining) : ESCPR_ERR_BAD_STATE;
}

JNIEXPORT jint JNICALL Java_com_mmetem55_prytinq_driver_epson_EscprNative_writeLine(JNIEnv* env, jobject, jlong h, jbyteArray line) {
    JSession* js = from(env, h);
    if (!js || !line) return ESCPR_ERR_BAD_STATE;
    jsize n = env->GetArrayLength(line);
    if (n != js->lineBytes) return ESCPR_ERR_BAD_ARG;
    env->GetByteArrayRegion(line, 0, n, reinterpret_cast<jbyte*>(js->line));
    return escpr_write_line(js->s, js->line, static_cast<int>(n));
}

JNIEXPORT jint JNICALL Java_com_mmetem55_prytinq_driver_epson_EscprNative_endPage(JNIEnv* env, jobject, jlong h, jboolean last) {
    JSession* js = from(env, h);
    return js ? escpr_end_page(js->s, last ? 1 : 0) : ESCPR_ERR_BAD_STATE;
}

JNIEXPORT jint JNICALL Java_com_mmetem55_prytinq_driver_epson_EscprNative_endJob(JNIEnv* env, jobject, jlong h) {
    JSession* js = from(env, h);
    return js ? escpr_end_job(js->s) : ESCPR_ERR_BAD_STATE;
}

JNIEXPORT void JNICALL Java_com_mmetem55_prytinq_driver_epson_EscprNative_cancel(JNIEnv* env, jobject, jlong h) {
    JSession* js = from(env, h);
    if (js) escpr_cancel(js->s);
}

JNIEXPORT void JNICALL Java_com_mmetem55_prytinq_driver_epson_EscprNative_close(JNIEnv* env, jobject, jlong h) {
    JSession* js = from(env, h);
    if (!js) return;
    escpr_close(js->s);   // may still emit the cancel sequence through the sink
    env->DeleteGlobalRef(js->sink);
    env->DeleteGlobalRef(js->buf);
    free(js->line);
    free(js);
}

}  // extern "C"
