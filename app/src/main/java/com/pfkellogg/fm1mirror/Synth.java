package com.pfkellogg.fm1mirror;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.util.Log;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * A piano built in ("Piano (built in)" under TO): for a keyboard to play when there's no synth to send to, out of
 * this device's speakers (on a Fire TV, the TV's). The Salamander Grand Piano (Alexander Holm, CC BY 3.0), 30 notes
 * three semitones apart from A0 to C8 (assets/piano, the first 6 s, mono): each note played is the nearest one,
 * pitched up or down, as loud as it was hit; the sustain pedal holds, a key let go fades out. Up to 32 at once.
 */
final class Synth {
    /**
     * The AIK Piano's flavors: 0 Regular (equal temperament, today's tuning), 1 Stretched (as a piano tuner leaves a
     * real piano: the highs a little sharp, the lows a little flat, the Railsback curve, about -35 cents at A0 and +23
     * at C8), 2 Rick's flavor (quarter-comma meantone on C, for Rick Doss, whose favorite it is: fifths a quarter of a
     * syntonic comma narrow so the major thirds are pure; sweet in C, G, D, F, B-flat; the wolf between G-sharp and
     * E-flat), 3 Adaptive (it follows what you play, like Rick's Roland: the notes held are found as a chord and tuned
     * pure from its root, thirds and fifths pure in every key, no wolf; the root stays where equal temperament has it, so
     * the piano never drifts; a held note glides the few cents to its new place when the chord changes). A4 at 440.
     */
    static volatile int tuning;
    static final String[] TUNINGS = {"Regular", "Stretched (like a piano tuner)", "Rick's flavor (quarter-comma meantone)",
            "Adaptive (pure in every key)"};
    /** The flavors' short names, for the spyglass ("AIK Piano · Rick's flavor"). */
    static final String[] SHORT = {"Regular", "Stretched", "Rick's flavor", "Adaptive"};

    /** Adaptive: cents from equal temperament of a pure interval n half steps above the root (16/15, 9/8, 6/5, 5/4, 4/3,
     *  45/32, 3/2, 8/5, 5/3, 16/9, 15/8). */
    static final double[] JUST = {0, 11.73, 3.91, 15.64, -13.69, -1.96, -9.78, 1.96, 13.69, -15.64, -3.91, -11.73};
    /** How much a note n half steps above a would-be root says "that's the root" (fifth, third, seventh…). */
    private static final double[] ROOTNESS = {0, -1, 0.5, 2, 3, 0, 0, 3, 0.5, 1, 1, 1};

    /** Adaptive, for any notes sounding (the AIK Grand Piano sound too): each one's cents, pure from their chord's root. */
    static double[] adaptive(int[] notes) {
        double[] out = new double[notes.length];
        if (notes.length == 0) return out;
        boolean[] pcs = new boolean[12];
        int low = 999;
        for (int n : notes) {
            pcs[n % 12] = true;
            low = Math.min(low, n);
        }
        int r = rootOf(pcs, low % 12);
        if (r < 0) r = low % 12;
        for (int i = 0; i < notes.length; i++) out[i] = JUST[(notes[i] % 12 - r + 12) % 12];
        return out;
    }

    /** The root (0..11) of the pitch classes held, or -1 with none: the one the others fit best, the lowest on a tie. */
    static int rootOf(boolean[] pcs, int lowest) {
        int best = -1;
        double bestScore = -1e9;
        for (int k = 0; k < 12; k++) {
            int r = (lowest + k) % 12;                          // from the lowest note up: it wins ties
            if (lowest < 0 || !pcs[r]) continue;
            double sc = 0;
            for (int p = 0; p < 12; p++) if (pcs[p] && p != r) sc += ROOTNESS[(p - r + 12) % 12];
            if (sc > bestScore) {
                bestScore = sc;
                best = r;
            }
        }
        return best;
    }

    /** The cents a note is moved from equal temperament. */
    static double cents(int note) {
        if (tuning == 1) {
            double d = (note - 69) / 12.0;                      // octaves from A4
            return 2.2 * d * Math.abs(d);
        }
        if (tuning != 2) return 0;
        // fifths from C: C G D A E B F# C# G#, and F Bb Eb the other way; each fifth 3.42 cents narrow
        int[] fifths = {0, 7, 2, -3, 4, -1, 6, 1, 8, 3, -2, 5};
        return -3.4215 * fifths[note % 12] + 3.4215 * 3;   // A (3 fifths up) back to 440
    }

    private static final int RATE = 44100, VOICES = 32, BLOCK = 256;
    private static final String[] NAMES = {"C", "Ds", "Fs", "A"};

    /** A sample, by the note it is (MIDI number). Filled in the background: until then notes are silent. */
    private final short[][] samples = new short[128][];
    private volatile boolean loaded;
    private final List<Voice> voices = new ArrayList<>();
    private boolean sustain;
    private volatile boolean stop;
    private Thread player;
    private int status;   // running status, for messages that come in pieces

    private static final class Voice {
        final int note;
        final short[] data;
        final double baseStep;                                  // equal temperament
        double cents, target;                                   // the tuning: now, and where it glides to
        final float gain;
        double pos;
        float env = 1f;
        boolean held = true, released;

        Voice(int note, short[] data, double baseStep, double cents, float gain) {
            this.note = note;
            this.data = data;
            this.baseStep = baseStep;
            this.cents = this.target = cents;
            this.gain = gain;
        }
    }

    /** Loads the samples and starts playing (both on threads of their own). */
    void start(Context ctx) {
        if (player != null) return;
        Context app = ctx.getApplicationContext();
        Thread load = new Thread(() -> load(app), "Piano samples");
        load.setDaemon(true);
        load.start();
        player = new Thread(this::play, "Piano");
        player.setDaemon(true);
        player.start();
    }

    void stop() {
        stop = true;
    }

    // ---- the samples

    private void load(Context ctx) {
        for (int octave = 0; octave <= 8; octave++) {
            for (int k = 0; k < NAMES.length; k++) {
                int note = 12 * (octave + 1) + k * 3;      // C1 = 24, Ds1 = 27, Fs1 = 30, A0 = 21
                if (note < 21 || note > 108) continue;
                String file = "piano/" + NAMES[k] + octave + ".mp3";
                short[] s = decode(ctx, file);
                if (s != null) samples[note] = s;
            }
        }
        loaded = true;
        Log.i("FM1Mirror", "piano: samples loaded");
    }

    /** An mp3 in the assets, as mono 16-bit samples at RATE (the files are mono, 44.1 kHz). */
    private static short[] decode(Context ctx, String asset) {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec codec = null;
        try {
            android.content.res.AssetFileDescriptor fd = ctx.getAssets().openFd(asset);
            ex.setDataSource(fd.getFileDescriptor(), fd.getStartOffset(), fd.getLength());
            fd.close();
            ex.selectTrack(0);
            MediaFormat f = ex.getTrackFormat(0);
            int channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            codec = MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME));
            codec.configure(f, null, null, 0);
            codec.start();
            ShortBuffer out = ShortBuffer.allocate(RATE * 7);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inDone = false, outDone = false;
            while (!outDone) {
                if (!inDone) {
                    int i = codec.dequeueInputBuffer(10000);
                    if (i >= 0) {
                        ByteBuffer b = codec.getInputBuffer(i);
                        int n = ex.readSampleData(b, 0);
                        if (n < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inDone = true;
                        } else {
                            codec.queueInputBuffer(i, 0, n, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }
                int o = codec.dequeueOutputBuffer(info, 10000);
                if (o >= 0) {
                    ShortBuffer pcm = codec.getOutputBuffer(o).order(ByteOrder.nativeOrder()).asShortBuffer();
                    while (pcm.remaining() >= channels && out.hasRemaining()) {
                        int sum = 0;
                        for (int c = 0; c < channels; c++) sum += pcm.get();
                        out.put((short) (sum / channels));
                    }
                    codec.releaseOutputBuffer(o, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outDone = true;
                }
            }
            short[] s = new short[out.position()];
            out.flip();
            out.get(s);
            return s;
        } catch (Exception e) {
            Log.w("FM1Mirror", "piano: " + asset, e);
            return null;
        } finally {
            if (codec != null) {
                try {
                    codec.stop();
                } catch (RuntimeException ignored) {
                }
                codec.release();
            }
            ex.release();
        }
    }

    // ---- MIDI in

    /** Whole or partial MIDI messages, from a keyboard's thread. */
    synchronized void midi(byte[] m) {
        int d1 = -1;
        for (byte x : m) {
            int b = x & 0xff;
            if (b >= 0xf8) continue;
            if (b >= 0x80) {
                status = b < 0xf0 ? b : 0;
                d1 = -1;
                continue;
            }
            if (status == 0) continue;
            int type = status & 0xf0;
            if (type == 0xc0 || type == 0xd0) continue;
            if (d1 < 0) {
                d1 = b;
                continue;
            }
            event(type, d1, b);
            d1 = -1;
        }
    }

    private void event(int type, int a, int b) {
        if (type == 0x90 && b > 0) noteOn(a, b);
        else if (type == 0x80 || type == 0x90) noteOff(a);
        else if (type == 0xb0 && a == 64) {
            sustain = b >= 64;
            if (!sustain) for (Voice v : voices) if (!v.held) v.released = true;
            retune();
        } else if (type == 0xb0 && (a == 123 || a == 120)) {
            for (Voice v : voices) v.released = true;
        }
    }

    private void noteOn(int note, int vel) {
        if (!loaded) return;
        int root = -1;
        for (int d = 0; d < 128 && root < 0; d++) {
            if (note - d >= 0 && samples[note - d] != null) root = note - d;
            else if (note + d < 128 && samples[note + d] != null) root = note + d;
        }
        if (root < 0) return;
        for (Voice v : voices) if (v.note == note) v.released = true;    // the same key again: the old one fades
        if (voices.size() >= VOICES) voices.remove(0);                    // the oldest goes
        float gain = (float) Math.pow(vel / 127.0, 1.6) * 0.55f;
        Voice nv = new Voice(note, samples[root], Math.pow(2, (note - root) / 12.0), cents(note), gain);
        voices.add(nv);
        retune();
        nv.cents = nv.target;                                   // a new note starts in tune; held ones glide
    }

    /** Adaptive: the notes sounding (held or on the pedal) tuned pure from their chord's root. */
    private void retune() {
        if (tuning != 3) return;
        boolean[] pcs = new boolean[12];
        int lowest = -1, low = 999;
        for (Voice v : voices) {
            if (v.released) continue;
            pcs[v.note % 12] = true;
            if (v.note < low) {
                low = v.note;
                lowest = v.note % 12;
            }
        }
        int r = rootOf(pcs, lowest);
        if (r < 0) return;
        for (Voice v : voices) if (!v.released) v.target = JUST[(v.note % 12 - r + 12) % 12];
    }

    private void noteOff(int note) {
        for (Voice v : voices) {
            if (v.note != note || !v.held) continue;
            v.held = false;
            if (!sustain) v.released = true;
        }
        retune();
    }

    // ---- out

    private void play() {
        int min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioTrack track = new AudioTrack(AudioManager.STREAM_MUSIC, RATE, AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT, Math.max(min, BLOCK * 4), AudioTrack.MODE_STREAM);
        track.play();
        float[] mix = new float[BLOCK];
        short[] out = new short[BLOCK];
        float fade = (float) Math.pow(0.001, 1.0 / (0.35 * RATE));   // a let-go key: gone in about a third of a second
        while (!stop) {
            java.util.Arrays.fill(mix, 0f);
            synchronized (this) {
                for (int i = voices.size() - 1; i >= 0; i--) {
                    Voice v = voices.get(i);
                    if (v.cents != v.target) {                  // a glide of about a tenth of a second
                        v.cents += (v.target - v.cents) * 0.15;
                        if (Math.abs(v.target - v.cents) < 0.05) v.cents = v.target;
                    }
                    double step = v.baseStep * Math.pow(2, v.cents / 1200.0);
                    for (int k = 0; k < BLOCK; k++) {
                        int p = (int) v.pos;
                        if (p + 1 >= v.data.length || v.env < 0.0005f) {
                            v.env = 0;
                            break;
                        }
                        float f = (float) (v.pos - p);
                        float s = v.data[p] * (1 - f) + v.data[p + 1] * f;
                        mix[k] += s * v.gain * v.env;
                        v.pos += step;
                        if (v.released) v.env *= fade;
                    }
                    if (v.env == 0) voices.remove(i);
                }
            }
            for (int k = 0; k < BLOCK; k++) {
                float x = mix[k] / 32768f;
                x = x / (1 + Math.abs(x));                              // soft, never clips
                out[k] = (short) (x * 32767);
            }
            track.write(out, 0, BLOCK);
        }
        track.stop();
        track.release();
    }
}
