"""Minimal reader/writer for Android binary XML (AndroidManifest.xml). Standard library only.

parse(bytes) -> Doc; Doc.root is a tree of Element; Doc.encode() -> bytes.
Attribute values keep their raw (type, data) form; strings are Python str, so nothing needs re-resolving.
"""
import struct

ANDROID = "http://schemas.android.com/apk/res/android"
STRING, REFERENCE, INT_DEC, INT_HEX, BOOL = 0x03, 0x01, 0x10, 0x11, 0x12
_POOL, _XML, _NS_START, _NS_END, _EL_START, _EL_END, _TEXT, _RESMAP = \
    0x1, 0x3, 0x100, 0x101, 0x102, 0x103, 0x104, 0x180
_NONE = 0xFFFFFFFF


class Attr:
    def __init__(self, ns, name, res_id, type_, data):
        self.ns, self.name, self.res_id, self.type, self.data = ns, name, res_id, type_, data


class Element:
    def __init__(self, ns, name, line=1):
        self.ns, self.name, self.line, self.attrs, self.children = ns, name, line, [], []

    def get(self, name, default=None):
        return next((a.data for a in self.attrs if a.name == name), default)

    def set(self, name, res_id, type_, data, ns=ANDROID):
        self.attrs = [a for a in self.attrs if a.name != name]
        self.attrs.append(Attr(ns, name, res_id, type_, data))

    def unset(self, name):
        self.attrs = [a for a in self.attrs if a.name != name]

    def find(self, name):
        return [c for c in self.children if c.name == name]


def _strings(b, at):
    typ, hdr, size, n, _styles, flags, start, _ = struct.unpack_from("<HHIIIIII", b, at)
    assert typ == _POOL, "string pool expected"
    out = []
    for i in range(n):
        p = at + start + struct.unpack_from("<I", b, at + hdr + 4 * i)[0]
        if flags & 0x100:  # UTF-8: char count, byte count, bytes
            for _ in range(2):
                ln = b[p]; p += 1
                if ln & 0x80:
                    ln = (ln & 0x7F) << 8 | b[p]; p += 1
            out.append(b[p:p + ln].decode("utf-8"))
        else:
            ln = struct.unpack_from("<H", b, p)[0]; p += 2
            if ln & 0x8000:
                ln = (ln & 0x7FFF) << 16 | struct.unpack_from("<H", b, p)[0]; p += 2
            out.append(b[p:p + 2 * ln].decode("utf-16-le"))
    return out, at + size


class Doc:
    def __init__(self, root, prefixes):
        self.root, self.prefixes = root, prefixes

    def encode(self):
        # Attribute names that have a resource id must come first, in the order of the resource map.
        ids, names, index, pool = [], [], {}, []

        def walk(e):
            yield e
            for c in e.children:
                yield from walk(c)

        elements = list(walk(self.root))
        res = sorted({(a.res_id, a.name) for e in elements for a in e.attrs if a.res_id})
        attr_index = {}
        for rid, name in res:
            attr_index[(rid, name)] = len(pool)
            pool.append(name); ids.append(rid)

        def s(v):
            if v is None:
                return _NONE
            if v not in index:
                index[v] = len(pool); pool.append(v)
            return index[v]

        body = bytearray()

        def node(typ, line, payload):
            body.extend(struct.pack("<HHIII", typ, 16, 16 + len(payload), line, _NONE) + payload)

        def emit(e):
            blob = bytearray()
            # The framework looks attributes up by binary search over resource ids.
            for a in sorted(e.attrs, key=lambda a: (a.res_id == 0, a.res_id)):
                raw = s(a.data) if a.type == STRING else _NONE
                name = attr_index[(a.res_id, a.name)] if a.res_id else s(a.name)
                blob += struct.pack("<IIIHBBI", s(a.ns), name, raw, 8, 0, a.type, raw if a.type == STRING else a.data)
            node(_EL_START, e.line, struct.pack("<IIHHHHHH", s(e.ns), s(e.name), 20, 20, len(e.attrs), 0, 0, 0) + blob)
            for c in e.children:
                emit(c)
            node(_EL_END, e.line, struct.pack("<II", s(e.ns), s(e.name)))

        for prefix, uri in self.prefixes:
            node(_NS_START, 1, struct.pack("<II", s(prefix), s(uri)))
        emit(self.root)
        for prefix, uri in reversed(self.prefixes):
            node(_NS_END, 1, struct.pack("<II", s(prefix), s(uri)))

        data, offs = bytearray(), []
        for v in pool:
            u = v.encode("utf-16-le")
            assert len(u) // 2 < 0x8000
            offs.append(len(data))
            data += struct.pack("<H", len(u) // 2) + u + b"\0\0"
        data += b"\0" * (-len(data) % 4)
        start = 28 + 4 * len(pool)
        sp = struct.pack("<HHIIIIII", _POOL, 28, start + len(data), len(pool), 0, 0, start, 0)
        sp += struct.pack(f"<{len(offs)}I", *offs) + data
        rm = struct.pack("<HHI", _RESMAP, 8, 8 + 4 * len(ids)) + struct.pack(f"<{len(ids)}I", *ids)
        return struct.pack("<HHI", _XML, 8, 8 + len(sp) + len(rm) + len(body)) + sp + rm + bytes(body)


def parse(b):
    typ, hdr, size = struct.unpack_from("<HHI", b, 0)
    assert typ == _XML and size <= len(b), "not a binary XML file"
    pool, at = _strings(b, hdr)
    ids, root, stack, prefixes = [], None, [], []
    st = lambda i: None if i == _NONE else pool[i]
    while at < size:
        typ, hdr, csize = struct.unpack_from("<HHI", b, at)
        assert csize >= 8, "corrupt chunk"
        if typ == _RESMAP:
            ids = struct.unpack_from(f"<{(csize - hdr) // 4}I", b, at + hdr)
        elif typ == _NS_START:
            p, u = struct.unpack_from("<II", b, at + hdr)
            prefixes.append((st(p), st(u)))
        elif typ == _EL_START:
            line = struct.unpack_from("<I", b, at + 8)[0]
            x = at + hdr
            ns, name, astart, asize, n = struct.unpack_from("<IIHHH", b, x)
            e = Element(st(ns), st(name), line)
            for i in range(n):
                ans, an, raw, _, _, t, d = struct.unpack_from("<IIIHBBI", b, x + astart + i * asize)
                e.attrs.append(Attr(st(ans), st(an), ids[an] if an < len(ids) else 0, t, st(d) if t == STRING else d))
            if stack:
                stack[-1].children.append(e)
            else:
                root = e
            stack.append(e)
        elif typ == _EL_END:
            stack.pop()
        elif typ not in (_NS_END, _TEXT):  # text between elements means nothing in a manifest
            raise ValueError(f"unexpected XML chunk {typ:#x} at {at:#x}")
        at += csize
    assert root is not None and not stack, "unbalanced XML"
    return Doc(root, prefixes)
