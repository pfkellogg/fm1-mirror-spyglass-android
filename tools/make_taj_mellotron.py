# make_taj_mellotron.py: the TAJ MAHAL MELLOTRON: our Big Screen Classical firmware's TAJ MAHAL FLUTE (a flute under
# the marble dome, vibrato on) recorded key by key in the firmware's own host simulator, then put on Mellotron tape:
# one strip per key over the Mellotron's 35 keys, G2 (MIDI 43) to F5 (77). Each strip plays the held note for 7 s, then the
# tape runs out and the dome rings on for 1.9 s (8.9 s in all: the Android app keeps 9 s of a strip). The tape: coming up to speed, slow wow and
# quick flutter, each strip a little out of tune its own way, a touch of saturation, the top rolled off.
# No outside recordings: the flute is the firmware's own sample set (GeneralUser GS, free) and our own reverb.
# Written as 16-bit mono WAV at 44100 Hz to samples/tajflute/043.wav ... 077.wav (like make_mellotron_flute.py).
import os, subprocess, sys, tempfile, numpy as np, soundfile as sf
from scipy.signal import butter, lfilter

SIM = os.path.expanduser("~/claude-apps/fm1-classical/app/build/host/big-screen-classical_host")
RATE, HOLD, RING = 44100, 7.0, 1.9   # 8.9 s in all: the Android app keeps 9 s of a strip
TUNE_SD, WOW, TOP_HZ, LEVEL_SLOPE_DB = 2.3, 0.0012, 8000, 2.0
OUT = os.path.join(os.path.dirname(__file__), "..", "samples", "tajflute")


def record(midi, d):
    """the firmware plays the key: TAJ MAHAL FLUTE (PRESET -1 from the start), vibrato on (LFO), held 7 s"""
    s = os.path.join(d, f"{midi}.txt")
    open(s, "w").write("wait 700\nturn PRESET -1\nwait 300\ntap LFO\nwait 600\n"
                       f"wav {midi}.wav\nmidi 90 {midi:02X} 64\nwait {int(HOLD * 1000)}\nmidi 80 {midi:02X} 00\n"
                       f"wait {int(RING * 1000) + 200}\nwavstop\n")
    subprocess.run([SIM, s, d], check=True, capture_output=True)
    x, sr = sf.read(os.path.join(d, f"{midi}.wav"), always_2d=True)
    assert sr == RATE, sr
    x = x.mean(axis=1)
    i = np.argmax(np.abs(x) > 1e-4)                       # from the note's first sound
    return x[i:i + int(RATE * (HOLD + RING))]


def tape(x, midi):
    """the Mellotron's tape machine on the recorded note: read at a speed that wanders (scoop, wow, flutter, the
    strip's own tuning), a little saturation, the tape's top, the strip running out with the dome left ringing"""
    me = np.random.default_rng(2000 + midi)               # this strip's own character, the same every build
    n = len(x); t = np.arange(n) / RATE
    p = me.uniform(0, 6.28, 4)
    tune = np.clip(me.normal(0, TUNE_SD), -5, 5) / 1731.0
    speed = 1 + tune - 0.006 * np.exp(-t / 0.06) \
        + WOW * np.sin(2 * np.pi * 0.55 * t + p[0]) + WOW * 0.4 * np.sin(2 * np.pi * 1.3 * t + p[1]) \
        + 0.0006 * np.sin(2 * np.pi * 7.0 * t + p[2]) + 0.0003 * np.sin(2 * np.pi * 11.3 * t + p[3])
    pos = np.cumsum(speed) - speed[0]
    pos = pos[pos < n - 1]
    y = np.interp(pos, np.arange(n), x)
    y = y / (np.abs(y).max() + 1e-9)
    y = np.tanh(1.3 * y) / np.tanh(1.3)
    b, a = butter(2, TOP_HZ / (RATE / 2)); y = lfilter(b, a, y)
    b, a = butter(2, 35 / (RATE / 2), btype="high"); y = lfilter(b, a, y)
    t = np.arange(len(y)) / RATE
    # the tape stops at 7 s (a quick fade, as the strip runs out); after it only the dome is heard, fading away
    end = np.where(t < HOLD, 1.0, np.exp(-(t - HOLD) / 1.2))
    end *= np.clip((t[-1] - t) / 0.3, 0, 1)
    hi = np.clip((midi - 50) / 27, 0, 1)
    gain = 10 ** ((-LEVEL_SLOPE_DB * (1 - hi) + me.normal(0, 0.5)) / 20)
    y = y * end
    return y / (np.abs(y).max() + 1e-9) * 0.7 * gain


if __name__ == "__main__":
    os.makedirs(OUT, exist_ok=True)
    keys = [int(a) for a in sys.argv[1:]] or range(43, 78)
    with tempfile.TemporaryDirectory() as d:
        for midi in keys:
            sf.write(os.path.join(OUT, f"{midi:03d}.wav"), tape(record(midi, d), midi).astype(np.float32), RATE, subtype="PCM_16")
            print(midi, end=" ", flush=True)
    print("\nwrote", len(keys), "strips to", os.path.abspath(OUT))
