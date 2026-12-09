package com.carobd.kushaq;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Automatic trips only work while the app runs. After the phone restarts, start it again by itself
 * when the user chose automatic trip tracking (the setting lives in logs/app_settings.json).
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context ctx, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        try {
            File f = new File(new File(ctx.getExternalFilesDir(null), "logs"), "app_settings.json");
            String mode = new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8))
                    .optString("trip_mode");
            if ("auto".equals(mode)) ctx.startForegroundService(new Intent(ctx, ObdService.class));
        } catch (Exception ignored) {
            // no settings yet, or manual mode: nothing to do
        }
    }
}
