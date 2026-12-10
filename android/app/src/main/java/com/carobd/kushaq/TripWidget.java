package com.carobd.kushaq;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;

/** Home-screen widget: is a trip running? If so, End trip right from the widget. */
public class TripWidget extends AppWidgetProvider {
    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        PendingResult r = goAsync();
        new Thread(() -> { try { Widgets.refresh(c, true); } finally { r.finish(); } }, "widget").start();
    }

    @Override
    public void onReceive(Context c, Intent i) {
        if (Widgets.ACTION_END_TRIP.equals(i.getAction())) {
            PendingResult r = goAsync();
            new Thread(() -> {
                try { ObdApi.endTrip(); Widgets.refresh(c, true); } finally { r.finish(); }
            }, "widget-end").start();
            return;
        }
        super.onReceive(c, i);
    }
}
