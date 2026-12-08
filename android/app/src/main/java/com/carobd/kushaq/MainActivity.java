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
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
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
        web.setBackgroundColor(0xFF0B0F14);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onReceivedError(WebView v, WebResourceRequest req, WebResourceError err) {
                if (req.isForMainFrame()) showLoading();      // dashboard not up yet / restarted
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

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack();
        else moveTaskToBack(true);      // keep running; use the notification's Stop to quit
    }

    @Override
    protected void onDestroy() {
        if (web != null) web.destroy();
        super.onDestroy();
    }
}
