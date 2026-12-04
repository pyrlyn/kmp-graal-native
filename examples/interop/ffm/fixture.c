#include <limits.h>
#include <stdint.h>
#include <stddef.h>

_Static_assert(sizeof(int) == 4 && INT_MAX == 2147483647, "fixture requires 32-bit C int");

/* Caller owns output storage; no pointer retained after call. */
int ffi_checked_add(int a, int b, int *output) {
    if (output == NULL) return 1;
    int64_t sum = (int64_t)a + (int64_t)b;
    if (sum < INT_MIN || sum > INT_MAX) return 2;
    *output = (int)sum;
    return 0;
}
int ffi_apply(int value, int (*callback)(int), int *output) {
    if (callback == NULL || output == NULL) return 1;
    *output = callback(value);
    return 0;
}
