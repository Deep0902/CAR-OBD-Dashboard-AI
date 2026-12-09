package com.carobd.kushaq;

import android.content.Intent;
import android.media.MediaDescription;
import android.media.session.PlaybackState;
import android.media.browse.MediaBrowser;
import android.media.session.MediaSession;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.service.media.MediaBrowserService;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Android Auto for APK installs (Android Auto's "Unknown sources" setting only covers media apps).
 *
 * Shown as a browse screen with two tabs, never as a player:
 *  - Dashboard: eight gauge tiles (pictures drawn by {@link CarArt}); tap one for its details.
 *  - Past trips: the saved trips; tap one for its numbers.
 * Nothing is "playable" and the media session is never made active, so Android Auto always opens
 * the app on its Dashboard tab: no Play button, no Now Playing / player screen, no media card.
 * (v1.6 made the session active to try to get a shortcut in Android Auto's app bar. That didn't add
 * the shortcut, and it made Android Auto open the app on its player screen, so it was removed.)
 *
 * Flicker: a tile's picture address only changes when that tile's value changes, and the screen is
 * only told to refresh when something visible changed.
 */
public class ObdMediaService extends MediaBrowserService {
    private static final long REFRESH_MS = 2000;
    private static final String ROOT = "root", DASH = "dash", TRIPS = "trips";
    private static final String STYLE_BROWSABLE = "android.media.browse.CONTENT_STYLE_BROWSABLE_HINT";
    private static final String STYLE_PLAYABLE = "android.media.browse.CONTENT_STYLE_PLAYABLE_HINT";
    private static final String STYLE_SUPPORTED = "android.media.browse.CONTENT_STYLE_SUPPORTED";
    private static final int STYLE_LIST = 1, STYLE_GRID = 2;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private MediaSession session;
    private volatile JSONObject state;
    private volatile List<CarTiles.Tile> tiles = new ArrayList<>();
    private final Map<String, String> drawnKey = new HashMap<>();     // tile id -> what its picture shows
    private final Map<String, Long> artVersion = new HashMap<>();     // tile id -> picture address version
    private String lastSig = "";
    private volatile JSONArray trips = new JSONArray();
    private volatile long tripsAt;
    private final Map<String, String> tripDrawn = new HashMap<>();   // trip art name -> what it shows
    private final Map<String, Long> tripVer = new HashMap<>();
    private String currentKey = "";       // what the ongoing-trip card shows ("" = no trip running)
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            refresh();
            ui.postDelayed(this, REFRESH_MS);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        session = new MediaSession(this, "KushaqOBD");
        session.setCallback(new MediaSession.Callback() { });   // play requests (e.g. auto-resume) are ignored
        session.setPlaybackState(new PlaybackState.Builder()
                .setState(PlaybackState.STATE_STOPPED, 0, 0f).setActions(0).build());   // no Play button
        setSessionToken(session.getSessionToken());
        try {    // make sure the Bluetooth link + dashboard engine are running
            startForegroundService(new Intent(this, ObdService.class));
        } catch (Exception ignored) { }
        CarArt.init(this);
        drawTiles(CarTiles.from(null));
        ui.post(tick);
    }

    @Override
    public void onDestroy() {
        ui.removeCallbacks(tick);
        session.release();
        super.onDestroy();
    }

    @Override
    public BrowserRoot onGetRoot(String clientPackageName, int clientUid, Bundle rootHints) {
        // The phone's "resume media" controls ask for recent items: there is nothing to resume.
        if (rootHints != null && rootHints.getBoolean(BrowserRoot.EXTRA_RECENT)) return null;
        Bundle extras = new Bundle();
        extras.putBoolean(STYLE_SUPPORTED, true);
        extras.putInt(STYLE_BROWSABLE, STYLE_LIST);
        extras.putInt(STYLE_PLAYABLE, STYLE_LIST);
        return new BrowserRoot(ROOT, extras);
    }

    @Override
    public void onLoadChildren(String parentId, Result<List<MediaBrowser.MediaItem>> result) {
        List<MediaBrowser.MediaItem> out = new ArrayList<>();
        if (ROOT.equals(parentId)) {                        // the two tabs
            out.add(folder(DASH, "Dashboard", null, STYLE_GRID));
            out.add(folder(TRIPS, "Past trips", null, STYLE_GRID));
        } else if (DASH.equals(parentId)) {
            for (CarTiles.Tile t : tiles) {
                Long v = artVersion.get(t.id);
                out.add(new MediaBrowser.MediaItem(new MediaDescription.Builder()
                        .setMediaId("tile:" + t.id)
                        .setTitle(t.label)
                        .setSubtitle(t.caption)
                        .setIconUri(CarArtProvider.uri(t.id, v == null ? 0 : v))
                        .setExtras(style(STYLE_LIST))
                        .build(), MediaBrowser.MediaItem.FLAG_BROWSABLE));
            }
        } else if (parentId.startsWith("tile:")) {          // a tile's details
            String id = parentId.substring(5);
            if ("trip".equals(id)) {
                // Media screens have no buttons: opening this line starts / ends the trip.
                boolean active = ObdApi.tripActive(state);
                out.add(new MediaBrowser.MediaItem(new MediaDescription.Builder()
                        .setMediaId(active ? "act:end" : "act:start")
                        .setTitle(active ? "End trip" : "Start trip")
                        .setSubtitle(active ? "Tap to save this trip" : "Tap to start recording a new trip")
                        .build(), MediaBrowser.MediaItem.FLAG_BROWSABLE));
            }
            for (CarTiles.Tile t : tiles) {
                if (!t.id.equals(id)) continue;
                for (String[] row : t.details) out.add(info(parentId + ":" + row[0], row[1], row[0]));
            }
        } else if (parentId.startsWith("act:")) {
            boolean start = "act:start".equals(parentId);
            result.detach();
            new Thread(() -> {
                JSONObject s = ObdApi.state();
                boolean active = ObdApi.tripActive(s);
                String msg;
                if (start && active) msg = "A trip is already running";
                else if (!start && !active) msg = "No trip is running";
                else msg = (start ? ObdApi.startTrip() : ObdApi.endTrip())
                        ? (start ? "Trip started" : "Trip saved to Past trips") : "Couldn't reach the phone app";
                tripsAt = 0;                                   // reload Past trips next time
                List<MediaBrowser.MediaItem> r = new ArrayList<>();
                r.add(info(parentId + ":done", msg, "Go back to the dashboard"));
                result.sendResult(r);
                ui.post(() -> {
                    refresh();
                    notifyChildrenChanged("tile:trip");
                    notifyChildrenChanged(TRIPS);
                });
            }, "media-trip").start();
            return;
        } else if (TRIPS.equals(parentId)) {
            result.detach();
            new Thread(() -> {
                if (System.currentTimeMillis() - tripsAt > 15000) {
                    trips = ObdApi.trips();
                    tripsAt = System.currentTimeMillis();
                }
                result.sendResult(tripItems());
            }, "media-trips").start();
            return;
        } else if (parentId.startsWith("trip:")) {
            String id = parentId.substring(5);
            JSONObject t = "current".equals(id) ? ObdApi.currentTrip(state) : findTrip(id);
            if (t != null) {
                JSONObject s = t.optJSONObject("summary");
                String cur = s == null ? "" : s.optString("currency");
                Double cost = ObdApi.num(s, "cost");
                out.add(info(parentId + ":w", ObdApi.tripDay(t), ObdApi.ongoing(t) ? "Trip in progress" : "Date"));
                out.add(info(parentId + ":t", ObdApi.tripTimes(t), "Start – end"));
                out.add(info(parentId + ":d", ObdApi.tripDistance(t) + " km", "Distance covered"));
                out.add(info(parentId + ":e", ObdApi.tripEngine(t), "Engine running"));
                out.add(info(parentId + ":m", ObdApi.fmt(ObdApi.num(s, "avg_kmpl"), 1, false) + " km/L", "Mileage"));
                out.add(info(parentId + ":f", ObdApi.fmt(ObdApi.num(s, "fuel_l"), 2, false) + " L", "Fuel used"));
                out.add(info(parentId + ":c", cost == null ? "—" : cur + Math.round(cost), "Cost"));
                out.add(info(parentId + ":s", ObdApi.fmt(ObdApi.num(s, "max_speed"), 0, false) + " km/h", "Top speed"));
            } else {
                out.add(info(parentId + ":gone", "This trip has ended", "Go back to see it in Past trips"));
            }
        }
        result.sendResult(out);
    }

    /** Past trips tab: the running trip first, then saved trips, newest first. Call off the main thread. */
    private List<MediaBrowser.MediaItem> tripItems() {
        List<MediaBrowser.MediaItem> out = new ArrayList<>();
        List<JSONObject> list = new ArrayList<>();
        JSONObject cur = ObdApi.currentTrip(state);
        if (cur != null) list.add(cur);
        JSONArray a = trips;
        for (int i = 0; i < Math.min(a.length(), 20); i++) {
            JSONObject t = a.optJSONObject(i);
            if (t != null) list.add(t);
        }
        if (list.isEmpty()) {
            out.add(info("trips:none", "No trips yet", "Start a trip on the Trip tile"));
            return out;
        }
        for (JSONObject t : list) {
            String art = tripArt(t);
            Long v = tripVer.get(art);
            boolean on = ObdApi.ongoing(t);
            out.add(new MediaBrowser.MediaItem(new MediaDescription.Builder()
                    .setMediaId("trip:" + t.optString("id"))
                    .setTitle(new java.text.SimpleDateFormat("dd MMM", java.util.Locale.getDefault())
                            .format(new java.util.Date((long) (t.optDouble("started") * 1000))))
                    .setSubtitle(on ? "Ongoing" : ObdApi.clock(t.optDouble("started")))
                    .setIconUri(CarArtProvider.uri(art, v == null ? 0 : v))
                    .setExtras(style(STYLE_LIST))
                    .build(), MediaBrowser.MediaItem.FLAG_BROWSABLE));
        }
        return out;
    }

    /** Draws a trip's card if what it shows changed; returns the picture's name. */
    private String tripArt(JSONObject t) {
        String name = "trip_" + t.optString("id").replaceAll("[^0-9a-z]", "_");
        boolean on = ObdApi.ongoing(t);
        String day = ObdApi.tripDay(t), dist = ObdApi.tripDistance(t), times = ObdApi.tripTimes(t), eng = ObdApi.tripEngine(t);
        String key = day + "|" + dist + "|" + times + "|" + eng + "|" + on;
        synchronized (tripDrawn) {
            if (!key.equals(tripDrawn.get(name))) {
                CarArt.tripCard(this, name, day, dist, times, eng, on ? CarArt.GOOD : CarArt.MUTED);
                tripDrawn.put(name, key);
                Long v = tripVer.get(name);
                tripVer.put(name, v == null ? 1 : v + 1);
            }
        }
        return name;
    }

    /** Card text for the running trip ("" when none): changes about once a minute / every 100 m. */
    private static String currentLine(JSONObject cur) {
        return cur == null ? "" : ObdApi.tripDistance(cur) + "|" + ObdApi.tripEngine(cur) + "|" + cur.optDouble("started");
    }

    private JSONObject findTrip(String id) {
        JSONArray a = trips;
        for (int i = 0; i < a.length(); i++) {
            JSONObject t = a.optJSONObject(i);
            if (t != null && id.equals(t.optString("id"))) return t;
        }
        return null;
    }

    private static Bundle style(int childStyle) {
        Bundle b = new Bundle();
        b.putInt(STYLE_BROWSABLE, childStyle);
        b.putInt(STYLE_PLAYABLE, childStyle);
        return b;
    }

    private static MediaBrowser.MediaItem folder(String id, String title, String sub, int childStyle) {
        return new MediaBrowser.MediaItem(new MediaDescription.Builder()
                .setMediaId(id).setTitle(title).setSubtitle(sub).setExtras(style(childStyle)).build(),
                MediaBrowser.MediaItem.FLAG_BROWSABLE);
    }

    /** A read-only line (value as the title, what it is as the subtitle). */
    private static MediaBrowser.MediaItem info(String id, String value, String what) {
        return new MediaBrowser.MediaItem(new MediaDescription.Builder()
                .setMediaId(id).setTitle(value).setSubtitle(what).build(), MediaBrowser.MediaItem.FLAG_BROWSABLE);
    }

    // ------------------------------------------------------------------ refresh without flicker

    /** Redraws only the tiles whose value changed; returns true if anything visible changed. */
    private boolean drawTiles(List<CarTiles.Tile> next) {
        boolean changed = false;
        StringBuilder sig = new StringBuilder();
        for (CarTiles.Tile t : next) {
            sig.append(t.key()).append(t.caption).append(';');
            if (!t.key().equals(drawnKey.get(t.id))) {
                CarArt.tile(this, t.id, t.label, t.value, t.unit, t.accent, t.fill);
                drawnKey.put(t.id, t.key());
                Long v = artVersion.get(t.id);
                artVersion.put(t.id, v == null ? 1 : v + 1);
                changed = true;
            }
        }
        tiles = next;
        String s = sig.toString();
        if (!s.equals(lastSig)) {
            lastSig = s;
            changed = true;
        }
        return changed;
    }

    private void refresh() {
        new Thread(() -> {
            state = ObdApi.state();
            boolean changed;
            synchronized (drawnKey) {
                changed = drawTiles(CarTiles.from(state));
            }
            JSONObject cur = ObdApi.currentTrip(state);
            String line = currentLine(cur);
            boolean tripsChanged = !line.equals(currentKey);
            if (tripsChanged) {
                if (cur == null || currentKey.isEmpty()) tripsAt = 0;     // a trip started or ended: reload the list
                currentKey = line;
                if (cur != null) tripArt(cur);
            }
            ui.post(() -> {
                if (changed) notifyChildrenChanged(DASH);
                if (tripsChanged) {
                    notifyChildrenChanged(TRIPS);
                    notifyChildrenChanged("trip:current");
                }
            });
        }, "media-refresh").start();
    }
}
