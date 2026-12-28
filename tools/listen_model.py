"""Define and pack our polyphonic transcription network for umod.make.Listen.

usage: python3 -I listen_model.py CHECKPOINT.pt shell/assets/umod/listen.bin

Front end: 4 FFT sizes (8192..1024 at 22050 Hz, hop 441 = 50 fps) mapped onto 292 log-frequency bins
(3 bins/semitone, bin 1 = A0) in 2 channels (sharp in pitch, sharp in time).
Network: 2 spectral convolutions -> harmonic gather across 10 pitch shifts -> 8 separable residual blocks
along time and keys (with global cross-key context every 3rd block) -> 5 heads: onset, frame, lead, bass, loud.
Batch norms are folded into their preceding convolutions and written as big-endian float32 weights.
"""
import math, struct, sys
import torch
import torch.nn as nn
import torch.nn.functional as F

RATE, HOP, KEYS, BINS = 22050, 441, 88, 292
SIZES = (8192, 4096, 2048, 1024)
SHIFTS = (-57, -36, 0, 36, 57, 72, 84, 93, 101, 108)  # 1/3, 1/2, 1, 2..8 x f0
CHANNELS = (((260, 0), (900, 1), (1e9, 2)), ((520, 2), (1e9, 3)))
HEADS = ("onset", "frame", "lead", "bass", "loud")


def bank(n, detune, a, b):
    fc = 27.5 * 2 ** ((torch.arange(a, b, device=detune.device) - 1) / 36 + detune[:, None] / 12)
    fk = torch.arange(n // 2 + 1, device=detune.device) * (RATE / n)
    w = (fc * (2 ** (1 / 36) - 1)).clamp(min=RATE / n)
    m = (1 - (fk - fc[..., None]).abs() / w[..., None]).clamp(min=0)
    return m / m.sum(2, keepdim=True).clamp(min=1e-9)


def parts():
    for c, ch in enumerate(CHANNELS):
        a = 0
        for hi, i in ch:
            b = min(BINS, max(a, math.ceil(36 * math.log2(hi / 27.5)) + 1))
            yield c, i, a, b
            a = b


def front(x, detune=None):
    T = x.shape[1] // HOP
    spec = []
    detune = torch.zeros(1, device=x.device) if detune is None else detune
    for n in SIZES:
        w = torch.hann_window(n, device=x.device)
        w = w / w.sum()
        s = torch.stft(F.pad(x, (n // 2, n // 2)), n, HOP, n, w, center=False, return_complex=True)[:, :, :T]
        spec.append(s.real ** 2 + s.imag ** 2)
    out = [[], []]
    for c, i, a, b in parts():
        out[c].append(bank(SIZES[i], detune, a, b) @ spec[i])
    return torch.log10(torch.stack([torch.cat(o, 1) for o in out], 1) + 1e-9) / 3 + 2


class Block(nn.Module):
    def __init__(self, c, t, dt, f, df):
        super().__init__()
        pad = (f // 2 * df, t // 2 * dt)
        self.dw = nn.Conv2d(c, c, (f, t), padding=pad, dilation=(df, dt), groups=c, bias=False)
        self.n1 = nn.BatchNorm2d(c)
        self.pw = nn.Conv2d(c, c, 1, bias=False)
        self.n2 = nn.BatchNorm2d(c)

    def forward(self, x):
        return x + self.n2(self.pw(F.relu(self.n1(self.dw(x)))))


class Room(nn.Module):
    def __init__(self, c, m=32):
        super().__init__()
        self.a = nn.Conv1d(2 * c, m, 3, padding=1)
        self.b = nn.Conv1d(m, c, 1)

    def forward(self, x):
        return x + self.b(F.relu(self.a(torch.cat([x.mean(2), x.amax(2)], 1))))[:, :, None]


class Net(nn.Module):
    def __init__(self, c1=16, c=64, blocks=((5, 1, 3, 1), (5, 1, 3, 12), (5, 2, 3, 1), (5, 4, 3, 12),
                                            (5, 8, 3, 1), (5, 1, 3, 1), (5, 4, 5, 1), (5, 1, 3, 12))):
        super().__init__()
        self.c1 = nn.Conv2d(2, c1, (5, 3), padding=(2, 1), bias=False); self.n1 = nn.BatchNorm2d(c1)
        self.c2 = nn.Conv2d(c1, c1, (3, 3), padding=(1, 1), bias=False); self.n2 = nn.BatchNorm2d(c1)
        self.gather = nn.Conv2d(c1 * len(SHIFTS), c, (3, 1), stride=(3, 1), bias=False); self.n3 = nn.BatchNorm2d(c)
        self.key = nn.Parameter(torch.zeros(1, c, KEYS, 1))
        self.blocks = nn.ModuleList()
        self.rooms = nn.ModuleList()
        for i, b in enumerate(blocks):
            self.blocks.append(Block(c, *b))
            self.rooms.append(Room(c) if i % 3 == 1 else nn.Identity())
        self.h1 = nn.Conv2d(c, 48, (1, 3), padding=(0, 1))
        self.h2 = nn.Conv2d(48, len(HEADS), 1)

    def forward(self, x):
        x = F.relu(self.n1(self.c1(x)))
        x = F.relu(self.n2(self.c2(x)))
        lo = -min(SHIFTS)
        p = F.pad(x, (0, 0, lo, max(SHIFTS) + 3 * KEYS - BINS + 1))
        x = torch.cat([p[:, :, lo + h:lo + h + 3 * KEYS] for h in SHIFTS], 1)
        x = F.relu(self.n3(self.gather(x))) + self.key
        for b, r in zip(self.blocks, self.rooms):
            x = r(b(x))
        return self.h2(F.relu(self.h1(F.relu(x))))


def pack(net):
    out = []
    put_f = lambda x: out.append(x.detach().double().cpu().numpy().astype(">f4").tobytes())
    put_i = lambda *v: out.append(struct.pack(">%di" % len(v), *v))

    def layer(m, bn=None):
        w = m.weight.double()
        b = m.bias.double() if m.bias is not None else torch.zeros(len(w), dtype=torch.float64, device=w.device)
        if bn is not None:
            g = bn.weight.double() / torch.sqrt(bn.running_var.double() + bn.eps)
            w = w * g.view(-1, *[1] * (w.ndim - 1))
            b = b * g + bn.bias.double() - bn.running_mean.double() * g
        put_f(w); put_f(b)

    c = net.gather.weight.shape[0]
    put_i(net.c1.weight.shape[0], c, net.h1.weight.shape[0], len(net.blocks))
    layer(net.c1, net.n1); layer(net.c2, net.n2); layer(net.gather, net.n3); put_f(net.key[0, :, :, 0])
    for b, r in zip(net.blocks, net.rooms):
        f, t = b.dw.kernel_size; df, dt = b.dw.dilation
        assert t == 5
        room = isinstance(r, Room)
        put_i(t, dt, f, df, r.a.weight.shape[0] if room else 0)
        layer(b.dw, b.n1); layer(b.pw, b.n2)
        if room:
            layer(r.a); layer(r.b)
    layer(net.h1); layer(net.h2)
    return b"".join(out)


if __name__ == "__main__":
    ckpt = torch.load(sys.argv[1], weights_only=True, map_location="cpu")
    net = Net(c1=ckpt["c"] // 4, c=ckpt["c"]).eval()
    net.load_state_dict(ckpt["net"])
    data = pack(net)
    open(sys.argv[2], "wb").write(data)
    print(len(data), "bytes")
