"""앱 기본 기상벨 소리 합성 (저작권 걱정 없는 직접 생성 WAV, 반복 재생용).

usage: python3 scripts/make_tones.py app/src/main/res/raw
"""
import math
import struct
import sys
import wave

RATE = 22050


def note(freq, dur, vol=0.6, decay=4.0, harmonics=((1, 1.0),)):
    n = int(RATE * dur)
    out = []
    for i in range(n):
        t = i / RATE
        env = math.exp(-decay * t) * min(1.0, t * 200)  # 빠른 어택 + 감쇠
        v = sum(a * math.sin(2 * math.pi * freq * h * t) for h, a in harmonics)
        out.append(vol * env * v / sum(a for _, a in harmonics))
    return out


def silence(dur):
    return [0.0] * int(RATE * dur)


def mix_seq(parts):
    out = []
    for p in parts:
        out += p
    return out


def write(path, samples):
    with wave.open(path, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(RATE)
        w.writeframes(b"".join(struct.pack("<h", int(max(-1, min(1, s)) * 32000)) for s in samples))


C5, D5, E5, G5, A5, C6, E6, G6 = 523.25, 587.33, 659.25, 783.99, 880.0, 1046.5, 1318.5, 1568.0
bell = ((1, 1.0), (2.76, 0.4), (5.4, 0.2))       # 종소리 배음
marimba = ((1, 1.0), (4.0, 0.3), (10.0, 0.08))  # 마림바 느낌

tones = {
    # 맑은 차임: 도-미-솔-도 종소리
    "wake_chime": mix_seq([note(f, 0.45, 0.7, 3.0, bell) for f in (C6, E6, G6, C6 * 2)] + [silence(1.2)]),
    # 마림바: 경쾌한 아침 멜로디
    "wake_marimba": mix_seq([note(f, 0.22, 0.75, 9.0, marimba) for f in (C5, E5, G5, E5, A5, G5, E5, D5)] + [silence(0.8)]),
    # 디지털 비프: 삐삐삐- 쉼 (알람시계)
    "wake_beep": mix_seq([note(2000, 0.12, 0.5, 0.5) + silence(0.08) for _ in range(4)] + [silence(0.7)]),
    # 점점 올라가는 화음
    "wake_rise": mix_seq([note(f, 0.35, 0.6, 2.5, bell) for f in (C5, E5, G5, C6, E6, G6)] + [silence(1.0)]),
}

out_dir = sys.argv[1]
for name, samples in tones.items():
    write(f"{out_dir}/{name}.wav", samples)
    print(name, f"{len(samples) / RATE:.1f}s")
