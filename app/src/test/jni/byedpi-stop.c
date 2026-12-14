#include <assert.h>
static int optreset; /* Android getopt extension, unused by this host test. */
#include "byedpi-jni.c"

int main(void) {
    int fd = socket(AF_INET, SOCK_STREAM, 0);
    assert(fd >= 0 && listen(fd, 1) == 0);
    g_running = true;
    g_run_id = 2;
    g_wake_fd = dup(fd);
    assert(g_wake_fd >= 0);
    assert(!android_listener_stopped(EINVAL));
    assert(Java_io_github_bropines_tailscaled_core_ByeDpiProxy_jniStopProxy(NULL, NULL, 1) == -1);
    assert(!android_listener_stopped(EINVAL));
    assert(Java_io_github_bropines_tailscaled_core_ByeDpiProxy_jniStopProxy(NULL, NULL, 2) == 0);
    alarm(2);
    assert(accept(fd, NULL, NULL) < 0 && android_listener_stopped(errno));
    assert(!android_listener_stopped(EMFILE));
    close(fd);
    close(g_wake_fd);
    return 0;
}
