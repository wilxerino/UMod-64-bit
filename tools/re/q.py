"""Fast cross-reference queries over the arm64 libcocos2dcpp.so (needs numpy, capstone, lief).

First run builds LIB.idx.pkl (~10 s); later runs load it. Function bounds come from .eh_frame_hdr.
Addresses are vaddrs (.text/.rodata: file offset == vaddr).

usage: q.py LIB COMMAND ARGS...
  func ADDR        annotated disassembly of the function containing ADDR
  callers ADDR     direct bl/b callers of ADDR, plus data slots (vtables, callbacks) holding it
  refs ADDR        code that materialises ADDR (adrp+add / adrp+ldr / adrp+str), plus data slots holding it
  str TEXT         strings containing TEXT, and the functions that reference each
  class NAME       vtables of classes whose mangled RTTI name contains NAME, with slots and constructors
  fstr ADDR        only the strings and named calls a function uses
"""
import sys, os, re, struct, bisect, pickle


def build(lib):
    import numpy as np, lief
    b = lief.parse(lib)
    d = open(lib, "rb").read()
    segs = [(s.virtual_address, s.file_offset, s.physical_size) for s in b.segments if s.type == lief.ELF.Segment.TYPE.LOAD]
    sec = {s.name: s for s in b.sections}
    h = sec[".eh_frame_hdr"].virtual_address
    n = struct.unpack_from("<I", d, h + 8)[0]
    starts = sorted(h + struct.unpack_from("<i", d, h + 12 + 8 * i)[0] for i in range(n))
    rel, names = {}, {}
    for r in b.relocations:
        if r.has_symbol and r.symbol.name:
            names[r.address] = r.symbol.name
            if r.symbol.value: rel[r.address] = r.symbol.value + r.addend
        elif r.addend: rel[r.address] = r.addend
    syms = {}
    for s in b.exported_symbols: syms.setdefault(s.value, s.name)
    p = sec[".plt"]
    for a in range(p.virtual_address, p.virtual_address + p.size, 16):  # adrp x16; ldr x17,[x16,#o]
        w0, w1 = struct.unpack_from("<II", d, a)
        if w0 & 0x9F00001F != 0x90000010: continue
        imm = ((w0 >> 5 & 0x7FFFF) << 2 | w0 >> 29 & 3); imm -= (imm >> 20) << 21
        got = (a & ~0xFFF) + (imm << 12) + (w1 >> 10 & 0xFFF) * 8
        if got in names: syms[a] = names[got] + "@plt"
    t = sec[".text"]; base = t.virtual_address
    w = np.frombuffer(d, "<u4", t.size // 4, base)
    pc = base + 4 * np.arange(len(w), dtype=np.int64)
    calls = {}
    m = np.nonzero((w & 0x7C000000) == 0x14000000)[0]
    imm = (w[m] & 0x3FFFFFF).astype(np.int64); imm -= (imm >> 25) << 26
    for a, x in zip(pc[m].tolist(), (pc[m] + 4 * imm).tolist()): calls.setdefault(x, []).append(a)
    refs, at = {}, {}
    for i in np.nonzero((w & 0x9F000000) == 0x90000000)[0].tolist():
        x = int(w[i]); r = x & 31; a = base + 4 * i
        imm = (x >> 5 & 0x7FFFF) << 2 | x >> 29 & 3; imm -= (imm >> 20) << 21
        page = (a & ~0xFFF) + (imm << 12)
        for j in range(i + 1, min(i + 24, len(w))):
            y = int(w[j])
            if (y >> 5 & 31) == r:
                o = y >> 10 & 0xFFF
                if y & 0xFFC00000 == 0x91000000: v = page + o
                elif y & 0x3B000000 == 0x39000000: v = page + (o << (y >> 30) if not (y >> 26 & 1 and y >> 23 & 1) else o << 4)
                else: v = None
                if v is not None:
                    refs.setdefault(v, []).append(base + 4 * j); at[base + 4 * j] = v
            if y & 0x9F00001F == 0x90000000 | r or (y & 0xFFC0001F == 0x91000000 | r): break
    return dict(segs=segs, starts=starts, rel=rel, names=names, syms=syms, calls=calls, refs=refs, at=at,
                text=(base, base + t.size), ro=(sec[".rodata"].virtual_address, sec[".rodata"].virtual_address + sec[".rodata"].size))


def main():
    lib, cmd, arg = sys.argv[1:4]
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    cache = lib + ".idx.pkl"
    if not os.path.exists(cache):
        tmp = f"{cache}.{os.getpid()}"
        with open(tmp, "wb") as fh: pickle.dump(build(lib), fh, 4)
        os.replace(tmp, cache)
    ix = pickle.load(open(cache, "rb"))
    d = open(lib, "rb").read()
    starts, rel, syms, calls, refs, at = (ix[k] for k in ("starts", "rel", "syms", "calls", "refs", "at"))
    inv = {}
    for a, v in rel.items(): inv.setdefault(v, []).append(a)

    def off(v):
        for va, o, n in ix["segs"]:
            if va <= v < va + n: return o + v - va

    def cstr(v):
        o = off(v)
        if o is None or not ix["ro"][0] <= v < ix["ro"][1]: return None
        s = d[o:d.find(b"\0", o)]
        try: t = s.decode("utf-8")
        except UnicodeError: return None
        return t if len(t) > 1 and t.isprintable() else None

    def fn(a):
        i = bisect.bisect_right(starts, a) - 1
        return starts[i], starts[i + 1] if i + 1 < len(starts) else ix["text"][1]

    def tname(ti):
        p = rel.get(ti + 8)
        o = off(p) if p else None
        return d[o:d.find(b"\0", o)].decode("latin1") if o else "?"

    def label(v):
        """symbol / string / vtable name for a value"""
        if v in syms: return syms[v]
        s = cstr(v)
        if s: return repr(s[:120])
        if v - 8 in rel and rel.get(rel[v - 8] + 8): 
            nm = tname(rel[v - 8])
            if re.match(r"^[N\d]", nm): return f"vtable {nm}"
        if v in ix["names"]: return f"got {ix['names'][v]}"
        if v in rel: return f"-> {rel[v]:#x} {label(rel[v]) if rel[v] != v else ''}"
        return ""

    def note(a, word):
        if word & 0x7C000000 == 0x14000000:
            i = word & 0x3FFFFFF; i -= (i >> 25) << 26
            return syms.get(a + 4 * i, "")
        return f"{at[a]:#x} {label(at[a])}" if a in at else ""

    num = lambda s: int(s, 16)
    if cmd in ("func", "fstr"):
        import capstone
        lo, hi = fn(num(arg)); md = capstone.Cs(capstone.CS_ARCH_ARM64, capstone.CS_MODE_ARM)
        print(f"function {lo:#x}..{hi:#x} {syms.get(lo, '')}")
        for a in range(lo, hi, 4):
            wd = struct.unpack_from("<I", d, a)[0]; nt = note(a, wd)
            if cmd == "fstr":
                if nt or wd >> 26 == 0x25: print(f"{a:x}: {nt or 'bl ' + hex(a + 4 * ((wd & 0x3FFFFFF) - ((wd >> 25 & 1) << 26)))}")
                continue
            i = next(md.disasm(d[a:a + 4], a), None)
            print(f"{a:x}: {(i.mnemonic + ' ' + i.op_str) if i else hex(wd):<44} {'; ' + nt if nt else ''}")
    elif cmd in ("callers", "refs"):
        v = num(arg)
        for a in (calls if cmd == "callers" else refs).get(v, []): print(f"{a:#x} in {fn(a)[0]:#x}")
        for a in inv.get(v, []): print(f"data slot {a:#x}")
    elif cmd == "str":
        for m in re.finditer(re.escape(arg.encode()), d[ix["ro"][0]:ix["ro"][1]]):
            v = ix["ro"][0] + m.start(); v = d.rfind(b"\0", 0, v) + 1
            print(f"{v:#x} {cstr(v)!r}: {sorted({hex(fn(a)[0]) for a in refs.get(v, [])})} {['slot ' + hex(a) for a in inv.get(v, [])]}")
    elif cmd == "class":
        for ti in sorted(rel):
            if off(ti) is None or ti + 8 not in rel and ti not in ix["names"]: continue
            if "class_type_info" not in ix["names"].get(ti, "") or arg not in tname(ti): continue
            bases = [tname(rel[a]) for a in range(ti + 16, ti + 72, 8) if a in rel and a not in ix["names"]][:3]
            for a in inv.get(ti, []):
                vt = a + 8
                if vt not in rel: continue
                top = struct.unpack_from("<q", d, off(a - 8))[0]
                sl = []
                while vt + 8 * len(sl) in rel: sl.append(rel[vt + 8 * len(sl)])
                print(f"{tname(ti)} bases={bases} vtable {vt:#x} top={top} slots={len(sl)} loaded in {[hex(fn(x)[0]) for x in refs.get(vt, [])]}")
                if len(sys.argv) > 4 or top == 0: print("   ", " ".join(f"{i}:{x:x}" for i, x in enumerate(sl)))
    else: sys.exit(__doc__)


main()
