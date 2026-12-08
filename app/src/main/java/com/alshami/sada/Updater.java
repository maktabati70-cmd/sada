package com.alshami.sada;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * تحديث صامت للواجهة: يقرأ version.json من مستودع GitHub، وإن وجد إصداراً أحدث
 * ينزّل index.html فقط ويطبّقه عند الفتح التالي. لا حاجة لتنزيل APK جديد.
 */
final class Updater {
    // غيّر هذا السطر إن كان اسم المستودع مختلفاً
    static final String BASE = "https://raw.githubusercontent.com/maktabati70-cmd/sada/main/app/src/main/assets/";
    static final int MAX = 5 * 1024 * 1024;

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("upd", Context.MODE_PRIVATE); }
    static File file(Context c) { File d = new File(c.getFilesDir(), "www"); d.mkdirs(); return new File(d, "index.html"); }

    static int bundled(Context c) {
        try (InputStream in = c.getAssets().open("version.json")) {
            byte[] b = new byte[4096]; int n = in.read(b);
            return new JSONObject(new String(b, 0, Math.max(n, 0), StandardCharsets.UTF_8)).getInt("v");
        } catch (Exception e) { return 0; }
    }

    static int currentVersion(Context c) {
        int b = bundled(c), l = prefs(c).getInt("v", 0);
        return file(c).exists() && l > b ? l : b;
    }

    static String startUrl(Context c) {
        File f = file(c);
        int l = prefs(c).getInt("v", 0);
        if (f.exists() && l > bundled(c)) return "file://" + f.getAbsolutePath();
        if (f.exists()) f.delete(); // نسخة APK الجديدة أحدث من التحديث المحفوظ
        return MainActivity.ASSET_HOME;
    }

    static void rollback(Context c) {
        file(c).delete();
        // نتجنب إعادة تنزيل نفس الإصدار المعطوب
        prefs(c).edit().putInt("bad", prefs(c).getInt("v", 0)).putInt("v", 0).apply();
    }

    /** يعيد: رقم الإصدار الجديد إن نُزّل، 0 إن لا جديد، -1 عند الخطأ */
    static int check(Context c) { return check(c, false); }

    static synchronized int check(Context c, boolean force) {
        try {
            long t = force ? System.currentTimeMillis() : System.currentTimeMillis() / 600000;
            JSONObject v = new JSONObject(Net.getText(BASE + "version.json?t=" + t, 64 * 1024));
            int rv = v.getInt("v");
            int have = Math.max(bundled(c), file(c).exists() ? prefs(c).getInt("v", 0) : 0);
            if (rv <= have) return 0;
            if (rv == prefs(c).getInt("bad", -1) && !force) return 0;
            String html = Net.getText(BASE + "index.html?v=" + rv + "&t=" + t, MAX);
            // فحص سلامة: بصمة SHA-256 إن وُجدت، ثم شكل الملف
            String sha = v.optString("sha256", "");
            if (!sha.isEmpty() && !sha.equalsIgnoreCase(sha256(html))) return -1;
            if (html.length() < 20000 || !html.startsWith("<!DOCTYPE html") || !html.contains("window.RADIOS") || !html.contains("A.ready")) return -1;
            File out = file(c), tmp = new File(out.getPath() + ".tmp");
            try (FileOutputStream os = new FileOutputStream(tmp)) { os.write(html.getBytes(StandardCharsets.UTF_8)); }
            if (!tmp.renameTo(out)) { tmp.delete(); return -1; }
            prefs(c).edit().putInt("v", rv).remove("bad").apply();
            return rv;
        } catch (Exception e) { return -1; }
    }

    static String sha256(String s) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte x : d) sb.append(String.format("%02x", x));
        return sb.toString();
    }
}
