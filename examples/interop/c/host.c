#include "kmpinterop.h"
#include <limits.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>

_Static_assert(sizeof(int) == 4 && INT_MAX == 2147483647, "ABI requires signed 32-bit C int");
enum { ABI_VERSION = 1, OK = 0, NULL_OUTPUT = 1, OVERFLOW = 2 };
static void require(int condition, const char *description) {
    if (!condition) {
        fprintf(stderr, "FAIL: %s\n", description);
        exit(EXIT_FAILURE);
    }
}
struct thread_data { graal_isolate_t *isolate; int ok; };
static void *worker(void *opaque) {
    struct thread_data *data = opaque;
    graal_isolatethread_t *thread = NULL;
    int output = 0;
    if (graal_attach_thread(data->isolate, &thread) != 0) return NULL;
    int good = kmp_checked_add_i32(thread, -21, 21, &output) == OK && output == 0;
    if (graal_detach_thread(thread) != 0) return NULL;
    data->ok = good;
    return NULL;
}
int main(void) {
    graal_isolate_t *isolate = NULL;
    graal_isolatethread_t *thread = NULL;
    require(graal_create_isolate(NULL, &isolate, &thread) == 0, "create isolate");
    require(kmp_abi_version(thread) == ABI_VERSION, "ABI version");
    require(kmp_is_native_shared_library(thread) == 1, "runtime shared-library kind");
    int output = 99;
    require(kmp_checked_add_i32(thread, 20, 22, &output) == OK && output == 42, "common KMP addition");
    require(kmp_checked_add_i32(thread, INT_MAX, 0, &output) == OK && output == INT_MAX, "upper boundary");
    require(kmp_checked_add_i32(thread, INT_MIN, 0, &output) == OK && output == INT_MIN, "lower boundary");
    output = 123;
    require(kmp_checked_add_i32(thread, INT_MAX, 1, &output) == OVERFLOW && output == 123, "positive overflow, no write");
    require(kmp_checked_add_i32(thread, INT_MIN, -1, &output) == OVERFLOW && output == 123, "negative overflow, no write");
    require(kmp_checked_add_i32(thread, 1, 2, NULL) == NULL_OUTPUT, "null output");
    pthread_t worker_thread;
    struct thread_data data = { isolate, 0 };
    require(pthread_create(&worker_thread, NULL, worker, &data) == 0, "create host thread");
    require(pthread_join(worker_thread, NULL) == 0 && data.ok, "attach, call, detach worker");
    require(graal_tear_down_isolate(thread) == 0, "tear down isolate");
    puts("PASS: C ABI v1 common KMP, boundaries, error sentinel and isolate lifecycle");
    return EXIT_SUCCESS;
}
