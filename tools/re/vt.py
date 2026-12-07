"""Find a class's vtable from its RTTI name in an Android arm64 .so and print slots.
usage: python3 -I vt.py LIB RELOCS NAME [BASE_NAME]"""
import sys, struct
lib, relf, names = sys.argv[1], sys.argv[2], sys.argv[3:]
f = open(lib, 'rb').read()
rel = {}
for line in open(relf):
    a, b = line.split()
    rel[int(a, 16)] = int(b.split('+')[-1], 16)
inv = {}
for a, v in rel.items():
    inv.setdefault(v, []).append(a)
phoff = struct.unpack_from('<Q', f, 0x20)[0]; n = struct.unpack_from('<H', f, 0x38)[0]
segs = [struct.unpack_from('<IIQQQQQQ', f, phoff + i * 56) for i in range(n)]
def v2o(va):
    for t, fl, off, v, pa, fs, ms, al in segs:
        if t == 1 and v <= va < v + fs: return off + va - v
def vtable(name):
    s = f.find(b'\0' + name.encode() + b'\0') + 1
    assert s > 0, name
    ti = [a - 8 for a in inv.get(s, [])]          # typeinfo: [vptr][name]
    vts = [a + 8 for t in ti for a in inv.get(t, [])]  # vtable: [offset][typeinfo][slots...]
    vts = [v for v in vts if struct.unpack_from('<q', f, v2o(v - 16))[0] == 0]  # primary vtable
    return vts[0]
def slots(vt, k=600):
    out = []
    for i in range(k):
        x = rel.get(vt + 8 * i)
        if x is None: break
        out.append(x)
    return out
res = [(nm, vtable(nm)) for nm in names]
for nm, vt in res: print(nm, 'vtable', hex(vt), 'slots', len(slots(vt)))
if len(res) == 2:
    a, b = slots(res[0][1]), slots(res[1][1])
    for i, x in enumerate(a):
        if i >= len(b) or x != b[i]: print(f'  slot {i:3d} (+{8*i:#x}): {x:#x}' + ('' if i < len(b) else '  (new)'))
