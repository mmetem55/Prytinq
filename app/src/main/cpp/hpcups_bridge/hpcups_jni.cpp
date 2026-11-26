// Original code for this Android project — NOT from HPLIP.
//
// JNI bridge around HPLIP's *real* hpcups filter (vendored under hpcups/, see docs/THIRD-PARTY.md). Upstream hpcups is a
// CUPS filter: it reads a CUPS raster stream and writes printer bytes. Here the stream is fed through a pipe by Kotlin
// (a real CUPS raster: "RaS3" sync, one cups_page_header2_t + raw pixel rows per page), a worker thread runs the
// filter on the read end (HPCupsFilter::StartPrintJob through PrytinqRunFilter), and everything the filter would
// write to stdout is collected here for Kotlin to drain. Because the code path is the filter's own, every driver class
// it supports (pcl3, pcl3gui, pcl3gui2, lidil, ljmono, ljcolor, ljfastraster, hbpl1, quickconnect, ljjetready) behaves exactly like HPLIP.
//
// The filter keeps process-wide state, so one job runs at a time (nativeFilterOpen returns 0 if busy).
//
// Session lifecycle (HpcupsNative.kt):
//   nativeFilterOpen(ppdFile, options) -> handle   starts the worker, pipe is ready
//   nativeFilterWrite(handle, bytes, off, len)     raster stream bytes (blocks while the filter is busy: back-pressure)
//   nativeFilterDrain(handle) -> bytes | null      printer bytes produced so far (non-blocking)
//   nativeFilterClose(handle) -> bytes             EOF, join the worker, remaining printer bytes; frees the handle
//   nativeFilterResult(handle)                     exit code of the filter (0 = ok); valid until Close

#include <jni.h>
#include <pthread.h>
#include <unistd.h>
#include <fcntl.h>
#include <errno.h>
#include <stdlib.h>
#include <string.h>
#include <signal.h>
#include <string>
#include <vector>
#include <mutex>
#include <android/log.h>

#define LOG_TAG "hpcups_bridge"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

extern void (*g_prytinqSink)(const unsigned char *, int);
int PrytinqRunFilter(const char *ppdPath, const char *rasterPath, const char *options, const char *user, const char *title);

namespace {

struct Job {
    int readFd = -1, writeFd = -1;
    pthread_t thread{};
    bool threadStarted = false;
    std::string ppd, options;
    std::mutex mu;
    std::vector<unsigned char> out;
    int rc = -1;
    volatile bool done = false;
};

std::mutex g_busy;          // held for the whole life of a job: the filter has process-wide state
Job *g_job = nullptr;       // job whose output the sink should append to
int g_lastRc = -1;          // exit code of the job that Close() last ended

void sink(const unsigned char *data, int len) {
    Job *j = g_job;
    if (!j || len <= 0) return;
    std::lock_guard<std::mutex> lock(j->mu);
    j->out.insert(j->out.end(), data, data + len);
}

void *worker(void *arg) {
    auto *j = static_cast<Job *>(arg);
    char path[32];
    snprintf(path, sizeof path, "fd:%d", j->readFd);
    j->rc = PrytinqRunFilter(j->ppd.c_str(), path, j->options.c_str(), "android", "Prytinq");
    // Drain whatever is still in the pipe so a writer blocked on a full pipe is released instead of hanging.
    close(j->readFd); j->readFd = -1;
    j->done = true;
    return nullptr;
}

jbyteArray takeOutput(JNIEnv *env, Job *j) {
    std::vector<unsigned char> chunk;
    { std::lock_guard<std::mutex> lock(j->mu); chunk.swap(j->out); }
    jbyteArray arr = env->NewByteArray(static_cast<jsize>(chunk.size()));
    if (arr && !chunk.empty()) env->SetByteArrayRegion(arr, 0, static_cast<jsize>(chunk.size()), reinterpret_cast<const jbyte *>(chunk.data()));
    return arr;
}

} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_mmetem55_prytinq_driver_hp_HpcupsNative_nativeFilterOpen(JNIEnv *env, jobject, jstring ppdFile, jstring options, jstring tmpDir) {
    if (!g_busy.try_lock()) { LOGE("filter busy"); return 0; }
    auto *j = new Job();
    const char *p = env->GetStringUTFChars(ppdFile, nullptr);
    const char *o = env->GetStringUTFChars(options, nullptr);
    const char *t = env->GetStringUTFChars(tmpDir, nullptr);
    j->ppd = p; j->options = o;
    setenv("TMPDIR", t, 1);   // the filter's scratch files (swapped pages) go to the app cache
    env->ReleaseStringUTFChars(ppdFile, p); env->ReleaseStringUTFChars(options, o); env->ReleaseStringUTFChars(tmpDir, t);
    int fds[2];
    if (pipe(fds) != 0) { delete j; g_busy.unlock(); return 0; }
    j->readFd = fds[0]; j->writeFd = fds[1];
    signal(SIGPIPE, SIG_IGN);
    g_job = j;
    g_prytinqSink = sink;
    if (pthread_create(&j->thread, nullptr, worker, j) != 0) {
        close(fds[0]); close(fds[1]); g_job = nullptr; delete j; g_busy.unlock(); return 0;
    }
    j->threadStarted = true;
    return reinterpret_cast<jlong>(j);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_mmetem55_prytinq_driver_hp_HpcupsNative_nativeFilterWrite(JNIEnv *env, jobject, jlong handle, jbyteArray data, jint off, jint len) {
    auto *j = reinterpret_cast<Job *>(handle);
    if (!j || j->writeFd < 0) return JNI_FALSE;
    jbyte *buf = env->GetByteArrayElements(data, nullptr);
    if (!buf) return JNI_FALSE;
    const char *p = reinterpret_cast<const char *>(buf) + off;
    int left = len;
    bool ok = true;
    while (left > 0) {
        ssize_t n = write(j->writeFd, p, left);
        if (n < 0) { if (errno == EINTR) continue; ok = false; break; }   // EPIPE: the filter stopped reading
        p += n; left -= static_cast<int>(n);
    }
    env->ReleaseByteArrayElements(data, buf, JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_mmetem55_prytinq_driver_hp_HpcupsNative_nativeFilterDrain(JNIEnv *env, jobject, jlong handle) {
    auto *j = reinterpret_cast<Job *>(handle);
    return j ? takeOutput(env, j) : nullptr;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_mmetem55_prytinq_driver_hp_HpcupsNative_nativeFilterResult(JNIEnv *, jobject, jlong handle) {
    auto *j = reinterpret_cast<Job *>(handle);
    return j ? (j->done ? j->rc : -1) : -1;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_mmetem55_prytinq_driver_hp_HpcupsNative_nativeFilterLastResult(JNIEnv *, jobject) { return g_lastRc; }

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_mmetem55_prytinq_driver_hp_HpcupsNative_nativeFilterClose(JNIEnv *env, jobject, jlong handle) {
    auto *j = reinterpret_cast<Job *>(handle);
    if (!j) return nullptr;
    if (j->writeFd >= 0) { close(j->writeFd); j->writeFd = -1; }   // EOF: the filter finishes the job and returns
    if (j->threadStarted) pthread_join(j->thread, nullptr);
    jbyteArray result = takeOutput(env, j);
    g_job = nullptr;
    g_prytinqSink = nullptr;
    g_lastRc = j->rc;
    delete j;
    g_busy.unlock();
    return result;
}
