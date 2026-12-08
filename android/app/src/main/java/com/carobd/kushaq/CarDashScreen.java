package com.carobd.kushaq;

import android.content.Intent;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.car.app.CarContext;
import androidx.car.app.Screen;
import androidx.car.app.model.Action;
import androidx.car.app.model.Pane;
import androidx.car.app.model.PaneTemplate;
import androidx.car.app.model.Row;
import androidx.car.app.model.Template;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * The Android Auto screen: four rows of live readings, refreshed every 2 seconds. Android Auto only
 * allows its own templates (no web pages, no custom drawing), so this is a compact text view of the
 * dashboard; the full dashboard stays on the phone.
 */
public class CarDashScreen extends Screen implements DefaultLifecycleObserver {
    private static final String STATE_URL = "http://127.0.0.1:8327/api/state";
    private static final long REFRESH_MS = 2000;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile JSONObject state;
    private volatile String problem = "Starting…";
    private boolean started;
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            fetch();
            ui.postDelayed(this, REFRESH_MS);
        }
    };

    CarDashScreen(@NonNull CarContext ctx) {
        super(ctx);
        getLifecycle().addObserver(this);
    }

    @Override public void onStart(@NonNull LifecycleOwner owner) {
        if (!started) {
            started = true;
            try {    // make sure the Bluetooth link + dashboard engine are running
                getCarContext().startForegroundService(new Intent(getCarContext(), ObdService.class));
            } catch (Exception e) {
                problem = "Open Kushaq OBD on the phone once to start it";
            }
        }
        ui.post(tick);
    }

    @Override public void onStop(@NonNull LifecycleOwner owner) {
        ui.removeCallbacks(tick);
    }

    private void fetch() {
        new Thread(() -> {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(STATE_URL).openConnection();
                c.setConnectTimeout(1500);
                c.setReadTimeout(3000);
                try (InputStream in = c.getInputStream()) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    state = new JSONObject(out.toString(StandardCharsets.UTF_8.name()));
                    problem = null;
                }
            } catch (Exception e) {
                state = null;
                if (problem == null) problem = "Starting the dashboard on the phone…";
            } finally {
                if (c != null) c.disconnect();
            }
            ui.post(this::invalidate);
        }, "car-fetch").start();
    }

    // ------------------------------------------------------------------ reading the dashboard state

    private static Double live(JSONObject s, String name) {
        JSONArray a = s.optJSONArray("live");
        if (a == null) return null;
        for (int i = 0; i < a.length(); i++) {
            JSONObject r = a.optJSONObject(i);
            if (r != null && name.equals(r.optString("name")) && !r.isNull("value")) {
                double v = r.optDouble("value", Double.NaN);
                return Double.isNaN(v) ? null : v;
            }
        }
        return null;
    }

    private static String fmt(Double v, String unit, int decimals) {
        if (v == null) return "—";
        return String.format(Locale.US, "%." + decimals + "f", v) + (unit.isEmpty() ? "" : " " + unit);
    }

    private static Double num(JSONObject o, String k) {
        return o == null || o.isNull(k) ? null : o.optDouble(k);
    }

    private String status(JSONObject s) {
        JSONObject c = s.optJSONObject("conn");
        String st = c == null ? "" : c.optString("status");
        switch (st) {
            case "connected": return "Live";
            case "parked": return "Car is off";
            case "waiting for bluetooth": return "Connecting to the OBD adapter…";
            case "demo": return "Demo data";
            default: return st.isEmpty() ? "Starting…" : "Reconnecting to the car…";
        }
    }

    @NonNull
    @Override
    public Template onGetTemplate() {
        Pane.Builder pane = new Pane.Builder();
        JSONObject s = state;
        String title = "Kushaq OBD";
        if (s == null) {
            pane.addRow(new Row.Builder().setTitle(problem == null ? "Starting…" : problem)
                    .addText("The readings appear here once the phone app is connected to the car").build());
        } else {
            JSONObject prof = s.optJSONObject("vehicle") == null ? null : s.optJSONObject("vehicle").optJSONObject("profile");
            if (prof != null && !prof.optString("name").isEmpty()) title = prof.optString("name");
            JSONObject trip = s.optJSONObject("trip");
            String cur = trip == null ? "" : trip.optString("currency");
            pane.addRow(new Row.Builder()
                    .setTitle(fmt(live(s, "SPEED"), "km/h", 0) + "   ·   " + fmt(live(s, "RPM"), "rpm", 0))
                    .addText(status(s)).build());
            pane.addRow(new Row.Builder()
                    .setTitle("Engine " + fmt(live(s, "COOLANT_TEMP"), "°C", 0) + "   ·   Battery " + fmt(live(s, "ELM_VOLTAGE"), "V", 1))
                    .addText("Engine effort " + fmt(live(s, "ENGINE_LOAD"), "%", 0)).build());
            pane.addRow(new Row.Builder()
                    .setTitle("Mileage now " + fmt(num(trip, "kmpl_now"), "km/L", 1))
                    .addText("Trip average " + fmt(num(trip, "avg_kmpl"), "km/L", 1)).build());
            Double cost = num(trip, "cost");
            pane.addRow(new Row.Builder()
                    .setTitle("Trip " + fmt(num(trip, "distance_km"), "km", 1) + "   ·   " + (cost == null ? "—" : cur + Math.round(cost)))
                    .addText("Fuel used " + fmt(num(trip, "fuel_l"), "L", 2)).build());
        }
        return new PaneTemplate.Builder(pane.build())
                .setTitle(title)
                .setHeaderAction(Action.APP_ICON)
                .build();
    }
}
