package com.carobd.kushaq;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * The car screens' link to the dashboard engine running in the phone app (http://127.0.0.1:8327),
 * plus the formatting both car screens share. Call from a worker thread.
 */
final class ObdApi {
    static final String BASE = "http://127.0.0.1:8327";

    private ObdApi() { }

    private static String request(String method, String path) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(BASE + path).openConnection();
        try {
            c.setRequestMethod(method);
            c.setConnectTimeout(1500);
            c.setReadTimeout(4000);
            if ("POST".equals(method)) {
                c.setDoOutput(true);
                c.getOutputStream().close();
            }
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                return out.toString(StandardCharsets.UTF_8.name());
            }
        } finally {
            c.disconnect();
        }
    }

    /** Live state, or null if the engine isn't reachable. */
    static JSONObject state() {
        try { return new JSONObject(request("GET", "/api/state")); } catch (Exception e) { return null; }
    }

    /** Past trips, newest first (empty if none / unreachable). */
    static JSONArray trips() {
        try { return new JSONArray(request("GET", "/api/trips")); } catch (Exception e) { return new JSONArray(); }
    }

    static boolean startTrip() {
        try { request("POST", "/api/trip/start"); return true; } catch (Exception e) { return false; }
    }

    static boolean endTrip() {
        try { request("POST", "/api/trip/end"); return true; } catch (Exception e) { return false; }
    }

    // ------------------------------------------------------------------ reading the state

    static Double live(JSONObject s, String name) {
        JSONArray a = s == null ? null : s.optJSONArray("live");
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

    static Double num(JSONObject o, String k) {
        return o == null || o.isNull(k) ? null : o.optDouble(k);
    }

    static String fmt(Double v, int decimals, boolean grouped) {
        if (v == null) return "—";
        return String.format(Locale.US, grouped ? "%,." + decimals + "f" : "%." + decimals + "f", v);
    }

    static String status(JSONObject s) {
        if (s == null) return "Starting the phone app…";
        JSONObject c = s.optJSONObject("conn");
        String st = c == null ? "" : c.optString("status");
        switch (st) {
            case "connected": return "Live";
            case "parked": return "Car is off";
            case "waiting for bluetooth": return "Connecting to the OBD adapter…";
            default: return st.isEmpty() ? "Starting…" : "Reconnecting to the car…";
        }
    }

    static boolean isLive(JSONObject s) {
        JSONObject c = s == null ? null : s.optJSONObject("conn");
        return c != null && ("connected".equals(c.optString("status")) || c.optBoolean("demo"));
    }

    static boolean tripActive(JSONObject s) {
        JSONObject t = s == null ? null : s.optJSONObject("trip");
        return t != null && t.optBoolean("active");
    }

    static Double battery(JSONObject s) {
        Double v = live(s, "ELM_VOLTAGE");
        if (v == null) v = live(s, "CONTROL_MODULE_VOLTAGE");
        JSONObject c = s == null ? null : s.optJSONObject("conn");
        if (v == null && c != null && !c.isNull("voltage")) v = c.optDouble("voltage");
        return v;
    }

    /** "12.4" while moving, "Idle" when the engine runs but the car stands, "—" otherwise. */
    static String mileageNow(JSONObject s) {
        JSONObject t = s == null ? null : s.optJSONObject("trip");
        Double k = num(t, "kmpl_now");
        if (k != null) return fmt(k, 1, false);
        return t != null && !t.isNull("lph") && isLive(s) ? "Idle" : "—";
    }

    // ------------------------------------------------------------------ past trips

    static String tripWhen(JSONObject trip) {
        long t = (long) (trip.optDouble("started") * 1000);
        return new SimpleDateFormat("EEE d MMM · h:mm a", Locale.getDefault()).format(new Date(t));
    }

    static String tripDuration(JSONObject trip) {
        long sec = Math.max(0, Math.round(trip.optDouble("ended") - trip.optDouble("started")));
        return sec >= 3600 ? (sec / 3600) + " h " + (sec % 3600 / 60) + " min" : Math.max(1, sec / 60) + " min";
    }

    // Trip card text for the car screens: "Wednesday | 09 Dec", "1:39 PM – 1:52 PM", "Engine 12 min".

    static String tripDay(JSONObject trip) {
        long t = (long) (trip.optDouble("started") * 1000);
        return new SimpleDateFormat("EEEE | dd MMM", Locale.getDefault()).format(new Date(t));
    }

    static String clock(double unixSeconds) {
        return new SimpleDateFormat("h:mm a", Locale.getDefault()).format(new Date((long) (unixSeconds * 1000)));
    }

    static boolean ongoing(JSONObject trip) {
        return trip.optBoolean("ongoing");
    }

    static String tripTimes(JSONObject trip) {
        return clock(trip.optDouble("started")) + " – " + (ongoing(trip) ? "Ongoing" : clock(trip.optDouble("ended")));
    }

    static Double engineSeconds(JSONObject trip) {
        JSONObject s = trip.optJSONObject("summary");
        Double e = num(s, "engine_s");
        if (e == null && s != null && (s.has("idle_s") || s.has("moving_s"))) e = s.optDouble("idle_s", 0) + s.optDouble("moving_s", 0);
        return e;
    }

    static String tripEngine(JSONObject trip) {
        return CarTiles.duration(engineSeconds(trip));
    }

    static String tripDistance(JSONObject trip) {
        return fmt(num(trip.optJSONObject("summary"), "distance_km"), 1, false);
    }

    /** The running trip, shaped like a saved one (id "current", "ongoing": true), or null. */
    static JSONObject currentTrip(JSONObject state) {
        if (!tripActive(state)) return null;
        JSONObject t = state.optJSONObject("trip");
        try {
            return new JSONObject().put("id", "current").put("ongoing", true)
                    .put("started", t.optDouble("started")).put("summary", t);
        } catch (Exception e) {
            return null;
        }
    }

    /** "9.6 km · 12.4 km/L · ₹128" */
    static String tripLine(JSONObject trip) {
        JSONObject s = trip.optJSONObject("summary");
        String cur = s == null ? "" : s.optString("currency");
        Double cost = num(s, "cost");
        return fmt(num(s, "distance_km"), 1, false) + " km  ·  " + fmt(num(s, "avg_kmpl"), 1, false) + " km/L  ·  "
                + (cost == null ? "—" : cur + Math.round(cost));
    }
}
