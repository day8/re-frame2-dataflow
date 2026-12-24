// One private scratch region per instance. Input and output share it because
// each group is loaded before we emit any of its (at most four) offsets.
#include <wasm_simd128.h>

enum { capacity = 8192 };
static uint32_t scratch[capacity];

__attribute__((export_name("address")))
uintptr_t address(void) { return (uintptr_t)scratch; }

__attribute__((export_name("capacity")))
uint32_t size(void) { return capacity; }

// Compile a separate loop for each comparison so the operator dispatch
// happens once per scan in the caller. Skip empty masks and emit in order.
#define SCAN(name, op)                                                        \
    __attribute__((export_name(#name)))                                       \
    uint32_t scan_##name(uint32_t n, int32_t k, uint32_t base) {              \
        if (n > capacity) return 0;                                           \
        v128_t bound = wasm_i32x4_splat(k);                                   \
        uint32_t i = 0, used = 0;                                             \
        for (; i + 4 <= n; i += 4) {                                          \
            v128_t v = wasm_v128_load(scratch + i);                           \
            uint32_t mask = wasm_i32x4_bitmask(wasm_i32x4_##name(v, bound));   \
            while (mask) {                                                    \
                scratch[used++] = base + i + __builtin_ctz(mask);             \
                mask &= mask - 1;                                             \
            }                                                                 \
        }                                                                     \
        for (; i < n; ++i)                                                    \
            if ((int32_t)scratch[i] op k) scratch[used++] = base + i;          \
        return used;                                                          \
    }

SCAN(eq, ==)
SCAN(ne, !=)
SCAN(lt, <)
SCAN(le, <=)
SCAN(gt, >)
SCAN(ge, >=)
