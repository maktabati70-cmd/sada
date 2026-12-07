package com.alshami.sada;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.widget.RemoteViews;

/** ويدجت الشاشة الرئيسية: آخر ما استمعت إليه، مع تشغيل/إيقاف ورجوع 15 ثانية */
public class SadaWidget extends AppWidgetProvider {
    static final String TOGGLE = "com.alshami.sada.W_TOGGLE", BACK = "com.alshami.sada.W_BACK";

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("widget", Context.MODE_PRIVATE); }

    /** يُستدعى من خدمة التشغيل عند كل تغيّر */
    static void push(Context c, String title, String sub, boolean playing) {
        prefs(c).edit().putString("t", title == null ? "" : title).putString("s", sub == null ? "" : sub).putBoolean("p", playing).apply();
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        int[] ids = m.getAppWidgetIds(new ComponentName(c, SadaWidget.class));
        if (ids != null && ids.length > 0) for (int id : ids) m.updateAppWidget(id, views(c));
    }

    static void refresh(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        int[] ids = m.getAppWidgetIds(new ComponentName(c, SadaWidget.class));
        if (ids != null && ids.length > 0) for (int id : ids) m.updateAppWidget(id, views(c));
    }

    static RemoteViews views(Context c) {
        SharedPreferences p = prefs(c);
        String t = p.getString("t", ""), s = p.getString("s", "");
        boolean playing = p.getBoolean("p", false);
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget);
        v.setTextViewText(R.id.w_title, t.isEmpty() ? "صدى - اضغط للاستماع" : t);
        v.setTextViewText(R.id.w_sub, s.isEmpty() ? "البودكست العربي" : s);
        v.setImageViewResource(R.id.w_play, playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play);
        PendingIntent open = PendingIntent.getActivity(c, 10, new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE);
        v.setOnClickPendingIntent(R.id.w_root, open);
        // إن كان التطبيق مغلقاً يفتحه زر التشغيل ليستأنف (فتح نشاط من الويدجت مسموح دائماً)
        if (MainActivity.inst != null) v.setOnClickPendingIntent(R.id.w_play, self(c, TOGGLE, 11));
        else v.setOnClickPendingIntent(R.id.w_play, PendingIntent.getActivity(c, 13,
                new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("ctl", "resume"), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        v.setOnClickPendingIntent(R.id.w_back, self(c, BACK, 12));
        return v;
    }

    static PendingIntent self(Context c, String action, int code) {
        Intent i = new Intent(c, SadaWidget.class).setAction(action);
        return PendingIntent.getBroadcast(c, code, i, PendingIntent.FLAG_IMMUTABLE);
    }

    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        for (int id : ids) m.updateAppWidget(id, views(c));
    }

    @Override
    public void onReceive(Context c, Intent in) {
        super.onReceive(c, in);
        String a = in.getAction();
        if (TOGGLE.equals(a)) PlayService.ctl(c, "toggle");
        else if (BACK.equals(a)) PlayService.ctl(c, "back");
    }
}
