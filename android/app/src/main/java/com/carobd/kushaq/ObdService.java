package com.carobd.kushaq;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.content.res.AssetManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;

import com.chaquo.python.PyException;
import com.chaquo.python.Python;
import com.chaquo.python.android.AndroidPlatform;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;

/**
 * Keeps everything running while the screen is off or the app is in the background:
 *  - the Bluetooth bridge (phone <-> ELM327 adapter, served on 127.0.0.1:35000),
 *  - the Python dashboard (obd_dashboard.py, served on http://127.0.0.1:8327).
 */
public class ObdService extends Service {
    private static final String TAG = "ObdService";
    static final String CHANNEL = "obd";
    static final String ACTION_STOP = "com.carobd.kushaq.STOP";
    private static final int NOTE_ID = 1;

    private static volatile boolean pythonRunning;
    static volatile String pythonError;

    private BluetoothBridge bridge;
    private static volatile ObdService current;

    /** Called from the dashboard's Refresh button (via MainActivity's JavaScript bridge). */
    static void reconnectAdapter() {
        ObdService s = current;
        if (s != null && s.bridge != null) s.bridge.reconnect();
    }
    private PowerManager.WakeLock wake;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable refresher = new Runnable() {
        @Override public void run() {
            updateNote();
            ui.postDelayed(this, 3000);
        }
    };

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            shutdown();
            return START_NOT_STICKY;
        }
        goForeground("Starting…");
        if (bridge == null) startAll();
        return START_STICKY;
    }

    private void startAll() {
        File data = getExternalFilesDir(null);
        if (data == null) data = getFilesDir();
        File logs = new File(data, "logs");
        logs.mkdirs();
        final File dataDir = data;

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KushaqOBD:link");
        wake.setReferenceCounted(false);
        wake.acquire();

        bridge = new BluetoothBridge(this, logs);
        current = this;
        Thread b = new Thread(bridge, "bt-bridge");
        b.setDaemon(true);
        b.start();

        if (!pythonRunning) {
            pythonRunning = true;
            Thread py = new Thread(() -> runPython(dataDir, logs), "python");
            py.setDaemon(true);
            py.start();
        }
        ui.post(refresher);
        startWidgetLoop();
    }

    // Home-screen widgets: redraw every few seconds while the app runs (only if any widget is placed).
    private volatile boolean widgetsOn;
    private void startWidgetLoop() {
        if (widgetsOn) return;
        widgetsOn = true;
        Thread w = new Thread(() -> {
            int n = 0;
            while (widgetsOn) {
                try { Widgets.refresh(this, n++ % 20 == 0); } catch (Exception ignored) { }
                try { Thread.sleep(4000); } catch (InterruptedException e) { return; }
            }
        }, "widgets");
        w.setDaemon(true);
        w.start();
    }

    private void runPython(File dataDir, File logs) {
        try {
            File appDir = new File(getFilesDir(), "obd");
            copyAssets(getAssets(), "obd", appDir);
            if (!Python.isStarted()) Python.start(new AndroidPlatform(this));
            Python.getInstance().getModule("android_boot")
                    .callAttr("run", appDir.getAbsolutePath(), dataDir.getAbsolutePath());
            pythonError = "Dashboard stopped";
        } catch (Throwable e) {
            StringWriter sw = new StringWriter();
            e.printStackTrace(new PrintWriter(sw));
            pythonError = (e instanceof PyException ? "Python: " : "") + e.getMessage();
            Log.e(TAG, "dashboard failed", e);
            try (FileOutputStream f = new FileOutputStream(new File(logs, "app_error.txt"))) {
                f.write(sw.toString().getBytes(StandardCharsets.UTF_8));
            } catch (IOException ignored) { }
        } finally {
            pythonRunning = false;
        }
    }

    /** Unpacks the dashboard files shipped in the APK (assets/obd) to a real folder Python can import. */
    private static void copyAssets(AssetManager am, String path, File dest) throws IOException {
        String[] names = am.list(path);
        if (names == null || names.length == 0) {          // a file
            dest.getParentFile().mkdirs();
            try (InputStream in = am.open(path); OutputStream out = new FileOutputStream(dest)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            return;
        }
        dest.mkdirs();
        for (String n : names) copyAssets(am, path + "/" + n, new File(dest, n));
    }

    // ------------------------------------------------------------------ notification

    private Notification buildNote(String text) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "OBD link", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Shows the connection to the OBD adapter while the dashboard runs");
            nm.createNotificationChannel(ch);
        }
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), flags);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, ObdService.class).setAction(ACTION_STOP), flags);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle("Kushaq OBD")
                .setContentText(text)
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(null, "Stop", stop).build())
                .build();
    }

    private void goForeground(String text) {
        Notification n = buildNote(text);
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                startForeground(NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
                return;
            } catch (Exception e) {
                Log.w(TAG, "connectedDevice foreground refused: " + e);
            }
        }
        startForeground(NOTE_ID, n);
    }

    private void updateNote() {
        String text = bridge == null ? "Stopped" : bridge.summary();
        if (pythonError != null) text = text + " · " + pythonError;
        getSystemService(NotificationManager.class).notify(NOTE_ID, buildNote(text));
    }

    private void shutdown() {
        ui.removeCallbacks(refresher);
        widgetsOn = false;
        new Thread(() -> Widgets.offline(this)).start();
        if (bridge != null) bridge.stop();
        if (wake != null && wake.isHeld()) wake.release();
        stopForeground(true);
        stopSelf();
        sendBroadcast(new Intent(ACTION_STOP).setPackage(getPackageName()));
        // Python's web server can't be stopped cleanly from Java; ending the process is the clean stop.
        ui.postDelayed(() -> android.os.Process.killProcess(android.os.Process.myPid()), 300);
    }

    @Override
    public void onDestroy() {
        current = null;
        widgetsOn = false;
        ui.removeCallbacks(refresher);
        if (bridge != null) bridge.stop();
        if (wake != null && wake.isHeld()) wake.release();
        super.onDestroy();
    }
}
