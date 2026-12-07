package com.alshami.sada;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.Icon;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/**
 * خدمة التشغيل في الخلفية: إشعار وسائط بأزرار (يظهر عند الخروج من التطبيق وعلى شاشة القفل)،
 * أزرار السماعة والساعة والسيارة عبر MediaSession، ويبقى الإشعار عند الإيقاف المؤقت لتستأنف منه.
 */
public class PlayService extends Service {
    static PlayService inst;
    private PowerManager.WakeLock lock;
    private MediaSession ms;
    private String title = "", sub = "";
    private boolean playing = false, fg = false;
    private Bitmap big;

    @Override
    public void onCreate() {
        super.onCreate();
        inst = this;
        ms = new MediaSession(this, "sada");
        ms.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { ctl("play"); }
            @Override public void onPause() { ctl("pause"); }
            @Override public void onSkipToNext() { ctl("next"); }
            @Override public void onFastForward() { ctl("fwd"); }
            @Override public void onRewind() { ctl("back"); }
            @Override public void onStop() { ctl("pause"); }
        });
        ms.setActive(true);
    }

    /** يرسل الأمر لواجهة التطبيق؛ وإن كان التطبيق مغلقاً يفتحه ليستأنف */
    static void ctl(Context c, String cmd) {
        MainActivity a = MainActivity.inst;
        if (a != null) a.js("window.__ctl&&__ctl('" + cmd + "')");
        else if ("play".equals(cmd) || "toggle".equals(cmd)) {
            try {
                c.startActivity(new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("ctl", "resume"));
            } catch (Exception ignored) {}
        }
    }

    void ctl(String cmd) { ctl(this, cmd); }

    @Override
    public int onStartCommand(Intent in, int f, int id) {
        String act = in != null ? in.getAction() : null;
        if (act != null) {
            switch (act) {
                case "sada.FWD": ctl("fwd"); break;
                case "sada.BACK": ctl("back"); break;
                case "sada.NEXT": ctl("next"); break;
                case "sada.CLOSE": ctl("pause"); stopAll(); return START_NOT_STICKY;
                default: ctl("toggle");
            }
            // يجب أن تُظهر الخدمة إشعاراً إن بدأت للتو بأمر من الإشعار
            if (!fg && playing) show();
            return START_NOT_STICKY;
        }
        String t = in != null ? in.getStringExtra("t") : null;
        String p = in != null ? in.getStringExtra("p") : null;
        update(t, p, true);
        return START_NOT_STICKY;
    }

    /** تحديث الحالة (يُستدعى مباشرة من التطبيق) */
    void update(String t, String p, boolean on) {
        if (t != null) title = t;
        if (p != null) sub = p;
        playing = on;
        if (ms != null) {
            ms.setMetadata(new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, sub)
                    .build());
            ms.setPlaybackState(new PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                            | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_FAST_FORWARD | PlaybackState.ACTION_REWIND)
                    .setState(on ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                    .build());
        }
        show();
        SadaWidget.push(this, title, sub, on);
        if (on) {
            if (lock == null) {
                lock = ((PowerManager) getSystemService(POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sada:play");
                lock.acquire(6 * 60 * 60 * 1000L);
            }
        } else if (lock != null) {
            if (lock.isHeld()) lock.release();
            lock = null;
        }
    }

    private void show() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26)
            nm.createNotificationChannel(new NotificationChannel("play", "التشغيل", NotificationManager.IMPORTANCE_LOW));
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder nb = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, "play") : new Notification.Builder(this);
        if (big == null) try { big = BitmapFactory.decodeResource(getResources(), R.drawable.notif_art); } catch (Exception ignored) {}
        nb.setSmallIcon(playing ? android.R.drawable.ic_media_play : android.R.drawable.ic_media_pause)
                .setContentTitle(title == null || title.isEmpty() ? "صدى" : title)
                .setContentText(sub == null ? "" : sub)
                .setSubText(playing ? "يعمل الآن" : "متوقف مؤقتاً")
                .setContentIntent(pi).setOngoing(playing).setShowWhen(false)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setDeleteIntent(svc("sada.CLOSE"))
                .addAction(action("sada.BACK", android.R.drawable.ic_media_rew, "رجوع 15"))
                .addAction(action("sada.TOGGLE", playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play, playing ? "إيقاف" : "تشغيل"))
                .addAction(action("sada.FWD", android.R.drawable.ic_media_ff, "تقديم 30"))
                .addAction(action("sada.NEXT", android.R.drawable.ic_media_next, "التالية"))
                .setStyle(new Notification.MediaStyle().setMediaSession(ms.getSessionToken()).setShowActionsInCompactView(0, 1, 2));
        if (big != null) nb.setLargeIcon(big);
        Notification n = nb.build();
        try {
            if (playing) {
                if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
                else startForeground(1, n);
                fg = true;
            } else {
                // عند الإيقاف: يبقى الإشعار (يمكن سحبه) لتستأنف منه
                if (fg) { stopForeground(STOP_FOREGROUND_DETACH); fg = false; }
                nm.notify(1, n);
            }
        } catch (Exception e) {
            nm.notify(1, n);
        }
    }

    private PendingIntent svc(String a) {
        Intent i = new Intent(this, PlayService.class).setAction(a);
        return PendingIntent.getService(this, a.hashCode(), i, PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification.Action action(String a, int icon, String t) {
        return new Notification.Action.Builder(Icon.createWithResource(this, icon), t, svc(a)).build();
    }

    void stopAll() {
        playing = false;
        SadaWidget.push(this, title, sub, false);
        try { stopForeground(STOP_FOREGROUND_REMOVE); } catch (Exception ignored) {}
        getSystemService(NotificationManager.class).cancel(1);
        stopSelf();
    }

    @Override
    public void onDestroy() {
        if (lock != null && lock.isHeld()) lock.release();
        lock = null;
        if (ms != null) { ms.setActive(false); ms.release(); ms = null; }
        if (inst == this) inst = null;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent i) { return null; }
}
