// Minimal arm64 function hooks for one known engine build.
#pragma once
#include <cstdint>
#include <cstring>
#include <sys/mman.h>
#include <unistd.h>
#include <android/log.h>

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "umod", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "umod", __VA_ARGS__)

namespace hook {

inline bool unprotect(void* p, size_t n, int prot) {
    uintptr_t page = sysconf(_SC_PAGESIZE), lo = (uintptr_t)p & -page, hi = ((uintptr_t)p + n + page - 1) & -page;
    return mprotect((void*)lo, hi - lo, prot) == 0;
}

inline void writeJump(uint32_t* at, const void* to) {
    at[0] = 0x58000051;  // ldr x17, #8
    at[1] = 0xD61F0220;  // br x17
    memcpy(at + 2, &to, 8);
}

// Copies one instruction to `out` so that it behaves as it did at `pc`. Returns the end of the emitted code,
// or null when it cannot be moved. Branches that go back into the overwritten 16 bytes are refused.
inline uint32_t* relocate(uint32_t w, const uint32_t* pc, uint32_t* out, const uint32_t* start) {
    auto sext = [](uint64_t v, int bits) { return (int64_t)(v << (64 - bits)) >> (64 - bits); };
    auto literal = [&](uint32_t load, uint64_t value) {  // load; b over; .quad value
        *out++ = load; *out++ = 0x14000003;
        memcpy(out, &value, 8);
        return out + 2;
    };
    auto branch = [&](int64_t off, uint32_t cond, int shift, uint32_t mask) -> uint32_t* {
        const uint32_t* to = pc + off;
        if (to >= start && to < start + 4) return nullptr;
        if (cond) { *out++ = (cond & ~mask) | (2u << shift); *out++ = 0x14000005; }  // taken: +8; else skip the jump
        writeJump(out, to);
        return out + 4;
    };
    if ((w & 0x1F000000) == 0x10000000) {  // adr, adrp -> ldr xd, =address
        int64_t imm = sext((w >> 5 & 0x7FFFF) << 2 | (w >> 29 & 3), 21);
        uint64_t v = w >> 31 ? ((uint64_t)pc & ~0xFFFull) + imm * 4096 : (uint64_t)pc + imm;
        return literal(0x58000040 | (w & 31), v);
    }
    if ((w & 0xFC000000) == 0x14000000) return branch(sext(w & 0x3FFFFFF, 26), 0, 0, 0);                    // b
    if ((w & 0xFF000010) == 0x54000000 || (w & 0x7E000000) == 0x34000000)                                  // b.cond, cbz
        return branch(sext(w >> 5 & 0x7FFFF, 19), w, 5, 0x7FFFFu << 5);
    if ((w & 0x7E000000) == 0x36000000) return branch(sext(w >> 5 & 0x3FFF, 14), w, 5, 0x3FFFu << 5);       // tbz
    if ((w & 0xFC000000) == 0x94000000 || (w & 0x3B000000) == 0x18000000) return nullptr;                  // bl, ldr literal
    *out++ = w;
    return out;
}

// Redirects `fn` to `replacement`; returns a pointer that calls the original, or null (nothing changed).
// Must run before other threads execute `fn`. Pages stay executable throughout (SELinux allows no execmod).
inline void* install(void* fn, const void* replacement) {
    static uint32_t* pool = nullptr;
    static size_t used = 0;
    constexpr size_t kPool = 16384, kSlot = 4 * 6 + 4;  // words: 4 relocated instructions + the jump back
    auto* code = (uint32_t*)fn;
    if (!pool) {
        void* m = mmap(nullptr, kPool, PROT_READ | PROT_WRITE | PROT_EXEC, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
        if (m == MAP_FAILED) { LOGE("hook: no executable memory"); return nullptr; }
        pool = (uint32_t*)m;
    }
    if ((used + kSlot) * 4 > kPool) return nullptr;
    uint32_t *tramp = pool + used, *out = tramp;
    for (int i = 0; i < 4; i++) {
        out = relocate(code[i], code + i, out, code);
        if (!out) { LOGE("hook %p: cannot move instruction %d", fn, i); return nullptr; }
    }
    writeJump(out, code + 4);
    if (!unprotect(code, 16, PROT_READ | PROT_WRITE | PROT_EXEC)) { LOGE("hook %p: mprotect", fn); return nullptr; }
    used += kSlot;
    __builtin___clear_cache((char*)tramp, (char*)(tramp + kSlot));
    writeJump(code, replacement);
    __builtin___clear_cache((char*)code, (char*)(code + 4));
    unprotect(code, 16, PROT_READ | PROT_EXEC);
    return tramp;
}

// Replaces one instruction. Must run before other threads execute it.
inline bool word(uint32_t* at, uint32_t value) {
    if (!unprotect(at, 4, PROT_READ | PROT_WRITE | PROT_EXEC)) { LOGE("patch %p: mprotect", at); return false; }
    *at = value;
    __builtin___clear_cache((char*)at, (char*)(at + 1));
    return unprotect(at, 4, PROT_READ | PROT_EXEC);
}

// Replaces a pointer in a (possibly RELRO) table; returns the old value.
inline void* slot(void* at, const void* value) {
    void* old = *(void**)at;
    if (!unprotect(at, 8, PROT_READ | PROT_WRITE)) return nullptr;
    *(const void**)at = value;
    return old;
}

}  // namespace hook
