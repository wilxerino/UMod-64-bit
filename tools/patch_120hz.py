"""Make Piano Tiles 2 3.1.0.1132 arm64 gameplay frame-rate independent (fixes 2x speed at 120 Hz).

BattleMainLayer::update(float dt) (0x5716c0) replaces the engine's real dt with a constant 1/60,
so game time advances 1/60 s per rendered frame. Patched to use real dt, capped at 1/30 s.
A per-frame state timer (0x58b250) adds a constant 1/60; patched to add its real dt (s8).

usage: python3 -I patch_120hz.py IN.so OUT.so
"""
import sys, struct, hashlib

SRC, DST = sys.argv[1:3]
EXPECTED_SHA256 = None  # filled from first run below; checked by the original-word asserts instead

# (vaddr, original word, new word, meaning)
PATCHES = [
    # cbz w0, 0x571794 -> cbz w0, 0x57178c : "fixed-step" path now also runs the clamp below
    (0x5716E8, 0x34000560, 0x34000520, "cbz w0, 0x57178c"),
    # ldr s8, =1/60 -> ldr s1, =1/60
    (0x57178C, 0x1C0033A8, 0x1C0033A1, "ldr s1, 0x571e00 (1/60)"),
    # b 0x571798 -> fadd s1, s1, s1 (s1 = 1/30)
    (0x571790, 0x14000002, 0x1E212821, "fadd s1, s1, s1"),
    # ldr s8, =1/60 -> fminnm s8, s8, s1 (dt = min(real dt, 1/30))
    (0x571794, 0x1C003368, 0x1E217908, "fminnm s8, s8, s1"),
    # ldr s0, =1/60 -> fmov s0, s8 (timer += real dt)
    (0x58B2A4, 0x1C000980, 0x1E204100, "fmov s0, s8"),
]
LIT_1_60 = 0x571E00  # literal pool constant used by the patched code


def main():
    f = bytearray(open(SRC, "rb").read())
    phoff = struct.unpack_from("<Q", f, 0x20)[0]
    n = struct.unpack_from("<H", f, 0x38)[0]
    segs = [struct.unpack_from("<IIQQQQQQ", f, phoff + i * 56) for i in range(n)]

    def off(va):
        for t, flags, o, v, pa, fs, ms, al in segs:
            if t == 1 and v <= va < v + fs:
                assert flags & 1 or va == LIT_1_60, f"{va:#x} not executable"
                return o + va - v
        raise SystemExit(f"{va:#x} not mapped")

    lit = struct.unpack_from("<f", f, off(LIT_1_60))[0]
    assert abs(lit - 1 / 60) < 1e-7, f"literal at {LIT_1_60:#x} is {lit}, expected 1/60"
    for va, old, new, what in PATCHES:
        cur = struct.unpack_from("<I", f, off(va))[0]
        if cur == new:
            print(f"{va:#x}: already patched")
            continue
        assert cur == old, f"{va:#x}: found {cur:#010x}, expected {old:#010x}; wrong library build"
        struct.pack_into("<I", f, off(va), new)
        print(f"{va:#x}: {old:#010x} -> {new:#010x}  {what}")
    open(DST, "wb").write(f)
    print("sha256", hashlib.sha256(f).hexdigest())


main()
