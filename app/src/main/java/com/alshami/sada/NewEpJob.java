package com.alshami.sada;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * مهمة خلفية كل 6 ساعات تقريباً (والتطبيق مغلق):
 * 1) إشعار بالحلقات الجديدة في البودكستات المفضلة
 * 2) تنزيل تلقائي لأحدث حلقة على الواي فاي فقط
 */
public class NewEpJob extends JobService {
    static final int JOB_ID = 7007;

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("bg", Context.MODE_PRIVATE); }

    /** يُستدعى من التطبيق عند تغيّر المفضلة أو الإعدادات */
    static void configure(Context c, String favsJson, boolean notify, boolean autoDl) {
        prefs(c).edit().putString("favs", favsJson == null ? "[]" : favsJson).putBoolean("notify", notify).putBoolean("autoDl", autoDl).apply();
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (js == null) return;
        if (!notify && !autoDl) { js.cancel(JOB_ID); return; }
        for (JobInfo j : js.getAllPendingJobs()) if (j.getId() == JOB_ID) return; // مجدولة مسبقاً
        JobInfo.Builder b = new JobInfo.Builder(JOB_ID, new ComponentName(c, NewEpJob.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(6 * 60 * 60 * 1000L)
                .setPersisted(true);
        try { js.schedule(b.build()); } catch (Exception ignored) {}
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        new Thread(() -> {
            try { run(getApplicationContext()); } catch (Exception ignored) {}
            jobFinished(params, false);
        }).start();
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) { return true; }

    static class Ep { String id, t, u, img; }

    static void run(Context c) throws Exception {
        SharedPreferences p = prefs(c);
        boolean notify = p.getBoolean("notify", false), autoDl = p.getBoolean("autoDl", false);
        JSONArray favs = new JSONArray(p.getString("favs", "[]"));
        JSONObject seen = new JSONObject(p.getString("seen", "{}"));
        JSONObject tried = new JSONObject(p.getString("tried", "{}"));
        // بقايا تنزيلات انقطعت (أُوقفت المهمة أو انقطع النت) تأخذ مساحة بلا فائدة
        File[] parts = Downloader.dlDir(c).listFiles((d, n) -> n.endsWith(".part"));
        if (parts != null) for (File f : parts) if (System.currentTimeMillis() - f.lastModified() > 3600000L) f.delete();
        List<String[]> fresh = new ArrayList<>(); // [podName, epTitle, podId]
        boolean wifi = isUnmetered(c);
        int downloads = 0;
        for (int i = 0; i < favs.length() && i < 40; i++) {
            JSONObject f = favs.getJSONObject(i);
            String pid = f.optString("id"), name = f.optString("n");
            Ep e;
            try { e = latest(pid, f.optString("f")); } catch (Exception ex) { continue; }
            if (e == null) continue;
            String prev = seen.optString(pid, "");
            seen.put(pid, e.id);
            boolean isNew = !prev.isEmpty() && !prev.equals(e.id);
            if (isNew) fresh.add(new String[]{name, e.t, pid});
            // تنزيل تلقائي لأحدث حلقة (حتى 3 في كل مرة) على الواي فاي فقط
            // نعيد المحاولة في المرة القادمة إن فشل التنزيل (حتى 3 محاولات لنفس الحلقة)
            String id = Downloader.cleanId(e.id);
            if (autoDl && wifi && downloads < 3 && tried.optInt(id, 0) < 3) {
                if (Downloader.find(Downloader.dlDir(c), id) == null) {
                    tried.put(id, tried.optInt(id, 0) + 1);
                    JSONObject meta = new JSONObject().put("t", e.t).put("u", e.u).put("img", e.img)
                            .put("pod", new JSONObject().put("id", pid).put("n", name).put("img", f.optString("img")).put("f", f.optString("f")));
                    if (Downloader.downloadBg(c, id, e.u, meta.toString())) { downloads++; tried.put(id, 99); }
                    // نحفظ بعد كل تنزيل: قد يوقف النظام المهمة في أي لحظة
                    p.edit().putString("seen", seen.toString()).putString("tried", tried.toString()).apply(); // 99: لا نعيد تنزيلها إن حذفها المستخدم
                }
            }
        }
        // حتى لا يكبر السجل بلا حد
        if (tried.length() > 300) tried = new JSONObject();
        p.edit().putString("seen", seen.toString()).putString("tried", tried.toString()).apply();
        if (notify && !fresh.isEmpty()) notifyNew(c, fresh);
    }

    static boolean isUnmetered(Context c) {
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        return cm != null && cm.getActiveNetwork() != null && !cm.isActiveNetworkMetered();
    }

    /** أحدث حلقة: من دليل Apple للمعرّفات الرقمية، أو من خلاصة RSS مباشرة */
    static Ep latest(String pid, String feed) throws Exception {
        if (pid.matches("\\d{3,15}")) {
            JSONArray r = null;
            for (String cc : new String[]{"sa", "us"}) {
                try {
                    JSONObject d = new JSONObject(Net.getText("https://itunes.apple.com/lookup?id=" + pid + "&entity=podcastEpisode&limit=1&country=" + cc, 512 * 1024));
                    r = d.optJSONArray("results");
                    if (r != null && r.length() > 1) break;
                } catch (Exception ignored) {}
            }
            if (r == null) return null;
            for (int i = 0; i < r.length(); i++) {
                JSONObject x = r.getJSONObject(i);
                if (x.has("episodeUrl")) {
                    Ep e = new Ep();
                    e.id = String.valueOf(x.optLong("trackId"));
                    e.t = x.optString("trackName");
                    e.u = x.optString("episodeUrl");
                    e.img = x.optString("artworkUrl600", x.optString("artworkUrl160"));
                    return Net.okUrl(e.u) ? e : null;
                }
            }
            return null;
        }
        if (pid.startsWith("f") && Net.okUrl(feed)) {
            String xml = Net.getText(feed, 4 * 1024 * 1024);
            Matcher m = Pattern.compile("<item[\\s>][\\s\\S]*?</item>").matcher(xml);
            if (!m.find()) return null;
            String item = m.group();
            Matcher u = Pattern.compile("<enclosure[^>]*url=\"([^\"]+)\"").matcher(item);
            Matcher t = Pattern.compile("<title>(?:<!\\[CDATA\\[)?([\\s\\S]*?)(?:]]>)?</title>").matcher(item);
            if (!u.find()) return null;
            Ep e = new Ep();
            e.u = u.group(1).replace("&amp;", "&");
            e.t = t.find() ? t.group(1).trim() : "حلقة جديدة";
            e.id = "r" + jsHash(e.u); // نفس معرّف الواجهة
            e.img = "";
            return Net.okUrl(e.u) ? e : null;
        }
        return null;
    }

    /** نفس دالة hash في الواجهة (djb2 مع xor) */
    static String jsHash(String s) {
        int h = 5381;
        for (int i = 0; i < s.length(); i++) h = (h * 33) ^ s.charAt(i);
        return Long.toString(h & 0xFFFFFFFFL, 36);
    }

    static void notifyNew(Context c, List<String[]> fresh) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26)
            nm.createNotificationChannel(new NotificationChannel("new", "حلقات جديدة", NotificationManager.IMPORTANCE_DEFAULT));
        int n = 0;
        for (String[] f : fresh) {
            if (n++ >= 5) break;
            Intent open = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("openPod", f[2]);
            PendingIntent pi = PendingIntent.getActivity(c, 100 + n, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(c, "new") : new Notification.Builder(c);
            b.setSmallIcon(android.R.drawable.ic_media_play)
                    .setContentTitle("حلقة جديدة: " + f[0])
                    .setContentText(f[1])
                    .setStyle(new Notification.BigTextStyle().bigText(f[1]))
                    .setContentIntent(pi).setAutoCancel(true);
            nm.notify(("new" + f[2]).hashCode(), b.build());
        }
    }
}
