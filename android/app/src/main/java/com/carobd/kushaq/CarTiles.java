package com.carobd.kushaq;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * The nine dashboard tiles both car screens show (fuel left, speed, engine rpm, engine temperature, battery,
 * mileage, trip distance, engine running time, trip cost), worked out once from the live state so the two screens always agree.
 */
final class CarTiles {
    static final class Tile {
        final String id, label, value, unit, caption;
        final int accent;
        final double fill;                   // 0..1 level bar (fuel tile), -1 for none
        final String[][] details;            // {label, value} rows for the tile's detail view

        Tile(String id, String label, String value, String unit, int accent, String caption, String[][] details) {
            this(id, label, value, unit, accent, caption, details, -1);
        }

        Tile(String id, String label, String value, String unit, int accent, String caption, String[][] details, double fill) {
            this.id = id; this.label = label; this.value = value; this.unit = unit;
            this.accent = accent; this.caption = caption; this.details = details; this.fill = fill;
        }

        /** Changes whenever anything visible on the tile changes. */
        String key() { return label + "|" + value + "|" + unit + "|" + accent + "|" + Math.round(fill * 10); }
    }

    private CarTiles() { }

    static List<Tile> from(JSONObject s) {
        boolean live = ObdApi.isLive(s);
        Double speed = ObdApi.live(s, "SPEED"), rpm = ObdApi.live(s, "RPM"), temp = ObdApi.live(s, "COOLANT_TEMP");
        Double volts = ObdApi.battery(s);
        if (!live) { rpm = 0.0; speed = 0.0; }   // car off: the engine isn't turning, don't keep the last value
        JSONObject trip = s == null ? null : s.optJSONObject("trip");
        String cur = trip == null ? "" : trip.optString("currency");
        Double cost = ObdApi.num(trip, "cost"), dist = ObdApi.num(trip, "distance_km");

        int tempAccent = temp == null ? CarArt.MUTED : temp < 70 ? CarArt.WARN : temp <= 105 ? CarArt.GOOD : CarArt.BAD;
        String tempNote = temp == null ? "" : temp < 70 ? "Warming up" : temp <= 105 ? "Normal" : "Hot";
        int voltAccent = volts == null ? CarArt.MUTED : volts >= 12.4 ? CarArt.GOOD : volts >= 12 ? CarArt.WARN : CarArt.BAD;
        String voltNote = volts == null ? "" : volts >= 13.5 ? "Charging" : volts >= 12.4 ? "Good" : volts >= 12 ? "Low" : "Very low";
        int rpmAccent = rpm == null ? CarArt.MUTED : rpm > 4500 ? CarArt.WARN : CarArt.GOOD;
        String kmpl = ObdApi.mileageNow(s);
        String costText = cost == null ? "—" : cur + Math.round(cost);

        List<Tile> out = new ArrayList<>();
        // Fuel left out of the tank (e.g. 30 /50 L). The car doesn't report it, so the phone app counts down from
        // what the driver set; when the car is off this is the last known value.
        JSONObject g = s == null ? null : s.optJSONObject("gauges");
        Double fuel = ObdApi.num(g, "fuel_l"), tank = ObdApi.num(g, "tank_l"), odo = ObdApi.num(g, "odo_km");
        double cap = tank == null || tank <= 0 ? 50 : tank;
        String capText = ObdApi.fmt(cap, 0, false);
        Long pct = fuel == null ? null : Math.round(Math.max(0, Math.min(100, fuel / cap * 100)));
        int fuelAccent = pct == null ? CarArt.MUTED : pct < 15 ? CarArt.BAD : pct < 25 ? CarArt.WARN : CarArt.GOOD;
        boolean demo = s != null && s.optJSONObject("conn") != null && s.optJSONObject("conn").optBoolean("demo");
        String fuelSrc = fuel == null ? "Not set (set it in the phone app, My Car)" : demo ? "Demo"
                : !live ? "Last known" : "car".equals(g.optString("fuel_src")) ? "From the car" : "Estimated";
        out.add(new Tile("fuel", "Fuel", fuel == null ? "—" : String.valueOf(Math.round(fuel)), "/" + capText + " L", fuelAccent,
                fuel == null ? "Not set" : Math.round(fuel) + "/" + capText + " L · " + pct + "% full",
                new String[][]{{"Fuel left", fuel == null ? "—" : ObdApi.fmt(fuel, 1, false) + " L"},
                        {"Tank", capText + " L"},
                        {"Full", pct == null ? "—" : pct + "%"},
                        {"Source", fuelSrc},
                        {"Odometer", odo == null ? "—" : ObdApi.fmt(Math.floor(odo), 0, true) + " km"}},
                pct == null ? 0 : pct / 100.0));
        // Speed tile doubles as the connection status when the car isn't live.
        out.add(new Tile("speed", live ? "Speed" : ObdApi.status(s).replace("…", ""),
                live ? ObdApi.fmt(speed, 0, false) : "—", "km/h", live ? CarArt.GOOD : CarArt.WARN,
                ObdApi.fmt(speed, 0, false) + " km/h",
                new String[][]{{"Now", ObdApi.fmt(speed, 0, false) + " km/h"},
                        {"Top speed this trip", ObdApi.fmt(ObdApi.num(trip, "max_speed"), 0, false) + " km/h"},
                        {"Status", ObdApi.status(s)}}));
        out.add(new Tile("rpm", "Engine", ObdApi.fmt(rpm, 0, true), "rpm", rpmAccent,
                ObdApi.fmt(rpm, 0, true) + " rpm",
                new String[][]{{"Now", ObdApi.fmt(rpm, 0, true) + " rpm"},
                        {"Highest this trip", ObdApi.fmt(ObdApi.num(trip, "max_rpm"), 0, true) + " rpm"}}));
        out.add(new Tile("coolant", "Engine temp", ObdApi.fmt(temp, 0, false), "°C", tempAccent,
                ObdApi.fmt(temp, 0, false) + " °C " + tempNote.toLowerCase(),
                new String[][]{{"Now", ObdApi.fmt(temp, 0, false) + " °C"}, {"State", tempNote.isEmpty() ? "—" : tempNote},
                        {"Highest this trip", ObdApi.fmt(ObdApi.num(trip, "max_coolant"), 0, false) + " °C"}}));
        out.add(new Tile("battery", "Battery", ObdApi.fmt(volts, 1, false), "V", voltAccent,
                ObdApi.fmt(volts, 1, false) + " V " + voltNote.toLowerCase(),
                new String[][]{{"Now", ObdApi.fmt(volts, 1, false) + " V"}, {"State", voltNote.isEmpty() ? "—" : voltNote}}));
        out.add(new Tile("mileage", "Mileage", kmpl, "Idle".equals(kmpl) || "—".equals(kmpl) ? "" : "km/L", CarArt.GOOD,
                kmpl + ("Idle".equals(kmpl) || "—".equals(kmpl) ? "" : " km/L"),
                new String[][]{{"Right now", kmpl + ("Idle".equals(kmpl) || "—".equals(kmpl) ? "" : " km/L")},
                        {"Trip average", ObdApi.fmt(ObdApi.num(trip, "avg_kmpl"), 1, false) + " km/L"},
                        {"Burning", ObdApi.fmt(ObdApi.num(trip, "lph"), 1, false) + " L/h"}}));
        // Current trip: distance and engine running time (both counted only while a trip runs).
        boolean active = ObdApi.tripActive(s);
        String distText = active ? ObdApi.fmt(dist, 1, false) : "—";
        out.add(new Tile("distance", "Distance", distText, "km", active ? CarArt.GOOD : CarArt.MUTED,
                active ? distText + " km this trip" : "No trip running",
                new String[][]{{"This trip", distText + " km"}, {"Moving time", duration(ObdApi.num(trip, "moving_s"))}}));
        Double engS = ObdApi.num(trip, "engine_s");
        String[] et = engineTime(active ? engS : null);
        out.add(new Tile("engine_time", "Engine time", et[0], et[1], active ? CarArt.GOOD : CarArt.MUTED,
                active ? duration(engS) + " running" : "No trip running",
                new String[][]{{"Engine running", duration(engS)}, {"Idling", duration(ObdApi.num(trip, "idle_s"))},
                        {"Moving", duration(ObdApi.num(trip, "moving_s"))}}));
        out.add(new Tile("trip", "Trip", costText, active ? "fuel cost" : "Not started",
                active ? CarArt.GOOD : CarArt.MUTED,
                active ? costText + " · " + ObdApi.fmt(dist, 1, false) + " km" : "Not started",
                new String[][]{{"Distance", ObdApi.fmt(dist, 1, false) + " km"},
                        {"Fuel used", ObdApi.fmt(ObdApi.num(trip, "fuel_l"), 2, false) + " L"},
                        {"Cost", costText},
                        {"Average", ObdApi.fmt(ObdApi.num(trip, "avg_kmpl"), 1, false) + " km/L"}}));
        // Order and on/off come from the phone app (My Car → Android Auto dashboard, saved as
        // settings.aa_tiles). Default: Speed, Mileage, Distance, Engine rpm, then the rest.
        List<String> order = new ArrayList<>(java.util.Arrays.asList("speed", "mileage", "distance", "rpm"));
        java.util.Set<String> off = new java.util.HashSet<>();
        org.json.JSONArray cfg = s == null || s.optJSONObject("settings") == null ? null
                : s.optJSONObject("settings").optJSONArray("aa_tiles");
        if (cfg != null && cfg.length() > 0) {
            order.clear();
            for (int i = 0; i < cfg.length(); i++) {
                JSONObject x = cfg.optJSONObject(i);
                if (x == null) continue;
                order.add(x.optString("id"));
                if (!x.optBoolean("on", true)) off.add(x.optString("id"));
            }
        }
        List<Tile> sorted = new ArrayList<>();
        for (String id : order) for (Tile t : out) if (t.id.equals(id) && !off.contains(id)) sorted.add(t);
        for (Tile t : out) if (!order.contains(t.id)) sorted.add(t);       // a tile added in a later version
        return sorted.isEmpty() ? out : sorted;
    }

    /** Big value + unit for the Engine time tile: "23" min, or "1:05" h:mm. Changes once a minute. */
    static String[] engineTime(Double sec) {
        if (sec == null) return new String[]{"—", "min"};
        long m = Math.round(sec) / 60;
        return m < 60 ? new String[]{String.valueOf(m), "min"}
                : new String[]{String.format(java.util.Locale.US, "%d:%02d", m / 60, m % 60), "h : min"};
    }

    static String duration(Double sec) {
        if (sec == null) return "—";
        long m = Math.round(sec) / 60;
        return m < 60 ? m + " min" : (m / 60) + " h " + (m % 60) + " min";
    }
}
