"""Single files out of a zip on a web server, by range requests: a few songs of a data set without the rest."""
import bz2, io, struct, time, urllib.request, zipfile, zlib


class Remote(io.RawIOBase):
    """wait: seconds between requests, what the server's robots.txt asks for"""
    def __init__(self, url, wait):
        self.url, self.at, self.wait, self.last = url, 0, wait, 0.0
        with self.get(0, 0) as r:
            if r.status != 206: raise OSError("server does not do ranges")
            self.size = int(r.headers["Content-Range"].split("/")[1])

    def get(self, a, z):
        time.sleep(max(0, self.last + self.wait - time.time()))
        self.last = time.time()
        return urllib.request.urlopen(urllib.request.Request(self.url, headers={"Range": f"bytes={a}-{z}", "User-Agent": "audio-bench/1.0"}), timeout=120)

    def seekable(self): return True
    def readable(self): return True
    def tell(self): return self.at

    def seek(self, to, whence=0):
        self.at = to + (0, self.at, self.size)[whence]
        return self.at

    def readinto(self, b):
        z = min(self.size, self.at + len(b))
        if z <= self.at: return 0
        with self.get(self.at, z - 1) as r: d = r.read()
        b[:len(d)] = d
        self.at += len(d)
        return len(d)


class Archive:
    def __init__(self, url, wait=0):
        self.f = Remote(url, wait)
        self.z = zipfile.ZipFile(io.BufferedReader(self.f, 1 << 20))
        self.names = self.z.namelist()

    def read(self, name):
        i = self.z.getinfo(name)
        self.f.seek(i.header_offset)
        need = i.compress_size + 30 + len(name.encode()) + 4096
        chunks, got = [], 0
        while got < need:
            c = self.f.read(need - got)
            if not c: break
            chunks.append(c); got += len(c)
        d = b"".join(chunks)
        n, m = struct.unpack("<HH", d[26:30])
        d = d[30 + n + m:][:i.compress_size]
        if i.compress_type == 8: out = zlib.decompress(d, -15)
        elif i.compress_type == 12: out = bz2.decompress(d)
        elif i.compress_type == 0: out = d
        else: raise OSError(f"unsupported zip method {i.compress_type} for {name}")
        if (zlib.crc32(out) & 0xFFFFFFFF) != i.CRC: raise OSError(f"CRC mismatch for {name}")
        return out
