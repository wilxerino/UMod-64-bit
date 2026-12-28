"""Neutralise the few Java methods of the official 3.1.0.1132 dex files that UmodApp/UmodActivity cannot bypass.

usage: patch_dex.py IN.dex OUT.dex [IN2.dex OUT2.dex ...]

Each patch replaces the body of one method by an immediate return. The method is found by its full
signature and its original bytecode must match a pinned SHA-256; anything else aborts. Everything not listed here is
handled without touching the original code: see UmodApp (application start) and QuietDelegate (calls from C++).
"""
import hashlib, struct, sys, zlib

APP = "Lcom/cmplay/tile2/ui/AppActivity;"
NAT = "Lcom/cmplay/util/NativeUtil;"
BUG = "Lcom/tencent/bugly/agent/GameAgent;"
S = "Ljava/lang/String;"
RETURN_VOID = "0e00"
# (class, signature, sha256 of the original instructions, 16 digits, replacement, why)
PATCHES = [
    (APP, "a()V", "ba75e1a644c0d70d", RETURN_VOID, "onCreate: ads, share, pay, focus, report service, GDPR dialog"),
    (APP, "d()V", "54af1841a686beaf", RETURN_VOID, "onStart: play-time tracking"),
    (APP, "f()V", "61cf7edaaffb394a", RETURN_VOID, "onResume: SDK refresh, net receiver, ad reload"),
    (APP, "h()V", "eafa27f3c82eed87", RETURN_VOID, "onPause: Facebook deactivateApp"),
    (APP, "j()V", "5a2b9589154830ad", RETURN_VOID, "onStop: cloud config, notification scheduling"),
    (APP, "l()V", "4ba40b615d8d7c7b", RETURN_VOID, "onDestroy: pay and share teardown"),
    (NAT, f"reportData({S}{S}Z)V", "e3c48feb2ad2ae4d", RETURN_VOID, "native -> kinfoc telemetry"),
    (NAT, f"getAppsFlyerUID(){S}", "fac232368208b99d", "empty-string", "AppsFlyer id"),
    (NAT, "showGDPRDialog()V", "87553901da95dd29", RETURN_VOID, "GDPR dialog from native"),
    (NAT, "checkIfGDPRAgreedPolicyUpdates()Z", "aa60abd15dff07ba", "12100f00", "consent is moot: nothing is collected"),
    (BUG, f"initCrashReport({S}{S}{S}{S}J)V", "67e2d9a157c43455", RETURN_VOID, "Bugly crash reporter, started by the C++ engine"),
    (BUG, "runTaskInUiThread(Ljava/lang/Runnable;)V", "b0da6f2f08e3e52a", RETURN_VOID, "every other Bugly call from C++"),
    (NAT, "checkIsChina()Z", "c1d090abf206757d", "12000f00", "reads the SIM operator"),
    (NAT, "getCloudControlType()I", "de39412a88aaca3f", "12000f00", "cloud config"),
]


class Dex:
    def __init__(self, data):
        self.b = b = bytearray(data)
        assert b[:4] == b"dex\n", "not a dex file"
        (self.ns, self.os, self.nt, self.ot, self.np, self.op, self.nf, self.of, self.nm, self.om, self.nc, self.oc
         ) = struct.unpack_from("<12I", b, 56)

    def u32(self, at):
        return struct.unpack_from("<I", self.b, at)[0]

    def uleb(self, p):
        v = s = 0
        while True:
            c = self.b[p]; p += 1
            v |= (c & 0x7F) << s; s += 7
            if c < 0x80:
                return v, p

    def string(self, i):
        _, p = self.uleb(self.u32(self.os + 4 * i))
        return bytes(self.b[p:self.b.index(0, p)]).decode("utf-8", "surrogatepass")

    def type(self, i):
        return self.string(self.u32(self.ot + 4 * i))

    def proto(self, i):
        _, ret, params = struct.unpack_from("<III", self.b, self.op + 12 * i)
        ts = struct.unpack_from(f"<{self.u32(params)}H", self.b, params + 4) if params else ()
        return "(" + "".join(map(self.type, ts)) + ")" + self.type(ret)

    def method(self, i):
        c, p, n = struct.unpack_from("<HHI", self.b, self.om + 8 * i)
        return self.type(c), self.string(n) + self.proto(p)

    def field(self, i):
        c, t, n = struct.unpack_from("<HHI", self.b, self.of + 8 * i)
        return self.type(c), self.string(n) + ":" + self.type(t)

    def classes(self):
        for i in range(self.nc):
            c, _, sup, itf, _, _, data, _ = struct.unpack_from("<8I", self.b, self.oc + 32 * i)
            ts = struct.unpack_from(f"<{self.u32(itf)}H", self.b, itf + 4) if itf else ()
            yield self.type(c), None if sup == 0xFFFFFFFF else self.type(sup), [self.type(t) for t in ts], data

    def members(self, data):
        """-> (field indices, [(method index, code offset)])"""
        if not data:
            return [], []
        sizes, p = [], data
        for _ in range(4):
            v, p = self.uleb(p); sizes.append(v)
        fields, methods = [], []
        for n in sizes[:2]:
            idx = 0
            for _ in range(n):
                d, p = self.uleb(p); _, p = self.uleb(p)
                idx += d; fields.append(idx)
        for n in sizes[2:]:
            idx = 0
            for _ in range(n):
                d, p = self.uleb(p); _, p = self.uleb(p); code, p = self.uleb(p)
                idx += d; methods.append((idx, code))
        return fields, methods

    def finish(self):
        self.b[12:32] = hashlib.sha1(self.b[32:]).digest()
        self.b[8:12] = struct.pack("<I", zlib.adler32(bytes(self.b[12:])))
        return bytes(self.b)


def patch(datas, show=print):
    dexes, todo = [Dex(d) for d in datas], {(c, m): (h, r, w) for c, m, h, r, w in PATCHES}
    owners = {c for c, _ in todo}
    for d in dexes:
        for cls, _, _, data in d.classes():
            if cls not in owners:
                continue
            for idx, code in d.members(data)[1]:
                key = d.method(idx)
                if key not in todo:
                    continue
                want, repl, why = todo.pop(key)
                regs, ins, _, _, _, n = struct.unpack_from("<HHHHII", d.b, code)
                old = bytes(d.b[code + 16:code + 16 + 2 * n])
                have = hashlib.sha256(old).hexdigest()[:16]
                assert have == want, f"{key}: bytecode is {have}, expected {want}; wrong APK build"
                if repl == "empty-string":  # const-string v0, "" ; return-object v0
                    sid = next(i for i in range(d.ns) if d.string(i) == "")
                    new = struct.pack("<HHH", 0x001A, sid, 0x0011)
                else:
                    new = bytes.fromhex(repl)
                assert len(new) <= len(old) and (len(new) == 2 or regs >= 1)
                # The verifier also decodes unreachable code, so the rest becomes nops (0x0000).
                d.b[code + 16:code + 16 + len(old)] = new.ljust(len(old), b"\0")
                show(f"{key[0][1:-1].rsplit('/', 1)[1]}.{key[1]}: neutralised ({why})")
    assert not todo, f"methods not found: {sorted(todo)}"
    return [d.finish() for d in dexes]


def check_refs(shell_dex, base_dexes, app_prefixes=("Lcom/cmplay/", "Lorg/cocos2dx/", "Landroid/support/")):
    """The shell is compiled against hand-written stubs: make sure everything it references really exists."""
    sup, members = {}, {}
    wanted = [Dex(d) for d in base_dexes]
    for d in wanted:
        for cls, parent, itf, data in d.classes():
            if cls.startswith(app_prefixes) and cls not in sup:
                sup[cls] = [t for t in [parent] + itf if t]
                f, m = d.members(data)
                members[cls] = {d.field(i)[1] for i in f} | {d.method(i)[1] for i, _ in m}
    s = Dex(shell_dex)

    def has(cls, name):
        if cls not in sup:
            return not cls.startswith(app_prefixes)  # framework class: checked by javac
        return name in members[cls] or any(has(p, name) for p in sup[cls])

    used = {s.type(i) for i in range(s.nt)}
    own = {c for c, _, _, _ in s.classes()}
    bad = [t for t in used if t.startswith(app_prefixes) and t not in sup and t not in own]
    for cls, name in [s.field(i) for i in range(s.nf)] + [s.method(i) for i in range(s.nm)]:
        if cls in sup and not has(cls, name):
            bad.append(f"{cls}->{name}")
    clash = own & set(sup)
    assert not bad and not clash, f"stubs do not match the game: missing {bad}, duplicate {sorted(clash)}"


if __name__ == "__main__":
    a = sys.argv[1:]
    for path, out in zip(a[1::2], patch([open(p, "rb").read() for p in a[0::2]])):
        open(path, "wb").write(out)
