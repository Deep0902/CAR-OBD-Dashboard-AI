package com.carobd.kushaq;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.view.View;
import android.widget.RemoteViews;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Home-screen widgets (phone only, not Android Auto): Trip status and Car information.
 * The background service calls {@link #refresh} every few seconds while the app runs; when the app isn't
 * running the widgets show the last known values and say so. Call refresh from a worker thread.
 */
final class Widgets {
    static final String ACTION_END_TRIP = "com.carobd.kushaq.widget.END_TRIP";
    private static final String PREFS = "widgets";
    private static String lastTrip = "", lastCar = "";
    private static JSONArray tripsCache;
    private static long tripsAt;

    private Widgets() { }

    static boolean any(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        return m.getAppWidgetIds(new ComponentName(c, TripWidget.class)).length > 0
                || m.getAppWidgetIds(new ComponentName(c, CarWidget.class)).length > 0;
    }

    /** Fetch the state and redraw both widgets if anything shown changed. force = redraw anyway. */
    static void refresh(Context c, boolean force) {
        if (!any(c)) return;
        JSONObject s = ObdApi.state();
        if (s != null && (tripsCache == null || System.currentTimeMillis() - tripsAt > 60_000)) {
            tripsCache = ObdApi.trips();
            tripsAt = System.currentTimeMillis();
        }
        draw(c, s, force);
    }

    /** The app is stopping: show the widgets as not running. */
    static void offline(Context c) {
        if (any(c)) draw(c, null, true);
    }

    private static void draw(Context c, JSONObject s, boolean force) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        RemoteViews trip = tripViews(c, s);
        String tSig = sig(trip);
        if (force || !tSig.equals(lastTrip)) {
            m.updateAppWidget(new ComponentName(c, TripWidget.class), trip);
            lastTrip = tSig;
        }
        RemoteViews car = carViews(c, s);
        String cSig = sig(car);
        if (force || !cSig.equals(lastCar)) {
            m.updateAppWidget(new ComponentName(c, CarWidget.class), car);
            lastCar = cSig;
        }
    }

    // Each RemoteViews is built from strings we keep alongside it, so a signature is cheap.
    private static final java.util.WeakHashMap<RemoteViews, String> SIGS = new java.util.WeakHashMap<>();
    private static String sig(RemoteViews v) { String x = SIGS.get(v); return x == null ? "" : x; }

    private static PendingIntent openApp(Context c) {
        Intent i = new Intent(c, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(c, 10, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static String chip(JSONObject s) {
        if (s == null) return "App closed";
        JSONObject c = s.optJSONObject("conn");
        String st = c == null ? "" : c.optString("status");
        if (c != null && c.optBoolean("demo")) return "Demo";
        return "connected".equals(st) ? "Connected" : "parked".equals(st) ? "Car off" : "Not connected";
    }

    // ------------------------------------------------------------------ Trip status

    static RemoteViews tripViews(Context c, JSONObject s) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_trip);
        v.setOnClickPendingIntent(R.id.w_root, openApp(c));
        boolean active = ObdApi.tripActive(s);
        JSONObject t = s == null ? null : s.optJSONObject("trip");
        String title, sub;
        if (s == null) {
            title = "Trip status unknown";
            sub = "The app isn't running. Tap to open it.";
        } else if (active) {
            double el = Math.max(0, s.optDouble("now") - t.optDouble("started"));
            title = "Trip running";
            sub = CarTiles.duration(el) + "  ·  " + ObdApi.fmt(ObdApi.num(t, "distance_km"), 1, false) + " km  ·  "
                    + ObdApi.fmt(ObdApi.num(t, "avg_kmpl"), 1, false) + " km/L";
        } else {
            JSONObject set = s.optJSONObject("settings");
            boolean auto = set != null && "auto".equals(set.optString("trip_mode"));
            title = "No trip running";
            sub = auto ? "A trip starts by itself when you drive." : "Start a trip from the app.";
        }
        v.setTextViewText(R.id.w_title, title);
        v.setTextViewText(R.id.w_sub, sub);
        v.setTextViewText(R.id.w_chip, chip(s));
        v.setImageViewResource(R.id.w_dot, active ? R.drawable.widget_dot_on : R.drawable.widget_dot_off);
        v.setViewVisibility(R.id.w_end, active ? View.VISIBLE : View.GONE);
        if (active) {
            Intent end = new Intent(c, TripWidget.class).setAction(ACTION_END_TRIP);
            v.setOnClickPendingIntent(R.id.w_end, PendingIntent.getBroadcast(c, 11, end,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        }
        SIGS.put(v, active + "|" + title + "|" + sub + "|" + chip(s));
        return v;
    }

    // ------------------------------------------------------------------ Car information

    static RemoteViews carViews(Context c, JSONObject s) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_car);
        v.setOnClickPendingIntent(R.id.w_root, openApp(c));

        String name = p.getString("name", "My car"), odo = p.getString("odo", "—"), fuel = p.getString("fuel", "—"),
                avg = p.getString("avg", "—"), range = p.getString("range", "—");
        int pct = p.getInt("pct", -1);
        if (s != null) {
            JSONObject veh = s.optJSONObject("vehicle"), prof = veh == null ? null : veh.optJSONObject("profile");
            if (prof != null) {
                // same rule as the app's top bar: "Škoda Kushaq"
                String make = prof.optString("make", "").replace("Skoda", "Škoda");
                String nm = prof.optString("name", "").replace("Skoda", "Škoda");
                String n = nm.isEmpty() ? make : !make.isEmpty() && !nm.toLowerCase().contains(make.toLowerCase()) ? make + " " + nm : nm;
                if (!n.isEmpty()) name = n;
            }
            JSONObject g = s.optJSONObject("gauges");
            Double f = ObdApi.num(g, "fuel_l"), tank = ObdApi.num(g, "tank_l"), o = ObdApi.num(g, "odo_km");
            double cap = tank == null || tank <= 0 ? 50 : tank;
            odo = o == null ? "—" : ObdApi.fmt(Math.floor(o), 0, true);
            fuel = f == null ? "—" : Math.round(f) + "/" + Math.round(cap);
            pct = f == null ? -1 : (int) Math.round(Math.max(0, Math.min(100, f / cap * 100)));
            Double a = overallKmpl(tripsCache);
            if (a != null) avg = ObdApi.fmt(a, 1, false);
            // rough range: fuel left x average mileage (only when both are known)
            range = f != null && a != null ? "≈" + ObdApi.fmt((double) Math.round(f * a / 10.0) * 10, 0, true) : "—";
            p.edit().putString("name", name).putString("odo", odo).putString("fuel", fuel).putString("avg", avg)
                    .putString("range", range)
                    .putInt("pct", pct).apply();
        }
        v.setTextViewText(R.id.w_name, name);
        v.setTextViewText(R.id.w_chip, chip(s));
        v.setTextViewText(R.id.w_odo, odo);
        v.setTextViewText(R.id.w_fuel, fuel);
        v.setTextViewText(R.id.w_avg, avg);
        v.setTextViewText(R.id.w_range, range);
        v.setProgressBar(R.id.w_fuelbar, 100, Math.max(0, pct), false);
        v.setViewVisibility(R.id.w_fuelbar, pct >= 0 ? View.VISIBLE : View.INVISIBLE);
        SIGS.put(v, name + "|" + chip(s) + "|" + odo + "|" + fuel + "|" + avg + "|" + range + "|" + pct);
        return v;
    }

    /** All saved trips together: total km / total litres. */
    private static Double overallKmpl(JSONArray trips) {
        if (trips == null) return null;
        double km = 0, l = 0;
        for (int i = 0; i < trips.length(); i++) {
            JSONObject sm = trips.optJSONObject(i) == null ? null : trips.optJSONObject(i).optJSONObject("summary");
            Double d = ObdApi.num(sm, "distance_km"), f = ObdApi.num(sm, "fuel_l");
            if (d != null && f != null && f > 0) { km += d; l += f; }
        }
        return l > 0.05 ? km / l : null;
    }
}
