package com.pfkellogg.fm1mirror;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

/**
 * A piano keyboard on the screen, for when no MIDI keyboard is plugged in: nobody waits for one. Two octaves (C3 to C5),
 * big keys. Touch plays (several fingers at once); with a TV remote, Left and Right step through every key, black
 * keys too (the one picked is outlined in yellow), OK plays it for as long as it's held, Rewind and Fast-forward
 * change the octave. What it plays goes out as MIDI
 * (note on / note off, channel 1) to `out`, the same way a real keyboard's notes go.
 */
final class VirtualKeys extends View {
    interface Out {
        void midi(byte[] m);
    }

    private static final int WHITE_KEYS = 15;                  // C to C, two octaves
    private static final int[] WHITE = {0, 2, 4, 5, 7, 9, 11};
    private static final boolean[] HAS_BLACK = {true, true, false, true, true, true, false};  // after C D E F G A B
    private static final int YELLOW = 0xffffd60a;

    private final Out out;
    private int base = 48;                                     // C3
    private int cursor = 12;                                   // the key the remote is on, in semitones from `base` (C4)
    private final boolean[] down = new boolean[128];
    private final android.util.SparseIntArray fingers = new android.util.SparseIntArray();
    private int remoteNote = -1;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();

    VirtualKeys(Context c, Out out) {
        super(c);
        this.out = out;
        setFocusable(true);
        setFocusableInTouchMode(false);
    }

    private void send(int status, int note, int vel) {
        if (note < 0 || note > 127) return;
        down[note] = status == 0x90 && vel > 0;
        out.midi(new byte[] {(byte) status, (byte) note, (byte) vel});
        invalidate();
    }

    void allOff() {
        for (int n = 0; n < 128; n++) if (down[n]) send(0x80, n, 0);
        fingers.clear();
        remoteNote = -1;
    }

    private float whiteW() {
        return (getWidth() - getPaddingLeft() - getPaddingRight()) / (float) WHITE_KEYS;
    }

    private int whiteNote(int i) {
        return base + 12 * (i / 7) + WHITE[i % 7];
    }

    /** The note under a point: a black key first (it sits on top), else the white key. */
    private int noteAt(float x, float y) {
        float w = whiteW(), x0 = x - getPaddingLeft();
        int i = (int) Math.floor(x0 / w);
        if (i < 0 || i >= WHITE_KEYS) return -1;
        if (y < getHeight() * 0.6f) {
            float in = x0 - i * w;
            if (in > w * 0.7f && i < WHITE_KEYS - 1 && HAS_BLACK[i % 7]) return whiteNote(i) + 1;
            if (in < w * 0.3f && i > 0 && HAS_BLACK[(i - 1) % 7]) return whiteNote(i - 1) + 1;
        }
        return whiteNote(i);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int a = e.getActionMasked();
        int idx = e.getActionIndex();
        int id = e.getPointerId(idx);
        if (a == MotionEvent.ACTION_DOWN) allOff();            // a new first finger: nothing can still be held from before
        switch (a) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                int n = noteAt(e.getX(idx), e.getY(idx));
                if (n >= 0) {
                    fingers.put(id, n);
                    send(0x90, n, 96);
                }
                return true;
            }
            case MotionEvent.ACTION_MOVE:
                for (int k = 0; k < e.getPointerCount(); k++) {
                    int pid = e.getPointerId(k), was = fingers.get(pid, -1), n = noteAt(e.getX(k), e.getY(k));
                    if (n != was && n >= 0) {
                        if (was >= 0) send(0x80, was, 0);
                        fingers.put(pid, n);
                        send(0x90, n, 96);
                    }
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
            case MotionEvent.ACTION_CANCEL: {
                int was = fingers.get(id, -1);
                if (was >= 0) send(0x80, was, 0);
                fingers.delete(id);
                if (a == MotionEvent.ACTION_CANCEL) allOff();
                return true;
            }
        }
        return super.onTouchEvent(e);
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (cursor > 0) cursor--;                      // every key: black ones too
                invalidate();
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (cursor < 24) cursor++;
                invalidate();
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                if (e.getRepeatCount() == 0 && remoteNote < 0) {
                    remoteNote = base + cursor;
                    send(0x90, remoteNote, 96);
                }
                return true;
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                if (base < 84) base += 12;
                invalidate();
                return true;
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                if (base > 24) base -= 12;
                invalidate();
                return true;
        }
        return super.onKeyDown(code, e);
    }

    @Override
    public boolean onKeyUp(int code, KeyEvent e) {
        if ((code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_BUTTON_A) && remoteNote >= 0) {
            send(0x80, remoteNote, 0);
            remoteNote = -1;
            return true;
        }
        return super.onKeyUp(code, e);
    }

    @Override
    protected void onFocusChanged(boolean gained, int direction, android.graphics.Rect previous) {
        super.onFocusChanged(gained, direction, previous);
        if (!gained && remoteNote >= 0) {
            send(0x80, remoteNote, 0);
            remoteNote = -1;
        }
        invalidate();
    }

    @Override
    public void onWindowFocusChanged(boolean has) {
        super.onWindowFocusChanged(has);
        if (!has) allOff();                                    // a touch Android took away: its lift never comes
    }

    @Override
    protected void onDetachedFromWindow() {
        allOff();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = whiteW(), x0 = getPaddingLeft(), top = getPaddingTop(), h = getHeight() - getPaddingBottom() - top;
        c.drawColor(Color.BLACK);
        for (int i = 0; i < WHITE_KEYS; i++) {
            int n = whiteNote(i);
            r.set(x0 + i * w + 2, top, x0 + (i + 1) * w - 2, top + h);
            p.setStyle(Paint.Style.FILL);
            p.setColor(down[n] ? YELLOW : 0xfff2f2f2);
            c.drawRoundRect(r, 8, 8, p);
            if (n % 12 == 0) {                                 // the Cs say which octave
                p.setColor(0xff606060);
                p.setTextSize(Math.min(w * 0.42f, h * 0.12f));
                p.setTextAlign(Paint.Align.CENTER);
                c.drawText("C" + (n / 12 - 1), r.centerX(), top + h - h * 0.06f, p);
            }
        }
        for (int i = 0; i < WHITE_KEYS - 1; i++) {
            if (!HAS_BLACK[i % 7]) continue;
            int n = whiteNote(i) + 1;
            float cx = x0 + (i + 1) * w;
            r.set(cx - w * 0.3f, top, cx + w * 0.3f, top + h * 0.6f);
            p.setStyle(Paint.Style.FILL);
            p.setColor(down[n] ? YELLOW : 0xff1a1a1a);
            c.drawRoundRect(r, 6, 6, p);
        }
        if (isFocused()) {                                     // the remote's key: a white one, or a black one
            int oct = cursor / 12, pc = cursor % 12, wi = -1;
            for (int k = 0; k < 7; k++) if (WHITE[k] == pc) wi = k;
            if (wi >= 0) {
                int i = oct * 7 + wi;
                r.set(x0 + i * w + 4, top + 4, x0 + (i + 1) * w - 4, top + h - 4);
            } else {
                int left = 0;                                  // the white key just below it
                for (int k = 0; k < 7; k++) if (WHITE[k] == pc - 1) left = k;
                float cx = x0 + (oct * 7 + left + 1) * w;
                r.set(cx - w * 0.3f - 2, top + 2, cx + w * 0.3f + 2, top + h * 0.6f + 2);
            }
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(8);
            p.setColor(YELLOW);
            c.drawRoundRect(r, 8, 8, p);
        }
    }
}
