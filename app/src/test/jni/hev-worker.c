/* Host-only test. Stand in for the HEV loop and its readiness transition. */
#include <assert.h>
#include <pthread.h>
#include <errno.h>
#include <unistd.h>

static int fail_create;
static int create_thread(pthread_t *thread, const pthread_attr_t *attr,
                         void *(*entry)(void *), void *arg) {
    return fail_create ? EAGAIN : pthread_create(thread, attr, entry, arg);
}

#define pthread_create create_thread
#include "hev-android.c"
#undef pthread_create

static pthread_barrier_t initializing;
static int events[2], quits;

int hev_socks5_tunnel_main(const char *file, int fd) {
    if (fd == 1) return -1; /* config rejected, no event socket */
    if (fd == 2) {
        pthread_barrier_wait(&initializing);
        usleep(10000); /* stop arrives while initialization is in flight */
    }
    assert(pipe(events) == 0);
    int rc = __wrap_hev_socks5_tunnel_run();
    close(events[0]);
    close(events[1]);
    return rc;
}

int __real_hev_socks5_tunnel_run(void) {
    char value;
    assert(read(events[0], &value, 1) == 1);
    return 0;
}

void hev_socks5_tunnel_quit(void) {
    ++quits;
    assert(write(events[1], "x", 1) == 1);
}

static void *start_slow(void *arg) {
    assert(start_worker("slow", 2) == 0);
    return NULL;
}

int main(void) {
    alarm(5);
    fail_create = 1;
    assert(start_worker("thread", 0) == -EAGAIN);
    fail_create = 0;
    stop(NULL, NULL);
    assert(start_worker("bad", 1) == -1);
    stop(NULL, NULL);
    assert(!quits && !joinable);

    pthread_t caller;
    pthread_barrier_init(&initializing, NULL, 2);
    assert(pthread_create(&caller, NULL, start_slow, NULL) == 0);
    pthread_barrier_wait(&initializing);
    stop(NULL, NULL);
    pthread_join(caller, NULL);
    pthread_barrier_destroy(&initializing);
    assert(quits == 1 && !joinable);

    assert(start_worker("next", 0) == 0);
    assert(start_worker("duplicate", 0) == -EBUSY);
    assert(write(events[1], "x", 1) == 1);
    pthread_mutex_lock(&lock);
    while (state != FINISHED) pthread_cond_wait(&ready, &lock);
    pthread_mutex_unlock(&lock);
    assert(start_worker("after unexpected exit", 0) == 0);
    stop(NULL, NULL);
    stop(NULL, NULL);
    assert(quits == 2 && !joinable);
}
