package com.pfkellogg.fm1mirror;

import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.accessibility.AccessibilityManager;

import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Speak the screen, for blind and low-vision players (as the desktop app's speak.rs). The FM-1's screen comes over
 * USB as a picture, which TalkBack can't read, so the app reads it: the words on it are found by Google's ML Kit text
 * recognition, built into the app (on the device, nothing sent anywhere; works without Google Play, on a Fire Stick
 * too), and what's new is said: through TalkBack when it's on (its own voice and speed), else the device's voice.
 * Firmware that names its sound (F0 7D FS 02) has the name said at once. The whole screen is read once, then only
 * what changes, and only once it holds still: a word has to be seen in two readings in a row, so a clock or a meter
 * that never stops isn't read over and over.
 */
final class Speak {
    interface Screen {
        /** The FM-1's screen now (RGB565, SIZE x SIZE), a copy; null if there's none yet. */
        int[] pixels();
        /** When the screen last changed (ms), 0 if never. */
        long painted();
    }

    private static final long QUIET = 350, AT_MOST = 1200, FORGET = 4000, NAMED_FOR = 4000, TICK = 150;

    boolean on;
    private final View view;
    private final Screen screen;
    private final Consumer<String> voice;
    private final Handler main = new Handler(Looper.getMainLooper());
    private TextRecognizer reader;
    private List<String> lines = new ArrayList<>();
    private final List<String> seen = new ArrayList<>();
    /** what's been said (normalised), and when it was last on the screen */
    private final List<String> said = new ArrayList<>();
    private final List<Long> saidAt = new ArrayList<>();
    private String sound;
    private long namedAt, lastRead, seenPaint = -1;
    private boolean reading, dirty = true, readAll;

    Speak(View view, Screen screen, Consumer<String> voice) {
        this.view = view;
        this.screen = screen;
        this.voice = voice;
    }

    /** The Speak button (or V): on or off, and says so. */
    void toggle() {
        on = !on;
        said.clear();
        saidAt.clear();
        seen.clear();
        lines = new ArrayList<>();
        dirty = true;
        say(on ? "Speak the screen on." : "Speak the screen off.");
        if (on) {
            readAll = true;
            main.removeCallbacks(tick);
            main.postDelayed(tick, TICK);
        } else {
            main.removeCallbacks(tick);
        }
    }

    /** R: the whole screen again. */
    void again() {
        if (!on) return;
        readAll = true;
        dirty = true;
    }

    /** The FM-1 named its sound: said at once (if it's new). */
    void sound(String name) {
        if (name == null || name.isEmpty() || name.equals(sound)) return;
        sound = name;
        if (!on) return;
        namedAt = System.currentTimeMillis();
        say(spoken(name));
    }

    void close() {
        main.removeCallbacks(tick);
        if (reader != null) reader.close();
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!on) return;
            step();
            main.postDelayed(this, TICK);
        }
    };

    private void step() {
        long painted = screen.painted();
        if (painted != seenPaint) {
            seenPaint = painted;
            dirty = true;
        }
        if (reading || !dirty) return;
        int[] px = screen.pixels();
        if (px == null) return;
        boolean lit = false;
        for (int p : px) if (p != 0) { lit = true; break; }
        if (!lit) return; // no screen yet (or a black one): nothing to read
        long now = System.currentTimeMillis();
        boolean still = painted == 0 || now - painted >= QUIET;
        boolean due = now - lastRead >= AT_MOST;
        if (!(still || (due && !readAll))) return; // the whole screen only once it's drawn and still
        dirty = false;
        reading = true;
        lastRead = now;
        if (reader == null) reader = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
        reader.process(InputImage.fromBitmap(picture(px, 4), 0))
                .addOnSuccessListener(t -> { reading = false; heard(lines(t)); })
                .addOnFailureListener(e -> { reading = false; dirty = true; android.util.Log.w("FM1Speak", "reading failed", e); });
    }

    /** Debug (".demo") builds only, for testing without an FM-1: files/speak-screen.raw, a 240x240 screen as RGB565
     *  (big-endian), is read as if the FM-1 showed it (adb push it, then run-as cp it into files/). */
    static int[] testScreen(android.content.Context c) {
        if ((c.getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) == 0) return null;
        java.io.File f = new java.io.File(c.getFilesDir(), "speak-screen.raw");
        int n = Codec.SIZE * Codec.SIZE;
        if (f.length() != n * 2L) return null;
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            byte[] b = new byte[n * 2];
            int got = 0;
            while (got < b.length) { int r = in.read(b, got, b.length - got); if (r < 0) return null; got += r; }
            int[] px = new int[n];
            for (int i = 0; i < n; i++) px[i] = (b[2 * i] & 255) << 8 | (b[2 * i + 1] & 255);
            return px;
        } catch (java.io.IOException e) {
            return null;
        }
    }

    /** The screen `k` times bigger, crisp pixels (the recogniser reads small letters better so). */
    private static Bitmap picture(int[] px, int k) {
        int n = Codec.SIZE, w = n * k;
        int[] out = new int[w * w];
        for (int y = 0; y < w; y++)
            for (int x = 0; x < w; x++) {
                int p = px[(y / k) * n + x / k];
                int r = (p >> 11 & 31) * 255 / 31, g = (p >> 5 & 63) * 255 / 63, b = (p & 31) * 255 / 31;
                out[y * w + x] = 0xff000000 | r << 16 | g << 8 | b;
            }
        return Bitmap.createBitmap(out, w, w, Bitmap.Config.ARGB_8888);
    }

    /** The recognised lines, top to bottom, those on one row joined left to right; icons (one letter) dropped. */
    private static List<String> lines(Text t) {
        List<int[]> pos = new ArrayList<>();
        List<String> txt = new ArrayList<>();
        for (Text.TextBlock b : t.getTextBlocks())
            for (Text.Line l : b.getLines()) {
                String s = latin(l.getText().trim());
                int letters = 0;
                for (char c : s.toCharArray()) if (Character.isLetterOrDigit(c)) letters++;
                Rect r = l.getBoundingBox();
                if (letters < 2 || r == null) continue;
                pos.add(new int[] {r.top, r.left, txt.size()});
                txt.add(s);
            }
        pos.sort((a, b) -> a[0] != b[0] ? Integer.compare(a[0], b[0]) : Integer.compare(a[1], b[1]));
        List<String> out = new ArrayList<>();
        int rowTop = Integer.MIN_VALUE;
        List<int[]> row = new ArrayList<>();
        int tol = Codec.SIZE * 4 * 3 / 100; // 3 % of the picture
        for (int[] p : pos) {
            if (!row.isEmpty() && Math.abs(p[0] - rowTop) >= tol) {
                out.add(join(row, txt));
                row.clear();
            }
            if (row.isEmpty()) rowTop = p[0];
            row.add(p);
        }
        if (!row.isEmpty()) out.add(join(row, txt));
        return out;
    }

    private static String join(List<int[]> row, List<String> txt) {
        row.sort((a, b) -> Integer.compare(a[1], b[1]));
        StringBuilder s = new StringBuilder();
        for (int[] p : row) s.append(s.length() > 0 ? "  " : "").append(txt.get(p[2]));
        return s.toString();
    }

    private void heard(List<String> now) {
        long t = System.currentTimeMillis();
        if (readAll) {
            readAll = false;
            List<String> all = new ArrayList<>();
            if (sound != null && !sound.isEmpty()) {
                boolean shown = false;
                for (String l : now) if (norm(l).contains(norm(sound))) shown = true;
                if (!shown) all.add(spoken(sound));
            }
            for (String l : now) all.add(spoken(l));
            say(all.isEmpty() ? "No words on the screen." : String.join(". ", all));
            said.clear();
            saidAt.clear();
            for (String l : now) { said.add(norm(l)); saidAt.add(t); }
            seen.clear();
            lines = now;
            return;
        }
        // lines said long ago and gone from the screen since: forgotten (said again if they come back)
        List<String> normNow = new ArrayList<>();
        for (String l : now) normNow.add(norm(l));
        for (int i = said.size() - 1; i >= 0; i--) {
            if (normNow.contains(said.get(i))) saidAt.set(i, t);
            else if (t - saidAt.get(i) > FORGET) { said.remove(i); saidAt.remove(i); }
        }
        // new lines, seen in two readings in a row, not said already
        List<String> fresh = new ArrayList<>();
        List<String> waiting = new ArrayList<>();
        for (String l : now) {
            String n = norm(l);
            if (said.contains(n)) continue;
            if (seen.contains(n)) {
                if (sound != null && t - namedAt < NAMED_FOR && n.equals(norm(sound))) { said.add(n); saidAt.add(t); continue; }
                fresh.add(spoken(l));
                said.add(n);
                saidAt.add(t);
            } else {
                waiting.add(n);
                dirty = true; // read again soon, to see it a second time
            }
        }
        seen.clear();
        seen.addAll(waiting);
        lines = now;
        if (!fresh.isEmpty()) say(String.join(". ", fresh));
    }

    /** Says it: through the screen reader when one is on (TalkBack; VoiceView on a Fire TV), as an announcement in
     *  its own voice; else the device's voice. */
    private void say(String text) {
        AccessibilityManager am = (AccessibilityManager) view.getContext().getSystemService(android.content.Context.ACCESSIBILITY_SERVICE);
        boolean reader = am != null && am.isEnabled() && (am.isTouchExplorationEnabled()
                || !am.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_SPOKEN).isEmpty());
        android.util.Log.i("FM1Speak", (reader ? "screen reader: " : "voice: ") + text);
        if (reader) {
            view.announceForAccessibility(text);
            return;
        }
        voice.accept(text);
    }

    private static String norm(String s) {
        return s.trim().replaceAll("\\s+", " ").toLowerCase();
    }

    /** Screen words as words to say: abbreviations with no vowel spelled ("BPM" -> "B P M"); "=" as "equals". */
    static String spoken(String s) {
        StringBuilder out = new StringBuilder();
        for (String w : s.replace("=", " equals ").replace('_', ' ').replace('|', ' ').trim().split("\\s+")) {
            if (w.isEmpty()) continue;
            int letters = 0;
            boolean vowel = false, upper = true;
            for (char c : w.toCharArray())
                if (Character.isLetter(c)) {
                    letters++;
                    if ("AEIOUYaeiouy".indexOf(c) >= 0) vowel = true;
                    if (!Character.isUpperCase(c)) upper = false;
                }
            if (letters > 0 && letters <= 4 && !vowel && upper) {
                StringBuilder sp = new StringBuilder();
                for (char c : w.toCharArray()) {
                    if (sp.length() > 0 && (Character.isLetter(c) || Character.isLetter(sp.charAt(sp.length() - 1)))) sp.append(' ');
                    sp.append(c);
                }
                w = sp.toString();
            }
            out.append(out.length() > 0 ? " " : "").append(w);
        }
        return out.toString();
    }

    /** Look-alike letters (Cyrillic, Greek) as the Latin ones the FM-1 shows. */
    private static String latin(String s) {
        String from = "АΑВΒСЕΕНΗІΙКΚМΜОΟРΡТХΧУЅаеорсху", to = "AABBCEEHHIIKKMMOOPPTXXYSaeopcxy";
        StringBuilder b = new StringBuilder(s.length());
        for (char c : s.toCharArray()) {
            int i = from.indexOf(c);
            b.append(i >= 0 ? to.charAt(i) : c);
        }
        return b.toString();
    }
}
