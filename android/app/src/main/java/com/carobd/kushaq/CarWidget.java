package com.carobd.kushaq;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;

/** Home-screen widget: odometer, fuel level and average mileage. */
public class CarWidget extends AppWidgetProvider {
    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        PendingResult r = goAsync();
        new Thread(() -> { try { Widgets.refresh(c, true); } finally { r.finish(); } }, "widget").start();
    }
}
