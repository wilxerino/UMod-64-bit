"""Cross-references in the arm64 libcocos2dcpp.so disassembly (llvm-objdump text).

usage: xref.py DIS RELOCS LIB CLASS...   -> for each RTTI class: vtable, code that loads it (ctors),
       the functions containing those, and direct callers of those functions.
"""
import sys, re, struct, bisect

dis_path, rel_path, lib_path, *classes = sys.argv[1:]
f = open(lib_path, "rb").read()
rel, inv = {}, {}
for line in open(rel_path):
    a, b = line.split()
    a, v = int(a, 16), int(b.split("+")[-1], 16)
    rel[a] = v
    inv.setdefault(v, []).append(a)

ins_re = re.compile(r"^\s*([0-9a-f]+):\s+(\S+)\t?(.*)$")
addrs, ops, args = [], [], []
for line in open(dis_path):
    m = ins_re.match(line)
    if m:
        addrs.append(int(m.group(1), 16)); ops.append(m.group(2)); args.append(m.group(3).split("<")[0].strip())

# function starts: frame setup "stp x29, x30, [sp, #-N]!" (heuristic; leaf funcs without frames are missed)
starts = [addrs[i] for i in range(len(addrs)) if ops[i] == "stp" and args[i].startswith("x29, x30, [sp, #-")]
def func_of(a):
    i = bisect.bisect_right(starts, a) - 1
    return starts[i] if i >= 0 else None

# address materialisation: adrp xN, PAGE ; add xN, xN, #OFF (within 8 insns)
loads = {}
for i, op in enumerate(ops):
    if op != "adrp": continue
    reg, page = args[i].split(", ")
    page = int(page, 16)
    for j in range(i + 1, min(i + 9, len(ops))):
        if ops[j] == "add" and args[j].startswith(f"{reg}, {reg}, #") and "lsl" not in args[j]:
            loads.setdefault(page + int(args[j].split("#")[1], 16), []).append(addrs[j]); break
calls = {}
for i, op in enumerate(ops):
    if op == "bl":
        try: calls.setdefault(int(args[i], 16), []).append(addrs[i])
        except ValueError: pass

def vtable_of(name):
    s = f.find(b"\0" + name.encode() + b"\0") + 1
    ti = [a - 8 for a in inv.get(s, [])]
    for t in ti:
        for a in inv.get(t, []):
            if (a - 8) not in rel: return a + 8   # [offset_to_top=0][typeinfo][slots]
    return None

for name in classes:
    vt = vtable_of(name)
    if vt is None:
        print(name, "vtable not found"); continue
    ctors = sorted({func_of(a) for a in loads.get(vt, [])})
    print(f"{name}: vtable {vt:#x}; ctors {[hex(c) for c in ctors]}")
    for c in ctors:
        callers = calls.get(c, [])
        print(f"   ctor {c:#x} called from {[hex(x) for x in callers[:6]]} in funcs {sorted({hex(func_of(x)) for x in callers})[:6]}")
        for x in callers[:4]:
            fn = func_of(x)
            cc = calls.get(fn, [])
            print(f"      {fn:#x} <- {[hex(y) for y in cc[:6]]} funcs {sorted({hex(func_of(y)) for y in cc})[:6]}")
