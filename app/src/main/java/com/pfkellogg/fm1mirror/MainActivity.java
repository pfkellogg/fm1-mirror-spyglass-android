package com.pfkellogg.fm1mirror;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.media.midi.MidiDevice;
import android.media.midi.MidiDeviceInfo;
import android.media.midi.MidiManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * FM-1 Big Screen for Android: the FM-1's screen, big, sent over USB by the FM-1 Big Screen firmware
 * (the desktop app's src/main.rs). Plug the FM-1 into the phone or tablet, open the app.
 * A keyboard plugged in too plays the FM-1 through it (Keys): Android lets only one app send to the FM-1.
 * What it plays shows in the spyglass (Glass), beside the screen. Over Bluetooth too (Ble), when the
 * FM-1 isn't plugged in: the newer Big Screen firmware answers on the port that asked.
 */
public class MainActivity extends Activity {
    static final String WORKBENCH = "https://open.m-vave.com/fm1-workbench";
    /** aikellogg.com's Make a Big Screen: any FM-1 firmware from The Firmware Hub, with Big Screen, Big Knobs and Key Lights. */
    static final String MAKE_BIG_SCREEN = "https://aikellogg.com/#/make-big-screen";
    private static final long HELLO_EVERY = 900, QUIET = 4000;
    private static final int TEXT = Color.WHITE, DIM = 0xffb0b0b0, BG = Color.BLACK;

    private MidiManager mm;
    /** Straight USB, when Android has no MIDI service (an onn Google TV box): see UsbMidi. */
    private android.hardware.usb.UsbManager um;
    /** The keyboard over straight USB, and the USB devices already asked about (when, by device id). */
    private volatile UsbMidi usbKeys;
    private final java.util.Map<Integer, Long> usbAsked = new java.util.concurrent.ConcurrentHashMap<>();
    private SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());

    // Shared with the MIDI threads; guarded by `this`.
    private final int[] pixels = new int[Codec.SIZE * Codec.SIZE];
    private boolean changed;
    /** Big Screen version 2 (konsumer's): the frame being put together, shown whole; INFOs heard (for the Asker). */
    private final BigScreen2.Viewer v2 = new BigScreen2.Viewer();
    private volatile int v2Answers;
    private long lastScreen; // when the last screen message came (0: not since the link opened)
    private String identity;
    /** What a Felucca-family firmware says it is ("FELUCCA SLOOP 2.8.4"): its USB name may only say "Felucca". */
    private String firmware;
    /** The sound playing, when the firmware says it ("T1 FM6 ICE BELL"): on top of the spyglass. */
    private volatile String sound;

    private volatile Fm1Port link;
    private volatile long opened;
    private volatile boolean lost, running;
    /** The FM-1 answered Charles Vestal's mirror (Fm1Base: fm1-base firmware with mirror = true): keep it on. */
    private volatile boolean baseOn;
    /** Big Knobs and Key Lights (Panel): the strip and the knobs under the FM-1's screen, and their buttons. */
    private Panel.PanelView panelView, knobsView;
    private Button knobsButton, lightsButton, staleButton;
    /** When this link's screen first came (0: not yet): a screen with no Key Lights 5 s later is the older,
     *  screen-only Big Screen. staleBox says so, in the strip's place. */
    private volatile long screenSince;
    private LinearLayout staleBox;
    private boolean knobsOn, lightsOn;
    /** The Lookout turned the Lights strip on (an FM-1 and no MIDI keyboard: its keys light up as they're played); off again when a keyboard comes. */
    private boolean lightsAuto;
    /** Which link thread is the live one: leaving and coming back quickly mustn't leave two fighting over the FM-1. */
    private volatile int linkGen;
    /** Playing on behind another app: no screen asked for (the FM-1 stops sending 3 s after the last hello). */
    private volatile boolean behind;
    /** Other FM-1s plugged in at the same time (Extra), each linked and shown; the app's own link is the one picked. */
    private final java.util.List<Extra> extras = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** The FM-1 picked on its tab: the link opens it first. */
    private volatile int preferId = -1;
    /** Every FM-1's screen at once; and the lock (Big Knobs and Key Lights work every FM-1 at once). */
    private volatile boolean sideBySide, locked;
    // A Contour ShuttleXpress / ShuttlePRO as a knob remote (Shuttle.java; the desktop app's shuttle.rs): the knob it
    // turns (0..7, NAMES), the ring's position, its buttons' press times, speech, the big label
    private Shuttle shuttle;
    private int shKnob = 2, shRing = 0, shMaster = 512, shTurned = 0, shTurnedKnob = -1;
    private long shTurnedAt = 0;
    private final long[] shDown = new long[6];
    private final boolean[] shHeld = new boolean[6];
    private boolean shSpeak = true;
    private android.speech.tts.TextToSpeech tts;
    private TextView shLabel;
    private static final String[] SH_NAMES = {"SELECT", "ALGORITHM", "KNOB 1", "KNOB 2", "KNOB 3", "KNOB 4", "PRESETS", "MASTER"};
    private LinearLayout unitsRow;
    private String unitsShown = "";
    private float touchX, touchY;
    /** Side by side: each screen's place and whose it is (null: the one picked), for a tap to pick it. */
    private final java.util.List<android.graphics.RectF> cells = new java.util.ArrayList<>();
    private final java.util.List<Extra> cellOwners = new java.util.ArrayList<>();
    private boolean drawnLinked;
    private volatile Installer installer;
    private volatile boolean keysChanged;
    private final Played played = new Played();
    /** The MIDI connections, in pairs as in MIDI Spyglass (null without Android's MIDI service), and the pair shown. */
    private Inputs inputs;
    private int current;
    /** Something was plugged in: look for the FM-1 at once. */
    private volatile boolean rescan;
    private Glass glass;
    /** The keyboard on the screen (no MIDI keyboard here), and the flash that says something new was plugged in. */
    private VirtualKeys virtualKeys;
    private LinearLayout flashBox;
    private TextView flashTitle, flashName, flashNote;
    private long startedAt;
    /** An FM-1 plugged into USB that isn't linked: another app (the Lab, MIDI Bridge…) has it open. */
    private volatile boolean fm1Busy;
    private boolean drawnBusy;
    /** Flashes waiting their turn (two things plugged in at once: each gets its full time). */
    private final java.util.ArrayDeque<String[]> flashes = new java.util.ArrayDeque<>();
    private final Runnable flashOff = () -> {
        if (flashBox == null) return;
        flashBox.setVisibility(View.GONE);
        String[] next = flashes.poll();
        if (next != null) flash(next[0], next[1], next[2]);
    };
    private volatile String build; // the Big Screen build the FM-1 runs (its updater's answer)
    private String bundled = "";   // the build this app installs
    private volatile MidiDevice ble; // held open while the FM-1 is used over Bluetooth
    private volatile boolean bleOpening, bleScanning;
    private volatile long bleTriedAt;
    /** The user disconnected Bluetooth here: don't reconnect until they say so. */
    private volatile boolean bleOff;
    /** An FM-1 that Android lists over Bluetooth while this app isn't the one using it (another app has it). */
    private volatile String bleOther;
    /** The Bluetooth radio link to the FM-1 is up (not just Android trying to reach it). */
    private volatile boolean bleLinked;
    private Button btButton, wifiButton;

    private Codec.Look look = Codec.Look.COLOR;
    private boolean confirming, full;
    private String shown = "";

    private ScreenView screen;
    private LinearLayout bar, panel;
    /** The bar's second row: the buttons after the lights that don't fit on one row at a readable size (a TV). */
    private LinearLayout bar2;
    private final java.util.List<Button> movable = new java.util.ArrayList<>();
    private FrameLayout stage;
    private ScrollView panelScroll;
    private Button lookButton, keysButton, updateButton, mirrorButton, smoothButton, voiceButton, showMirror, mellotronButton;
    /** The built-in Mellotron while it's on: the FM-1's keys play it, out of this device's own sound. */
    private Mellotron mellotron;
    /** The FM-1's screen shows; and with the jaggies taken off (off: exactly as it sends it). */
    private boolean mirrorOn = true, smoothOn = true;
    private TextView title;
    private TextView stepText;
    private ProgressBar progressBar;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        mm = (MidiManager) getSystemService(Context.MIDI_SERVICE); // (null where Android has no MIDI service)
        um = (android.hardware.usb.UsbManager) getSystemService(Context.USB_SERVICE);
        prefs = getSharedPreferences("mirror", MODE_PRIVATE);
        shSpeak = prefs.getBoolean("voice", false);         // the Voice button: off until turned on
        try {
            look = Codec.Look.valueOf(prefs.getString("look", "COLOR"));
        } catch (IllegalArgumentException ignored) {
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(12), dp(8), dp(12), dp(8));
        title = text("FM-1 Big Screen", 22, TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        bar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        updateButton = button("Update FM-1", v -> confirmUpdate());
        updateButton.setVisibility(View.GONE);
        bar.addView(updateButton);
        bleOff = prefs.getBoolean("bleOff", false);
        if (!prefs.getString("wifiName", "").isEmpty()) // (the FM-1 over Wi-Fi, joined before: Android joins it again when it is on)
            Fm1Wifi.join(this, prefs.getString("wifiName", ""), prefs.getString("wifiPassword", ""));
        btButton = button("BT", v -> manageBle());
        btButton.setVisibility(View.GONE);
        bar.addView(btButton);
        wifiButton = button("Wi-Fi", v -> askWifi());
        wifiButton.setVisibility(View.GONE);
        bar.addView(wifiButton);
        try {
            bundled = Codec.buildId(new String(asset("FM1_BIG_SCREEN_V14.build-identity.json")));
        } catch (IOException ignored) {
        }
        mirrorOn = prefs.getBoolean("mirror", true);
        smoothOn = true;                                  // always on at start (the button turns it off until the app closes)
        keysButton = button("MIDI", v -> chooseMidi());
        labelsOf.put(keysButton, new String[] {"MIDI: Keystation 49"}); // (a longer name is cut short)
        bar.addView(keysButton);
        mirrorButton = button("", v -> setMirror(!mirrorOn));
        labelsOf.put(mirrorButton, new String[] {"Mirror"});
        bar.addView(mirrorButton);
        smoothButton = button("", v -> toggleSmooth());
        labelsOf.put(smoothButton, new String[] {"Smooth"});
        bar.addView(smoothButton);
        voiceButton = button("Voice", v -> toggleVoice());     // says what the Shuttle does out loud (off by default)
        labelsOf.put(voiceButton, new String[] {"Voice"});
        voiceButton.setAlpha(shSpeak ? 1f : 0.45f);
        voiceButton.setVisibility(View.GONE);                   // shown only while a ShuttleXpress is plugged in
        bar.addView(voiceButton);
        mellotronButton = button("", v -> soundMenu());          // one Sound menu (as the desktop's, 1.3.26)
        mellotronButton.setOnLongClickListener(v -> {
            soundMenu();
            return true;
        });
        Rich.pick = prefs.getInt("richPick", -1) < 0 ? null : prefs.getInt("richPick", -1);
        bar.addView(mellotronButton);
        birdsButton = button("Upload bird song", v -> pickBird());   // BIG SCREEN BIRDS OF THE WORLD: YOUR BIRD
        birdsButton.setVisibility(View.GONE);
        bar.addView(birdsButton);
        // Two lights, stacked: what you hear. Lit (green) = you hear it; tap one to switch it (remembered).
        fm1WithMellotron = prefs.getBoolean("fm1WithMellotron", true);
        lights = new LinearLayout(this);
        lights.setOrientation(LinearLayout.HORIZONTAL);
        lights.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout pair = new LinearLayout(this);
        pair.setOrientation(LinearLayout.VERTICAL);
        Sweeten.on = prefs.getBoolean("sweeten", false);
        fm1Light = light("FM-1", v -> {
            if (mellotronSound.isEmpty()) {
                Toast.makeText(this, "You hear the FM-1. While the Mellotron is on, tap this for both sounds or only the Mellotron.", Toast.LENGTH_SHORT).show();
                return;
            }
            fm1WithMellotron = !fm1WithMellotron;
            prefs.edit().putBoolean("fm1WithMellotron", fm1WithMellotron).apply();
            applyFm1Light();
        });
        melLight = light("Mellotron", v -> {
            if (mellotronSound.isEmpty()) nextMellotron();
            else setMellotron("");
        });
        pair.addView(fm1Light);
        pair.addView(melLight);
        lights.addView(pair);
        // Sweeten: the Mellotron as a good stereo makes it (warmth and air, saturation, stereo width, a small room)
        sweetLight = light("Sweeten", v -> {
            Sweeten.on = !Sweeten.on;
            prefs.edit().putBoolean("sweeten", Sweeten.on).apply();
            showLight(sweetLight, Sweeten.on);
        });
        lights.addView(sweetLight);
        // (the FM-1 / Mellotron lights and Sweeten: in the Sound menu now, "Hear the FM-1 too" and "Sweeten")
        // (1.6.8 remembered just on / off: on was the flute)
        setMellotron(prefs.getString("mellotronSound", prefs.getBoolean("mellotron", false) ? "flute" : ""));
        Demo.startIfDebug(this, played.keys);
        knobsOn = prefs.getBoolean("knobs", false);
        lightsOn = prefs.getBoolean("lights", false);
        knobsButton = button("", v -> {
            knobsOn = !knobsOn;
            prefs.edit().putBoolean("knobs", knobsOn).apply();
            showPanel();
        });
        labelsOf.put(knobsButton, new String[] {"Knobs"});
        staleButton = button("Get Knobs and Lights \u203A", v -> startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(MAKE_BIG_SCREEN))));
        staleButton.setVisibility(View.GONE);
        bar.addView(staleButton);
        bar.addView(knobsButton);
        lightsButton = button("", v -> {
            lightsOn = !lightsOn;
            lightsAuto = false; // (yours now: the Lookout leaves it alone)
            prefs.edit().putBoolean("lights", lightsOn).apply();
            showPanel();
        });
        labelsOf.put(lightsButton, new String[] {"Lights"});
        bar.addView(lightsButton);
        bar.addView(button("Spyglass", v -> setGlass(glass == null)));
        lookButton = button(look.label, v -> nextLook());
        bar.addView(lookButton);
        Button big = button("Full screen", v -> setFull(true));
        bar.addView(big);
        root.addView(bar);
        bar2 = new LinearLayout(this);
        bar2.setOrientation(LinearLayout.HORIZONTAL);
        bar2.setGravity(Gravity.CENTER_VERTICAL);
        bar2.setPadding(dp(12), 0, dp(12), dp(8));
        bar2.setVisibility(View.GONE);
        root.addView(bar2);
        sideBySide = prefs.getBoolean("sideBySide", false);
        locked = prefs.getBoolean("locked", false);
        unitsRow = new LinearLayout(this);               // several FM-1s: a tab each, Side by side, the lock
        unitsRow.setOrientation(LinearLayout.HORIZONTAL);
        unitsRow.setGravity(Gravity.CENTER_VERTICAL);
        unitsRow.setPadding(dp(12), 0, dp(12), dp(4));
        unitsRow.setVisibility(View.GONE);
        android.widget.HorizontalScrollView unitsScroll = new android.widget.HorizontalScrollView(this);
        unitsScroll.addView(unitsRow);
        root.addView(unitsScroll);
        boolean after = false;                     // the buttons after the lights may go to the second row
        for (int i = 0; i < bar.getChildCount(); i++) {
            View c = bar.getChildAt(i);
            if (c == lights) after = true;
            else if (after && c instanceof Button) movable.add((Button) c);
        }
        bar.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> bar.post(this::fitBar));

        stage = new FrameLayout(this);
        screen = new ScreenView(this);
        screen.setOnTouchListener((v, e) -> {
            touchX = e.getX();
            touchY = e.getY();
            return false;
        });
        screen.setOnClickListener(v -> {
            if (sideBySideNow()) {
                for (int i = 0; i < cells.size(); i++)
                    if (cells.get(i).contains(touchX, touchY)) {
                        Extra e = cellOwners.get(i);
                        if (e != null) pick(e);
                        return;
                    }
                return;
            }
            setFull(!full);
        });
        stage.addView(screen, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // Always a way back on the hidden mirror's black screen.
        showMirror = button("Show mirror", v -> setMirror(true));
        stage.addView(showMirror, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.CENTER_HORIZONTAL | android.view.Gravity.BOTTOM));
        showMirrors();
        panelScroll = new ScrollView(this);
        panelScroll.setBackgroundColor(BG);
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(24), dp(16), dp(24), dp(24));
        panelScroll.addView(panel);
        stage.addView(panelScroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(stage, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        // No MIDI keyboard (and no FM-1 with its own keys): a keyboard on the screen, so nobody waits for one
        virtualKeys = new VirtualKeys(this, m -> {
            played.keys.feed(m, 0, m.length);
            if (inputs != null) inputs.virtual(route(), m);
        });
        virtualKeys.setPadding(dp(16), dp(8), dp(16), dp(16));
        virtualKeys.setVisibility(View.GONE);
        stage.addView(virtualKeys, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, android.view.Gravity.BOTTOM));
        stage.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int want = Math.max(dp(110), (b - t) * 3 / 10);
            if (virtualKeys.getLayoutParams().height != want) {
                virtualKeys.getLayoutParams().height = want;
                virtualKeys.post(virtualKeys::requestLayout);
            }
        });
        flashBox = new LinearLayout(this);
        flashBox.setOrientation(LinearLayout.VERTICAL);
        flashBox.setGravity(android.view.Gravity.CENTER);
        flashBox.setBackgroundColor(0xf0000000);
        flashBox.setVisibility(View.GONE);
        flashTitle = text("", 44, 0xffffd60a);
        flashTitle.setGravity(android.view.Gravity.CENTER);
        flashName = text("", 34, TEXT);
        flashName.setGravity(android.view.Gravity.CENTER);
        flashNote = text("", 22, DIM);
        flashNote.setGravity(android.view.Gravity.CENTER);
        flashBox.addView(flashTitle);
        flashBox.addView(flashName);
        flashBox.addView(flashNote);
        stage.addView(flashBox, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // Big Knobs over the screen's empty sides (they take no room from it); Key Lights, a slim strip under it
        knobsView = new Panel.PanelView(this, this::sendPanel);
        knobsView.asOverlay();
        stage.addView(knobsView, stage.indexOfChild(screen) + 1, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        panelView = new Panel.PanelView(this, this::sendPanel) {
            @Override
            protected void onDraw(android.graphics.Canvas c) {
                setPlayed(Panel.playedKeys(played.keysDown()));
                super.onDraw(c);
                if (getVisibility() == View.VISIBLE) postInvalidateDelayed(60); // the notes being played, in blue
            }
        };
        panelView.asStrip();
        root.addView(panelView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0));
        // the older Big Screen (screen only): in the strip's place, the way to its new version
        staleBox = new LinearLayout(this);
        staleBox.setOrientation(LinearLayout.HORIZONTAL);
        staleBox.setGravity(Gravity.CENTER_VERTICAL);
        staleBox.setBackgroundColor(0xff121212);
        staleBox.setPadding(dp(16), dp(8), dp(16), dp(8));
        TextView st = text("This firmware has the older Big Screen: the screen only. For Big Knobs and Key Lights, install its new version.", 18, 0xffffd21f);
        st.setTypeface(Typeface.DEFAULT_BOLD);
        staleBox.addView(st, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        staleBox.addView(button("Get it at aikellogg.com \u203A", v -> startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(MAKE_BIG_SCREEN)))));
        staleBox.setVisibility(View.GONE);
        root.addView(staleBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        showPanel();
        // A TV crops the picture's edges (overscan): keep the FM-1's screen, and its bottom row, inside the safe area.
        tv = getPackageManager().hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK);
        if (tv)
            root.setPadding(dp(24), dp(12), dp(24), dp(40));
        setContentView(root);
        startShuttle();                               // a Contour ShuttleXpress on USB, if there is one (Shuttle.java)
        wakeBar();
        if (prefs.getBoolean("glass", false)) setGlass(true);
        // Android 13+: ask once to show "FM-1 Big Screen is on" (and its Quit) while it plays on in the background.
        if (android.os.Build.VERSION.SDK_INT >= 33 && !prefs.getBoolean("askedNotify", false)
                && !getPackageManager().hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            prefs.edit().putBoolean("askedNotify", true).apply();
            requestPermissions(new String[] {android.Manifest.permission.POST_NOTIFICATIONS}, 9);
        }

        if (mm != null) {
            mm.registerDeviceCallback(new MidiManager.DeviceCallback() {
                @Override
                public void onDeviceAdded(MidiDeviceInfo info) {
                    rescan = true; // (the FM-1 at once, not at the next look)
                }

                @Override
                public void onDeviceRemoved(MidiDeviceInfo info) {
                    Fm1Port l = link;
                    if (l != null && l.info != null && l.info.getId() == info.getId()) lost = true;
                    for (Extra e : extras) if (e.info.getId() == info.getId()) e.lost = true;
                    MidiDevice b = ble;
                    if (b != null && b.getInfo().getId() == info.getId()) dropBle();
                }
            }, Fm1Port.callbacks());
            inputs = new Inputs(mm, () -> runOnUiThread(this::showPair));
            inputs.onNewSynth = this::newSynth;
            inputs.onNewKeyboard = n -> flash("New MIDI keyboard found", shortName(n), "It plays now");
            loadRoutes();
            pianoIfWanted();
            current = prefs.getInt("current", 0);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        behind = false;
        startedAt = System.currentTimeMillis();
        Background.stop(this);
        if (!running) { // (still running when it played on in the background)
            running = true;
            if (inputs != null) inputs.start(); // the keyboards, FM-1 or not: the show goes on
            final int gen = ++linkGen;
            Thread t = new Thread(() -> keepLinked(gen), "FM-1 link");
            t.setDaemon(true);
            t.start();
        }
        main.removeCallbacks(tick);
        main.post(tick);
    }

    @Override
    protected void onStop() {
        super.onStop();
        main.removeCallbacks(tick);
        // Another app on screen (flowkey, say), on a tablet, phone or TV, with an FM-1 here: keep playing it from the
        // keyboard; the notification keeps Android from closing the app. With no FM-1, or Back pressed: let go.
        if (link != null && !isFinishing()) {
            // Only the keyboard to the FM-1: no screen, no recording its sound (less for the tablet and the FM-1 to do,
            // and the FM-1's USB sound is left alone while another app plays through it).
            behind = true;
            if (glass != null) glass.quiet();
            Background.start(this);
            return;
        }
        letGo();
    }

    // On a TV the bar hides after a few quiet seconds (its room kept, so nothing moves; Full screen gives the FM-1's
    // screen the whole height). Any remote button brings it back; that press only shows the bar, it doesn't also press a button.
    private static final long BAR_SECONDS = 5;
    private boolean tv, barAsleep, swallowUp;
    private View barFocus;
    private final Runnable sleepBar = () -> {
        if (full || barAsleep || panelScroll.getVisibility() == View.VISIBLE) return;
        View f = getCurrentFocus();
        barFocus = f != null && f.getParent() == bar ? f : null;
        barAsleep = true;
        bar.setVisibility(View.INVISIBLE); // (its room kept: the FM-1's screen doesn't change size when it comes and goes)
        if (bar2.getVisibility() == View.VISIBLE) bar2.setVisibility(View.INVISIBLE);
    };

    /** The remote was used: show the bar (if it slept) and start counting again. */
    private void wakeBar() {
        if (!tv) return;
        main.removeCallbacks(sleepBar);
        if (barAsleep) {
            barAsleep = false;
            bar.setVisibility(View.VISIBLE);
            if (bar2.getChildCount() > 0) bar2.setVisibility(View.VISIBLE);
            if (barFocus != null) barFocus.requestFocus();
        }
        main.postDelayed(sleepBar, BAR_SECONDS * 1000);
    }

    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent e) {
        if (tv && !full) {
            int k = e.getKeyCode();
            boolean remote = k == android.view.KeyEvent.KEYCODE_DPAD_UP || k == android.view.KeyEvent.KEYCODE_DPAD_DOWN
                    || k == android.view.KeyEvent.KEYCODE_DPAD_LEFT || k == android.view.KeyEvent.KEYCODE_DPAD_RIGHT
                    || k == android.view.KeyEvent.KEYCODE_DPAD_CENTER || k == android.view.KeyEvent.KEYCODE_ENTER
                    || k == android.view.KeyEvent.KEYCODE_MENU;
            if (remote && e.getAction() == android.view.KeyEvent.ACTION_DOWN) {
                boolean wasAsleep = barAsleep;
                wakeBar();
                if (wasAsleep) {
                    swallowUp = true;
                    return true;
                }
            } else if (remote && e.getAction() == android.view.KeyEvent.ACTION_UP && swallowUp) {
                swallowUp = false;
                return true;
            }
        }
        return super.dispatchKeyEvent(e);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (shuttle != null) shuttle.close();
        if (tts != null) tts.shutdown();
        main.removeCallbacks(sleepBar);
        letGo();
        Background.stop(this);
        if (mellotron != null) mellotron.stop();
    }

    /** The notification's Quit: close the app. */
    @Override
    protected void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent);
        if (Background.QUIT.equals(intent.getAction())) {
            letGo();
            Background.stop(this);
            finishAndRemoveTask();
        }
    }

    private void letGo() {
        if (!running) return;
        running = false; // the link thread lets go of the FM-1
        if (inputs != null) inputs.stop();
    }

    // ---- the link: open the FM-1, keep saying hello, ask what it is

    /** On a thread of its own: opening waits for Android, and the FM-1 stops sending 3 s after the last hello. */
    /** All notes off in the sounds of this device: the built-in AIK Piano and the Mellotron. */
    private void silenceHere() {
        byte[] off = new byte[48];
        for (int ch = 0; ch < 16; ch++) {
            off[ch * 3] = (byte) (0xb0 | ch);
            off[ch * 3 + 1] = 123;
        }
        Inputs in = inputs;
        if (in != null && in.synth != null) in.synth.midi(off);
        Mellotron mel = Mellotron.active;
        if (mel != null) mel.allOff();
    }

    private void keepLinked(int gen) {
        long lookedAt = 0, helloAt = 0, keysLookedAt = 0, otherAt = 0, baseAt = 0, extrasAt = 0;
        boolean askedIdentity = false, askedBuild = false, askedInfo = false, baseFirst = true;
        // Big Screen version 2 first (whole frames, less to send); version 1 if the firmware doesn't answer.
        BigScreen2.Asker asker = new BigScreen2.Asker();
        int baseAsked = 0;
        final long[] baseAskAt = {1000, 5000, 6000}; // ms after opening: clear of the questions at 2, 3 and 4 s
        Fm1Port told = null;
        boolean downSent = false; // the FM-1 turned down (CC 11) on this link
        Fm1Port heldBy = null; // the link notes went to last time round
        while (running && gen == linkGen) {
            if (link != heldBy) {
                // The FM-1 came or went (a restart over Wi-Fi, a cable): the keys' notes change places between it and
                // the sounds here, so a note started on one would wait for its release on the other: all off, both.
                heldBy = link;
                silenceHere();
                if (heldBy != null) Keys.silence(heldBy);
            }
            if (rescan) {
                rescan = false;
                lookedAt = 0;
            }
            Fm1Port l = link;
            if (l != null && l.usb != null && !l.usb.present(um)) lost = true; // (straight USB: unplugged)
            if (l != null && l.wifi != null && !l.wifi.present()) lost = true; // (Wi-Fi: off the FM-1's network)
            if (l != null && (lost || installing())) {
                link = null;
                l.close();
                l = null;
            }
            // Disconnected by the user: let go of the FM-1 over Bluetooth (USB stays).
            if (bleOff && (ble != null || (l != null && Ble.isBluetooth(l.info)))) {
                if (l != null && Ble.isBluetooth(l.info)) {
                    link = null;
                    l.close();
                    l = null;
                }
                dropBle();
            }
            long now = System.currentTimeMillis();
            if (mm != null && now - otherAt >= 2000) {
                otherAt = now;
                bleOther = otherBle(l);
                bleLinked = (ble != null || (l != null && Ble.isBluetooth(l.info)))
                        && Ble.linked(this, prefs.getString("bleAddress", ""));
            }
            // Plugged in while on Bluetooth: USB is much faster, so move over.
            if (l != null && Ble.isBluetooth(l.info) && now - lookedAt >= 2000 && usbFm1()) {
                lookedAt = now;
                link = null;
                l.close();
                l = null;
                dropBle();
            }
            // Not plugged in: open the FM-1 found over Bluetooth before (every 10 s while it isn't there).
            if (mm != null && l == null && !bleOff && !installing() && ble == null && !bleOpening && now - bleTriedAt >= 10000 && !usbFm1()) {
                bleTriedAt = now;
                String address = prefs.getString("bleAddress", "");
                if (!address.isEmpty() && Ble.allowed(this)) {
                    bleOpening = true;
                    Ble.open(this, mm, address, d -> {
                        if (running && d != null) ble = d;
                        else closeQuietly(d);
                        bleOpening = false;
                    });
                }
            }
            if (l == null && !installing() && now - lookedAt >= 2000) {
                lookedAt = now;
                l = openFm1();
                if (l == null && !usbFm1() && extras.isEmpty())
                    l = Fm1Port.openWifi(this, this::onMessage); // (no cable, no Bluetooth: the FM-1's own Wi-Fi)
                if (l == null && !extras.isEmpty()) {
                    // the one picked went and the others are all extras: the first of them becomes the one picked
                    Extra e = extras.remove(0);
                    preferId = e.info.getId();
                    e.close();
                    lookedAt = now - 1500;
                    main.post(this::showUnits);
                }
                if (l != null) {
                    final boolean birdsFw = l.name != null && l.name.toUpperCase(java.util.Locale.US).contains("BIRDS");
                    Birds.active = birdsFw;
                    main.post(() -> birdsButton.setVisibility(birdsFw ? View.VISIBLE : View.GONE));
                    synchronized (this) {
                        lastScreen = 0;
                        identity = null;
                        firmware = null;
                    }
                    firmwareChecked = false;
                    setSound(null);
                    lost = false;
                    opened = System.currentTimeMillis();
                    askedIdentity = askedBuild = askedInfo = false;
                    asker = new BigScreen2.Asker();
                    baseOn = false;
                    Fm1Base.panel.clear(); // a new link: its lights and remote found again
                    screenSince = 0;
                    Fm1Base.lights = null;
                    panelView.setLights(null);
                    baseAsked = 0;
                    baseFirst = true;
                    helloAt = 0;
                    downSent = false;
                    link = l;
                }
            }
            if (l != null && !fm1Down && fm1UpOnce) {
                fm1UpOnce = false;
                downSent = true; // (so it's sent below)
            }
            if (l != null && fm1Down != downSent) {
                try {
                    l.send(fm1Volume(!fm1Down));
                    downSent = fm1Down;
                } catch (IOException e) {
                    lost = true;
                }
            }
            if (l != null) {
                try {
                    if (behind) {
                        asker.wantAll(); // the whole screen again when it's back on screen
                    } else if (now - helloAt >= asker.every(HELLO_EVERY)) {
                        helloAt = now;
                        // The whole screen the first time: someone else may be keeping the mirror on.
                        l.send(asker.next(v2Answers));
                    }
                    // One question at a time: the FM-1's updater drops a second one sent straight after.
                    if (!askedIdentity && now - opened > 2000) {
                        askedIdentity = true;
                        l.send(Codec.frame(17, new byte[0]));
                    }
                    if (!askedBuild && now - opened > 3000) {
                        askedBuild = true;
                        l.send(Codec.frame(49, new byte[0]));
                    }
                    if (!askedInfo && now - opened > 4000) {
                        askedInfo = true;
                        l.send(Codec.ASK_INFO);
                    }
                    // Charles Vestal's mirror (fm1-base firmware): asked three times; once it answers, kept on every
                    // 2 s (it stops after 6), and the whole screen again when the app comes back to the front.
                    if (baseOn) {
                        byte[] next = Fm1Base.panel.next(); // Big Knobs' turns still waiting for the last answer
                        if (next != null) l.send(next);
                        if (behind) {
                            baseFirst = true;
                        } else if (now - baseAt >= 2000) {
                            baseAt = now;
                            l.send(Fm1Base.request(baseFirst ? 2 : 1));
                            baseFirst = false;
                        }
                    } else if (!behind && baseAsked < baseAskAt.length && now - opened > baseAskAt[baseAsked]) {
                        baseAsked++;
                        l.send(Fm1Base.request(2));
                    }
                } catch (IOException e) {
                    lost = true;
                }
            }
            // Every other FM-1 plugged in: linked and listening (every 2 s)
            if (mm != null && now - extrasAt >= 2000) {
                extrasAt = now;
                keepExtras(l);
            }
            // The pairs (Inputs) hear about the FM-1 coming and going: "FM-1" under TO plays it through this link.
            if (l != told) {
                if (told == null && l != null && System.currentTimeMillis() - startedAt > 4000)
                    main.post(() -> flash("New hardware synth found", "FM-1", "Its screen shows here, and your keyboard plays it"));
                told = l;
                final Fm1Port now1 = l;
                main.post(() -> {
                    if (inputs != null) inputs.setFm1(now1 == null || now1.info == null ? -1 : now1.info.getId(), now1 == null ? null : this::toFm1);
                });
            }
            // Without Android's MIDI service (a Google TV box): the keyboard straight over USB, while the FM-1 is here.
            boolean again = keysChanged;
            if (again) {
                keysChanged = false;
                keysLookedAt = 0;
            }
            UsbMidi uk = usbKeys;
            if (uk != null && (l == null || again || !uk.present(um))) {
                usbKeys = null;
                uk.close();
                if (l != null) Keys.silence(l);
                uk = null;
            }
            if (mm == null && l != null && uk == null && now - keysLookedAt >= 2000) {
                keysLookedAt = now;
                usbKeys = openUsbKeys(l);
            }
            sleep(100);
        }
        UsbMidi uk = usbKeys;
        usbKeys = null;
        if (uk != null) uk.close();
        for (Extra e : extras) e.close();
        extras.clear();
        main.post(this::showUnits);
        Fm1Port l = link;
        link = null;
        if (l != null) {
            if (downSent) {
                try {
                    l.send(fm1Volume(true)); // leaving: the FM-1's own sound back up
                } catch (IOException ignored) {
                }
            }
            l.close();
        }
        dropBle();
    }

    // ---- several FM-1s at once

    private boolean heldByExtra(MidiDeviceInfo info) {
        for (Extra e : extras) if (e.info.getId() == info.getId()) return true;
        return false;
    }

    /** The other FM-1s on USB: each opened as an Extra (once the app's own link has its one); gone ones let go. */
    private void keepExtras(Fm1Port l) {
        boolean changed = false;
        for (Extra e : extras)
            if (e.lost) {
                extras.remove(e);
                e.close();
                changed = true;
            }
        if (l != null && l.info != null && !installing()) {
            for (MidiDeviceInfo i : Fm1Port.candidates(mm, false)) {
                if (Ble.isBluetooth(i) || i.getId() == l.info.getId() || heldByExtra(i)) continue;
                Extra e = Extra.open(mm, i, () -> { if (sideBySide) screen.postInvalidateOnAnimation(); }, () -> behind);
                if (e != null) {
                    extras.add(e);
                    changed = true;
                }
            }
        }
        // the tabs again when an FM-1 came or went, or said what it runs
        StringBuilder sig = new StringBuilder(String.valueOf(l == null ? "" : l.name)).append(firmware).append(identity);
        for (Extra e : extras) sig.append('|').append(e.info.getId()).append(e.firmware).append(e.identity);
        if (changed || !sig.toString().equals(unitsShown)) {
            unitsShown = sig.toString();
            main.post(this::showUnits);
        }
    }

    /** Works with this FM-1 from now on (its tab, or its screen side by side): the app's own link moves over to it. */
    private void pick(Extra e) {
        if (!extras.remove(e)) return;
        preferId = e.info.getId();
        Keys.silence(link);                          // no note left hanging on the one let go
        new Thread(() -> {
            e.close();
            lost = true;                             // the link thread opens the one picked (the other becomes an extra)
            rescan = true;
        }, "FM-1 pick").start();
        showUnits();
    }

    private boolean sideBySideNow() {
        return sideBySide && !extras.isEmpty() && mirrorOn;
    }

    /** A tab's name: "FM-1 2 · SHRUB". */
    private static String unitName(int n, String firmware, String identity) {
        String w = firmware != null ? firmware : identity;
        if (w != null) {
            String[] parts = w.trim().split("\\s+");
            w = parts.length > 1 ? parts[0] + " " + parts[1] : parts[0];
        }
        return w == null || w.isEmpty() ? "FM-1 " + n : "FM-1 " + n + " \u00B7 " + w;
    }

    /** The row of tabs (only with two or more FM-1s): the one picked yellow; Side by side; the lock. */
    private void showUnits() {
        unitsRow.removeAllViews();
        if (extras.isEmpty()) {
            unitsRow.setVisibility(View.GONE);
            screen.invalidate();
            return;
        }
        unitsRow.setVisibility(View.VISIBLE);
        java.util.List<Extra> order = new java.util.ArrayList<>(extras);
        order.sort((a, b) -> Integer.compare(a.info.getId(), b.info.getId()));
        Fm1Port l = link;
        int mine = l != null && l.info != null ? l.info.getId() : -1;
        int n = 1;
        boolean placed = false;
        for (int k = 0; k <= order.size(); k++) {
            Extra e = k < order.size() ? order.get(k) : null;
            if (!placed && (e == null || e.info.getId() > mine)) {
                placed = true;
                String f, id;
                synchronized (this) {
                    f = firmware;
                    id = identity;
                }
                unitsRow.addView(unitTab(unitName(n++, f, id), true, null));
            }
            if (e != null) unitsRow.addView(unitTab(unitName(n++, e.firmware, e.identity), false, e));
        }
        Button sbs = button(sideBySide ? "Side by side: on" : "Side by side", v -> {
            sideBySide = !sideBySide;
            prefs.edit().putBoolean("sideBySide", sideBySide).apply();
            for (Extra x : extras) x.changed = true;
            showUnits();
        });
        unitsRow.addView(sbs);
        Button lock = button(locked ? "LOCKED: knobs move all" : "Unlocked: one FM-1", v -> {
            locked = !locked;
            prefs.edit().putBoolean("locked", locked).apply();
            showUnits();
        });
        if (locked) lock.setBackground(flat(0xffff9628));
        else greyOut(lock);
        unitsRow.addView(lock);
        screen.invalidate();
    }

    private Button unitTab(String name, boolean picked, Extra e) {
        Button b = button(name, v -> { if (e != null) pick(e); });
        if (!picked) greyOut(b);
        return b;
    }

    private void greyOut(Button b) {
        b.setBackground(flat(0xff3a3a3a));
        b.setTextColor(Color.WHITE);
    }

    private android.graphics.drawable.GradientDrawable flat(int color) {
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(14));
        return d;
    }

    private void dropBle() {
        MidiDevice b = ble;
        ble = null;
        closeQuietly(b);
    }

    private static void closeQuietly(MidiDevice d) {
        try {
            if (d != null) d.close();
        } catch (IOException ignored) {
        }
    }

    /** The name of an FM-1 Android lists over Bluetooth that this app isn't using, or null. */
    private String otherBle(Fm1Port l) {
        MidiDevice mine = ble;
        for (MidiDeviceInfo i : Fm1Port.candidates(mm, true)) {
            if (!Ble.isBluetooth(i)) continue;
            if (l != null && l.info.getId() == i.getId()) continue;
            if (mine != null && mine.getInfo().getId() == i.getId()) continue;
            return Fm1Port.name(i);
        }
        return null;
    }

    /** An FM-1 on USB right now. */
    private boolean usbFm1() {
        for (MidiDeviceInfo i : Fm1Port.candidates(mm, true)) if (!Ble.isBluetooth(i)) return true;
        return false;
    }

    /** While the installer has the FM-1 to itself. */
    private boolean installing() {
        Installer ins = installer;
        return ins != null && !ins.progress.done && ins.progress.error == null;
    }

    /**
     * An FM-1 that names itself first (Open firmware), then one that doesn't (the original), then
     * anything else that might be one (a "USB MIDI" name may as well be a keyboard's interface).
     */
    private Fm1Port openFm1() {
        if (mm == null) return openUsbFm1();
        List<MidiDeviceInfo> all = Fm1Port.candidates(mm, true);
        all.sort((a, b) -> Integer.compare(a.getId() == preferId ? -1 : rank(a), b.getId() == preferId ? -1 : rank(b)));
        for (MidiDeviceInfo info : all) {
            if (bleOff && Ble.isBluetooth(info)) continue;
            if (heldByExtra(info)) continue;
            Fm1Port p = Fm1Port.open(mm, info, this::onMessage, played.fm1);
            if (p != null) return p;
        }
        return null;
    }

    // ---- straight over USB, where Android has no MIDI service (an onn Google TV box): see UsbMidi

    /** The FM-1 among the USB MIDI devices, opened straight over USB; asks for USB permission the first time. */
    private Fm1Port openUsbFm1() {
        for (android.hardware.usb.UsbDevice d : UsbMidi.devices(um)) {
            if (!Codec.isFm1(UsbMidi.name(d))) continue;
            if (!um.hasPermission(d)) {
                askUsb(d);
                continue;
            }
            Fm1Port p = Fm1Port.openUsb(um, d, this::onMessage, played.fm1);
            if (p != null) return p;
        }
        return null;
    }

    /** The keyboard over straight USB ("" any, "-" none, else its name), playing the FM-1 through `l` like Keys. */
    private UsbMidi openUsbKeys(Fm1Port l) {
        String from = prefs.getString("keys", "");
        if (from.equals("-")) return null;
        for (android.hardware.usb.UsbDevice d : UsbMidi.devices(um)) {
            if (l.usb != null && d.getDeviceId() == l.usb.device.getDeviceId()) continue;
            String n = UsbMidi.name(d);
            if (from.isEmpty() ? Codec.isFm1(n) && !n.toLowerCase().contains("key") : !n.equals(from)) continue;
            if (!um.hasPermission(d)) {
                askUsb(d);
                continue;
            }
            int channel = keysChannel();
            Keys.Filter filter = new Keys.Filter();
            UsbMidi m = UsbMidi.open(um, d, (data, offset, count) -> {
                byte[] pass = filter.pass(data, offset, count, channel);
                if (pass.length == 0) return;
                played.keys.feed(pass, 0, pass.length);
                // the Mellotron on: the keyboard plays it, and its notes stay off the FM-1
                Mellotron mel = Mellotron.active;
                byte[] toFm1 = pass;
                if (mel != null) {
                    mel.keys(pass, 0, pass.length);
                    toFm1 = Mellotron.withoutNotes(pass);
                    if (toFm1.length == 0) return;
                }
                try {
                    l.send(toFm1);
                } catch (IOException ignored) {
                    // the FM-1 went: the link notices
                }
            });
            if (m != null) return m;
        }
        return null;
    }

    /** Asks Android for permission to use a USB device (a dialog, answered with the remote); again after 15 s. */
    private void askUsb(android.hardware.usb.UsbDevice d) {
        long now = System.currentTimeMillis();
        Long at = usbAsked.get(d.getDeviceId());
        if (at != null && now - at < 15000) return;
        usbAsked.put(d.getDeviceId(), now);
        android.content.Intent i = new android.content.Intent("com.pfkellogg.fm1mirror.USB_PERMISSION").setPackage(getPackageName());
        android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(this, d.getDeviceId(), i, android.app.PendingIntent.FLAG_MUTABLE);
        runOnUiThread(() -> um.requestPermission(d, pi));
    }

    /** USB before Bluetooth; by name within each. */
    private static int rank(MidiDeviceInfo i) {
        String n = Fm1Port.name(i).toLowerCase();
        return (Ble.isBluetooth(i) ? 10 : 0) + (n.contains("fm1") || n.contains("fm-1") ? 0 : n.contains("composite") ? 1 : 2);
    }

    // ---- the keyboard: "" any keyboard plugged in, "-" none, or a device's name

    private MidiDeviceInfo wantedKeys(MidiDeviceInfo fm1) {
        String from = prefs.getString("keys", "");
        if (from.equals("-")) return null;
        for (MidiDeviceInfo i : Keys.sources(mm, fm1))
            if (from.isEmpty() ? Keys.plugged(i) : Fm1Port.name(i).equals(from)) return i;
        return null;
    }

    private void pickKeys() {
        Fm1Port l = link;
        List<String> names = new ArrayList<>();
        if (mm != null) {
            for (MidiDeviceInfo i : Keys.sources(mm, l == null ? null : l.info)) names.add(Fm1Port.name(i));
        } else {
            for (android.hardware.usb.UsbDevice d : UsbMidi.devices(um))
                if (l == null || l.usb == null || d.getDeviceId() != l.usb.device.getDeviceId()) names.add(UsbMidi.name(d));
        }
        List<String> items = new ArrayList<>();
        items.add("Any keyboard plugged in");
        items.addAll(names);
        items.add("None");
        int ch = keysChannel();
        items.add("Channel: " + (ch == 0 ? "as they come" : String.valueOf(ch)) + " (tap to change)");
        int none = items.size() - 2, channels = items.size() - 1;
        dialog()
                .setTitle("Play the FM-1 from")
                .setItems(items.toArray(new String[0]), (d, which) -> {
                    if (which == channels) {
                        pickChannel();
                        return;
                    }
                    prefs.edit().putString("keys", which == 0 ? "" : which == none ? "-" : names.get(which - 1)).apply();
                    keysChanged = true;
                })
                .show();
    }

    // ---- the MIDI connections, in pairs (as MIDI Spyglass): a keyboard (FROM) and what it plays (TO, the FM-1 first)

    /** The MIDI button and a tap on the spyglass (on a TV: OK): the connections; without a MIDI service, the keyboard. */
    private void chooseMidi() {
        if (inputs == null) pickKeys();
        else chooseInputs();
    }

    /** What "FM-1" under TO plays: on the channel set here (1 by default, where the FM-1 listens). */
    private void toFm1(byte[] m) {
        Fm1Port l = link;
        if (l == null) return;
        int ch = keysChannel();
        for (int i = 0; i < m.length; i++) {
            int b = m[i] & 0xff;
            if (ch > 0 && b >= 0x80 && b < 0xf0) m[i] = (byte) ((b & 0xf0) | (ch - 1));
        }
        try {
            l.send(m);
        } catch (IOException e) {
            lost = true;
        }
    }

    private void loadRoutes() {
        inputs.routes.clear();
        try {
            org.json.JSONArray a = new org.json.JSONArray(prefs.getString("routes", "[]"));
            for (int i = 0; i < a.length(); i++) {
                org.json.JSONObject o = a.getJSONObject(i);
                Inputs.Route r = new Inputs.Route();
                r.from = o.optString("from", "");
                org.json.JSONArray to = o.optJSONArray("to");
                if (to != null) for (int k = 0; k < to.length(); k++) r.to.add(to.getString(k));
                inputs.routes.add(r);
            }
        } catch (org.json.JSONException ignored) {
        }
        if (!prefs.contains("routes")) {
            // (from Keys: its keyboard, "" any, playing the FM-1; "-" none)
            String from = prefs.getString("keys", "");
            if (!from.equals("-")) {
                Inputs.Route r = new Inputs.Route();
                r.from = from;
                r.to.add(Inputs.FM1);
                inputs.routes.add(r);
            }
        }
    }

    private void saveRoutes() {
        org.json.JSONArray a = new org.json.JSONArray();
        for (Inputs.Route r : inputs.routes) {
            org.json.JSONObject o = new org.json.JSONObject();
            try {
                o.put("from", r.from);
                o.put("to", new org.json.JSONArray(r.to));
            } catch (org.json.JSONException ignored) {
            }
            a.put(o);
        }
        prefs.edit().putString("routes", a.toString()).putInt("current", current).apply();
    }

    private Inputs.Route route() {
        if (inputs == null || inputs.routes.isEmpty()) return null;
        if (current >= inputs.routes.size()) current = 0;
        // A pair whose keyboard isn't plugged in shows nothing: follow one whose keyboard is (keyboards swapped).
        if (inputs.inputOf(inputs.routes.get(current)) == null)
            for (int i = 0; i < inputs.routes.size(); i++)
                if (inputs.inputOf(inputs.routes.get(i)) != null) {
                    current = i;
                    break;
                }
        return inputs.routes.get(current);
    }

    private void nextPair() {
        if (inputs == null || inputs.routes.size() < 2) return;
        current = (current + 1) % inputs.routes.size();
        saveRoutes();
        showPair();
    }

    /**
     * The spyglass shows the pair: its keyboard's notes, in the header its name (with several pairs) and what it plays.
     * No keyboard yet: the FM-1's own keys. Never a "waiting": what isn't there is simply left out.
     */
    private void showPair() {
        showKeys();
        if (glass == null) return;
        if (inputs == null) {
            glass.showPair(played, null, true, false);
            return;
        }
        Inputs.Route r = route();
        String in = r == null ? null : inputs.inputOf(r);
        boolean many = inputs.routes.size() > 1;
        boolean fm1 = r == null || r.to.contains(Inputs.FM1) || (inputs.routes.size() == 1 && r.to.isEmpty());
        Played p = in == null ? null : inputs.played(in);
        // The header says whose with several pairs, and "Piano" when the built-in piano plays (not the FM-1).
        String name = many && in != null ? shortName(in) : null;
        // the AIK Piano playing (picked, or by itself with no synth here): the header's synth line says so, with its flavor
        boolean piano = r != null && ((r.to.contains(Inputs.PIANO) && !r.to.contains(Inputs.FM1))
                || (link == null && inputs.playingTo(r).equals(java.util.Collections.singletonList(Inputs.PIANO))));
        if (r == null && link == null && inputs.synth != null) piano = true;
        // the header's first line: the keyboard playing
        String kb = in != null ? shortName(in) : link != null ? "FM-1's own keys" : virtualKeys != null && virtualKeys.getVisibility() == View.VISIBLE ? "Keyboard on the screen" : null;
        glass.setHeader(kb, piano ? "AIK Piano \u00b7 " + Synth.SHORT[Synth.tuning] : null);
        name = null;   // (the keyboard is the first line now)
        glass.showPair(p != null ? p : played, name, fm1, many);
        glass.setIdle("play a note");
        glass.setAlert(null, null);
    }

    /** "Keystation 49 MK3 (USB)" is "Keystation 49 MK3". */
    private static String shortName(String n) {
        int i = n.indexOf(" (");
        return i > 0 ? n.substring(0, i) : n;
    }

    /** The connections: each keyboard (FROM) with a tick box; ticked, the devices it plays (TO) under it. */
    private void chooseInputs() {
        List<String> froms = inputs.froms();
        for (Inputs.Route r : inputs.routes) if (r.from.isEmpty() && !froms.isEmpty()) r.from = froms.get(0);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(20), dp(10), dp(20), 0);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(list);
        fillMidi(list);
        AlertDialog.Builder b = dialog()
                .setTitle("MIDI: keyboards, each with what it plays")
                .setView(scroll)
                .setPositiveButton("Done", null);
        if (glass != null) {
            b.setNeutralButton(glass.wave() ? "Hide waveform" : "Show waveform", (d, w) -> glass.setWave(!glass.wave()));
            b.setNegativeButton(glass.soundOn() ? "Hide sound name" : "Show sound name", (d, w) -> glass.setSoundOn(!glass.soundOn()));
        }
        b.show();
    }

    private void fillMidi(LinearLayout list) {
        list.removeAllViews();
        List<String> froms = inputs.froms(), tos = inputs.tos();
        if (froms.isEmpty()) {
            TextView t = new TextView(this);
            t.setText("No MIDI keyboards right now. Plug one in, or pair a Bluetooth MIDI one in Android's settings: it shows here at once.");
            list.addView(t);
        }
        for (String from : froms) {
            Inputs.Route found = null;
            for (Inputs.Route r : inputs.routes) if (r.from.equals(from)) found = r;
            final Inputs.Route pair = found;
            android.widget.CheckBox f = new android.widget.CheckBox(this);
            f.setText(from);
            f.setTextSize(17);
            f.setChecked(pair != null);
            f.setOnCheckedChangeListener((x, on) -> {
                if (on) {
                    Inputs.Route r = new Inputs.Route();
                    r.from = from;
                    r.to.add(Inputs.FM1); // (playing the FM-1 is what this app is for)
                    inputs.routes.add(r);
                    current = inputs.routes.size() - 1;
                } else {
                    inputs.routes.remove(pair);
                    if (current >= inputs.routes.size()) current = Math.max(0, inputs.routes.size() - 1);
                }
                midiChanged(list);
            });
            list.addView(f);
            if (pair == null) continue;
            for (String to : tos) {
                if (to.equals(from)) continue;
                android.widget.CheckBox t = new android.widget.CheckBox(this);
                t.setText(to.equals(Inputs.FM1) ? "FM-1 (this app's FM-1)" : to.equals(Inputs.PIANO) ? "AIK Piano (built in: this device's speakers)" : to);
                t.setChecked(pair.to.contains(to));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.leftMargin = dp(28);
                t.setLayoutParams(lp);
                t.setOnCheckedChangeListener((x, on) -> {
                    if (on) pair.to.add(to);
                    else pair.to.remove(to);
                    midiChanged(list);
                });
                list.addView(t);
            }
        }
        // The AIK Piano's flavor: Regular, Stretched, or Rick's flavor (quarter-comma meantone)
        TextView tu = text("AIK Piano: " + Synth.TUNINGS[Synth.tuning] + "  (change)", 15, TEXT);
        tu.setPadding(0, dp(12), 0, 0);
        tu.setFocusable(true);
        tu.setOnClickListener(v -> {
            Synth.tuning = (Synth.tuning + 1) % Synth.TUNINGS.length;
            prefs.edit().putInt("flavor", Synth.tuning).apply();
            fillMidi(list);
            showPair();
        });
        list.addView(tu);
        int ch = keysChannel();
        TextView c = text("Channel to the FM-1: " + (ch == 0 ? "as they come" : String.valueOf(ch)) + "  (change)", 15, TEXT);
        c.setPadding(0, dp(12), 0, dp(8));
        c.setFocusable(true);
        c.setOnClickListener(v -> pickChannel());
        list.addView(c);
    }

    /** A big notice over everything for a few seconds (and said aloud by TalkBack): something new was plugged in. */
    private void flash(String title, String name, String note) {
        if (flashBox == null) return;
        if (flashBox.getVisibility() == View.VISIBLE) {    // one at a time
            flashes.add(new String[] {title, name, note});
            return;
        }
        flashTitle.setText(title);
        flashName.setText(name);
        flashNote.setText(note);
        flashBox.setVisibility(View.VISIBLE);
        flashBox.bringToFront();
        flashBox.announceForAccessibility(title + ": " + name + ". " + note);
        main.removeCallbacks(flashOff);
        main.postDelayed(flashOff, 4000);
    }

    /** A hardware synth plugged into USB: every keyboard plays it from now on (it's ticked under TO), and the flash says so. */
    private void newSynth(String name) {
        if (inputs == null) return;
        if (inputs.routes.isEmpty()) {
            Inputs.Route r = new Inputs.Route();
            r.to.add(Inputs.FM1);
            inputs.routes.add(r);
        }
        for (Inputs.Route r : inputs.routes) r.to.add(name);
        saveRoutes();
        inputs.apply();
        flash("New hardware synth found", shortName(name), "Added: your keyboard plays it now (MIDI… to change)");
    }

    /** An FM-1 and no MIDI keyboard: the Lights strip (the FM-1's keys, lit blue as they're played) comes on by itself. */
    private void autoLights() {
        boolean want = inputs != null && link != null && inputs.froms().isEmpty();
        if (want && !lightsOn) {
            lightsOn = true;
            lightsAuto = true;
            showPanel();
        } else if (!want && lightsAuto) {
            lightsOn = false;
            lightsAuto = false;
            showPanel();
        }
    }

    /** The keyboard on the screen shows while there's no MIDI keyboard and no FM-1 (whose own keys play). */
    private void showVirtualKeys() {
        if (virtualKeys == null) return;
        boolean want = inputs != null && link == null && installer == null && inputs.froms().isEmpty();
        int vis = want ? View.VISIBLE : View.GONE;
        if (virtualKeys.getVisibility() == vis) return;
        if (!want) virtualKeys.allOff();
        virtualKeys.setVisibility(vis);
        if (want) virtualKeys.bringToFront();
        showPair(); // (the spyglass's first line: "Keyboard on the screen", or the keyboard)
        if (flashBox != null && flashBox.getVisibility() == View.VISIBLE) flashBox.bringToFront();
    }

    /** The built-in AIK Piano: always ready, so with no hardware synth the keys play it at once (nobody waits). */
    private void pianoIfWanted() {
        Synth.tuning = Math.max(0, Math.min(Synth.TUNINGS.length - 1, prefs.getInt("flavor", 0)));
        if (inputs == null || inputs.synth != null) return;
        Synth s = new Synth();
        s.start(this);
        inputs.synth = s;
    }

    private void midiChanged(LinearLayout list) {
        saveRoutes();
        pianoIfWanted();
        inputs.apply();
        list.post(() -> fillMidi(list));
    }

    /** The channel Keys sends on: 1 to 16, or 0 for as they come (an older "everything to channel 1" switch carries over). */
    private int keysChannel() {
        return prefs.getInt("keysChannel", prefs.getBoolean("keysToOne", true) ? 1 : 0);
    }

    private void pickChannel() {
        String[] items = new String[17];
        items[0] = "As they come (each note on its own channel)";
        for (int c = 1; c <= 16; c++)
            items[c] = "Channel " + c + (c == 1 ? " (the FM-1's own: the usual one)" : "");
        dialog()
                .setTitle("Send the keyboard on")
                .setSingleChoiceItems(items, keysChannel(), (d, which) -> {
                    prefs.edit().putInt("keysChannel", which).apply();
                    keysChanged = true;
                    d.dismiss();
                })
                .show();
    }

    /** The sound playing (null: not known), shown on top of the spyglass. */
    private void setSound(String name) {
        if (java.util.Objects.equals(name, sound)) return;
        sound = name; // (the spyglass reads it)
        Rich.fm1Sound = name == null ? "" : name;                        // Rich's Auto follows it

    }

    /** The spyglass on or off; it stays as it was next time. */
    private void setGlass(boolean on) {
        prefs.edit().putBoolean("glass", on).apply();
        if (on == (glass != null)) return;
        if (on) {
            // The FM-1's sound for the spyglass's waveform: Android calls any audio input the microphone.
            if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                requestPermissions(new String[] {android.Manifest.permission.RECORD_AUDIO}, 8);
            glass = new Glass(this, prefs, this::chooseMidi, this::nextPair, () -> sound);
            stage.addView(glass);
            glass.setFocusable(true); // (a TV: the remote reaches it; OK opens the MIDI connections)
            showPair();
            stage.post(() -> {
                if (glass != null) glass.place(stage.getWidth(), stage.getHeight());
            });
        } else {
            stage.removeView(glass);
            glass = null;
        }
    }

    /** The Keys button says what's playing the FM-1 now. */
    private void showKeys() {
        String s;
        if (inputs != null) {
            Inputs.Route r = route();
            String in = r == null ? null : inputs.inputOf(r);
            s = in != null ? "MIDI: " + shortName(in) : "MIDI…";
        } else {
            UsbMidi uk = usbKeys;
            String from = prefs.getString("keys", "");
            s = uk != null ? "Keys: " + uk.name : from.equals("-") ? "Keys: none" : "Keys…";
        }
        if (!s.contentEquals(keysButton.getText())) keysButton.setText(s);
    }


    /** Shows the version 2 frame (call holding this). */
    private void showV2() {
        v2.show(pixels);
        lastScreen = System.currentTimeMillis();
        if (screenSince == 0) screenSince = lastScreen;
        if (!changed) {
            changed = true;
            screen.postInvalidateOnAnimation();
        }
    }

    // ---- BIG SCREEN BIRDS OF THE WORLD (Birds.java): REAL recordings, and Upload bird song (YOUR BIRD)
    private Button birdsButton;
    private static final int REQ_BIRD = 4711;
    private void pickBird() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("audio/*");
        try { startActivityForResult(i, REQ_BIRD); } catch (Exception e) { birdsSay("This device has no file picker"); }
    }
    private void birdsSay(String s) {
        main.post(() -> android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_LONG).show());
    }
    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code != REQ_BIRD || result != RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        new Thread(() -> {
            try {
                birdsSay("Tracing your bird song…");
                float[] x = Birds.decode(this, uri);
                Birds.Song song = Birds.trace(x);
                if (song == null) { birdsSay("No bird song found in it (too quiet, or no whistles)"); return; }
                Birds.keep(this, x, song);
                String name = "Your Bird";
                String seg = uri.getLastPathSegment();
                if (seg != null) {
                    seg = seg.replaceAll(".*[/:]", "").replaceAll("\\.[A-Za-z0-9]+$", "").replace('_', ' ').replace('-', ' ');
                    if (!seg.isEmpty()) name = seg;
                }
                Fm1Port to = link;
                if (to == null) { birdsSay("The FM-1 isn't connected"); return; }
                birdsSay("Sending it to the FM-1…");
                for (byte[] f : Birds.frames(song, name)) { to.send(f); Thread.sleep(25); }
            } catch (Exception e) {
                birdsSay("Couldn't use that recording");
            }
        }).start();
    }

    private void onMessage(byte[] m) {
        int bs = Birds.shownMsg(m);                   // Birds: the bird on show, for the spyglass
        if (bs >= 0) {
            Birds.setShown(bs);
            if (glass != null) glass.invalidate();
            return;
        }
        int rb = Birds.real(m);
        if (rb >= 0) {
            Birds.playReal(this, rb);
            return;
        }
        int st = Birds.reply(m);
        if (st >= 0) {
            birdsSay(st == 0 ? "Saved on the FM-1: YOUR BIRD (OCT+ after #27)" : st == 1 ? "It didn't arrive whole: upload it again" : "The FM-1 couldn't save it");
            return;
        }
        Panel.Lights lit = Panel.lights(m);
        if (lit != null) {
            panelView.setLights(lit);
            return;
        }
        String name = Codec.sound(m);
        if (name != null) {
            setSound(name.isEmpty() ? null : name);
            return;
        }
        String info = Codec.firmwareInfo(m);
        if (info != null) {
            synchronized (this) {
                firmware = info;
            }
            return;
        }
        synchronized (this) {
            int got = v2.apply(m, System.currentTimeMillis());
            if (got == BigScreen2.INFO) {
                v2Answers++;
                return;
            }
            if (got == BigScreen2.FRAME) {
                showV2();
                return;
            }
            if (got == BigScreen2.PAINTED) {
                // no SYNC within 60 ms (the screen changes faster than it can be sent): show what came anyway
                if (v2.waitingSince != 0) screen.postDelayed(() -> { synchronized (MainActivity.this) { if (v2.overdue(System.currentTimeMillis())) showV2(); } }, BigScreen2.SHOW_AFTER + 5);
                return;
            }
        }
        synchronized (this) {
            if (Codec.apply(pixels, m)) {
                lastScreen = System.currentTimeMillis();
                if (screenSince == 0) screenSince = lastScreen;
                if (!changed) {
                    changed = true;
                    screen.postInvalidateOnAnimation();
                }
                return;
            }
        }
        synchronized (this) {
            int got = Fm1Base.apply(pixels, m); // Charles Vestal's mirror (fm1-base firmware)
            if (got == Fm1Base.HELLO) {
                baseOn = true;
                return;
            }
            if (got == Fm1Base.LIGHTS) {
                panelView.setLights(Fm1Base.lights);
                return;
            }
            if (got == Fm1Base.ANSWERED) {
                Fm1Base.panel.answered();
                return;
            }
            if (got == Fm1Base.PAINTED) {
                lastScreen = System.currentTimeMillis();
                if (!changed) {
                    changed = true;
                    screen.postInvalidateOnAnimation();
                }
                return;
            }
        }
        Codec.Reply r = Codec.parse(m);
        if (r != null && r.command == 17 && Codec.identity(r.data) != null) {
            synchronized (this) {
                identity = Codec.identity(r.data);
            }
        }
        if (r != null && r.command == 49 && Codec.capability(r.data) != null) build = Codec.capability(r.data).build;
    }

    // ---- what to show

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            showKeys();
            update();
            showVirtualKeys();
            autoLights();
            if (flashBox.getVisibility() == View.VISIBLE && stage.getChildAt(stage.getChildCount() - 1) != flashBox) flashBox.bringToFront();
            boolean busy = false;
            if (link == null && mm != null && System.currentTimeMillis() - startedAt > 6000)
                for (MidiDeviceInfo i : mm.getDevices())
                    if (i.getType() == MidiDeviceInfo.TYPE_USB && Codec.isFm1(Inputs.name(i))) busy = true;
            fm1Busy = busy;
            if (busy != drawnBusy) {
                drawnBusy = busy;
                screen.invalidate();
            }
            showLink();
            if (stale() != drawnStale) showPanel(); // (the older Big Screen found, or a new link)
            checkNewFirmware();
            boolean linked = link != null;
            if (linked != drawnLinked) { // the "No FM-1 yet" line comes and goes
                drawnLinked = linked;
                showPair(); // (the spyglass says "AIK Piano" while it plays, the FM-1's sound when it's here)
                screen.invalidate();
            }
            main.postDelayed(this, 300);
        }
    };

    /** The screen, or (when there's no picture) what to do, step by step, in big type. */
    private void update() {
        Installer ins = installer;
        String need = ins != null ? installState(ins) : need();
        boolean picture = need == null;
        screen.setVisibility(picture ? View.VISIBLE : View.GONE);
        panelScroll.setVisibility(picture ? View.GONE : View.VISIBLE);
        if (knobsView != null) knobsView.setFocusable(picture); // (the remote never lands on knobs hidden under help)
        if (glass != null) glass.setVisibility(picture ? View.VISIBLE : View.GONE);
        if (picture) {
            shown = "";
            return;
        }
        if (full) setFull(false);
        wakeBar(); // (a page to read and buttons to press: the bar stays up while it's there)
        if (ins != null && stepText != null && need.equals(shown)) {
            stepText.setText(ins.progress.step);
            progressBar.setProgress(ins.progress.percent);
        }
        if (need.equals(shown)) return;
        shown = need;
        panel.removeAllViews();
        stepText = null;
        String[] parts = need.split(":", 2);
        String detail = parts.length > 1 ? parts[1] : "";
        switch (parts[0]) {
            case "plug":
                headingWithBigScreen("No FM-1 yet");
                if (mm == null) {
                    // No MIDI service (a Google TV box): straight over USB only, through a powered OTG hub.
                    body("Plug the FM-1 into this box's USB port through a powered USB OTG hub (the hub powers the box too), and turn it on.");
                    body("The first time, the TV asks whether this app may use the FM-1: choose OK with the remote.");
                    break;
                }
                body("Plug it into this phone or tablet with its USB cable (through a USB-C or OTG adapter if the phone needs one), and turn it on.");
                if (bleOff && !prefs.getString("bleAddress", "").isEmpty()) {
                    body("Bluetooth is off in this app: you disconnected it, so the FM-1 is free for other devices.");
                    row(button("Connect over Bluetooth", v -> setBleOff(false)));
                    break;
                }
                if (bleOther != null) {
                    body("Another app on this tablet has \"" + bleOther + "\" open over Bluetooth. Close that app, or tap BT: busy above.");
                    break;
                }
                body(bleScanning ? "Looking for the FM-1 over Bluetooth…"
                        : prefs.getString("bleAddress", "").isEmpty()
                        ? "Or over Bluetooth: turn on the FM-1's Bluetooth MIDI (on its BLUETOOTH page), then:"
                        : "Or over Bluetooth: it connects by itself when the FM-1's Bluetooth MIDI is on (its BLUETOOTH page). A different FM-1?");
                if (!bleScanning) row(button("Find the FM-1 over Bluetooth", v -> findBle()));
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    String wifiName = prefs.getString("wifiName", "");
                    String js = Fm1Wifi.joinState;
                    body(wifiName.isEmpty() ? "Or over Wi-Fi, if its firmware has it: the FM-1 shows its network name and password on its screen."
                            : js.equals("not found") ? "Over Wi-Fi: \"" + wifiName + "\" wasn't found (or the connection was refused). Is the FM-1 on, and its password right?"
                            : "Over Wi-Fi: joining \"" + wifiName + "\" when it's on…");
                    row(button(wifiName.isEmpty() ? "Connect over Wi-Fi" : "Wi-Fi network…", v -> askWifi()));
                }
                break;
            case "connecting":
                heading("Connecting to the FM-1…");
                break;
            case "wifi":
                heading("Waiting for the FM-1's screen over Wi-Fi…");
                body("This tablet is on the FM-1's Wi-Fi network. Its screen comes by itself, usually within a few seconds (a little longer just after the FM-1 is switched on).");
                body("If it doesn't come: move closer to the FM-1, or check that its firmware has the Big Screen over Wi-Fi turned on.");
                break;
            case "original":
                heading("This FM-1 has M-VAVE's original firmware");
                makeBig();
                body("To show its screen here it needs the FM-1 Big Screen firmware: M-VAVE's free Official Open firmware plus one small addition that sends the screen to this app. Two steps, and you can go back to the original whenever you like.");
                step1();
                break;
            case "bluetooth":
                heading("No screen over Bluetooth yet");
                body("This FM-1 sends its screen over USB only. The newer Big Screen firmware in this app sends it over Bluetooth too: plug the FM-1 in with its USB cable once, and this app offers to update it (about 2 minutes). Installing over Bluetooth isn't possible.");
                break;
            case "open":
                heading("This FM-1 runs M-VAVE's Open firmware");
                makeBig();
                body("Install the Big Screen version of it: the same firmware, plus sending its screen to this app. It takes about 2 minutes.");
                if (confirming) {
                    body("Ready? Keep the FM-1 plugged in and on until it's done, keep this app open, and close other apps that use the FM-1. If you made your own sounds or projects, saving them first on M-VAVE's page is always a good idea.");
                    row(button("Install now", v -> {
                        confirming = false;
                        startInstall();
                    }), button("Cancel", v -> {
                        confirming = false;
                        shown = "";
                    }));
                } else {
                    row(button("Install Big Screen…", v -> {
                        confirming = true;
                        shown = "";
                    }));
                }
                break;
            case "updater":
                heading("The FM-1 is waiting in its updater");
                body("An update stopped partway, so the FM-1 is waiting for the rest of its firmware. Nothing is broken. Keep it plugged in and on, close other apps that use it, and finish installing Big Screen here (about 2 minutes). M-VAVE's page can also finish it.");
                row(button("Finish installing Big Screen", v -> startInstall()));
                break;
            case "other":
                heading("This FM-1 runs another firmware");
                makeBig();
                body("It says it is \"" + detail + "\". It's fine to keep using it, and nothing needs changing. This firmware doesn't send its screen, so it can't show here.");
                body("Only if you want to see the screen here: Big Screen replaces this firmware, and it installs over M-VAVE's Official Open firmware, so that comes first.");
                step1();
                break;
            case "unknown":
                Fm1Port ul = link;
                if (ul != null && Ble.isBluetooth(ul.info) && !bleLinked) {
                    heading("Can't reach the FM-1 over Bluetooth");
                    body("This tablet keeps trying \"" + detail + "\", but the FM-1 doesn't answer the radio, so there's no connection yet.");
                    body("On the FM-1, hold HOME and press GLO: BLUETOOTH should be ON and BLE ROLE DEVICE, and it should say WAITING FOR DEVICE. If it says it's connected, another phone, tablet or computer has it: disconnect it there. Turning the FM-1 off and on also helps.");
                    row(button("Stop trying", v -> setBleOff(true)));
                    break;
                }
                if (ul != null && Ble.isBluetooth(ul.info)) {
                    heading("No answer over Bluetooth yet");
                    body("Connected to \"" + detail + "\" over Bluetooth, but the FM-1 isn't answering: no screen and no firmware name. Your firmware doesn't need changing for this.");
                    body("Try: turn the FM-1's Bluetooth off and on (its BLUETOOTH page), close other apps or devices that use it, or plug it in with its USB cable.");
                    row(button("Disconnect Bluetooth", v -> setBleOff(true)));
                    break;
                }
                heading("No screen from the FM-1 yet");
                makeBig();
                body("Connected to \"" + detail + "\", but it isn't sending its screen and didn't say which firmware it runs. If you're using a community firmware, it's fine to keep it, and nothing needs changing: it just can't show here.");
                body("Only if you want to see the screen here, or if this FM-1 has M-VAVE's original firmware:");
                step1();
                break;
            case "installing":
                heading("Installing Big Screen…");
                stepText = text(ins.progress.step, 22, TEXT);
                panel.addView(stepText);
                progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
                progressBar.setMax(100);
                progressBar.setProgress(ins.progress.percent);
                panel.addView(progressBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36)));
                body("Keep the FM-1 plugged in and on, and keep this app open. The FM-1 restarts by itself at the end (about 2 minutes in all).");
                break;
            case "failed":
                heading("The install stopped");
                body(Character.toUpperCase(detail.charAt(0)) + detail.substring(1) + ".");
                body("Leave the FM-1 plugged in and on, close other apps that use it, and tap Try again: it carries on where it stopped. If the FM-1 is plugged in through a hub, plug it straight in. M-VAVE's page (or M-Upgrade on a computer) can also always install firmware on it.");
                row(button("Try again", v -> startInstall()), button("Close", v -> installer = null));
                break;
            case "installed":
                heading("Big Screen is installed");
                body("The FM-1 is coming back; its screen will appear here.");
                row(button("OK", v -> installer = null));
                break;
        }
        TextView back = text("Going back is easy: on M-VAVE's page, Device update › Start update puts back M-VAVE's own Official Open firmware, and Recovery & force update › Restore original V15 the firmware it came with.", 18, DIM);
        back.setPadding(0, dp(24), 0, 0);
        panel.addView(back);
    }

    private String installState(Installer ins) {
        if (ins.progress.error != null) return "failed:" + ins.progress.error;
        if (ins.progress.done) {
            if (screenSince(opened) && link != null) {
                installer = null;
                return need();
            }
            return "installed";
        }
        return "installing";
    }

    private synchronized boolean screenSince(long t) { return lastScreen != 0 && lastScreen >= t; }

    /** Why there's no picture, if there isn't one. */
    private String need() {
        Fm1Port l = link;
        // No FM-1 with the spyglass on: no panel in the way, the spyglass goes on with whatever MIDI there is.
        // No FM-1: nobody waits. The built-in AIK Piano plays (and the keyboard on the screen, with no MIDI keyboard);
        // a synth plugged in later is found at once. (With no MIDI service there's no piano: the old page still says what to do.)
        if (l == null && (glass != null || inputs != null)) return null;
        if (l == null) return "plug:" + (bleOff ? "off" : "") + (bleOther != null ? "busy" : ""); // the panel redraws when Bluetooth changes
        // The FM-1 only sends what changes, so a still screen is quiet: once it has come, keep it.
        if (screenSince(opened)) return null;
        // Over Wi-Fi: only a firmware with the mirror over Wi-Fi makes this network, so no firmware advice (installs
        // need USB anyway); a quiet moment is the FM-1 starting up, or the radio, and the screen comes by itself.
        if (l.wifi != null) return "wifi";
        if (System.currentTimeMillis() - opened < QUIET) return "connecting";
        String id;
        synchronized (this) {
            id = identity;
        }
        if (id == null) return l.name.toLowerCase().contains("usb composite") ? "original" : "unknown:" + l.name;
        if (Ble.isBluetooth(l.info) && !Codec.isUpdater(id)) return "bluetooth"; // installs need USB
        if (Codec.isOriginal(id)) return "original";
        if (Codec.isOpenFirmware(id)) return "open";
        if (Codec.isUpdater(id)) return "updater";
        return "other:" + id;
    }

    // ---- Bluetooth and the firmware update

    /** The title says when it's over Bluetooth and which firmware says it's running; Update shows when the FM-1 runs another Big Screen build. */
    private void showLink() {
        Fm1Port l = link;
        boolean onBle = l != null && Ble.isBluetooth(l.info);
        String b = build;
        String id, fw;
        synchronized (this) {
            id = identity;
            fw = firmware;
        }
        // Short: the buttons leave the title little room on a tablet.
        String t = onBle ? "Bluetooth" : "FM-1 Big Screen";
        if (l != null && fw != null) t = (onBle ? "BT · " : l.wifi != null ? "Wi-Fi · " : "") + Codec.firmwareName(fw, id);
        if (!t.contentEquals(title.getText())) title.setText(t);
        // Only over M-VAVE's Open firmware: another firmware with the mirror (ChoralRoot + Big Screen) stays.
        boolean offer = l != null && !onBle && installer == null && b != null && !bundled.isEmpty() && !b.equals(bundled)
                && id != null && Codec.isOpenFirmware(id) && screenSince(opened);
        updateButton.setVisibility(offer ? View.VISIBLE : View.GONE);
        // Bluetooth: in use here, used by another app, or switched off here.
        String bt = onBle ? (bleLinked ? "BT: on" : "BT: trying") : bleOther != null ? "BT: busy"
                : bleOff && !prefs.getString("bleAddress", "").isEmpty() ? "BT: off" : null;
        if (bt != null && !bt.contentEquals(btButton.getText())) btButton.setText(bt);
        btButton.setVisibility(bt != null ? View.VISIBLE : View.GONE);
        // Wi-Fi (Android 10 and later): on it, joining it, or a way in while no FM-1 is plugged in.
        boolean onWifi = l != null && l.wifi != null;
        String wf = android.os.Build.VERSION.SDK_INT < 29 || (l != null && !onWifi) ? null
                : onWifi && Fm1Wifi.vpnBlocks && !screenSince(opened) ? "Wi-Fi: VPN" : onWifi ? "Wi-Fi: on"
                : prefs.getString("wifiName", "").isEmpty() ? "Wi-Fi…"
                : Fm1Wifi.joinState.equals("not found") ? "Wi-Fi: not found" : "Wi-Fi: joining";
        if (wf != null && !wf.contentEquals(wifiButton.getText())) wifiButton.setText(wf);
        if (onWifi != wifiLamp) { // the lamp beside the screen (ScreenView)
            wifiLamp = onWifi;
            screen.setContentDescription(onWifi ? "The FM-1 is connected over Wi-Fi" : null);
            screen.invalidate();
        }
        wifiButton.setVisibility(wf != null ? View.VISIBLE : View.GONE);
        if (bleLinked != shownLinked) { // the panel says whether the radio link is up
            shownLinked = bleLinked;
            shown = "";
        }
    }

    private boolean shownLinked;
    /** The FM-1 comes over Wi-Fi: a big green lamp beside its screen. */
    private boolean wifiLamp;

    /** The FM-1's own Wi-Fi network: its name and password (shown on its screen), saved; Android joins it. */
    private void askWifi() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(10), dp(20), 0);
        android.widget.EditText name = new android.widget.EditText(this), pw = new android.widget.EditText(this);
        name.setHint("Network name, e.g. FM1-0B65");
        name.setSingleLine(true);
        name.setText(prefs.getString("wifiName", ""));
        pw.setHint("Password");
        pw.setSingleLine(true);
        pw.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        pw.setText(prefs.getString("wifiPassword", ""));
        TextView t = new TextView(this);
        t.setText(Fm1Wifi.vpnBlocks
                ? "A VPN on this tablet (Tailscale, say) keeps this app off the FM-1's network. In the VPN app, leave FM-1 Big Screen out (split tunnelling, or excluded apps), or turn the VPN off while you play.\n\nThe FM-1's network name and password, as it shows them on its screen:"
                : "As the FM-1 shows them on its screen. Android asks once whether this app may connect to it.");
        if (android.os.Build.VERSION.SDK_INT >= 26) { // (not offered to a password manager: it's the FM-1's)
            name.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
            pw.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        }
        box.addView(t);
        box.addView(name);
        box.addView(pw);
        AlertDialog.Builder b = dialog().setTitle("FM-1 over Wi-Fi").setView(box)
                .setPositiveButton("Connect", (d, w) -> {
                    String n = name.getText().toString().trim(), p = pw.getText().toString().trim();
                    prefs.edit().putString("wifiName", n).putString("wifiPassword", p).apply();
                    Fm1Wifi.join(this, n, p);
                    shown = "";
                })
                .setNegativeButton("Close", null);
        if (!prefs.getString("wifiName", "").isEmpty())
            b.setNeutralButton("Forget", (d, w) -> {
                prefs.edit().remove("wifiName").remove("wifiPassword").apply();
                Fm1Wifi.leave(this);
                shown = "";
            });
        b.show();
    }

    /** The Bluetooth connection: what's using the FM-1, and a way to let go of it. */
    private void manageBle() {
        Fm1Port l = link;
        boolean onBle = l != null && Ble.isBluetooth(l.info);
        String other = bleOther;
        AlertDialog.Builder b = dialog().setTitle("FM-1 over Bluetooth");
        if (onBle && !bleLinked) {
            b.setMessage("This tablet is trying to reach \"" + l.name + "\" over Bluetooth, but the FM-1 doesn't answer the radio, so there's no connection yet."
                    + "\n\nOn the FM-1, hold HOME and press GLO: BLUETOOTH should be ON and BLE ROLE DEVICE, and it should say WAITING FOR DEVICE. If it says it's connected, another phone, tablet or computer has it.")
                    .setPositiveButton("Stop trying", (d, w) -> setBleOff(true))
                    .setNeutralButton("Forget this FM-1", (d, w) -> forgetBle())
                    .setNegativeButton("Close", null);
        } else if (onBle) {
            String state = screenSince(opened) ? "Its screen is showing here."
                    : "It isn't answering yet (no screen and no firmware name).";
            b.setMessage("This tablet is connected to \"" + l.name + "\" over Bluetooth. " + state
                    + "\n\nThe FM-1 takes one Bluetooth connection at a time. Disconnect to free it for another device, such as a phone or a Mac.")
                    .setPositiveButton("Disconnect", (d, w) -> setBleOff(true))
                    .setNeutralButton("Forget this FM-1", (d, w) -> forgetBle())
                    .setNegativeButton("Close", null);
        } else if (other != null) {
            b.setMessage("Another app on this tablet has \"" + other + "\" open over Bluetooth, so this app can't use it. Close that app, or disconnect the FM-1 in Bluetooth settings.")
                    .setPositiveButton("Bluetooth settings", (d, w) -> {
                        try {
                            startActivity(new Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS));
                        } catch (RuntimeException ignored) {
                        }
                    })
                    .setNegativeButton("Close", null);
        } else {
            b.setMessage("Bluetooth is off in this app: you disconnected it, so it won't reconnect by itself. The FM-1 is free for other devices.")
                    .setPositiveButton("Connect again", (d, w) -> setBleOff(false))
                    .setNeutralButton("Forget this FM-1", (d, w) -> forgetBle())
                    .setNegativeButton("Close", null);
        }
        readable(b.create());
    }

    private void setBleOff(boolean off) {
        bleOff = off;
        prefs.edit().putBoolean("bleOff", off).apply();
        if (!off) bleTriedAt = 0; // connect now
        shown = "";
        Toast.makeText(this, off ? "Disconnected from the FM-1 over Bluetooth." : "Connecting over Bluetooth…", Toast.LENGTH_SHORT).show();
    }

    /** Disconnects and forgets the FM-1's address: Find the FM-1 over Bluetooth starts again. */
    private void forgetBle() {
        prefs.edit().remove("bleAddress").putBoolean("bleOff", true).apply();
        bleOff = true; // the link thread lets go
        main.postDelayed(() -> {
            bleOff = false;
            prefs.edit().putBoolean("bleOff", false).apply();
            shown = "";
        }, 1500);
        shown = "";
        Toast.makeText(this, "Forgot the FM-1 over Bluetooth.", Toast.LENGTH_SHORT).show();
    }

    private void confirmUpdate() {
        AlertDialog dialog = dialog()
                .setTitle("Update the FM-1's Big Screen firmware?")
                .setMessage("This app has a newer Big Screen firmware: it also sends the screen over Bluetooth. About 2 minutes; keep the FM-1 plugged in and on, and this app open. Your sounds and projects stay.")
                .setPositiveButton("Install now", (d, w) -> startInstall())
                .setNegativeButton("Not now", null)
                .create();
        readable(dialog);
    }

    /** Shows a dialog with its buttons big and yellow: the theme's blue-purple on dark is hard to read. */
    private void readable(AlertDialog dialog) {
        dialog.setOnShowListener(d -> {
            for (int which : new int[] {AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL}) {
                Button b = dialog.getButton(which);
                if (b == null) continue;
                b.setTextColor(0xffffd60a);
                b.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 22);
                b.setAllCaps(false);
            }
        });
        dialog.show();
    }

    private void findBle() {
        if (!Ble.allowed(this)) {
            requestPermissions(Ble.permissions(), 7);
            return;
        }
        if (Ble.adapter(this) == null) {
            Toast.makeText(this, "Turn on Bluetooth on this tablet first.", Toast.LENGTH_LONG).show();
            return;
        }
        bleScanning = true;
        shown = "";
        Ble.scan(this, 12000, d -> {
            bleScanning = false;
            shown = "";
            if (d == null) {
                Toast.makeText(this, "No FM-1 found over Bluetooth. Is its Bluetooth MIDI on, and is it close by?", Toast.LENGTH_LONG).show();
                return;
            }
            prefs.edit().putString("bleAddress", d.getAddress()).putBoolean("bleOff", false).apply();
            bleOff = false;
            dropBle();
            bleTriedAt = 0; // connect now
            Toast.makeText(this, "Found the FM-1. Connecting…", Toast.LENGTH_SHORT).show();
        });
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (code == 7 && Ble.allowed(this)) findBle();
    }

    private void step1() {
        body("Step 1 · On M-VAVE's FM1 Workbench page (in Chrome or Edge; a computer is easiest), put M-VAVE's free Official Open firmware on it: Device update › Recovery & force update › tick \"Force flash\" › Connect device › tick \"I have backed up…\" › Force flash. It replaces the FM-1's sounds with M-VAVE's: if you made your own, save them first on the page's Projects & sounds tab.");
        row(button("Open M-VAVE's page", v -> startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(WORKBENCH)))));
        body("Step 2 · Plug the FM-1 back into this phone or tablet: this app will offer to install Big Screen.");
    }

    private void startInstall() {
        byte[] pkg, id;
        try {
            pkg = asset("FM1_BIG_SCREEN_V14.fwsc");
            id = asset("FM1_BIG_SCREEN_V14.build-identity.json");
        } catch (IOException e) {
            return;
        }
        if (mm == null) {
            android.widget.Toast.makeText(this, "Installing firmware needs a tablet, phone or computer with USB MIDI.", android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        if (!extras.isEmpty()) {
            android.widget.Toast.makeText(this, "To install firmware, leave just that one FM-1 plugged in: with several, it could go to the wrong one.", android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        Installer ins = new Installer(mm, pkg, new String(id));
        installer = ins; // the link thread lets go of the FM-1: the installer has it to itself
        shown = "";
        Thread t = new Thread(ins, "FM-1 install");
        t.setDaemon(true);
        t.start();
    }

    private byte[] asset(String name) throws IOException {
        try (InputStream in = getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[65536];
            for (int n; (n = in.read(b)) > 0;) out.write(b, 0, n);
            return out.toByteArray();
        }
    }

    private void setMirror(boolean on) {
        mirrorOn = on;
        prefs.edit().putBoolean("mirror", on).apply();
        showMirrors();
        screen.invalidate();
    }

    private String mellotronSound = "";

    /** The button: steps through the sounds this device has (built in or downloaded), then off. With none yet (the
     *  lite version), it opens the list of sounds to download. A long press always opens the list. */
    private void nextMellotron() {
        java.util.List<String> have = Sounds.installed(this);
        if (have.isEmpty()) {
            openSounds();
            return;
        }
        int i = have.indexOf(mellotronSound);
        setMellotron(i + 1 < have.size() ? have.get(i + 1) : "");
    }

    /** The Sound button's words: what you hear. */
    private String soundLabel() {
        if (mellotronSound.isEmpty()) return "Sound: FM-1";              // (short: the bar has one row; the instrument
        if (Rich.ID.equals(mellotronSound)) return "Sound: Rich";        //  is in the Sound menu)
        return "Sound: " + ("piano".equals(mellotronSound) ? "AIK Grand Piano" : mellotronSound);
    }

    /** The Sound menu: what you hear, in one tap (touch or the TV remote). FM-1 only, Rich sounds, a Mellotron; Hear
     *  the FM-1 too; Sweeten; Rich's instrument; Get sounds. */
    private void soundMenu() {
        java.util.List<String> labels = new java.util.ArrayList<>();
        java.util.List<Runnable> acts = new java.util.ArrayList<>();
        labels.add((mellotronSound.isEmpty() ? "✓ " : "    ") + "FM-1 only");
        acts.add(() -> setMellotron(""));
        for (String id : Sounds.installed(this)) {
            boolean on = id.equals(mellotronSound);
            labels.add((on ? "✓ " : "    ") + (Rich.ID.equals(id) ? "Rich sounds" : Mellotron.nameOf(id)));
            acts.add(() -> setMellotron(id));
        }
        if (!mellotronSound.isEmpty()) {
            labels.add("Hear the FM-1 too: " + (fm1WithMellotron ? "on" : "off"));
            acts.add(() -> {
                fm1WithMellotron = !fm1WithMellotron;
                prefs.edit().putBoolean("fm1WithMellotron", fm1WithMellotron).apply();
                applyFm1Light();
                soundMenu();
            });
            labels.add("Sweeten: " + (Sweeten.on ? "on" : "off"));
            acts.add(() -> {
                Sweeten.on = !Sweeten.on;
                prefs.edit().putBoolean("sweeten", Sweeten.on).apply();
                showLight(sweetLight, Sweeten.on);
                soundMenu();
            });
        }
        if (Rich.ID.equals(mellotronSound)) {
            labels.add("Rich's instrument: " + (Rich.pick == null ? "Auto · " : "") + Gm.name(Rich.program()) + " ›");
            acts.add(this::richInstrument);
        }
        // the AIK Piano's flavor (the built-in AIK Piano and the AIK Grand Piano sound): press to change
        labels.add("AIK Piano flavor: " + Synth.TUNINGS[Synth.tuning] + " ›");
        acts.add(() -> {
            Synth.tuning = (Synth.tuning + 1) % Synth.TUNINGS.length;
            prefs.edit().putInt("flavor", Synth.tuning).apply();
            showPair();
            soundMenu();
        });
        labels.add("Get sounds…");
        acts.add(this::openSounds);
        dialog().setTitle("Sound").setItems(labels.toArray(new String[0]), (d, w) -> acts.get(w).run())
                .setNegativeButton("Close", null).show();
    }

    /** Rich's instrument: Auto (follows the sound the FM-1 names) or one of the 128. */
    private void richInstrument() {
        String[] items = new String[129];
        items[0] = "Auto · " + Gm.name(Rich.programFor(Rich.fm1Sound)) + " (follows the FM-1)";
        for (int i = 0; i < 128; i++) items[i + 1] = Gm.name(i);
        int at = Rich.pick == null ? 0 : Rich.pick + 1;
        dialog().setTitle("Rich's instrument").setSingleChoiceItems(items, at, (d, w) -> {
            Rich.pick = w == 0 ? null : w - 1;
            prefs.edit().putInt("richPick", w == 0 ? -1 : w - 1).apply();
            mellotronButton.setText(soundLabel());
            d.dismiss();
        }).setNegativeButton("Close", null).show();
    }

    /** The Mellotron playing `sound` ("" for off; remembered): the FM-1's own keys play it, out of this device. */
    private void setMellotron(String sound) {
        if (!Sounds.installed(this).contains(sound)) sound = "";
        if (mellotron != null && !sound.equals(mellotronSound)) {
            played.fm1.tap = null;
            mellotron.stop();
            mellotron = null;
        }
        if (!sound.isEmpty() && mellotron == null) {
            Mellotron m = new Mellotron(sound);
            m.start(this);
            mellotron = m;
            played.fm1.tap = m::midi;
        }
        mellotronSound = sound;
        prefs.edit().putString("mellotronSound", sound).remove("mellotron").apply();
        applyFm1Light();
        mellotronButton.setText(soundLabel());
    }

    // ---- the FM-1's own sound while the Mellotron plays

    /** Wanted: the FM-1's own sound down (the link thread sends it, and sends it back up when this goes false or the
     *  app lets go of the FM-1). */
    static volatile boolean fm1Down;
    /** Send "back up" once even if this app didn't turn it down (another app, a computer's, may have): "No", or the
     *  Mellotron off, means the FM-1's own sound is wanted. */
    private volatile boolean fm1UpOnce;

    /** The FM-1's own sound down (0) or back up (127): CC 11, EXPRESSION, on all 16 channels. SLOOP (2.7.1+) takes it
     *  as a gain over every track's LEVEL that isn't saved with the song, so nothing in a project changes and a
     *  restart is full again; firmware that doesn't know it ignores it. */
    static byte[] fm1Volume(boolean up) {
        byte[] m = new byte[16 * 3];
        for (int ch = 0; ch < 16; ch++) {
            m[ch * 3] = (byte) (0xB0 | ch);
            m[ch * 3 + 1] = 11;
            m[ch * 3 + 2] = (byte) (up ? 127 : 0);
        }
        return m;
    }

    /** The FM-1 light while the Mellotron is on: lit = you hear the FM-1 too (both sounds), dark = only the
     *  Mellotron. Remembered, like the Mellotron's own light (its sound). */
    private boolean fm1WithMellotron;
    private TextView fm1Light, melLight, sweetLight;
    private LinearLayout lights;

    /** The FM-1's own sound as its light says: down only while the Mellotron is on and the FM-1 light is dark (back up
     *  is sent even if another app turned it down), and the lights shown. */
    private void applyFm1Light() {
        boolean down = !mellotronSound.isEmpty() && !fm1WithMellotron, was = fm1Down;
        fm1Down = down;
        if (!down && !was) fm1UpOnce = true;
        if (fm1Light != null) {
            showLight(fm1Light, !down);
            showLight(melLight, !mellotronSound.isEmpty());
            if (sweetLight != null) showLight(sweetLight, Sweeten.on);
            // only with a Mellotron to hear: always in Max; in Basic once a sound has been downloaded
            lights.setVisibility(Sounds.installed(this).isEmpty() ? View.GONE : View.VISIBLE);
        }
    }

    /** A light with its name: green when lit (you hear it), dark when not. */
    private TextView light(String name, View.OnClickListener l) {
        TextView t = text(name, 16, TEXT);
        t.setSingleLine(true);
        t.setCompoundDrawablePadding(dp(6));
        t.setPadding(dp(6), dp(2), dp(6), dp(2));
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setClickable(true);
        t.setFocusable(true);
        t.setOnClickListener(l);
        return t;
    }

    private void showLight(TextView t, boolean lit) {
        android.graphics.drawable.GradientDrawable dot = new android.graphics.drawable.GradientDrawable();
        dot.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        dot.setColor(lit ? 0xff28e650 : 0xff373737);
        dot.setStroke(dp(lit ? 2 : 1), lit ? 0x6628ff5a : 0xff5a5a5a);
        dot.setSize(dp(14), dp(14));
        t.setCompoundDrawablesRelativeWithIntrinsicBounds(dot, null, null, null);
        t.setTextColor(lit ? Color.WHITE : 0xff8a8a8a);
    }

    /** "Mellotron sounds": what's on the list online, each with Download (or Remove, if downloaded). Built-in sounds
     *  can't be removed. Offline: the sounds this device has, and why the list can't be shown. */
    private void openSounds() {
        android.app.ProgressDialog wait = android.app.ProgressDialog.show(this, "Mellotron sounds", "Getting the list of sounds…", true, true);
        new Thread(() -> {
            java.util.List<Sounds.Pack> packs = null;
            String err = null;
            try {
                packs = Sounds.list();
            } catch (java.io.IOException e) {
                err = e.getMessage();
            }
            final java.util.List<Sounds.Pack> list = packs;
            final String why = err;
            main.post(() -> {
                wait.dismiss();
                if (isFinishing()) return;
                showSounds(list, why);
            });
        }, "Sounds list").start();
    }

    private void showSounds(java.util.List<Sounds.Pack> packs, String why) {
        java.util.List<String> labels = new java.util.ArrayList<>();
        java.util.List<Runnable> acts = new java.util.ArrayList<>();
        java.util.List<String> have = Sounds.installed(this);
        if (packs != null) {
            for (Sounds.Pack p : packs) {
                boolean built = Sounds.bundled(this, p.id), got = Sounds.downloaded(this, p.id);
                String mb = String.format(java.util.Locale.US, "%.1f MB", p.bytes / 1048576.0);
                if (built) {
                    labels.add(p.name + "  (built in)");
                    acts.add(null);
                } else if (got) {
                    labels.add(p.name + "  (downloaded: tap to remove)");
                    acts.add(() -> removeSound(p));
                } else {
                    labels.add(p.name + "  (download, " + mb + ")");
                    acts.add(() -> downloadSound(p));
                }
            }
        } else {
            for (String id : have) {
                labels.add(id + (Sounds.bundled(this, id) ? "  (built in)" : "  (downloaded)"));
                acts.add(null);
            }
        }
        if (Rich.supported()) {                                          // Rich sounds: GeneralUser GS, 32 MB (Rich.java)
            labels.add(0, Rich.downloaded(this) ? "Rich sounds, 128 instruments  (downloaded: tap to remove)"
                    : "Rich sounds, 128 instruments  (download, 32 MB)");
            acts.add(0, Rich.downloaded(this) ? this::removeRich : this::downloadRich);
        }
        AlertDialog.Builder b = dialog().setTitle("Sounds")
                .setNegativeButton("Close", null);
        if (packs == null)
            b.setMessage("The list of sounds can't be reached now (" + why + "). Check the internet connection and try again."
                    + (have.isEmpty() ? "" : "\n\nOn this device: " + String.join(", ", have) + "."));
        if (!labels.isEmpty())
            b.setItems(labels.toArray(new String[0]), (d, which) -> {
                Runnable r = acts.get(which);
                if (r != null) r.run();
            });
        b.show();
    }

    private void downloadSound(Sounds.Pack p) {
        android.app.ProgressDialog wait = android.app.ProgressDialog.show(this, "Mellotron sounds",
                "Downloading " + p.name + "…", true, false);
        new Thread(() -> {
            String err = null;
            try {
                Sounds.download(this, p);
            } catch (java.io.IOException e) {
                err = e.getMessage();
            }
            final String why = err;
            main.post(() -> {
                wait.dismiss();
                if (why != null) {
                    dialog().setTitle("Mellotron sounds")
                            .setMessage(p.name + " couldn't be downloaded (" + why + "). Try again later.")
                            .setPositiveButton("OK", null).show();
                    return;
                }
                setMellotron(p.id);                              // play it straight away
                android.widget.Toast.makeText(this, p.name + " is ready: pick it in the Sound menu", android.widget.Toast.LENGTH_LONG).show();
            });
        }, "Sound download").start();
    }

    private void downloadRich() {
        android.app.ProgressDialog wait = new android.app.ProgressDialog(this);
        wait.setTitle("Rich sounds");
        wait.setMessage("Downloading GeneralUser GS (32 MB)…");
        wait.setProgressStyle(android.app.ProgressDialog.STYLE_HORIZONTAL);
        wait.setMax(100);
        wait.setCancelable(false);
        wait.show();
        new Thread(() -> {
            String err = null;
            try {
                Rich.download(this, pc -> main.post(() -> wait.setProgress(Math.max(0, pc))));
            } catch (java.io.IOException e) {
                err = e.getMessage();
            }
            final String why = err;
            main.post(() -> {
                wait.dismiss();
                if (why != null) {
                    dialog().setTitle("Rich sounds")
                            .setMessage("It couldn't be downloaded (" + why + "). Try again later.")
                            .setPositiveButton("OK", null).show();
                    return;
                }
                setMellotron(Rich.ID);                            // play it straight away
                android.widget.Toast.makeText(this, "Rich sounds are ready: pick them in the Sound menu", android.widget.Toast.LENGTH_LONG).show();
            });
        }, "Rich download").start();
    }

    private void removeRich() {
        dialog().setTitle("Remove Rich sounds?")
                .setMessage("It can be downloaded again from this list any time.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Remove", (d, w) -> {
                    if (Rich.ID.equals(mellotronSound)) setMellotron("");
                    Rich.remove(this);
                    setMellotron(mellotronSound);
                }).show();
    }

    private void removeSound(Sounds.Pack p) {
        dialog().setTitle("Remove " + p.name + "?")
                .setMessage("It can be downloaded again from this list any time.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Remove", (d, w) -> {
                    if (p.id.equals(mellotronSound)) setMellotron("");
                    Sounds.remove(this, p.id);
                    setMellotron(mellotronSound);                // (the label: "get sounds" when none are left)
                }).show();
    }

    private boolean drawnStale;

    /** After a flash: a different firmware than last time turns the app's sound off (it would play over the new
     *  firmware's own sound, and may not suit it). Decided once per link, 5 s after its screen first came, once it has
     *  said what it is; remembered ("lastFirmware"). The same firmware again changes nothing. */
    private volatile boolean firmwareChecked;

    private void checkNewFirmware() {
        long t = screenSince;
        if (firmwareChecked || link == null || t == 0 || System.currentTimeMillis() - t < 5000) return;
        String id, fw;
        synchronized (this) {
            id = identity;
            fw = firmware;
        }
        if (id == null && fw == null) return;
        firmwareChecked = true;
        String now = (id == null ? "" : id) + "|" + (fw == null ? "" : fw);
        String last = prefs.getString("lastFirmware", "");
        if (now.equals(last)) return;
        prefs.edit().putString("lastFirmware", now).apply();
        if (!last.isEmpty() && !mellotronSound.isEmpty()) {
            setMellotron("");
            Toast.makeText(this, "New firmware: the app's sound is off, so you hear the FM-1 itself. Turn it on again in the Sound menu.",
                    Toast.LENGTH_LONG).show();
        }
    }

    /** The FM-1's firmware has the older Big Screen: its screen came 5 s ago or more, and no Key Lights (Charles
     *  Vestal's mirror sends its lights its own way: never stale). */
    /** Firmwares whose authors built Big Screen in themselves: never "the older Big Screen". SHRUB (Steve Duda, Xfer). */
    private static final String[] OWN_BIG_SCREEN = {"FM-1_901"};

    private boolean stale() {
        long t = screenSince;
        boolean known; // only a firmware that said what it is (our older builds do; SHRUB, whose author added the screen, doesn't)
        synchronized (this) {
            known = identity != null || firmware != null;
            for (String o : OWN_BIG_SCREEN) if (identity != null && identity.startsWith(o)) known = false;
        }
        return known && link != null && !baseOn && t != 0 && System.currentTimeMillis() - t > 5000 && !panelView.hasLights();
    }

    /** The strip and the knobs, as their buttons say. */
    private void showPanel() {
        knobsButton.setText("Knobs");
        lightsButton.setText("Lights");
        knobsButton.setAlpha(knobsOn ? 1f : 0.45f);        // on: bright yellow; off: dimmed
        lightsButton.setAlpha(lightsOn ? 1f : 0.45f);
        boolean stale = stale();
        panelView.showLights = lightsOn;
        panelView.setVisibility(lightsOn && !stale ? View.VISIBLE : View.GONE);
        knobsView.setVisibility(knobsOn && !stale ? View.VISIBLE : View.GONE);
        staleBox.setVisibility(stale && (knobsOn || lightsOn) ? View.VISIBLE : View.GONE);
        staleButton.setVisibility(stale && !knobsOn && !lightsOn ? View.VISIBLE : View.GONE);
        drawnStale = stale;
        knobsView.invalidate();
        ViewGroup.LayoutParams lp = panelView.getLayoutParams();
        lp.height = panelView.wanted();
        panelView.setLayoutParams(lp);
        panelView.invalidate();
    }


    // ---- the Contour Shuttle (Shuttle.java): turn the FM-1's knobs with a dial; everything shown big and said out loud ----

    private void startShuttle() {
        if (um == null || shuttle != null) return;
        shuttle = new Shuttle(this, um, new Shuttle.Listener() {
            @Override
            public void dial(int n) {
                shTurn(n);
            }

            @Override
            public void ring(int pos) {
                shRing = pos;
                main.removeCallbacks(shRingTick);
                if (pos != 0) main.post(shRingTick);
            }

            @Override
            public void button(int n, boolean down) {
                shButton(n, down);
            }

            @Override
            public void connected(boolean on) {
                if (voiceButton != null) voiceButton.setVisibility(on ? View.VISIBLE : View.GONE);
                if (on) shSay("Shuttle: " + SH_NAMES[shKnob], "Shuttle connected. " + spoken(SH_NAMES[shKnob]) + ".");
            }
        });
    }

    /** The ring held out: turns the knob again and again, faster the further out (as shuttle.rs's ring_speed). */
    private final Runnable shRingTick = new Runnable() {
        @Override
        public void run() {
            if (shRing == 0) return;
            int a = Math.min(7, Math.abs(shRing));
            int[] every = {0, 320, 220, 150, 110, 80, 60, 45}, clicks = {0, 1, 1, 1, 1, 2, 3, 4};
            shTurn(clicks[a] * Integer.signum(shRing));
            main.postDelayed(this, every[a]);
        }
    };

    private void shTurn(int clicks) {
        if (clicks == 0) return;
        if (shKnob == 7) {
            shMaster = Math.max(0, Math.min(1023, shMaster + clicks * 16));
            sendPanel(Panel.master(shMaster));
        } else {
            sendPanel(Panel.turn(shKnob, clicks));
        }
        long now = android.os.SystemClock.uptimeMillis();
        shTurned = shTurnedKnob == shKnob && now - shTurnedAt < 1500 ? shTurned + clicks : clicks;
        shTurnedKnob = shKnob;
        shTurnedAt = now;
        String all = locked && !extras.isEmpty() ? "  \u00B7  ALL" : "";
        shShow(shKnob == 7 ? "MASTER " + Math.round(shMaster / 10.23) + "%" + all
                : SH_NAMES[shKnob] + "  " + (shTurned > 0 ? "+" : "") + shTurned + all);
    }

    private void shButton(int n, boolean down) {
        if (n == 3) {                                         // SEL, pressed for as long as the button is held
            sendPanel(Panel.press(3, down));
            if (down) shShow("SEL");
            return;
        }
        if (down) {
            shDown[n] = android.os.SystemClock.uptimeMillis();
            shHeld[n] = false;
            main.postDelayed(() -> {
                if (shDown[n] > 0 && !shHeld[n] && android.os.SystemClock.uptimeMillis() - shDown[n] >= 590) {
                    shHeld[n] = true;
                    shHold(n);
                }
            }, 600);
        } else {
            boolean tap = shDown[n] > 0 && !shHeld[n] && android.os.SystemClock.uptimeMillis() - shDown[n] < 600;
            shDown[n] = 0;
            if (tap) shTap(n);
        }
    }

    private void shTap(int n) {
        switch (n) {
            case 1:
            case 2: {
                shKnob = (shKnob + (n == 1 ? 7 : 1)) % 8;
                String name = SH_NAMES[shKnob] + (shKnob == 7 ? " " + Math.round(shMaster / 10.23) + "%" : "");
                shSay(name, spoken(name));
                break;
            }
            case 4: {
                if (extras.isEmpty()) {
                    shSay("Only one FM-1", "Only one F M 1");
                    break;
                }
                java.util.List<Extra> order = new java.util.ArrayList<>(extras);
                order.sort((a, b) -> Integer.compare(a.info.getId(), b.info.getId()));
                Fm1Port l = link;
                int mine = l != null && l.info != null ? l.info.getId() : -1;
                Extra next = order.get(0);
                for (Extra e : order) if (e.info.getId() > mine) {
                    next = e;
                    break;
                }
                pick(next);
                main.postDelayed(() -> {
                    String[] st = shStatus();
                    shSay(st[0], st[1]);
                }, 900);                                      // once the link has moved over
                break;
            }
            case 5: {
                if (extras.isEmpty()) {
                    shSay("Only one FM-1", "Only one F M 1: the lock is for several");
                    break;
                }
                locked = !locked;
                prefs.edit().putBoolean("locked", locked).apply();
                showUnits();
                if (locked) shSay("LOCKED: knobs move every FM-1", "Locked. Knobs move every F M 1.");
                else shSay("Unlocked: only the picked FM-1", "Unlocked. Only this F M 1.");
                break;
            }
        }
    }

    private void shHold(int n) {
        if (n == 1) {
            String[] st = shStatus();
            shSay(st[0], st[1]);
        } else if (n == 2) {
            toggleVoice();
        } else if (n == 4) {
            if (extras.isEmpty()) {
                shSay("Only one FM-1", "Only one F M 1");
                return;
            }
            sideBySide = !sideBySide;
            prefs.edit().putBoolean("sideBySide", sideBySide).apply();
            for (Extra x : extras) x.changed = true;
            showUnits();
            String t = sideBySide ? "Side by side" : "One at a time";
            shSay(t, t);
        }
    }

    /** Where I am: shown, and said ("F M 1, 2 of 5. Knob 1. Locked."). */
    private String[] shStatus() {
        int total = extras.size() + 1, at = 1;
        Fm1Port l = link;
        int mine = l != null && l.info != null ? l.info.getId() : -1;
        for (Extra e : extras) if (e.info.getId() < mine) at++;
        String f, id;
        synchronized (this) {
            f = firmware;
            id = identity;
        }
        String name = unitName(at, f, id), of = total > 1 ? " of " + total : "", knob = SH_NAMES[shKnob];
        String lock = total > 1 ? (locked ? ". Locked" : ". Unlocked") : "";
        return new String[] {name + of + "  \u00B7  " + knob, spoken(name + of + ". " + knob + lock + ".")};
    }

    /** How a name sounds: "KNOB 1" -> "Knob 1", "FM-1" -> "F M 1". */
    private static String spoken(String t) {
        StringBuilder out = new StringBuilder();
        for (String w : t.replace("FM-1", "F M 1").replace(" \u00B7 ", ", ").split(" ")) {
            int letters = 0;
            boolean upper = true;
            for (char c : w.toCharArray()) {
                if (Character.isLetter(c)) letters++;
                if (Character.isLowerCase(c)) upper = false;
            }
            if (upper && letters > 2 && !w.equals("SLOOP")) w = w.charAt(0) + w.substring(1).toLowerCase();
            out.append(w).append(' ');
        }
        return out.toString().trim();
    }

    /** The Voice button (and holding Shuttle button 2): the spoken words on or off. Kept as a setting. */
    private void toggleVoice() {
        shSpeak = !shSpeak;
        prefs.edit().putBoolean("voice", shSpeak).apply();
        if (voiceButton != null) voiceButton.setAlpha(shSpeak ? 1f : 0.45f);
        shShow(shSpeak ? "Voice on" : "Voice off");
        if (tts != null) tts.stop();
        if (shSpeak) speak("Voice on");
    }

    private void shSay(String show, String say) {
        shShow(show);
        if (shSpeak) speak(say);
    }

    private void speak(String text) {
        if (tts == null) {
            tts = new android.speech.tts.TextToSpeech(this, st -> {
                if (st == android.speech.tts.TextToSpeech.SUCCESS) tts.speak(text, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "sh");
            });
            return;
        }
        tts.speak(text, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "sh");
    }

    private final Runnable shHide = () -> {
        if (shLabel != null) shLabel.setVisibility(View.GONE);
    };

    /** Big, yellow, at the top, for a moment. */
    private void shShow(String text) {
        if (shLabel == null) {
            shLabel = new TextView(this);
            shLabel.setTextColor(0xffffd60a);
            shLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 34);
            shLabel.setTypeface(Typeface.DEFAULT_BOLD);
            shLabel.setPadding(dp(22), dp(10), dp(22), dp(10));
            android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
            bg.setColor(0xe6000000);
            bg.setCornerRadius(dp(16));
            bg.setStroke(dp(3), 0xffffd60a);
            shLabel.setBackground(bg);
            shLabel.setSingleLine(true);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            lp.topMargin = dp(36);
            ((FrameLayout) findViewById(android.R.id.content)).addView(shLabel, lp);
        }
        shLabel.setText(text);
        shLabel.setVisibility(View.VISIBLE);
        shLabel.bringToFront();
        main.removeCallbacks(shHide);
        main.postDelayed(shHide, 1800);
    }

    /** A Big Knobs / remote press message to the FM-1: as it is to a Big Screen build, as Charles Vestal's remote to fm1-base. */
    private void sendPanel(byte[] m) {
        if (m.length == 8 && m[4] == 7 && m[5] >= 14 && m[6] == 1) {   // a key down: its bird, for the spyglass (Birds)
            Birds.key(m[5] - 14);
            if (glass != null) glass.invalidate();
        }
        Fm1Port l = link;
        if (l == null) return;
        try {
            if (baseOn) {
                Fm1Base.panel.take(m);
                byte[] c = Fm1Base.panel.console();            // keys: also through the console (fm1-base#105)
                if (c != null) l.send(c);
                byte[] f = Fm1Base.panel.next();
                if (f != null) l.send(f);
            } else {
                l.send(m);
            }
        } catch (IOException e) {
            lost = true;
        }
        if (locked)
            for (Extra x : extras) x.sendPanel(m); // locked: every FM-1's knob turns too
    }

    private void toggleSmooth() {
        smoothOn = !smoothOn;
        prefs.edit().putBoolean("smooth", smoothOn).apply();
        synchronized (this) {
            changed = true; // repaint it the other way
        }
        setMirror(true); // it's the mirror that's smooth: show it
    }

    /** The buttons say what they do, and the hidden mirror keeps a way back. */
    private void showMirrors() {
        mirrorButton.setText("Mirror");                    // on: bright yellow; off: dimmed (short: the bar fits)
        smoothButton.setText("Smooth");
        mirrorButton.setAlpha(mirrorOn ? 1f : 0.45f);
        smoothButton.setAlpha(smoothOn ? 1f : 0.45f);
        showMirror.setVisibility(mirrorOn ? View.GONE : View.VISIBLE);
    }

    private void nextLook() {
        Codec.Look[] all = Codec.Look.values();
        look = all[(look.ordinal() + 1) % all.length];
        lookButton.setText(look.label);
        prefs.edit().putString("look", look.name()).apply();
        synchronized (this) {
            changed = true;
        }
        screen.invalidate();
    }

    /** Full screen: only the FM-1's screen, no bar, no system bars. Tap the screen to come back. */
    private void setFull(boolean on) {
        full = on;
        barAsleep = false;
        bar.setVisibility(on ? View.GONE : View.VISIBLE);
        bar2.setVisibility(on || bar2.getChildCount() == 0 ? View.GONE : View.VISIBLE);
        if (on) main.removeCallbacks(sleepBar);
        else wakeBar();
        if (android.os.Build.VERSION.SDK_INT < 30) {
            // (Android 10 and older, e.g. a Fire TV Stick on Fire OS 6: the older flags)
            getWindow().getDecorView().setSystemUiVisibility(on
                    ? View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    : View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
            return;
        }
        WindowInsetsController c = getWindow().getInsetsController();
        if (c != null) {
            if (on) {
                c.hide(WindowInsets.Type.systemBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            } else {
                c.show(WindowInsets.Type.systemBars());
            }
        }
    }

    // ---- views (sizes in dp, so a big system font size can't overflow them)

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private TextView text(String s, float size, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, size);
        t.setTextColor(color);
        t.setLineSpacing(0, 1.15f);
        return t;
    }

    private void heading(String s) {
        TextView t = text(s, 30, TEXT);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(12), 0, dp(12));
        panel.addView(t);
    }

    /** A heading with, beside it, the big way to a Big Screen firmware (aikellogg.com, Make a Big Screen). */
    private void headingWithBigScreen(String s) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = text(s, 30, TEXT);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(12), dp(24), dp(12));
        row.addView(t);
        Button b = button("Get a Big Screen firmware at aikellogg.com \u203A", v -> startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(MAKE_BIG_SCREEN))));
        b.setTextSize(22);
        b.setMinHeight(dp(60));
        b.setPadding(dp(20), dp(8), dp(20), dp(8));
        row.addView(b);
        panel.addView(row);
    }

    /** Any firmware without Big Screen: the big way to one (aikellogg.com, Make a Big Screen). */
    private void makeBig() {
        TextView t = text("You need to install a Big Screen firmware of your choice.", 28, 0xffffd21f);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(8), 0, dp(8));
        panel.addView(t);
        Button b = button("Choose one at aikellogg.com  \u203A", v -> startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(MAKE_BIG_SCREEN))));
        b.setTextSize(26);
        b.setMinHeight(dp(64));
        b.setPadding(dp(24), dp(10), dp(24), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(14);
        panel.addView(b, lp);
    }

    private void body(String s) {
        TextView t = text(s, 22, TEXT);
        t.setPadding(0, dp(6), 0, dp(6));
        panel.addView(t);
    }

    /** A dialog whose buttons look like the app's own: black bold text on yellow, big (the system's thin blue text
     *  is hard to read). Every dialog in the app is made with this. */
    private AlertDialog.Builder dialog() {
        return new AlertDialog.Builder(this) {
            @Override
            public AlertDialog create() {
                AlertDialog d = super.create();
                d.setOnShowListener(x -> {
                    for (int which : new int[] {AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEUTRAL, AlertDialog.BUTTON_NEGATIVE}) {
                        Button b = d.getButton(which);
                        if (b == null || b.getVisibility() != View.VISIBLE || b.getText().length() == 0) continue;
                        b.setAllCaps(false);
                        b.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 20);
                        b.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                        b.setTextColor(Color.BLACK);
                        b.setTypeface(Typeface.DEFAULT_BOLD);
                        b.setBackground(buttonLook());
                        b.setPadding(dp(16), dp(8), dp(16), dp(8));
                        if (b.getLayoutParams() instanceof android.view.ViewGroup.MarginLayoutParams) {
                            android.view.ViewGroup.MarginLayoutParams lp = (android.view.ViewGroup.MarginLayoutParams) b.getLayoutParams();
                            lp.setMargins(dp(6), dp(6), dp(6), dp(6));
                            b.setLayoutParams(lp);
                        }
                    }
                });
                return d;
            }
        };
    }

    /** The bar's buttons at their usual size (20 dp text) when they fit; else a little smaller, all alike, so the last
     *  one (Full screen) is never cut off on a narrower screen or with a longer label ("Mellotron: strings"). */
    private float barScale = 1f;

    /** The labels a button can show (its widest sets its width, so a label changing never moves the bar). */
    private final java.util.Map<Button, String[]> labelsOf = new java.util.HashMap<>();

    private String[] labels(Button b) {
        if (b == mellotronButton) {
            java.util.List<String> l = new java.util.ArrayList<>();
            for (String x : Sounds.installed(this)) l.add(Rich.ID.equals(x) ? "Sound: Rich" : "Sound: " + x);
            l.add("Sound: FM-1");
            return l.toArray(new String[0]);
        }
        if (b == lookButton) {
            Codec.Look[] all = Codec.Look.values();
            String[] l = new String[all.length];
            for (int i = 0; i < all.length; i++) l[i] = all[i].label;
            return l;
        }
        String[] l = labelsOf.get(b);
        return l != null ? l : new String[] {b.getText().toString()};
    }

    /** One row at a readable size (scale 0.75 or more), else the last buttons on a second row. */
    private static final float READABLE = 0.75f;

    private float needOf(Button b, android.graphics.Paint paint) {
        float w = 0;
        for (String l : labels(b)) w = Math.max(w, paint.measureText(l));
        return w * 1.08f + dp(4) + dp(18) * 2 + dp(6) * 2;
    }

    private void fitBar() {
        int avail = bar.getWidth() - bar.getPaddingLeft() - bar.getPaddingRight() - (lights != null && lights.getVisibility() == View.VISIBLE ? lights.getWidth() : 0);
        if (avail <= 0) return;
        {
            android.graphics.Paint paint = new android.graphics.Paint(mellotronButton.getPaint());
            paint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 20, getResources().getDisplayMetrics()));
            float fixed = 0;                                    // what stays on the first row
            for (int i = 0; i < bar.getChildCount(); i++) {
                View c = bar.getChildAt(i);
                if (c instanceof Button && c.getVisibility() == View.VISIBLE && !movable.contains(c)) fixed += needOf((Button) c, paint);
            }
            int keep = 0;                                       // how many movable buttons still fit beside them
            float need = fixed;
            for (Button b : movable) {
                if (b.getVisibility() != View.VISIBLE) { keep++; continue; }
                if (false && (need + needOf(b, paint)) * READABLE > avail) break;   // (one row always: a second row took the screen's room)
                need += needOf(b, paint);
                keep++;
            }
            boolean changed = false;
            for (int i = 0; i < movable.size(); i++) {
                Button b = movable.get(i);
                LinearLayout want = i < keep ? bar : bar2;
                if (b.getParent() != want) {
                    ((ViewGroup) b.getParent()).removeView(b);
                    want.addView(b);                            // (in order: the first row's end, the second row's end)
                    changed = true;
                }
            }
            if (changed) {
                bar2.setVisibility(bar2.getChildCount() > 0 && bar.getVisibility() == View.VISIBLE && !full ? View.VISIBLE : View.GONE);
                for (int i = 0; i < bar2.getChildCount(); i++) {   // the second row's buttons at full size
                    Button b = (Button) bar2.getChildAt(i);
                    LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) b.getLayoutParams();
                    lp.width = Math.round(needOf(b, paint) - dp(6) * 2);
                    lp.setMargins(dp(6), dp(4), dp(6), dp(4));
                    b.setLayoutParams(lp);
                    b.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 20);
                }
            }
        }
        android.graphics.Paint paint = new android.graphics.Paint(mellotronButton.getPaint());
        paint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 20, getResources().getDisplayMetrics()));
        java.util.List<Button> bs = new java.util.ArrayList<>();
        java.util.List<Float> widest = new java.util.ArrayList<>();
        float need = 0;
        for (int i = 0; i < bar.getChildCount(); i++) {
            View c = bar.getChildAt(i);
            if (!(c instanceof Button) || c.getVisibility() != View.VISIBLE) continue;
            Button b = (Button) c;
            float w = 0;
            for (String l : labels(b)) w = Math.max(w, paint.measureText(l));
            w = w * 1.08f + dp(4);                              // slack: exactly the text's width cut its last letters ("Mirr…")
            bs.add(b);
            widest.add(w);
            need += w + dp(18) * 2 + dp(6) * 2;
        }
        float sc = need <= avail ? 1f : Math.max(0.3f, avail / need * 0.97f);   // smaller until everything fits: nothing cut off
        // the title only when it fits whole in what's left (squeezed, it was "F…")
        float left = avail - need * Math.min(1f, sc), titleW = title.getPaint().measureText(title.getText().toString()) + dp(8);
        int tv = left >= titleW ? View.VISIBLE : View.GONE;
        if (title.getVisibility() != tv) title.setVisibility(tv);
        boolean same = Math.abs(sc - barScale) < 0.01f;
        barScale = sc;
        for (int i = 0; i < bs.size(); i++) {
            Button b = bs.get(i);
            int width = Math.round((widest.get(i) + dp(18) * 2) * sc);
            if (same && b.getWidth() == width) continue;
            b.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 20 * sc);
            b.setPadding(Math.round(dp(18) * sc), dp(10), Math.round(dp(18) * sc), dp(10));
            b.setSingleLine(true);
            b.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) b.getLayoutParams();
            lp.width = width;
            int m = Math.round(dp(6) * sc);
            lp.setMargins(m, dp(6), m, dp(6));
            b.setLayoutParams(lp);
        }
    }

    /** Every button's look: rounded yellow, black bold text; pressed a deeper yellow; with the remote's focus on it (a
     *  TV) white with a thick blue edge, so you can see where you are. */
    private android.graphics.drawable.StateListDrawable buttonLook() {
        return buttonLook(0xffffd60a, 0xffb89600);
    }

    /** A button's look with its own colour (fill, edge): the Wi-Fi light is green while the FM-1 comes over Wi-Fi. */
    private android.graphics.drawable.StateListDrawable buttonLook(int fill, int edge) {
        float r = dp(14);
        android.graphics.drawable.GradientDrawable on = new android.graphics.drawable.GradientDrawable();
        on.setColor(Color.WHITE);
        on.setStroke(dp(4), 0xff2f7cf6);
        on.setCornerRadius(r);
        android.graphics.drawable.GradientDrawable down = new android.graphics.drawable.GradientDrawable();
        down.setColor(0xffe0b800);
        down.setCornerRadius(r);
        android.graphics.drawable.GradientDrawable off = new android.graphics.drawable.GradientDrawable();
        off.setColor(fill);
        off.setStroke(dp(1), edge);
        off.setCornerRadius(r);
        android.graphics.drawable.StateListDrawable bg = new android.graphics.drawable.StateListDrawable();
        bg.addState(new int[] {android.R.attr.state_focused}, on);
        bg.addState(new int[] {android.R.attr.state_pressed}, down);
        bg.addState(new int[] {}, off);
        return bg;
    }

    private Button button(String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 20);
        b.setTextColor(Color.BLACK);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(buttonLook());
        b.setStateListAnimator(null);              // (no grey shadow under it)
        b.setPadding(dp(18), dp(10), dp(18), dp(10));
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(6), dp(6), dp(6), dp(6));
        b.setLayoutParams(lp);
        return b;
    }

    private void row(View... views) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        for (View v : views) r.addView(v);
        panel.addView(r);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    /** The FM-1's 240x240 screen, the biggest square that fits; nearest scaling keeps its letters crisp blocks,
     *  and Smooth draws a bigger, smoothed copy instead. */
    private final class ScreenView extends View {
        private final Bitmap bitmap = Bitmap.createBitmap(Codec.SIZE, Codec.SIZE, Bitmap.Config.ARGB_8888);
        private final int[] argb = new int[Codec.SIZE * Codec.SIZE];
        private final Paint paint = new Paint(), hint = new Paint();
        private final Rect src = new Rect(0, 0, Codec.SIZE, Codec.SIZE), dst = new Rect();
        private final int smoothSize = Codec.SIZE * Codec.SMOOTH_SCALE;
        private final Bitmap smooth = Bitmap.createBitmap(smoothSize, smoothSize, Bitmap.Config.ARGB_8888);
        private final Rect smoothSrc = new Rect(0, 0, smoothSize, smoothSize);
        /** Smooth runs on a thread of its own (a whole screen takes about half a second on a small tablet): the newest
         *  picture waiting for it, the last one it smoothed, its work and the finished copy the screen takes from. */
        private final Object smoothLock = new Object();
        private int[] smoothWant;
        private final int[] smoothFrom = new int[Codec.SIZE * Codec.SIZE];
        private boolean smoothedOnce;
        private final int[] smoothWork = new int[smoothSize * smoothSize], smoothDone = new int[smoothSize * smoothSize];
        /** The smooth picture has been drawn once (until then the plain one shows). */
        private boolean smoothReady;
        private Thread smoother;

        ScreenView(Context c) {
            super(c);
            paint.setFilterBitmap(false);
            paint.setAntiAlias(false);
        }

        private void smoothLater(int[] picture) {
            synchronized (smoothLock) {
                smoothWant = picture;
                smoothLock.notify();
            }
            if (smoother == null) {
                smoother = new Thread(this::smoothing, "Smooth");
                smoother.setDaemon(true);
                smoother.setPriority(Thread.NORM_PRIORITY - 1);
                smoother.start();
            }
        }

        /** Only around what changed since the last one: a key bar lighting up costs next to nothing. */
        private void smoothing() {
            final int n = Codec.SIZE;
            while (true) {
                int[] a;
                synchronized (smoothLock) {
                    while (smoothWant == null) {
                        try {
                            smoothLock.wait();
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                    a = smoothWant;
                    smoothWant = null;
                }
                int x0 = n, y0 = n, x1 = 0, y1 = 0;
                if (!smoothedOnce) {
                    x0 = y0 = 0;
                    x1 = y1 = n;
                } else {
                    for (int y = 0; y < n; y++)
                        for (int x = 0; x < n; x++)
                            if (a[y * n + x] != smoothFrom[y * n + x]) {
                                x0 = Math.min(x0, x);
                                x1 = Math.max(x1, x + 1);
                                y0 = Math.min(y0, y);
                                y1 = Math.max(y1, y + 1);
                            }
                    if (x1 <= x0) continue; // nothing changed
                }
                smoothedOnce = true;
                System.arraycopy(a, 0, smoothFrom, 0, a.length);
                final int[] r = Codec.smoothInto(a, n, smoothWork, x0, y0, x1, y1);
                synchronized (smoothDone) {
                    for (int y = r[1]; y < r[3]; y++)
                        System.arraycopy(smoothWork, y * smoothSize + r[0], smoothDone, y * smoothSize + r[0], r[2] - r[0]);
                }
                post(() -> {
                    synchronized (smoothDone) {
                        smooth.setPixels(smoothDone, r[1] * smoothSize + r[0], smoothSize, r[0], r[1], r[2] - r[0], r[3] - r[1]);
                    }
                    smoothReady = true;
                    invalidate();
                });
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            synchronized (MainActivity.this) {
                if (changed) {
                    changed = false;
                    look.paintAll(pixels, argb, Codec.SIZE);
                    bitmap.setPixels(argb, 0, Codec.SIZE, 0, 0, Codec.SIZE, Codec.SIZE);
                    if (smoothOn) smoothLater(argb.clone());
                }
            }
            canvas.drawColor(BG);
            if (!mirrorOn) return;
            if (link == null) { // (the spyglass is on, so there's no panel saying what to do)
                hint.setColor(0xff9a9a9a);
                hint.setTextSize(dp(20));
                hint.setTextAlign(Paint.Align.CENTER);
                hint.setAntiAlias(true);
                boolean piano = inputs != null;
                if (glass != null && glass.getVisibility() == View.VISIBLE) return;   // (the spyglass's label says it)
                float y = virtualKeys != null && virtualKeys.getVisibility() == View.VISIBLE ? getHeight() * 0.3f : getHeight() / 2f;
                hint.setTextSize(dp(26));
                hint.setColor(0xffffd60a);
                canvas.drawText(piano ? "Playing the built-in AIK Piano" : "No FM-1 yet: plug it in", getWidth() / 2f, y, hint);
                hint.setTextSize(dp(18));
                hint.setColor(0xffb0b0b0);
                canvas.drawText(piano ? "Plug in an FM-1 or any USB synth: it's found at once" : "It's found at once", getWidth() / 2f, y + dp(40), hint);
                if (fm1Busy) {
                    hint.setColor(0xffff8a65);
                    canvas.drawText("An FM-1 is plugged in, but another app has it open: close that app", getWidth() / 2f, y + dp(80), hint);
                }
                return;
            }
            if (sideBySideNow()) {
                drawSideBySide(canvas);
                return;
            }
            int side = Math.min(getWidth(), getHeight());
            // A whole number of screen pixels per FM-1 pixel (3x, 4x, ...): with 3.2x some came out 3 wide and some 4,
            // and dotted pictures (Erik37's piano) looked streaky. Smooth on keeps the same size, so nothing jumps.
            // Big first: Smooth on (the default) fills all the room; Smooth off keeps whole FM-1 pixels (crisp dots) only
            // when that costs under 15% of the size: never the cliff from 2x down to 1x when the room is a bit short.
            int whole = side / Codec.SIZE * Codec.SIZE;
            if (!(smoothOn && smoothReady) && whole >= Codec.SIZE && whole >= side * 0.85f) side = whole;
            int x = (getWidth() - side) / 2, y = (getHeight() - side) / 2;
            dst.set(x, y, x + side, y + side);
            boolean sm = smoothOn && smoothReady;
            paint.setFilterBitmap(sm);
            canvas.drawBitmap(sm ? smooth : bitmap, sm ? smoothSrc : src, dst, paint);
            if (wifiLamp) drawWifiLamp(canvas);
        }

        /** The Wi-Fi lamp: a big round green light at the screen's top left, in the black beside it (or over the
         *  screen's corner when there's no room). */
        private void drawWifiLamp(Canvas canvas) {
            float r = dp(5), cx = dst.left - dp(18), cy = dst.top + dp(12);
            if (cx - r * 1.6f < 0) cx = dst.left + dp(30);
            lamp.setStyle(Paint.Style.FILL);
            lamp.setColor(0x3328ff5a);
            canvas.drawCircle(cx, cy, r * 1.6f, lamp);           // the glow
            lamp.setColor(0x6628ff5a);
            canvas.drawCircle(cx, cy, r * 1.3f, lamp);
            lamp.setColor(0xff28e650);
            canvas.drawCircle(cx, cy, r, lamp);
            lamp.setColor(0xffd2ffdc);
            canvas.drawCircle(cx - r * 0.35f, cy - r * 0.35f, r * 0.28f, lamp);   // the shine
            lamp.setColor(0xff78ff8c);
            lamp.setTextSize(dp(10));
            lamp.setTextAlign(Paint.Align.CENTER);
            lamp.setFakeBoldText(true);
            canvas.drawText("Wi-Fi", cx, cy + r * 1.6f + dp(10), lamp);
        }

        private final Paint lamp = new Paint(Paint.ANTI_ALIAS_FLAG);

        /** Every FM-1's screen at once, in as many columns as make them biggest; the one picked framed in yellow. */
        private void drawSideBySide(Canvas canvas) {
            java.util.List<Extra> order = new java.util.ArrayList<>(extras);
            order.sort((a, b) -> Integer.compare(a.info.getId(), b.info.getId()));
            Fm1Port l = link;
            int mine = l != null && l.info != null ? l.info.getId() : -1;
            java.util.List<Extra> all = new java.util.ArrayList<>();   // (null: the one picked)
            boolean placed = false;
            for (Extra e : order) {
                if (!placed && e.info.getId() > mine) {
                    all.add(null);
                    placed = true;
                }
                all.add(e);
            }
            if (!placed) all.add(null);
            int n = all.size();
            float w = getWidth(), h = getHeight(), label = dp(30);
            int cols = 1;
            float best = 0;
            for (int c = 1; c <= n; c++) {
                int rows = (n + c - 1) / c;
                float side = Math.min(w / c, (h - label * rows) / rows);
                if (side > best) {
                    best = side;
                    cols = c;
                }
            }
            int rows = (n + cols - 1) / cols;
            float cw = w / cols, ch = h / rows;
            cells.clear();
            cellOwners.clear();
            hint.setTextSize(dp(18));
            hint.setTextAlign(Paint.Align.CENTER);
            hint.setAntiAlias(true);
            paint.setFilterBitmap(true);
            Paint frame = new Paint();
            frame.setStyle(Paint.Style.STROKE);
            frame.setStrokeWidth(dp(4));
            frame.setColor(0xffffd21f);
            String f, id;
            synchronized (MainActivity.this) {
                f = firmware;
                id = identity;
            }
            for (int k = 0; k < n; k++) {
                Extra e = all.get(k);
                float x0 = (k % cols) * cw, y0 = (k / cols) * ch;
                float side = Math.min(cw - dp(12), ch - label - dp(12));
                float sx = x0 + (cw - side) / 2, sy = y0 + label + (ch - label - side) / 2;
                android.graphics.RectF r = new android.graphics.RectF(sx, sy, sx + side, sy + side);
                hint.setColor(e == null ? 0xffffd21f : 0xffc8c8c8);
                canvas.drawText(e == null ? unitName(k + 1, f, id) : unitName(k + 1, e.firmware, e.identity), sx + side / 2, sy - dp(8), hint);
                if (e == null) {
                    canvas.drawBitmap(bitmap, src, r, paint);
                    canvas.drawRect(r.left - dp(4), r.top - dp(4), r.right + dp(4), r.bottom + dp(4), frame);
                } else {
                    e.paint(look);
                    canvas.drawBitmap(e.bitmap, src, r, paint);
                }
                cells.add(new android.graphics.RectF(x0, y0, x0 + cw, y0 + ch));
                cellOwners.add(e);
            }
        }
    }
}
