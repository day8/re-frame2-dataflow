// Input and offsets share one buffer. The counter can also compare a
// parallel byte column. A negative code disables that comparison.
#include <wasm_simd128.h>

enum { capacity = 8192 };
static uint32_t scratch[capacity];
static uint8_t codes[capacity];

__attribute__((export_name("codes")))
uintptr_t code_address(void) { return (uintptr_t)codes; }

__attribute__((export_name("address")))
uintptr_t address(void) { return (uintptr_t)scratch; }

__attribute__((export_name("capacity")))
uint32_t size(void) { return capacity; }

// Compile a separate loop for each comparison so the operator dispatch
// happens once per scan in the caller. Skip empty masks and emit in order.
#define SCAN(name, op)                                                        \
    __attribute__((export_name("count_" #name)))                              \
    uint32_t count_##name(uint32_t n, int32_t k, int32_t code) {              \
        if (n > capacity) return 0;                                           \
        v128_t bound = wasm_i32x4_splat(k), acc = wasm_i32x4_splat(0);         \
        v128_t key = wasm_i8x16_splat(code);                                  \
        uint32_t i = 0;                                                       \
        for (; i + 4 <= n; i += 4) {                                          \
            v128_t v = wasm_v128_load(scratch + i);                           \
            v128_t hit = wasm_i32x4_##name(v, bound);                         \
            if (code >= 0) {                                                  \
                v128_t c = wasm_v128_load32_zero(codes + i);                  \
                v128_t m = wasm_i8x16_eq(c, key);                             \
                m = wasm_i32x4_extend_low_i16x8(wasm_i16x8_extend_low_i8x16(m)); \
                hit = wasm_v128_and(hit, m);                                   \
            }                                                                 \
            acc = wasm_i32x4_sub(acc, hit);                                   \
        }                                                                     \
        uint32_t used = wasm_i32x4_extract_lane(acc, 0) +                      \
                        wasm_i32x4_extract_lane(acc, 1) +                      \
                        wasm_i32x4_extract_lane(acc, 2) +                      \
                        wasm_i32x4_extract_lane(acc, 3);                       \
        for (; i < n; ++i)                                                    \
            used += ((int32_t)scratch[i] op k) && (code < 0 || codes[i] == code); \
        return used;                                                          \
    }                                                                         \
                                                                              \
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
