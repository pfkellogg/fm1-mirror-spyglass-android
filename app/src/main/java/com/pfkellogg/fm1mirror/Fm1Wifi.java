package com.pfkellogg.fm1mirror;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;

import java.io.Closeable;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.SocketTimeoutException;

/**
 * The FM-1 over Wi-Fi: an fm1-base firmware with the mirror over Wi-Fi (device/mirror_wifi.c), the FM-1 its own
 * network (192.168.4.1). The same messages as over USB, in UDP datagrams to port 5959; each datagram from the FM-1
 * starts with a 16-bit number (little-endian, one more each), then its slice of the F0..F7 stream (a message may span
 * two). A gap in the numbers: what was being put together is dropped and the whole screen asked for again (at most
 * twice a second); a number already had (the radio sent it again): ignored.
 *
 * The phone or tablet joins the FM-1's network itself (Android's Wi-Fi settings); the socket is bound to that network,
 * so the rest of the device may keep using another for the internet.
 */
final class Fm1Wifi implements Closeable {
    static final String FM1_IP = "192.168.4.1";
    static final int PORT = 5959;
    private static final String NET_PREFIX = "192.168.4.";

    private final Context context;
    private final Network network;
    private final DatagramSocket socket;
    private final InetAddress fm1;
    private final Codec.Sysex sysex;
    private final Thread reader;
    private volatile boolean open = true;
    private int next = -1;
    private long refreshedAt;
    /** Datagrams lost and had twice (for the status line). */
    volatile int lost, dups;

    private Fm1Wifi(Context context, Network network, DatagramSocket socket, Codec.Sysex.Sink sink) throws IOException {
        this.context = context.getApplicationContext();
        this.network = network;
        this.socket = socket;
        this.fm1 = InetAddress.getByName(FM1_IP);
        this.sysex = new Codec.Sysex(sink);
        reader = new Thread(this::read, "FM-1 Wi-Fi");
        reader.setDaemon(true);
        reader.start();
    }

    /** The FM-1's network this app asked Android for (join), while it's up; null otherwise. */
    private static volatile Network joined;
    private static ConnectivityManager.NetworkCallback joining;
    /** What join last heard: "", "joining", "joined", "not found" (for the status line). */
    static volatile String joinState = "";

    /**
     * Asks Android for the FM-1's network by name and password (Android 10 and later): the first time Android asks
     * the user (a small "connect to FM1-…?" box), after that it joins by itself whenever the FM-1 is on. The rest of
     * the device keeps its own Wi-Fi for the internet where the device can be on two at once. Stays asked for until
     * leave(): when the FM-1 restarts, Android joins again.
     */
    static synchronized void join(Context c, String ssid, String password) {
        leave(c);
        if (android.os.Build.VERSION.SDK_INT < 29 || ssid.isEmpty()) return;
        ConnectivityManager cm = (ConnectivityManager) c.getApplicationContext().getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return;
        android.net.wifi.WifiNetworkSpecifier.Builder spec = new android.net.wifi.WifiNetworkSpecifier.Builder().setSsid(ssid);
        if (!password.isEmpty()) spec.setWpa2Passphrase(password);
        android.net.NetworkRequest request = new android.net.NetworkRequest.Builder()
                .addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(spec.build())
                .build();
        final Context app = c.getApplicationContext();
        joining = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network n) { joined = n; joinState = "joined"; }
            @Override public void onLost(Network n) {
                if (n.equals(joined)) joined = null;
                joinState = "joining";
                again(app, ssid, password, this, 3000); // Android doesn't join it again by itself: ask again
            }
            @Override public void onUnavailable() {
                joined = null;
                joinState = "not found";
                again(app, ssid, password, this, 10000); // (the FM-1 off, or restarting: keep looking)
            }
        };
        joinState = "joining";
        cm.requestNetwork(request, joining);
    }

    private static final android.os.Handler later = new android.os.Handler(android.os.Looper.getMainLooper());

    /** Asks again after `ms`, unless leave() or another join came first. */
    private static void again(Context c, String ssid, String password, ConnectivityManager.NetworkCallback was, long ms) {
        later.postDelayed(() -> {
            synchronized (Fm1Wifi.class) {
                if (joining == was) join(c, ssid, password);
            }
        }, ms);
    }

    /** Stops asking for the FM-1's network (Android leaves it). */
    static synchronized void leave(Context c) {
        if (joining == null) return;
        ConnectivityManager cm = (ConnectivityManager) c.getApplicationContext().getSystemService(Context.CONNECTIVITY_SERVICE);
        try {
            if (cm != null) cm.unregisterNetworkCallback(joining);
        } catch (RuntimeException ignored) {
        }
        joining = null;
        joined = null;
        joinState = "";
    }

    /**
     * A VPN on this device (Tailscale, say) that keeps apps off any other network refused us the FM-1's: then only a
     * device joined to the FM-1's network as its main Wi-Fi reaches it (through the VPN's own way out), or the VPN must
     * leave this app out (its split tunnelling / excluded apps).
     */
    static volatile boolean vpnBlocks;

    static boolean vpnOn(Context c) {
        ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return false;
        for (Network n : cm.getAllNetworks()) {
            android.net.NetworkCapabilities nc = cm.getNetworkCapabilities(n);
            if (nc != null && nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) return true;
        }
        return false;
    }

    /** The network whose address is on the FM-1's (192.168.4.x), or null. */
    static Network fm1Network(Context c) {
        Network j = joined;
        if (j != null) return j;
        ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return null;
        for (Network n : cm.getAllNetworks()) {
            LinkProperties lp = cm.getLinkProperties(n);
            if (lp == null) continue;
            for (LinkAddress a : lp.getLinkAddresses())
                if (a.getAddress() instanceof Inet4Address && a.getAddress().getHostAddress().startsWith(NET_PREFIX))
                    return n;
        }
        return null;
    }

    /** Null unless this device is on an FM-1's network. Never on the main thread. */
    static Fm1Wifi open(Context c, Codec.Sysex.Sink sink) {
        Network n = fm1Network(c);
        if (n == null) return null;
        DatagramSocket s = null;
        try {
            s = new DatagramSocket();
            try {
                n.bindSocket(s);
                vpnBlocks = false;
            } catch (IOException e) {
                vpnBlocks = vpnOn(c);
                // A VPN that lets no app past it (Tailscale, say) refuses this; its routes leave the FM-1's network
                // (192.168.4.x) to the Wi-Fi anyway, so a socket of the default network gets there too
                s.close();
                s = new DatagramSocket();
            }
            s.setSoTimeout(500);
            return new Fm1Wifi(c, n, s, sink);
        } catch (IOException e) {
            if (s != null) s.close();
            return null;
        }
    }

    private long checkedAt;
    private boolean there = true;

    /** Still on the FM-1's network (looked at every 2 s: the link loop asks each pass). */
    boolean present() {
        long now = System.currentTimeMillis();
        if (now - checkedAt >= 2000) {
            checkedAt = now;
            there = network.equals(fm1Network(context));
        }
        return open && there;
    }

    /** Sends go out from a thread of their own: a button pressed on the main thread may send (Android forbids the
     * network there), and a send never waits on the caller. */
    private final java.util.concurrent.ExecutorService sender = java.util.concurrent.Executors.newSingleThreadExecutor();

    void send(byte[] m) throws IOException {
        if (!open) throw new IOException("closed");
        sender.execute(() -> {
            try {
                socket.send(new DatagramPacket(m, m.length, fm1, PORT));
                if (isRelease(m) || isAsk(m)) {      // (a lost release leaves the note on, a lost remote release the
                                                     //  key held: sent twice; the FM-1 does a remote seq once)
                    Thread.sleep(3);
                    socket.send(new DatagramPacket(m, m.length, fm1, PORT));
                }
            } catch (IOException | InterruptedException ignored) {
                // (lost on the air the same way: the mirror's keep-alive and the remote's answers cover it)
            }
        });
    }

    /** A short SysEx: the mirror's requests and the remote's presses (fm1-base 0x50 / 0x54, a seq each: a copy is
     *  answered, not done again). Not the long ones (an update's blocks). */
    private static boolean isAsk(byte[] m) {
        return m.length <= 24 && (m[0] & 0xff) == 0xf0;
    }

    /** A note's release (note off, or note on at 0), or all notes / sound off. */
    private static boolean isRelease(byte[] m) {
        if (m.length < 2) return false;
        int s = m[0] & 0xf0;
        if (s == 0x80) return true;
        if (s == 0x90) return m.length >= 3 && m[2] == 0;
        return s == 0xb0 && (m[1] == 120 || m[1] == 123);
    }

    private void read() {
        byte[] buf = new byte[2048];
        DatagramPacket p = new DatagramPacket(buf, buf.length);
        while (open) {
            try {
                socket.receive(p);
            } catch (SocketTimeoutException e) {
                continue;
            } catch (IOException e) {
                break;
            }
            int len = p.getLength();
            if (len < 2) continue;
            int n = (buf[0] & 255) | (buf[1] & 255) << 8;
            if (next >= 0) {
                int ahead = (n - next) & 0xFFFF;
                if (ahead >= 0x8000) {               // one already had
                    dups++;
                    continue;
                }
                if (ahead != 0) {                    // a gap: the part in hand is spoiled
                    lost += ahead;
                    sysex.feed(new byte[] {(byte) 0x80}, 0, 1);
                    long now = System.currentTimeMillis();
                    if (now - refreshedAt > 500) {
                        refreshedAt = now;
                        try {
                            send(Fm1Base.request(2));
                        } catch (IOException ignored) {
                        }
                    }
                }
            }
            next = (n + 1) & 0xFFFF;
            sysex.feed(buf, 2, len - 2);
        }
    }

    @Override
    public void close() {
        open = false;
        sender.shutdown();
        socket.close();
    }
}
