#include <assert.h>
#define main byedpi_main
#include "main.c"
#undef main

int main(void) {
    struct desync_params *last = NULL;
    params.debug = -2;
    for (int i = 0; i < 64; i++) {
        last = add_group(last);
        assert(last && last->id == i && last->bit == (UINT64_C(1) << i));
    }
    assert(params.dp_full_mask == UINT64_MAX);
    assert(!add_group(last) && !last->next && params.dp_n == 64);
    while (last) {
        struct desync_params *prev = last->prev;
        free(last);
        last = prev;
    }

    ssize_t size = 0;
    assert(!data_from_str("", &size));
    assert(!data_from_str("\\", &size));
    char *d = data_from_str("a\\n", &size);
    assert(d && size == 2 && d[0] == 'a' && d[1] == '\n');
    free(d);
}
