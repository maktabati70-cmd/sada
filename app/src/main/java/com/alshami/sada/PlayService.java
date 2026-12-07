package com.alshami.sada;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/** خدمة أمامية تبقي التشغيل حياً والشاشة مطفأة، مع أزرار تحكم في الإشعار */
public class PlayService extends Service {
    private PowerManager.WakeLock lock;

    @Override
    public int onStartCommand(Intent in, int f, int id) {
        String act = in != null ? in.getAction() : null;
        if (act != null) {
            MainActivity a = MainActivity.inst;
            if (a != null) {
                String c = "toggle";
                if ("sada.FWD".equals(act)) c = "fwd";
                else if ("sada.BACK".equals(act)) c = "back";
                a.js("window.__ctl&&__ctl('" + c + "')");
            }
            return START_NOT_STICKY;
        }
        String t = in != null ? in.getStringExtra("t") : "";
        String p = in != null ? in.getStringExtra("p") : "";
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26)
            nm.createNotificationChannel(new NotificationChannel("play", "التشغيل", NotificationManager.IMPORTANCE_LOW));
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder nb = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, "play") : new Notification.Builder(this);
        nb.setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(t == null || t.isEmpty() ? "صدى" : t)
                .setContentText(p == null ? "" : p)
                .setContentIntent(pi).setOngoing(true).setShowWhen(false)
                .addAction(action("sada.BACK", android.R.drawable.ic_media_rew, "رجوع 15"))
                .addAction(action("sada.TOGGLE", android.R.drawable.ic_media_pause, "إيقاف/تشغيل"))
                .addAction(action("sada.FWD", android.R.drawable.ic_media_ff, "تقديم 30"))
                .setStyle(new Notification.MediaStyle().setShowActionsInCompactView(0, 1, 2));
        Notification n = nb.build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        else startForeground(1, n);
        if (lock == null) {
            lock = ((PowerManager) getSystemService(POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sada:play");
            lock.acquire(6 * 60 * 60 * 1000L);
        }
        return START_NOT_STICKY;
    }

    private Notification.Action action(String a, int icon, String title) {
        Intent i = new Intent(this, PlayService.class).setAction(a);
        PendingIntent pi = PendingIntent.getService(this, a.hashCode(), i, PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Action.Builder(Icon.createWithResource(this, icon), title, pi).build();
    }

    @Override
    public void onDestroy() {
        if (lock != null && lock.isHeld()) lock.release();
        lock = null;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent i) { return null; }
}
