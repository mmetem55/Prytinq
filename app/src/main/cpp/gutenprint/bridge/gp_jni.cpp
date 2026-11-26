// Original code for this Android project, NOT from Gutenprint. JNI bridge around Gutenprint's *real* CUPS filter code (filter/gp_filter.c is
// rastertogutenprint.c with its main() renamed and its stdout replaced by a sink).
#include <jni.h>
#include <pthread.h>
#include <unistd.h>
#include <errno.h>
#include <signal.h>
#include <fcntl.h>
#include <stdlib.h>
#include <string.h>
#include <stdint.h>
#include <string>
#include <mutex>
#include <android/log.h>

extern "C" {
#include <cups/raster.h>
int gp_filter_main(int argc, char **argv);
void gp_filter_cancel(void);
extern void (*gp_sink)(const unsigned char *, int);
}

#define LOG_TAG "gutenprint_bridge"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

enum { ERR_NONE = 0, ERR_BUSY = -9001, ERR_BAD_ARG = -9003, ERR_IO = -9005, ERR_NOT_INIT = -9006 };

JavaVM *g_vm = nullptr;
std::mutex g_busy;
std::string g_dataDir;
bool g_inited = false;
int g_lastError = 0;

struct Job {
    int readFd = -1, writeFd = -1;
    pthread_t thread{};
    bool threadStarted = false;
    std::string driver, pageSize, mediaType, inputSlot, options, ppdPath;
    int pageW = 0, pageH = 0, widthPx = 0, heightPx = 0, dpi = 72, resIdx = -1, qIdx = -1, duplex = 0;
    bool color = true, headerStarted = false;
    jobject sink = nullptr;       // global ref
    jmethodID sinkWrite = nullptr;
    volatile int rc = -1;
    volatile bool done = false;
    volatile bool sinkFailed = false;
    volatile bool cancelRequested = false;   // set by cancel(); re-asserted from the sink because the filter resets its abort flag when.
    bool attachedHere = false;               // the worker thread attached itself to the VM (detached again when it ends)
    // Output batching: the filter calls the sink with small pieces (a few hundred bytes to a few KB, thousands of times per page); they are collected here
    // and handed to Kotlin in kOutBuf-sized chunks through one reused array.
    unsigned char *outBuf = nullptr;
    int outLen = 0;
    jbyteArray outArr = nullptr;   // global ref, kOutBuf bytes
    // Row staging for writeRow (reused, so no per-row copy allocation inside the JNI array accessors).
    unsigned char *rowBuf = nullptr;
    int rowCap = 0;
};

constexpr int kOutBuf = 256 * 1024;

Job *g_job = nullptr;

// JavaVM::AttachCurrentThread takes JNIEnv** on Android and void** in the JDK's jni.h (used for the host test build).
jint attachThread(JNIEnv **env) {
#ifdef __ANDROID__
    return g_vm->AttachCurrentThread(env, nullptr);
#else
    return g_vm->AttachCurrentThread(reinterpret_cast<void **>(env), nullptr);
#endif
}

// Hands the collected output to the Kotlin sink. Must run on a thread that is attached to the VM.
bool flushOut(Job *j, JNIEnv *env) {
    if (j->outLen <= 0) return true;
    bool ok = true;
    if (!j->outArr) ok = false;
    else {
        env->SetByteArrayRegion(j->outArr, 0, j->outLen, reinterpret_cast<const jbyte *>(j->outBuf));
        ok = env->CallBooleanMethod(j->sink, j->sinkWrite, j->outArr, j->outLen) == JNI_TRUE;
        if (env->ExceptionCheck()) { env->ExceptionClear(); ok = false; }
    }
    j->outLen = 0;
    if (!ok) { j->sinkFailed = true; gp_filter_cancel(); }
    return ok;
}

void sinkFn(const unsigned char *data, int len) {
    Job *j = g_job;
    if (!j || len <= 0 || j->sinkFailed || !j->outBuf) return;
    if (j->cancelRequested) { gp_filter_cancel(); return; }   // drop the output and make sure the filter stops
    JNIEnv *env = nullptr;
    // The worker thread attaches on its first output and stays attached until the job ends (see worker()).
    if (g_vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK) {
        if (attachThread(&env) != JNI_OK) { j->sinkFailed = true; return; }
        j->attachedHere = true;
    }
    while (len > 0 && !j->sinkFailed) {
        int n = kOutBuf - j->outLen;
        if (n > len) n = len;
        memcpy(j->outBuf + j->outLen, data, static_cast<size_t>(n));
        j->outLen += n; data += n; len -= n;
        if (j->outLen >= kOutBuf && !flushOut(j, env)) break;
    }
}

void *worker(void *arg) {
    Job *j = static_cast<Job *>(arg);
    char fdArg[24];
    snprintf(fdArg, sizeof fdArg, "fd:%d", j->readFd);
    char *argv[] = {const_cast<char *>("gp"), const_cast<char *>("1"), const_cast<char *>("android"), const_cast<char *>("Prytinq"),
                    const_cast<char *>("1"), const_cast<char *>(j->options.c_str()), fdArg, nullptr};
    setenv("PPD", j->ppdPath.c_str(), 1);
    j->rc = gp_filter_main(7, argv);
    JNIEnv *env = nullptr;
    if (g_vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) == JNI_OK) {
        if (!j->sinkFailed && !j->cancelRequested) flushOut(j, env);
        if (j->attachedHere) g_vm->DetachCurrentThread();
    }
    close(j->readFd); j->readFd = -1;   // a writer blocked on a full pipe gets EPIPE instead of hanging
    j->done = true;
    return nullptr;
}

bool writeAll(int fd, const void *buf, size_t len) {
    const char *p = static_cast<const char *>(buf);
    while (len > 0) {
        ssize_t n = write(fd, p, len);
        if (n < 0) { if (errno == EINTR) continue; return false; }
        p += n; len -= static_cast<size_t>(n);
    }
    return true;
}

void putStr(char *dst, size_t cap, const std::string &s) { strncpy(dst, s.c_str(), cap - 1); dst[cap - 1] = 0; }

std::string str(JNIEnv *env, jstring s) {
    if (!s) return "";
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string r = c ? c : "";
    if (c) env->ReleaseStringUTFChars(s, c);
    return r;
}

}  // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *) {
    g_vm = vm;
    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_mmetem55_prytinq_driver_gutenprint_GutenprintNative_init(JNIEnv *env, jobject, jstring dataDir) {
    g_dataDir = str(env, dataDir);
    if (g_dataDir.empty()) return ERR_BAD_ARG;
    setenv("STP_DATA_PATH", g_dataDir.c_str(), 1);
    setenv("STP_SUPPRESS_MESSAGES", "1", 1);
    setenv("STP_SUPPRESS_VERBOSE_MESSAGES", "1", 1);
    signal(SIGPIPE, SIG_IGN);
    g_inited = true;
    return 0;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_mmetem55_prytinq_driver_gutenprint_GutenprintNative_open(
    JNIEnv *env, jobject, jstring driver, jstring pageSize, jint pageWpt, jint pageHpt, jint widthPx, jint heightPx, jint dpi,
    jboolean color, jint resolutionIdx, jint qualityIdx, jstring mediaType, jstring inputSlot, jint duplex, jstring options,
    jstring ppdPath, jobject sink) {
    g_lastError = 0;
    if (!g_inited) { g_lastError = ERR_NOT_INIT; return 0; }
    if (!g_busy.try_lock()) { g_lastError = ERR_BUSY; return 0; }
    Job *j = new Job();
    j->driver = str(env, driver); j->pageSize = str(env, pageSize); j->mediaType = str(env, mediaType); j->inputSlot = str(env, inputSlot);
    j->options = str(env, options); j->ppdPath = str(env, ppdPath);
    j->pageW = pageWpt; j->pageH = pageHpt; j->widthPx = widthPx; j->heightPx = heightPx; j->dpi = dpi;
    j->color = color == JNI_TRUE; j->resIdx = resolutionIdx; j->qIdx = qualityIdx; j->duplex = duplex;
    if (widthPx <= 0 || heightPx <= 0 || dpi <= 0 || j->ppdPath.empty()) { g_lastError = ERR_BAD_ARG; delete j; g_busy.unlock(); return 0; }
    j->sink = env->NewGlobalRef(sink);
    jclass cls = env->GetObjectClass(sink);
    j->sinkWrite = env->GetMethodID(cls, "write", "([BI)Z");
    int fds[2];
    if (!j->sinkWrite || pipe(fds) != 0) { g_lastError = ERR_IO; env->DeleteGlobalRef(j->sink); delete j; g_busy.unlock(); return 0; }
    j->readFd = fds[0]; j->writeFd = fds[1];
#ifdef F_SETPIPE_SZ
    fcntl(fds[1], F_SETPIPE_SZ, 1 << 20);   // best effort: lets the rasteriser run ahead of the filter instead of blocking at 64 KB
#endif
    j->outBuf = static_cast<unsigned char *>(malloc(kOutBuf));
    jbyteArray local = env->NewByteArray(kOutBuf);
    if (local) { j->outArr = static_cast<jbyteArray>(env->NewGlobalRef(local)); env->DeleteLocalRef(local); }
    if (!j->outBuf || !j->outArr) {
        close(fds[0]); close(fds[1]); g_lastError = ERR_IO;
        free(j->outBuf); if (j->outArr) env->DeleteGlobalRef(j->outArr);
        env->DeleteGlobalRef(j->sink); delete j; g_busy.unlock(); return 0;
    }
    g_job = j;
    gp_sink = sinkFn;
    if (pthread_create(&j->thread, nullptr, worker, j) != 0) {
        close(fds[0]); close(fds[1]); gp_sink = nullptr; g_job = nullptr;
        g_lastError = ERR_IO; free(j->outBuf); env->DeleteGlobalRef(j->outArr);
        env->DeleteGlobalRef(j->sink); delete j; g_busy.unlock(); return 0;
    }
    j->threadStarted = true;
    return reinterpret_cast<jlong>(j);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_mmetem55_prytinq_driver_gutenprint_GutenprintNative_startPage(JNIEnv *, jobject, jlong handle) {
    Job *j = reinterpret_cast<Job *>(handle);
    if (!j || j->writeFd < 0) return ERR_BAD_ARG;
    if (!j->headerStarted) {
        // "3SaR": version-3 (uncompressed) CUPS raster, written little-endian.
        static const char sync[4] = {'3', 'S', 'a', 'R'};
        if (!writeAll(j->writeFd, sync, 4)) return ERR_IO;
        j->headerStarted = true;
    }
    cups_page_header2_t h;
    memset(&h, 0, sizeof h);
    int bpp = j->color ? 3 : 1;
    putStr(h.MediaClass, sizeof h.MediaClass, j->inputSlot);
    putStr(h.MediaType, sizeof h.MediaType, j->mediaType);
    putStr(h.cupsPageSizeName, sizeof h.cupsPageSizeName, j->pageSize);
    h.HWResolution[0] = h.HWResolution[1] = static_cast<unsigned>(j->dpi);
    h.NumCopies = 1;
    h.PageSize[0] = static_cast<unsigned>(j->pageW); h.PageSize[1] = static_cast<unsigned>(j->pageH);
    h.cupsPageSize[0] = static_cast<float>(j->pageW); h.cupsPageSize[1] = static_cast<float>(j->pageH);
    h.cupsImagingBBox[2] = static_cast<float>(j->pageW); h.cupsImagingBBox[3] = static_cast<float>(j->pageH);
    h.cupsBorderlessScalingFactor = 1.0f;
    h.cupsWidth = static_cast<unsigned>(j->widthPx); h.cupsHeight = static_cast<unsigned>(j->heightPx);
    h.cupsBitsPerColor = 8; h.cupsBitsPerPixel = 8u * bpp; h.cupsBytesPerLine = static_cast<unsigned>(j->widthPx * bpp);
    h.cupsColorOrder = 0;                          // chunked
    h.cupsColorSpace = j->color ? CUPS_CSPACE_RGB : CUPS_CSPACE_K;
    h.cupsNumColors = static_cast<unsigned>(bpp);
    h.cupsCompression = static_cast<unsigned>(j->resIdx + 1);   // 0 = the printer's default resolution
    h.cupsRowFeed = static_cast<unsigned>(j->qIdx + 1);          // 0 = the default quality
    if (j->duplex > 0) { h.Duplex = 1; h.Tumble = j->duplex == 2 ? 1 : 0; }
    return writeAll(j->writeFd, &h, sizeof h) ? 0 : ERR_IO;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_mmetem55_prytinq_driver_gutenprint_GutenprintNative_writeRow(JNIEnv *env, jobject, jlong handle, jbyteArray row) {
    Job *j = reinterpret_cast<Job *>(handle);
    if (!j || j->writeFd < 0) return ERR_BAD_ARG;
    int need = j->widthPx * (j->color ? 3 : 1);
    if (env->GetArrayLength(row) < need) return ERR_BAD_ARG;
    if (j->rowCap < need) {
        unsigned char *nb = static_cast<unsigned char *>(realloc(j->rowBuf, static_cast<size_t>(need)));
        if (!nb) return ERR_IO;
        j->rowBuf = nb; j->rowCap = need;
    }
    env->GetByteArrayRegion(row, 0, need, reinterpret_cast<jbyte *>(j->rowBuf));
    bool ok = writeAll(j->writeFd, j->rowBuf, static_cast<size_t>(need));
    return ok ? 0 : ERR_IO;
}

extern "C" JNIEXPORT void JNICALL
Java_com_mmetem55_prytinq_driver_gutenprint_GutenprintNative_cancel(JNIEnv *, jobject, jlong handle) {
    Job *j = reinterpret_cast<Job *>(handle);
    if (!j) return;
    j->cancelRequested = true;
    gp_filter_cancel();
    if (j->writeFd >= 0) { close(j->writeFd); j->writeFd = -1; }
}

extern "C" JNIEXPORT jint JNICALL
Java_com_mmetem55_prytinq_driver_gutenprint_GutenprintNative_finish(JNIEnv *, jobject, jlong handle) {
    Job *j = reinterpret_cast<Job *>(handle);
    if (!j) return ERR_BAD_ARG;
    if (j->writeFd >= 0) { close(j->writeFd); j->writeFd = -1; }   // EOF: the filter ends the job
    if (j->threadStarted) { pthread_join(j->thread, nullptr); j->threadStarted = false; }
    return j->sinkFailed ? ERR_IO : j->rc;
}

extern "C" JNIEXPORT void JNICALL
Java_com_mmetem55_prytinq_driver_gutenprint_GutenprintNative_close(JNIEnv *env, jobject, jlong handle) {
    Job *j = reinterpret_cast<Job *>(handle);
    if (!j) return;
    if (j->writeFd >= 0) { close(j->writeFd); j->writeFd = -1; }
    if (j->threadStarted) { j->cancelRequested = true; gp_filter_cancel(); pthread_join(j->thread, nullptr); j->threadStarted = false; }
    gp_sink = nullptr; g_job = nullptr;
    env->DeleteGlobalRef(j->sink);
    if (j->outArr) env->DeleteGlobalRef(j->outArr);
    free(j->outBuf); free(j->rowBuf);
    delete j;
    g_busy.unlock();
}

extern "C" JNIEXPORT jint JNICALL
Java_com_mmetem55_prytinq_driver_gutenprint_GutenprintNative_lastError(JNIEnv *, jobject) { return g_lastError; }
