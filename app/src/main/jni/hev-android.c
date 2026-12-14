/*
 * Android adapter for hev-socks5-tunnel (MIT, see hev-socks5-tunnel/LICENSE).
 * The caller keeps its TUN descriptor open until stop has joined the worker.
 */
#include <errno.h>
#include <jni.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include "hev-main.h"

#define STRINGIFY_(s) #s
#define STRINGIFY(s) STRINGIFY_(s)

/*
 * Serialize callers, including a stop during startup. The worker never takes
 * this lock. Every successful pthread_create has exactly one join, either by
 * start on initialization failure, or by stop (even after a spontaneous exit).
 */
static pthread_mutex_t callers = PTHREAD_MUTEX_INITIALIZER;
static pthread_t worker;
static int joinable;

/* Only between HEV's init and fini does quit have an event socket to signal.
 * Outside that window upstream quit can wait forever for a nonexistent fd.
 * Holding this lock while signalling also keeps fini from closing that fd. */
static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t ready = PTHREAD_COND_INITIALIZER;
static enum { STARTING, RUNNING, FINISHED } state;
static int exit_code;

int __real_hev_socks5_tunnel_run(void);

int __wrap_hev_socks5_tunnel_run(void) {
    pthread_mutex_lock(&lock);
    state = RUNNING;
    pthread_cond_signal(&ready);
    pthread_mutex_unlock(&lock);

    int rc = __real_hev_socks5_tunnel_run();

    pthread_mutex_lock(&lock);
    state = FINISHED;
    pthread_mutex_unlock(&lock);
    return rc;
}

struct start_args {
    const char *path;
    int fd;
};

static void *run(void *arg) {
    /* The caller waits for RUNNING or FINISHED before releasing args.
     * HEV reads the path in config_init, before announcing RUNNING. */
    const struct start_args *args = arg;
    int rc = hev_socks5_tunnel_main(args->path, args->fd);
    pthread_mutex_lock(&lock);
    exit_code = rc;
    state = FINISHED;
    pthread_cond_signal(&ready);
    pthread_mutex_unlock(&lock);
    return NULL;
}

static int start_worker(const char *path, int fd) {
    struct start_args args = { path, fd };
    pthread_mutex_lock(&callers);
    if (joinable) {
        pthread_mutex_lock(&lock);
        int finished = state == FINISHED;
        pthread_mutex_unlock(&lock);
        if (!finished) {
            pthread_mutex_unlock(&callers);
            return -EBUSY;
        }
        /* An unexpected exit can precede the next start without a stop. */
        pthread_join(worker, NULL);
        joinable = 0;
    }
    pthread_mutex_lock(&lock);
    state = STARTING;
    int rc = pthread_create(&worker, NULL, run, &args);
    if (rc) {
        state = FINISHED;
        rc = -rc;
    } else {
        while (state == STARTING)
            pthread_cond_wait(&ready, &lock);
        joinable = state == RUNNING;
    }
    pthread_mutex_unlock(&lock);
    if (!rc && !joinable) {
        pthread_join(worker, NULL);
        rc = exit_code ? exit_code : -EIO;
    }
    pthread_mutex_unlock(&callers);
    return rc;
}

static jint start(JNIEnv *env, jclass cls, jstring path, jint fd) {
    if (!path || fd < 0) return -EINVAL;
    const char *s = (*env)->GetStringUTFChars(env, path, NULL);
    if (!s) return -ENOMEM;
    int result = start_worker(s, fd);
    (*env)->ReleaseStringUTFChars(env, path, s);
    return result;
}

static void stop(JNIEnv *env, jclass cls) {
    pthread_mutex_lock(&callers);
    if (joinable) {
        pthread_mutex_lock(&lock);
        if (state == RUNNING) hev_socks5_tunnel_quit();
        pthread_mutex_unlock(&lock);
        pthread_join(worker, NULL);
        joinable = 0;
    }
    pthread_mutex_unlock(&callers);
}

static jlongArray stats(JNIEnv *env, jclass cls) {
    size_t tx, tx_bytes, rx, rx_bytes;
    hev_socks5_tunnel_stats(&tx, &tx_bytes, &rx, &rx_bytes);
    jlong values[] = { tx, tx_bytes, rx, rx_bytes };
    jlongArray result = (*env)->NewLongArray(env, 4);
    if (result) (*env)->SetLongArrayRegion(env, result, 0, 4, values);
    return result;
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    JNIEnv *env;
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK)
        return JNI_ERR;
    jclass cls = (*env)->FindClass(env, STRINGIFY(PKGNAME) "/" STRINGIFY(CLSNAME));
    if (!cls) return JNI_ERR;
    const JNINativeMethod methods[] = {
        { "TProxyStartService", "(Ljava/lang/String;I)I", (void *)start },
        { "TProxyStopService", "()V", (void *)stop },
        { "TProxyGetStats", "()[J", (void *)stats },
    };
    int rc = (*env)->RegisterNatives(env, cls, methods, sizeof(methods) / sizeof(methods[0]));
    (*env)->DeleteLocalRef(env, cls);
    return rc == JNI_OK ? JNI_VERSION_1_6 : JNI_ERR;
}
