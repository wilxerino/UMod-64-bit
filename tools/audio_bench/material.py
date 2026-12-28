"""Puts clips into the bench: NAME.wav (22050 mono, 16 bit) and NAME.json with what is known about it (README.md)."""
import json, os, subprocess
import numpy as np, soundfile as sf

R = 22050


def decode(path, start=0, seconds=None):
    """Any audio file as the app gets it."""
    cmd = ["ffmpeg", "-v", "error", "-ss", str(start)] + (["-t", str(seconds)] if seconds else []) + ["-i", path, "-ac", "1", "-ar", str(R), "-f", "f32le", "-"]
    return np.frombuffer(subprocess.run(cmd, check=True, capture_output=True).stdout, "<f4")


def cut(items, a, z):
    """Things with a start and an end that begin inside a..z, on the clip's own clock."""
    return [[round(n[0] - a, 4), round(min(n[1], z) - a, 4)] + list(n[2:]) for n in items if a - 1e-6 <= n[0] < z - 0.05]


def put(folder, name, y, **meta):
    """meta: title, genre, source, licence; and what is known of notes [s, e, pitch, loud, role], melody, bass, beats, bars (seconds of downbeats), chords;
    partial: only some instruments' notes are known; soft: onsets are annotated less exactly than 50 ms."""
    y = np.asarray(y, "f4")
    sf.write(f"{folder}/{name}.wav", y / max(1e-6, np.abs(y).max()) * 0.8, R, subtype="PCM_16")
    meta["seconds"] = round(len(y) / R, 3)
    json.dump({k: v for k, v in meta.items() if v is not None}, open(f"{folder}/{name}.json", "w", encoding="utf8"), ensure_ascii=False)


def roles(notes, tune):
    """notes [s, e, pitch, loud], tune: whether each belongs to the part with the melody -> with roles, outer voices of the parts."""
    from score import skyline, MELODY, BASS
    full = [n + [0] for n in notes]
    lead = {tuple(n[:3]) for n in skyline([n for n, t in zip(full, tune) if t])}
    low = {tuple(n[:3]) for n in skyline([n for n in full if n[2] < 60], True)} - lead
    return sorted([n[:4] + [MELODY if tuple(n[:3]) in lead else BASS if tuple(n[:3]) in low else 3] for n in full])
