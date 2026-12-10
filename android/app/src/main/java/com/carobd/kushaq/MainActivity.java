package com.carobd.kushaq;

import android.Manifest;
import android.app.Activity;
import android.app.DownloadManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.graphics.Color;
import android.view.View;
import android.view.WindowManager;
import android.os.PowerManager;
import android.provider.Settings;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.URLUtil;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/** Full-screen dashboard: asks for permissions, starts ObdService, shows http://127.0.0.1:8327. */
public class MainActivity extends Activity {
    static final String DASH = "http://127.0.0.1:8327/";
    private static final int REQ = 7;
    private static final int REQ_SAVE = 8;
    private static final int REQ_OPEN = 9;
    private ValueCallback<Uri[]> pendingOpen;
    private String pendingExportUrl;
    private WebView web;

    // Shown until the Python dashboard answers (first start unpacks files and takes a few seconds).
    private static final String LOADING =
            "<html><head><meta name='viewport' content='width=device-width,initial-scale=1'></head>"
            + "<body style='background:#0b0f14;color:#cfd8dc;font-family:sans-serif;display:flex;"
            + "align-items:center;justify-content:center;height:100vh;margin:0;text-align:center'>"
            + "<div><div style='font-size:22px;margin-bottom:10px'>Kushaq OBD</div>"
            + "<div id='m'>Starting dashboard…</div></div>"
            + "<script>var n=0;function t(){n++;fetch('" + DASH + "api/state',{cache:'no-store'})"
            + ".then(function(r){if(r.ok)location.replace('" + DASH + "');else throw 0})"
            + ".catch(function(){if(n>20)document.getElementById('m').textContent="
            + "'Still starting… (first launch can take ~30 s)';setTimeout(t,1000)})}t()</script>"
            + "</body></html>";

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        s.setTextZoom(100);             // a large system font size would otherwise break the gauge layout
        s.setUseWideViewPort(true);     // honour the page's width=device-width viewport
        s.setLoadWithOverviewMode(true);
        // Start with the colours of the system light/dark setting; the page then reports its own theme.
        // Light theme is the default; the page reports a dark choice once it loads.
        boolean night = false;
        int bg = 0xFFF2F6F3;
        web.setBackgroundColor(bg);
        paintBars(bg, !night);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onReceivedError(WebView v, WebResourceRequest req, WebResourceError err) {
                if (req.isForMainFrame()) showLoading();      // dashboard not up yet / restarted
            }
        });
        // <input type=file> (Past trips → Import trips): open Android's file picker. CSV files come with
        // different types depending on the app that made them, so offer all and let the page check.
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (pendingOpen != null) pendingOpen.onReceiveValue(null);
                pendingOpen = cb;
                Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("*/*")
                        .putExtra(Intent.EXTRA_MIME_TYPES, pickTypes(params));
                try {
                    startActivityForResult(pick, REQ_OPEN);
                } catch (Exception e) {
                    pendingOpen = null;
                    cb.onReceiveValue(null);
                    Toast.makeText(MainActivity.this, "No file picker on this phone", Toast.LENGTH_SHORT).show();
                }
                return true;
            }
        });
        // Exports (CSV / ZIP): open Android's "Save as" screen so the user picks the folder and name.
        web.setDownloadListener((url, ua, disposition, mime, length) -> {
            String name = URLUtil.guessFileName(url, disposition, mime);
            String type = mime == null || mime.isEmpty() ? "application/octet-stream" : mime;
            pendingExportUrl = url;
            Intent pick = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType(type)
                    .putExtra(Intent.EXTRA_TITLE, name);
            try {
                startActivityForResult(pick, REQ_SAVE);
            } catch (Exception e) {           // no document picker on this ROM: fall back to Downloads
                DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url));
                r.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
                r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                getSystemService(DownloadManager.class).enqueue(r);
                Toast.makeText(this, "Saving " + name + " to Downloads", Toast.LENGTH_SHORT).show();
            }
        });
        // window.KushaqApp.reconnect(): the dashboard's Refresh button restarts the Bluetooth link too.
        web.addJavascriptInterface(new Object() {
            @JavascriptInterface public void reconnect() { ObdService.reconnectAdapter(); }
            /** The page's background colour and theme, so the status bar and navigation bar match it. */
            @JavascriptInterface public void setBars(String hex, boolean light) {
                try {
                    int c = Color.parseColor(hex.trim());
                    runOnUiThread(() -> { paintBars(c, light); web.setBackgroundColor(c); });
                } catch (Exception ignored) { }
            }
            /** Automatic trips need the app to keep running in the background. */
            @JavascriptInterface public boolean backgroundAllowed() {
                PowerManager pm = getSystemService(PowerManager.class);
                return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
            }
            /** Opens Android's own "let this app run in the background?" prompt; the user decides. */
            @JavascriptInterface public void allowBackground() {
                runOnUiThread(() -> {
                    try {
                        startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Uri.parse("package:" + getPackageName())));
                    } catch (Exception e) {
                        try { startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)); }
                        catch (Exception ignored) { }
                    }
                });
            }
        }, "KushaqApp");
        setContentView(web);
        showLoading();

        List<String> need = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.BLUETOOTH_CONNECT);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.POST_NOTIFICATIONS);
        if (need.isEmpty()) startObd();
        else requestPermissions(need.toArray(new String[0]), REQ);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Without 'Nearby devices' the app can't reach the OBD adapter",
                    Toast.LENGTH_LONG).show();
        }
        startObd();     // the dashboard still runs; the bridge reports the missing permission
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == REQ_OPEN) {
            ValueCallback<Uri[]> cb = pendingOpen;
            pendingOpen = null;
            if (cb != null) {
                cb.onReceiveValue(result == RESULT_OK && data != null && data.getData() != null
                        ? new Uri[]{data.getData()} : null);
            }
            return;
        }
        if (code != REQ_SAVE) return;
        final String url = pendingExportUrl;
        pendingExportUrl = null;
        if (result != RESULT_OK || data == null || data.getData() == null || url == null) return;
        final Uri dest = data.getData();
        Toast.makeText(this, "Exporting…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String msg;
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(5000);
                c.setReadTimeout(60000);
                if (c.getResponseCode() != 200) throw new IOException("nothing to export yet (" + c.getResponseCode() + ")");
                long total = 0;
                try (InputStream in = c.getInputStream(); OutputStream out = getContentResolver().openOutputStream(dest, "wt")) {
                    if (out == null) throw new IOException("can't write there");
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) { out.write(buf, 0, n); total += n; }
                }
                msg = "Saved (" + Math.max(1, total / 1024) + " KB)";
            } catch (Exception e) {
                msg = "Export failed: " + e.getMessage();
                try { DocumentsContract.deleteDocument(getContentResolver(), dest); } catch (Exception ignored) { }
            } finally {
                if (c != null) c.disconnect();
            }
            final String m = msg;
            runOnUiThread(() -> Toast.makeText(this, m, Toast.LENGTH_LONG).show());
        }, "export").start();
    }

    private void startObd() {
        startForegroundService(new Intent(this, ObdService.class));
    }

    private void showLoading() {
        web.loadDataWithBaseURL(DASH + "loading", LOADING, "text/html", "utf-8", null);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        startObd();
    }

    /** Paint the status bar and the navigation bar in the app's background colour; dark icons on light. */
    private void paintBars(int color, boolean light) {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        getWindow().setStatusBarColor(color);
        getWindow().setNavigationBarColor(color);
        View d = getWindow().getDecorView();
        int f = d.getSystemUiVisibility() & ~(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        if (light) f |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        d.setSystemUiVisibility(f);
    }

    /** File types for the picker: a ZIP backup (Import data) or a CSV trip (Import trip). */
    private static String[] pickTypes(WebChromeClient.FileChooserParams params) {
        boolean zip = false;
        for (String t : params.getAcceptTypes()) if (t != null && t.toLowerCase().contains("zip")) zip = true;
        return zip ? new String[]{"application/zip", "application/x-zip-compressed", "application/x-zip", "application/octet-stream"}
                : new String[]{"text/csv", "text/comma-separated-values", "application/csv", "text/plain",
                        "application/vnd.ms-excel", "application/octet-stream"};
    }

    @Override
    public void onBackPressed() {
        // An open popup (trip details, a confirm box, an info tip) closes first; the page says whether it
        // handled Back. Only when nothing was open does Back leave (the app keeps running in the background).
        web.evaluateJavascript("(window.kushaqBack && window.kushaqBack()) ? 'yes' : 'no'", v -> {
            if (v != null && v.contains("yes")) return;
            if (web.canGoBack()) web.goBack();
            else moveTaskToBack(true);      // keep running; use the notification's Stop to quit
        });
    }

    @Override
    protected void onDestroy() {
        if (web != null) web.destroy();
        super.onDestroy();
    }
}
