package com.pfkellogg.fm1mirror;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaPlayer;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * BIG SCREEN BIRDS OF THE WORLD (pfkellogg/fm1-birds), as the desktop's birds.rs.
 * REAL: the firmware's SEL asks F0 7D 'F' 'S' 08 n F7 (1..27 a bird, 28 YOUR BIRD, 0 quiet): its real recording plays
 * here, from the app's external files/birds/NN.wav. YOUR BIRD: Upload bird song traces a recording (every 5 ms the strongest whistle,
 * 700 Hz - 11 kHz; notes followed, clicks dropped; the clearest 6 s) and sends it, F0 7D 'F' 'S' 09: 0 BEGIN, 1 DATA,
 * 2 END; the FM-1 answers 09 03 status.
 */
final class Birds {
    static final int MAX = 1200, SR = 44100, HOP = 220, N = 1024;
    private static MediaPlayer player;

    static File dir(Context c) {
        File ext = c.getExternalFilesDir("birds");             // (Android/data/<app>/files/birds: adb can put the recordings there)
        File d = ext != null ? ext : new File(c.getFilesDir(), "birds");
        d.mkdirs();
        return d;
    }

    /** the firmware asking for a real recording: 0..28, or -1 */
    static int real(byte[] m) {
        if (m.length != 7 || m[0] != (byte) 0xf0 || m[1] != 0x7d || m[2] != 'F' || m[3] != 'S' || m[4] != 8 || m[6] != (byte) 0xf7 || m[5] > 28) return -1;
        return m[5];
    }

    /** the FM-1's answer to an upload: its status (0 saved), or -1 */
    static int reply(byte[] m) {
        if (m.length != 8 || m[0] != (byte) 0xf0 || m[1] != 0x7d || m[2] != 'F' || m[3] != 'S' || m[4] != 9 || m[5] != 3 || m[7] != (byte) 0xf7) return -1;
        return m[6];
    }

    static synchronized void playReal(Context c, int n) {
        if (player != null) {
            try { player.stop(); } catch (Exception ignored) { }
            player.release();
            player = null;
        }
        if (n <= 0) return;
        File f = new File(dir(c), String.format(java.util.Locale.US, "%02d.ogg", n));   // the bird pack's
        if (!f.exists()) f = new File(dir(c), String.format(java.util.Locale.US, "%02d.wav", n));   // (YOUR BIRD: 28.wav)
        if (!f.exists()) return;
        try {
            MediaPlayer p = new MediaPlayer();
            p.setDataSource(f.getPath());
            p.prepare();
            p.start();
            player = p;
        } catch (IOException ignored) { }
    }

    // ------------------------------------------------------------------ reading any recording
    /** a recording (MP3, M4A, Ogg, FLAC, WAV...) as mono samples at SR */
    static float[] decode(Context c, Uri uri) throws IOException {
        MediaExtractor ex = new MediaExtractor();
        ex.setDataSource(c, uri, null);
        int track = -1;
        MediaFormat fmt = null;
        for (int i = 0; i < ex.getTrackCount(); i++) {
            MediaFormat f = ex.getTrackFormat(i);
            String mime = f.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("audio/")) { track = i; fmt = f; break; }
        }
        if (track < 0) throw new IOException("no sound in it");
        ex.selectTrack(track);
        MediaCodec dec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME));
        dec.configure(fmt, null, null, 0);
        dec.start();
        int rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE), ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
        List<float[]> parts = new ArrayList<>();
        int total = 0;
        MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
        boolean inDone = false, outDone = false;
        while (!outDone && total < rate * 600) {
            if (!inDone) {
                int ii = dec.dequeueInputBuffer(10000);
                if (ii >= 0) {
                    ByteBuffer b = dec.getInputBuffer(ii);
                    int n = ex.readSampleData(b, 0);
                    if (n < 0) { dec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true; }
                    else { dec.queueInputBuffer(ii, 0, n, ex.getSampleTime(), 0); ex.advance(); }
                }
            }
            int oi = dec.dequeueOutputBuffer(bi, 10000);
            if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                MediaFormat of = dec.getOutputFormat();
                rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            } else if (oi >= 0) {
                ByteBuffer b = dec.getOutputBuffer(oi).order(ByteOrder.LITTLE_ENDIAN);
                b.position(bi.offset);
                int frames = bi.size / 2 / Math.max(1, ch);
                float[] p = new float[frames];
                for (int i = 0; i < frames; i++) {
                    float s = 0;
                    for (int k = 0; k < ch; k++) s += b.getShort() / 32768f;
                    p[i] = s / ch;
                }
                parts.add(p);
                total += frames;
                dec.releaseOutputBuffer(oi, false);
                if ((bi.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outDone = true;
            }
        }
        dec.stop(); dec.release(); ex.release();
        float[] x = new float[total];
        int at = 0;
        for (float[] p : parts) { System.arraycopy(p, 0, x, at, p.length); at += p.length; }
        return resample(x, rate);
    }

    static float[] resample(float[] x, int from) {
        if (from == SR) return x;
        double step = from / (double) SR;
        int n = (int) (x.length / step);
        float[] y = new float[n];
        for (int i = 0; i < n; i++) {
            double p = i * step; int j = (int) p; float f = (float) (p - j);
            y[i] = x[j] + ((j + 1 < x.length ? x[j + 1] : x[j]) - x[j]) * f;
        }
        return y;
    }

    // ------------------------------------------------------------------ the tracer
    static final class Song { int[] p; int[] a; int h2, h3, start; }

    private static void fft(float[] re, float[] im) {
        int n = re.length;
        for (int i = 1, j = 0; i < n; i++) {
            int bit = n >> 1;
            for (; (j & bit) != 0; bit >>= 1) j ^= bit;
            j |= bit;
            if (i < j) { float t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t; }
        }
        for (int len = 2; len <= n; len <<= 1) {
            double ang = -2 * Math.PI / len;
            for (int s = 0; s < n; s += len)
                for (int k = 0; k < len / 2; k++) {
                    float wr = (float) Math.cos(ang * k), wi = (float) Math.sin(ang * k);
                    int a = s + k, b = a + len / 2;
                    float tr = re[b] * wr - im[b] * wi, ti = re[b] * wi + im[b] * wr;
                    re[b] = re[a] - tr; im[b] = im[a] - ti; re[a] += tr; im[a] += ti;
                }
        }
    }

    static Song trace(float[] x0) {
        float[] x = x0.clone();
        float m = 0;
        for (int i = 0; i < x.length; i++) { m += (x[i] - m) / 64f; x[i] -= m; }
        if (x.length < N * 4) return null;
        float hz = SR / (float) N;
        int k0 = (int) (700 / hz), k1 = (int) (11000 / hz), frames = (x.length - N) / HOP;
        float[] win = new float[N];
        for (int i = 0; i < N; i++) win[i] = (float) (0.5 - 0.5 * Math.cos(2 * Math.PI * i / N));
        float[][] mag = new float[frames][];
        float[] re = new float[N], im = new float[N];
        for (int t = 0; t < frames; t++) {
            for (int i = 0; i < N; i++) { re[i] = x[t * HOP + i] * win[i]; im[i] = 0; }
            fft(re, im);
            float[] r = new float[N / 2];
            for (int k = 0; k < N / 2; k++) r[k] = (float) Math.sqrt(re[k] * re[k] + im[k] * im[k]);
            mag[t] = r;
        }
        float[] floor = new float[k1 - k0];
        float[] col = new float[frames];
        for (int k = k0; k < k1; k++) {
            for (int t = 0; t < frames; t++) col[t] = mag[t][k];
            float[] c = col.clone(); Arrays.sort(c);
            floor[k - k0] = c[frames / 2] + 1e-9f;
        }
        float[] f1 = new float[frames], a1 = new float[frames];
        List<Float> h2s = new ArrayList<>(), h3s = new ArrayList<>();
        int prev = -1;
        float[] row = new float[k1 - k0];
        for (int t = 0; t < frames; t++) {
            int k = 0;
            for (int i = 0; i < row.length; i++) { row[i] = mag[t][i + k0] / floor[i]; if (row[i] > row[k]) k = i; }
            if (row[k] < 6 || k == 0 || k + 1 >= row.length) { prev = -1; continue; }
            if (prev >= 0) {
                int lo = Math.max(1, (int) (prev / 1.26f)), hi = Math.min(row.length - 2, (int) (prev * 1.26f) + 1), j = lo;
                for (int i = lo; i <= hi; i++) if (row[i] > row[j]) j = i;
                if (lo < hi && row[j] >= Math.max(6f, 0.25f * row[k])) k = j;
            }
            prev = k;
            int kk = k + k0;
            double a = Math.log(Math.max(mag[t][kk - 1], 1e-12)), b = Math.log(Math.max(mag[t][kk], 1e-12)), c = Math.log(Math.max(mag[t][kk + 1], 1e-12));
            double d = Math.max(-0.5, Math.min(0.5, 0.5 * (a - c) / (a - 2 * b + c + 1e-12)));
            float fb = (float) (kk + d);
            f1[t] = fb * hz; a1[t] = mag[t][kk];
            int hb = Math.round(2 * fb), hb3 = Math.round(3 * fb);
            if (hb + 1 < N / 2) h2s.add(Math.max(mag[t][hb - 1], Math.max(mag[t][hb], mag[t][hb + 1])) / a1[t]);
            if (hb3 + 1 < N / 2) h3s.add(Math.max(mag[t][hb3 - 1], Math.max(mag[t][hb3], mag[t][hb3 + 1])) / a1[t]);
        }
        for (int t = 1; t + 3 < frames; t++)               // bridge 5-15 ms gaps
            if (a1[t] == 0 && a1[t - 1] > 0)
                for (int g = 1; g <= 3; g++)
                    if (a1[t + g] > 0) { for (int u = t; u < t + g; u++) { f1[u] = f1[t - 1]; a1[u] = a1[t - 1] * 0.7f; } break; }
        for (int t = 0; t < frames; ) {                      // notes under 30 ms: gone
            if (a1[t] > 0) { int e = t; while (e < frames && a1[e] > 0) e++; if (e - t < 6) for (int u = t; u < e; u++) { a1[u] = 0; f1[u] = 0; } t = e; }
            else t++;
        }
        int n = Math.min(MAX, frames), s = 0;
        double sum = 0, best;
        for (int i = 0; i < n; i++) sum += a1[i] > 0 ? Math.sqrt(a1[i]) : 0;
        best = sum;
        for (int i = n; i < frames; i++) {
            sum += (a1[i] > 0 ? Math.sqrt(a1[i]) : 0) - (a1[i - n] > 0 ? Math.sqrt(a1[i - n]) : 0);
            if (sum > best) { best = sum; s = i + 1 - n; }
        }
        while (s > 0 && a1[s] > 0) s--;
        int e = Math.min(s + n, frames), voiced = 0;
        float peak = 1e-9f;
        for (int i = s; i < e; i++) { peak = Math.max(peak, a1[i]); if (a1[i] > 0) voiced++; }
        if (voiced < 40) return null;
        Song so = new Song();
        so.p = new int[e - s]; so.a = new int[e - s]; so.start = s * HOP;
        for (int i = s; i < e; i++) {
            so.p[i - s] = f1[i] > 0 ? (int) Math.max(1, Math.min(32767, Math.round((69 + 12 * Math.log(f1[i] / 440.0) / Math.log(2)) * 256))) : 0;
            so.a[i - s] = Math.min(255, Math.round(a1[i] / peak * 255));
        }
        so.h2 = (int) (Math.min(0.6f, median(h2s)) * 255);
        so.h3 = (int) (Math.min(0.4f, median(h3s)) * 255);
        return so;
    }

    private static float median(List<Float> v) {
        if (v.isEmpty()) return 0;
        Float[] a = v.toArray(new Float[0]);
        Arrays.sort(a);
        return a[a.length / 2];
    }

    /** the frames that send a song to the FM-1 (BEGIN, DATA.., END) */
    static List<byte[]> frames(Song s, String name) {
        int n = Math.min(MAX, s.p.length);
        List<byte[]> out = new ArrayList<>();
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        b.write(0xf0); b.write(0x7d); b.write('F'); b.write('S'); b.write(9); b.write(0);
        b.write(n & 127); b.write(n >> 7); b.write(s.h2 >> 1); b.write(s.h3 >> 1);
        for (char c : name.toCharArray()) if (c >= 0x20 && c < 0x7f && b.size() < 33) b.write(c);
        b.write(0xf7);
        out.add(b.toByteArray());
        int sum = 0;
        for (int at = 0; at < n; at += 40) {
            b = new java.io.ByteArrayOutputStream();
            b.write(0xf0); b.write(0x7d); b.write('F'); b.write('S'); b.write(9); b.write(1); b.write(at & 127); b.write(at >> 7);
            for (int i = at; i < Math.min(n, at + 40); i++) {
                int p = s.p[i], a = s.a[i];
                b.write(p & 127); b.write((p >> 7) & 127); b.write((p >> 14) & 3); b.write(a & 127); b.write((a >> 7) & 1);
                sum = (sum + p + a) & 0x3fff;
            }
            b.write(0xf7);
            out.add(b.toByteArray());
        }
        out.add(new byte[] {(byte) 0xf0, 0x7d, 'F', 'S', 9, 2, (byte) (sum & 127), (byte) (sum >> 7), (byte) 0xf7});
        return out;
    }

    /** YOUR BIRD's real recording: the traced stretch, as files/birds/28.wav */
    static void keep(Context c, float[] x, Song s) {
        int a = Math.min(s.start, x.length), e = Math.min(x.length, a + s.p.length * HOP + N);
        try (FileOutputStream o = new FileOutputStream(new File(dir(c), "28.wav"))) {
            int n = (e - a) * 2;
            ByteBuffer h = ByteBuffer.allocate(44 + n).order(ByteOrder.LITTLE_ENDIAN);
            h.put("RIFF".getBytes()).putInt(36 + n).put("WAVEfmt ".getBytes()).putInt(16).putShort((short) 1).putShort((short) 1)
             .putInt(SR).putInt(SR * 2).putShort((short) 2).putShort((short) 16).put("data".getBytes()).putInt(n);
            for (int i = a; i < e; i++) h.putShort((short) (Math.max(-1f, Math.min(1f, x[i])) * 32767));
            o.write(h.array());
        } catch (IOException ignored) { }
    }

    // ---- the spyglass shows the bird on show, not the note (as the Mac app's birds.rs)
    // The firmware says which bird is on its screen: F0 7D 'F' 'S' 0A b F7 (b 0..26 the birds by rank, 27 YOUR BIRD).
    // Older builds don't: then the key tapped on the Lights strip (key k is bird k) stands in. Photos NN.jpg and
    // names.json in dir(), put there by fm1-birds' tools/glass_photos.py.
    static volatile boolean active;
    static volatile int shown = -1;
    private static volatile boolean said;
    private static final android.util.SparseArray<android.graphics.Bitmap> photos = new android.util.SparseArray<>();
    private static org.json.JSONObject names;

    static int shownMsg(byte[] m) {
        return m.length == 7 && m[0] == (byte) 0xF0 && m[1] == 0x7D && m[2] == 'F' && m[3] == 'S' && m[4] == 0x0A
                && m[6] == (byte) 0xF7 && m[5] >= 0 && m[5] <= 27 ? m[5] : -1;
    }
    static void setShown(int b) { said = true; shown = b; }
    static void key(int k) { if (!said && k >= 0 && k < 27) shown = k; }

    static synchronized android.graphics.Bitmap photo(Context c, int b) {
        android.graphics.Bitmap bm = photos.get(b);
        if (bm == null) {
            bm = android.graphics.BitmapFactory.decodeFile(new File(dir(c), String.format(java.util.Locale.US, "%02d.jpg", b + 1)).getPath());
            if (bm != null) photos.put(b, bm);
        }
        return bm;
    }
    /** {en, es} of bird b (0-based), or null. */
    static synchronized String[] name(Context c, int b) {
        try {
            if (names == null) {
                File f = new File(dir(c), "names.json");
                byte[] all = new byte[(int) f.length()];
                try (java.io.FileInputStream in = new java.io.FileInputStream(f)) { int o = 0, k; while (o < all.length && (k = in.read(all, o, all.length - o)) > 0) o += k; }
                names = new org.json.JSONObject(new String(all, java.nio.charset.StandardCharsets.UTF_8));
            }
            org.json.JSONObject o = names.optJSONObject(String.valueOf(b + 1));
            return o == null ? null : new String[] {o.optString("en"), o.optString("es")};
        } catch (Exception e) {
            return null;
        }
    }
    // ---- the bird pack: the real recordings (NN.ogg), photos (NN.jpg) and names.json, downloaded (sounds.json's "birds",
    // the same zip as the desktop app's; CREDITS.md names who made each recording and photo, and its licence)
    static boolean packInstalled(Context c) {
        File d = dir(c);
        return new File(d, "names.json").exists() && (new File(d, "01.ogg").exists() || new File(d, "01.wav").exists());
    }
    static boolean packName(String n) {
        if (n.equals("names.json") || n.equals("CREDITS.md")) return true;
        return n.matches("[0-9][0-9]\\.(ogg|jpg)");
    }
    static void getPack(Context c) throws IOException {
        org.json.JSONObject e;
        try {
            e = new org.json.JSONObject(new String(Sounds.get(Sounds.INDEX), "UTF-8")).optJSONObject("birds");
        } catch (org.json.JSONException x) { throw new IOException("the list can't be read"); }
        if (e == null || e.optString("url").isEmpty()) throw new IOException("no bird pack in the list yet");
        byte[] zip = Sounds.get(e.optString("url"));
        String sha = e.optString("sha256", "");
        if (!sha.isEmpty() && !sha.equalsIgnoreCase(Sounds.sha256(zip))) throw new IOException("the download was damaged");
        File d = dir(c);
        try (java.util.zip.ZipInputStream z = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(zip))) {
            java.util.zip.ZipEntry en;
            byte[] buf = new byte[65536];
            while ((en = z.getNextEntry()) != null) {
                String n = en.getName(); n = n.substring(n.lastIndexOf('/') + 1);
                if (en.isDirectory() || !packName(n)) continue;
                try (FileOutputStream o = new FileOutputStream(new File(d, n))) {
                    int k; while ((k = z.read(buf)) > 0) o.write(buf, 0, k);
                }
            }
        }
        if (!new File(d, "names.json").exists()) throw new IOException("the pack has no names");
        forget();
    }
    static void removePack(Context c) {
        File[] fs = dir(c).listFiles();
        if (fs != null) for (File f : fs) if (packName(f.getName())) f.delete();
        forget();
    }
    static synchronized void forget() { photos.clear(); names = null; }
}
