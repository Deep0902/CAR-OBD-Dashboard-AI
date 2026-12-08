package com.carobd.kushaq;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ELM327 Bluetooth -> TCP bridge for Android: the Android twin of bt_bridge_win.py.
 *
 * Holds the Bluetooth (RFCOMM / SPP) link to the paired adapter and serves its raw byte stream on
 * 127.0.0.1:35000, where the dashboard connects. Like the Windows bridge it:
 *  - checks the adapter answers ATI before calling the link "up" (cheap clones are deaf for a moment),
 *  - sends an adapter-only ATRV every 3 s while no client is connected (the adapter drops an idle
 *    link after ~10 s; ATRV never goes onto the car's network, so the car can still sleep),
 *  - treats 6 s without any reply as a stuck adapter and reconnects,
 *  - writes logs/bridge_status.json in the same format, which the dashboard reads.
 */
public class BluetoothBridge implements Runnable {
    private static final String TAG = "ObdBridge";
    private static final UUID SPP = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    static final int TCP_PORT = 35000;
    private static final long STALL_MS = 6000;
    private static final long KEEPALIVE_MS = 3000;
    private static final Pattern VOLTS = Pattern.compile("(\\d+\\.\\d+)\\s*V");

    private final Context ctx;
    private final File statusFile;
    private final JSONObject st = new JSONObject();
    private final LinkedBlockingQueue<byte[]> tx = new LinkedBlockingQueue<>();
    private final Object btLock = new Object();
    private final Object clientLock = new Object();

    private volatile boolean running = true;
    private BluetoothSocket bt;
    private OutputStream btOut;
    private Socket client;
    private StringBuilder probeBuf;            // when not null, received bytes go here (link self-test)
    private volatile long lastTx, lastActivity;
    private volatile boolean pending;          // bytes sent, waiting for any reply
    private long backoffMs = 1000;
    private long bytesTx, bytesRx;
    private int generation, reconnects, stalls;
    private volatile String summary = "Starting";
    private volatile boolean retryNow;

    public BluetoothBridge(Context ctx, File logsDir) {
        this.ctx = ctx.getApplicationContext();
        this.statusFile = new File(logsDir, "bridge_status.json");
        put("state", "starting");
        put("device", null);
        put("address", null);
        put("rfcomm_channel", null);
        put("link_generation", 0);
        put("reconnects", 0);
        put("stalls", 0);
        put("client", null);
        put("bytes_tx", 0);
        put("bytes_rx", 0);
        put("last_error", null);
        put("since", null);
        put("pid", android.os.Process.myPid());
        put("tcp_port", TCP_PORT);
        put("platform", "android");
        writeStatus();
    }

    /** One line for the notification. */
    public String summary() { return summary; }

    public void stop() {
        running = false;
        closeLink();
        put("state", "stopped");
        writeStatus();
    }

    // ------------------------------------------------------------------ status

    private void put(String k, Object v) {
        try {
            synchronized (st) { st.put(k, v == null ? JSONObject.NULL : v); }
        } catch (Exception ignored) { }
    }

    private void writeStatus() {
        try {
            String json;
            synchronized (st) {
                st.put("updated", System.currentTimeMillis() / 1000.0);
                st.put("bytes_tx", bytesTx);
                st.put("bytes_rx", bytesRx);
                json = st.toString();
            }
            File tmp = new File(statusFile.getPath() + ".tmp");
            try (FileOutputStream f = new FileOutputStream(tmp)) {
                f.write(json.getBytes(StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(statusFile)) {        // rename over an existing file can fail on some phones
                statusFile.delete();
                tmp.renameTo(statusFile);
            }
        } catch (Exception e) {
            Log.w(TAG, "status write failed: " + e);
        }
    }

    private void down(String why) {
        put("state", "down");
        put("last_error", why);
        summary = why;
        writeStatus();
    }

    // ------------------------------------------------------------------ bluetooth

    private boolean hasConnectPermission() {
        return Build.VERSION.SDK_INT < 31
                || ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }

    private static final String[] ADAPTER_HINTS = {"OBD", "ELM", "V-LINK", "VLINK", "VGATE", "ICAR", "KONNWEI",
            "VEEPEAK", "CARISTA", "SCAN", "OBDLINK", "BAFX", "KIWI"};

    /**
     * Which paired device is the OBD adapter. No adapter name is hard-coded: the one that worked last
     * time (remembered by address) wins, else any paired device whose name looks like an OBD adapter.
     */
    @SuppressLint("MissingPermission")
    private BluetoothDevice findAdapter(BluetoothAdapter adapter) {
        Set<BluetoothDevice> paired = adapter.getBondedDevices();
        if (paired == null) return null;
        String last = ctx.getSharedPreferences("bridge", Context.MODE_PRIVATE).getString("last_address", null);
        BluetoothDevice guess = null;
        for (BluetoothDevice d : paired) {
            if (d.getAddress().equals(last)) return d;
            String u = d.getName() == null ? "" : d.getName().toUpperCase(Locale.ROOT);
            for (String h : ADAPTER_HINTS) {
                if (guess == null && u.contains(h)) guess = d;
            }
        }
        return guess;
    }

    /** Drop the Bluetooth link now and reconnect straight away (the dashboard's Refresh button). */
    public void reconnect() {
        backoffMs = 1000;
        retryNow = true;
        closeLink();
        put("last_error", null);
        summary = "Reconnecting to the OBD adapter…";
        writeStatus();
    }

    @SuppressLint("MissingPermission")
    private void openLink() throws Exception {
        if (!hasConnectPermission()) {
            throw new IllegalStateException("Bluetooth permission not granted: allow 'Nearby devices' for the app");
        }
        BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = bm == null ? null : bm.getAdapter();
        if (adapter == null) throw new IllegalStateException("This phone has no Bluetooth");
        if (!adapter.isEnabled()) throw new IllegalStateException("Bluetooth is off: turn it on");
        BluetoothDevice dev = findAdapter(adapter);
        if (dev == null) {
            throw new IllegalStateException("No paired OBD adapter found. Pair it in the phone's Bluetooth settings");
        }
        put("state", "connecting");
        put("device", "OBD adapter");
        put("address", null);
        summary = "Connecting to the OBD adapter…";
        writeStatus();
        Log.i(TAG, "connecting to the paired OBD adapter");

        BluetoothSocket s = null;
        int channel = -1;
        // 1) the standard way (service lookup by SPP UUID), 2) channel 1 directly: many ELM327 clones
        //    don't advertise the service properly, and channel 1 is where they listen.
        try {
            s = dev.createInsecureRfcommSocketToServiceRecord(SPP);
            s.connect();
        } catch (IOException first) {
            closeQuietly(s);
            Log.w(TAG, "SPP connect failed (" + first.getMessage() + "), trying RFCOMM channel 1");
            Method m = dev.getClass().getMethod("createInsecureRfcommSocket", int.class);
            s = (BluetoothSocket) m.invoke(dev, 1);
            try {
                s.connect();
                channel = 1;
            } catch (IOException second) {
                closeQuietly(s);
                throw new IOException("could not open a Bluetooth link to the OBD adapter (is it powered and in range?)", second);
            }
        }
        synchronized (btLock) {
            bt = s;
            btOut = s.getOutputStream();
        }
        final BluetoothSocket mine = s;
        Thread reader = new Thread(() -> btReader(mine), "bt-reader");
        reader.setDaemon(true);
        reader.start();

        // Self-test: the adapter must answer before the link is "up".
        Thread.sleep(500);
        String reply = "";
        boolean ok = false;
        for (int i = 0; i < 4 && !ok; i++) {
            reply = probe("ATI\r", 3000);
            ok = reply.toUpperCase(Locale.ROOT).contains("ELM");
            if (!ok) Thread.sleep(500);
        }
        if (!ok) {
            closeLink();
            throw new IOException("the OBD adapter connected but did not answer");
        }
        tx.clear();                                  // anything a client sent before the link was ready
        String ident = reply.replace("\r", " ").replace(">", "").replace("ATI", "").trim();
        backoffMs = 1000;
        generation++;
        put("state", "up");
        put("rfcomm_channel", channel == -1 ? JSONObject.NULL : channel);
        put("link_generation", generation);
        put("since", System.currentTimeMillis() / 1000.0);
        put("last_error", null);
        put("adapter", ident);
        summary = "Connected to the OBD adapter";
        ctx.getSharedPreferences("bridge", Context.MODE_PRIVATE).edit().putString("last_address", dev.getAddress()).apply();
        writeStatus();
        Log.i(TAG, "link up: " + ident + " generation " + generation);
    }

    private void btReader(BluetoothSocket s) {
        byte[] buf = new byte[1024];
        try {
            InputStream in = s.getInputStream();
            while (running) {
                int n = in.read(buf);
                if (n < 0) { onClosed(s, "adapter closed the link"); return; }
                if (n > 0) onRx(buf, n);
            }
        } catch (IOException e) {
            onClosed(s, "read error: " + e.getMessage());
        }
    }

    private void onRx(byte[] buf, int n) {
        lastActivity = System.currentTimeMillis();
        pending = false;
        bytesRx += n;
        synchronized (btLock) {
            if (probeBuf != null) {
                probeBuf.append(new String(buf, 0, n, StandardCharsets.ISO_8859_1));
                btLock.notifyAll();
                return;
            }
        }
        Socket c;
        synchronized (clientLock) { c = client; }
        if (c != null) {
            try {
                c.getOutputStream().write(buf, 0, n);
                c.getOutputStream().flush();
            } catch (IOException ignored) { }
        }
    }

    private void onClosed(BluetoothSocket s, String why) {
        synchronized (btLock) {
            if (bt != s) return;
            bt = null;
            btOut = null;
        }
        closeQuietly(s);
        Log.i(TAG, "link down: " + why);
        dropClient();
        down(why);
    }

    private String probe(String cmd, long timeoutMs) throws IOException, InterruptedException {
        synchronized (btLock) { probeBuf = new StringBuilder(); }
        writeRaw(cmd.getBytes(StandardCharsets.ISO_8859_1));
        long end = System.currentTimeMillis() + timeoutMs;
        String out;
        synchronized (btLock) {
            while (probeBuf.indexOf(">") < 0) {
                long left = end - System.currentTimeMillis();
                if (left <= 0) break;
                btLock.wait(Math.min(left, 50));
            }
            out = probeBuf.toString();
            probeBuf = null;
        }
        pending = false;
        return out;
    }

    private void writeRaw(byte[] data) throws IOException {
        OutputStream o;
        synchronized (btLock) { o = btOut; }
        if (o == null) throw new IOException("link is down");
        o.write(data);
        o.flush();
        lastActivity = System.currentTimeMillis();
        if (!pending) {
            pending = true;
            lastTx = lastActivity;
        }
        bytesTx += data.length;
    }

    private void closeLink() {
        dropClient();
        BluetoothSocket s;
        synchronized (btLock) {
            s = bt;
            bt = null;
            btOut = null;
        }
        closeQuietly(s);
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c == null) return;
        try { c.close(); } catch (IOException ignored) { }
    }

    // ------------------------------------------------------------------ tcp (dashboard side)

    private void dropClient() {
        Socket c;
        synchronized (clientLock) {
            c = client;
            client = null;
        }
        closeQuietly(c);
        put("client", null);
    }

    private void tcpServer() {
        while (running) {
            try (ServerSocket srv = new ServerSocket(TCP_PORT, 4, InetAddress.getByName("127.0.0.1"))) {
                srv.setReuseAddress(true);
                Log.i(TAG, "serving ELM327 on tcp://127.0.0.1:" + TCP_PORT);
                while (running) {
                    Socket c = srv.accept();
                    c.setTcpNoDelay(true);
                    Socket old;
                    synchronized (clientLock) {
                        old = client;
                        client = c;
                    }
                    closeQuietly(old);
                    put("client", c.getInetAddress().getHostAddress() + ":" + c.getPort());
                    Thread t = new Thread(() -> clientReader(c), "tcp-client");
                    t.setDaemon(true);
                    t.start();
                }
            } catch (IOException e) {
                Log.w(TAG, "tcp server: " + e);
                try { Thread.sleep(2000); } catch (InterruptedException ie) { return; }
            }
        }
    }

    private void clientReader(Socket c) {
        byte[] buf = new byte[4096];
        try {
            InputStream in = c.getInputStream();
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n > 0) {
                    byte[] copy = new byte[n];
                    System.arraycopy(buf, 0, copy, 0, n);
                    tx.offer(copy);
                }
            }
        } catch (IOException ignored) { }
        synchronized (clientLock) {
            if (client == c) {
                client = null;
                put("client", null);
            }
        }
    }

    // ------------------------------------------------------------------ main loop

    @Override
    public void run() {
        Thread srv = new Thread(this::tcpServer, "tcp-server");
        srv.setDaemon(true);
        srv.start();
        long lastStatus = 0;
        while (running) {
            boolean linkDown;
            synchronized (btLock) { linkDown = bt == null; }
            if (linkDown) {
                try {
                    openLink();
                    if (generation > 1) {
                        reconnects++;
                        put("reconnects", reconnects);
                    }
                } catch (Exception e) {
                    String why = e.getMessage() == null ? e.toString() : e.getMessage();
                    Log.w(TAG, "connect failed: " + why);
                    down(why);
                    tx.clear();
                    retryNow = false;
                    sleep(Math.max(backoffMs, 3000));    // the adapter needs a moment after a dropped link
                    backoffMs = Math.min(backoffMs * 2, 15000);
                    continue;
                }
            }

            try {
                byte[] item = tx.poll(50, TimeUnit.MILLISECONDS);
                if (item != null) {
                    writeRaw(item);
                    byte[] more;
                    while ((more = tx.poll()) != null) writeRaw(more);
                }
            } catch (Exception e) {
                Log.w(TAG, "write error: " + e);
                closeLink();
                continue;
            }

            long now = System.currentTimeMillis();
            boolean noClient;
            synchronized (clientLock) { noClient = client == null; }
            if (noClient && tx.isEmpty() && !pending && now - lastActivity > KEEPALIVE_MS) {
                try {
                    String reply = probe("ATRV\r", 3000);
                    if (reply.indexOf('>') < 0) {
                        Log.w(TAG, "adapter did not answer keep-alive; reconnecting");
                        stalls++;
                        put("stalls", stalls);
                        put("last_error", "adapter stopped answering");
                        closeLink();
                        continue;
                    }
                    Matcher m = VOLTS.matcher(reply);
                    if (m.find()) put("battery_v", Double.parseDouble(m.group(1)));
                } catch (Exception e) {
                    Log.w(TAG, "keep-alive failed: " + e);
                    closeLink();
                    continue;
                }
            }

            if (pending && now - lastTx > STALL_MS) {
                Log.w(TAG, "adapter stopped answering; reconnecting Bluetooth link");
                stalls++;
                put("stalls", stalls);
                put("last_error", "adapter stopped answering");
                pending = false;
                closeLink();
                continue;
            }

            if (now - lastStatus > 1000) {
                writeStatus();
                lastStatus = now;
            }
        }
    }

    private void sleep(long ms) {
        long end = System.currentTimeMillis() + ms;
        while (running && !retryNow && System.currentTimeMillis() < end) {
            try { Thread.sleep(100); } catch (InterruptedException e) { return; }
        }
    }
}
