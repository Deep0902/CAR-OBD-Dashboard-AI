package com.carobd.kushaq;

import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.car.app.CarContext;
import androidx.car.app.CarToast;
import androidx.car.app.Screen;
import androidx.car.app.constraints.ConstraintManager;
import androidx.car.app.model.Action;
import androidx.car.app.model.ActionStrip;
import androidx.car.app.model.CarIcon;
import androidx.car.app.model.GridItem;
import androidx.car.app.model.GridTemplate;
import androidx.car.app.model.ItemList;
import androidx.car.app.model.ListTemplate;
import androidx.car.app.model.Pane;
import androidx.car.app.model.PaneTemplate;
import androidx.car.app.model.Row;
import androidx.car.app.model.Template;
import androidx.core.graphics.drawable.IconCompat;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The full-screen Android Auto dashboard (Car App Library; shown when Android Auto accepts the app as
 * installed from Google Play). A grid of eight gauge tiles, with Start / End trip and Past trips at the
 * top right. No player, no Play button. Refreshes every 2 s, but only when a value actually changed,
 * and only the changed tile gets a new picture.
 */
public class CarDashScreen extends Screen implements DefaultLifecycleObserver {
    private static final long REFRESH_MS = 2000;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile JSONObject state;
    private volatile List<CarTiles.Tile> tiles;
    private final Map<String, String> drawnKey = new HashMap<>();
    private final Map<String, CarIcon> icons = new HashMap<>();
    private String lastSig = "";
    private boolean started;
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            refresh();
            ui.postDelayed(this, REFRESH_MS);
        }
    };

    CarDashScreen(@NonNull CarContext ctx) {
        super(ctx);
        CarArt.init(ctx);
        getLifecycle().addObserver(this);
    }

    @Override public void onStart(@NonNull LifecycleOwner owner) {
        if (!started) {
            started = true;
            try {    // make sure the Bluetooth link + dashboard engine are running
                getCarContext().startForegroundService(new Intent(getCarContext(), ObdService.class));
            } catch (Exception ignored) { }
        }
        ui.post(tick);
    }

    @Override public void onStop(@NonNull LifecycleOwner owner) {
        ui.removeCallbacks(tick);
    }

    private void refresh() {
        new Thread(() -> {
            JSONObject s = ObdApi.state();
            List<CarTiles.Tile> next = CarTiles.from(s);
            StringBuilder sig = new StringBuilder(ObdApi.tripActive(s) ? "T" : "-");
            synchronized (drawnKey) {
                for (CarTiles.Tile t : next) {
                    sig.append(t.key()).append(';');
                    if (!t.key().equals(drawnKey.get(t.id))) {
                        Bitmap b = CarArt.tileBitmap(t.label, t.value, t.unit, t.accent, t.fill);
                        icons.put(t.id, new CarIcon.Builder(IconCompat.createWithBitmap(b)).build());
                        drawnKey.put(t.id, t.key());
                    }
                }
            }
            state = s;
            tiles = next;
            String sg = sig.toString();
            if (!sg.equals(lastSig)) {
                lastSig = sg;
                ui.post(this::invalidate);
            }
        }, "car-refresh").start();
    }

    @NonNull
    @Override
    public Template onGetTemplate() {
        List<CarTiles.Tile> ts = tiles;
        GridTemplate.Builder g = new GridTemplate.Builder().setTitle("Kushaq OBD").setHeaderAction(Action.APP_ICON);
        if (ts == null) return g.setLoading(true).build();

        ItemList.Builder items = new ItemList.Builder();
        int limit = gridLimit(getCarContext(), 9);
        for (CarTiles.Tile t : ts) {
            if (limit-- <= 0) break;
            CarIcon icon = icons.get(t.id);
            GridItem.Builder gi = new GridItem.Builder().setTitle(t.label).setText(t.caption)
                    .setOnClickListener(() -> getScreenManager().push(new TileScreen(getCarContext(), t.id)));
            if (icon != null) gi.setImage(icon, GridItem.IMAGE_TYPE_LARGE);
            else gi.setLoading(true);
            items.addItem(gi.build());
        }
        boolean active = ObdApi.tripActive(state);
        Action trip = new Action.Builder()
                .setTitle(active ? "End trip" : "Start trip")
                .setOnClickListener(() -> new Thread(() -> {
                    boolean ok = active ? ObdApi.endTrip() : ObdApi.startTrip();
                    ui.post(() -> {
                        CarToast.makeText(getCarContext(), ok ? (active ? "Trip saved" : "Trip started")
                                : "Couldn't reach the phone app", CarToast.LENGTH_SHORT).show();
                        lastSig = "";          // redraw with the new trip state
                        refresh();
                    });
                }, "car-trip").start())
                .build();
        // Android Auto allows one titled button here; "Past trips" is the clock icon.
        Action history = new Action.Builder()
                .setIcon(new CarIcon.Builder(IconCompat.createWithResource(getCarContext(), R.drawable.ic_history)).build())
                .setOnClickListener(() -> getScreenManager().push(new TripsScreen(getCarContext())))
                .build();
        return g.setSingleList(items.build())
                .setActionStrip(new ActionStrip.Builder().addAction(trip).addAction(history).build())
                .build();
    }

    // ------------------------------------------------------------------ one tile, in detail

    static final class TileScreen extends Screen implements DefaultLifecycleObserver {
        private final String id;
        private final Handler ui = new Handler(Looper.getMainLooper());
        private volatile CarTiles.Tile tile;
        private String lastKey = "";
        private final Runnable tick = new Runnable() {
            @Override public void run() {
                new Thread(() -> {
                    for (CarTiles.Tile t : CarTiles.from(ObdApi.state())) {
                        if (!t.id.equals(id)) continue;
                        StringBuilder k = new StringBuilder();
                        for (String[] r : t.details) k.append(r[1]).append(';');
                        tile = t;
                        if (!k.toString().equals(lastKey)) {
                            lastKey = k.toString();
                            ui.post(TileScreen.this::invalidate);
                        }
                    }
                }, "car-tile").start();
                ui.postDelayed(this, REFRESH_MS);
            }
        };

        TileScreen(@NonNull CarContext ctx, String id) {
            super(ctx);
            this.id = id;
            getLifecycle().addObserver(this);
        }

        @Override public void onStart(@NonNull LifecycleOwner owner) { ui.post(tick); }
        @Override public void onStop(@NonNull LifecycleOwner owner) { ui.removeCallbacks(tick); }

        @NonNull
        @Override
        public Template onGetTemplate() {
            CarTiles.Tile t = tile;
            Pane.Builder p = new Pane.Builder();
            if (t == null) p.setLoading(true);
            else for (String[] r : t.details) p.addRow(new Row.Builder().setTitle(r[1]).addText(r[0]).build());
            return new PaneTemplate.Builder(p.build()).setTitle(t == null ? "…" : t.label)
                    .setHeaderAction(Action.BACK).build();
        }
    }

    // ------------------------------------------------------------------ past trips

    static int gridLimit(CarContext ctx, int fallback) {
        try {
            return ctx.getCarService(ConstraintManager.class).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_GRID);
        } catch (Exception e) {
            return fallback;
        }
    }

    static int listLimit(CarContext ctx, int fallback) {
        try {
            return ctx.getCarService(ConstraintManager.class).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST);
        } catch (Exception e) {
            return fallback;
        }
    }

    static final class TripsScreen extends Screen {
        private volatile JSONArray trips;

        TripsScreen(@NonNull CarContext ctx) {
            super(ctx);
            new Thread(() -> {
                JSONArray all = new JSONArray();
                JSONObject cur = ObdApi.currentTrip(ObdApi.state());       // the running trip first
                if (cur != null) all.put(cur);
                JSONArray saved = ObdApi.trips();
                for (int i = 0; i < saved.length(); i++) all.put(saved.opt(i));
                trips = all;
                new Handler(Looper.getMainLooper()).post(this::invalidate);
            }, "car-trips").start();
        }

        @NonNull
        @Override
        public Template onGetTemplate() {
            ListTemplate.Builder l = new ListTemplate.Builder().setTitle("Past trips").setHeaderAction(Action.BACK);
            JSONArray a = trips;
            if (a == null) return l.setLoading(true).build();
            ItemList.Builder items = new ItemList.Builder();
            if (a.length() == 0) {
                items.setNoItemsMessage("No trips yet. Tap Start trip on the dashboard before you drive.");
            }
            int max = Math.min(a.length(), listLimit(getCarContext(), 6));
            for (int i = 0; i < max; i++) {
                JSONObject t = a.optJSONObject(i);
                if (t == null) continue;
                // Wednesday | 09 Dec / 1:39 PM – 1:52 PM / 3.6 km · Engine 12 min
                items.addItem(new Row.Builder()
                        .setTitle(ObdApi.tripDay(t))
                        .addText(ObdApi.tripTimes(t))
                        .addText(ObdApi.tripDistance(t) + " km  ·  Engine " + ObdApi.tripEngine(t))
                        .setOnClickListener(() -> getScreenManager().push(new TripScreen(getCarContext(), t)))
                        .build());
            }
            return l.setSingleList(items.build()).build();
        }
    }

    static final class TripScreen extends Screen {
        private final JSONObject trip;

        TripScreen(@NonNull CarContext ctx, JSONObject trip) {
            super(ctx);
            this.trip = trip;
        }

        @NonNull
        @Override
        public Template onGetTemplate() {
            JSONObject s = trip.optJSONObject("summary");
            String cur = s == null ? "" : s.optString("currency");
            Double cost = ObdApi.num(s, "cost");
            Pane.Builder p = new Pane.Builder()
                    .addRow(new Row.Builder().setTitle(ObdApi.tripTimes(trip))
                            .addText(ObdApi.ongoing(trip) ? "Trip in progress" : "Start – end").build())
                    .addRow(new Row.Builder().setTitle(ObdApi.tripDistance(trip) + " km  ·  Engine " + ObdApi.tripEngine(trip))
                            .addText("Distance covered and engine running time").build())
                    .addRow(new Row.Builder().setTitle(ObdApi.fmt(ObdApi.num(s, "avg_kmpl"), 1, false) + " km/L  ·  "
                            + ObdApi.fmt(ObdApi.num(s, "fuel_l"), 2, false) + " L").addText("Mileage and fuel used").build())
                    .addRow(new Row.Builder().setTitle(cost == null ? "—" : cur + Math.round(cost)).addText("Fuel cost").build())
                    .addRow(new Row.Builder().setTitle(ObdApi.fmt(ObdApi.num(s, "max_speed"), 0, false) + " km/h  ·  "
                            + ObdApi.fmt(ObdApi.num(s, "max_rpm"), 0, true) + " rpm").addText("Top speed and highest rpm").build());
            return new PaneTemplate.Builder(p.build()).setTitle(ObdApi.tripDay(trip)).setHeaderAction(Action.BACK).build();
        }
    }
}
