package com.alshami.sada;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** تنزيل الحلقات (دائم) والحفظ المؤقت للحلقة الجارية (لضمان الاستمرار عند الانقطاع) */
final class Downloader {
    static final long MAX = 700L * 1024 * 1024;
    static final ExecutorService dlPool = Executors.newFixedThreadPool(2);
    static final ExecutorService cachePool = Executors.newSingleThreadExecutor();
    static final Map<String, Boolean> cancel = new ConcurrentHashMap<>();
    static volatile String cachingId = null;

    static String cleanId(String id) {
        String s = id == null ? "" : id.replaceAll("[^A-Za-z0-9_-]", "");
        return s.length() > 40 ? s.substring(0, 40) : s;
    }

    static File dlDir(Context c) {
        File d = new File(c.getExternalFilesDir(null) != null ? c.getExternalFilesDir(null) : c.getFilesDir(), "episodes");
        d.mkdirs();
        return d;
    }

    static File cacheDir(Context c) { File d = new File(c.getCacheDir(), "aud"); d.mkdirs(); return d; }

    static File find(File dir, String id) {
        if (id.isEmpty()) return null;
        File[] fs = dir.listFiles((d, n) -> n.startsWith(id + ".") && !n.endsWith(".part") && !n.endsWith(".json"));
        return fs == null || fs.length == 0 ? null : fs[0];
    }

    static File cachedFile(Context c, String id) { return find(cacheDir(c), id); }

    static List<String> downloadedIds(Context c) {
        List<String> l = new ArrayList<>();
        File[] fs = dlDir(c).listFiles();
        if (fs != null) for (File f : fs) {
            String n = f.getName();
            if (!n.endsWith(".part") && !n.endsWith(".json") && n.contains(".")) l.add(n.substring(0, n.indexOf('.')));
        }
        return l;
    }

    static String ext(String url) {
        String p = url.toLowerCase().split("[?#]")[0];
        for (String e : new String[]{"mp3", "m4a", "aac", "ogg", "opus", "wav", "mp4"})
            if (p.endsWith("." + e)) return e;
        return "mp3";
    }

    static void delete(Context c, String id) {
        File f = find(dlDir(c), id);
        if (f != null) f.delete();
        new File(dlDir(c), id + ".json").delete();
    }

    /** تنزيل في الخلفية (من المهمة المجدولة) مع ملف بيانات جانبي تقرؤه الواجهة لاحقاً */
    static boolean downloadBg(Context c, String id, String url, String metaJson) {
        if (id.isEmpty() || !Net.okUrl(url)) return false;
        try {
            File out = new File(dlDir(c), id + "." + ext(url));
            fetchTo(url, out, id, null);
            try (FileOutputStream os = new FileOutputStream(new File(dlDir(c), id + ".json"))) {
                os.write(metaJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            return true;
        } catch (Exception e) { return false; }
    }

    /** بيانات حلقة نُزّلت في الخلفية: {t,u,img,pod} */
    static String readMeta(Context c, String id) {
        File f = new File(dlDir(c), id + ".json");
        if (!f.exists() || f.length() > 64 * 1024) return "";
        try (InputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int n = 0, r;
            while (n < b.length && (r = in.read(b, n, b.length - n)) > 0) n += r;
            return new String(b, 0, n, java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception e) { return ""; }
    }

    static void cancelDl(String id) { if (cancel.containsKey(id)) cancel.put(id, true); }

    static void cancelCache() { String c = cachingId; if (c != null) cancel.put(c, true); }

    static void cancelAll() { for (String k : cancel.keySet()) cancel.put(k, true); cachingId = null; }

    /** ينزّل إلى ملف مؤقت ثم يعيد التسمية عند الاكتمال */
    static long fetchTo(String url, File out, String id, Progress p) throws Exception {
        File part = new File(out.getPath() + ".part");
        HttpURLConnection con = Net.open(url);
        long total = con.getContentLengthLong(), got = 0;
        if (total > MAX) { con.disconnect(); throw new Exception("too big"); }
        try (InputStream in = con.getInputStream(); OutputStream os = new FileOutputStream(part)) {
            byte[] b = new byte[65536];
            int n, last = -1;
            while ((n = in.read(b)) > 0) {
                if (Boolean.TRUE.equals(cancel.get(id))) throw new Exception("cancel");
                os.write(b, 0, n);
                got += n;
                if (got > MAX) throw new Exception("too big");
                if (p != null && total > 0) {
                    int pc = (int) (got * 100 / total);
                    if (pc != last) { last = pc; p.on(pc); }
                }
            }
        } catch (Exception e) {
            part.delete();
            throw e;
        } finally { con.disconnect(); }
        if (got < 1024) { part.delete(); throw new Exception("empty"); }
        if (!part.renameTo(out)) { part.delete(); throw new Exception("rename"); }
        return got;
    }

    interface Progress { void on(int pc); }

    static void download(MainActivity a, String id, String url, String title) {
        if (id.isEmpty() || !Net.okUrl(url)) { a.js("__dl(" + JSONObject.quote(id) + ",0,'fail','',0,false)"); return; }
        Context c = a.getApplicationContext();
        cancel.put(id, false);
        dlPool.execute(() -> {
            String q = JSONObject.quote(id);
            try {
                File out = new File(dlDir(c), id + "." + ext(url));
                // إن كانت الحلقة محفوظة مؤقتاً ننسخها بدل تنزيلها مرة ثانية (توفير بيانات)
                File cf = cachedFile(c, id);
                long size;
                if (cf != null) { copy(cf, out); size = out.length(); }
                else size = fetchTo(url, out, id, pc -> a.js("__dl(" + q + "," + pc + ",'progress','',0,false)"));
                boolean pub = savePublic(c, out, title);
                a.js("__dl(" + q + ",100,'done'," + JSONObject.quote(out.getAbsolutePath()) + "," + size + "," + pub + ")");
            } catch (Exception e) {
                String st = "cancel".equals(e.getMessage()) ? "cancel" : "fail";
                a.js("__dl(" + q + ",0,'" + st + "','',0,false)");
            } finally { cancel.remove(id); }
        });
    }

    static void cache(MainActivity a, String id, String url) {
        if (id.isEmpty() || !Net.okUrl(url) || id.equals(cachingId)) return;
        Context c = a.getApplicationContext();
        if (cachedFile(c, id) != null || find(dlDir(c), id) != null) return;
        if (cachingId != null) cancel.put(cachingId, true); // نحفظ الحلقة الجارية فقط
        cachingId = id;
        cancel.put(id, false);
        cachePool.execute(() -> {
            try {
                if (!id.equals(cachingId)) return;
                trimCache(c);
                File out = new File(cacheDir(c), id + "." + ext(url));
                fetchTo(url, out, id, null);
                a.js("window.__cache&&__cache(" + JSONObject.quote(id) + "," + JSONObject.quote(out.getAbsolutePath()) + ")");
            } catch (Exception ignored) {
            } finally {
                cancel.remove(id);
                if (id.equals(cachingId)) cachingId = null;
            }
        });
    }

    /** يبقي آخر 5 حلقات مؤقتة فقط */
    static void trimCache(Context c) {
        File[] fs = cacheDir(c).listFiles();
        if (fs == null) return;
        Arrays.sort(fs, (x, y) -> Long.compare(y.lastModified(), x.lastModified()));
        for (int i = 0; i < fs.length; i++) if (i >= 5 || fs[i].getName().endsWith(".part")) fs[i].delete();
    }

    static void copy(File src, File dst) throws Exception {
        try (InputStream in = new FileInputStream(src); OutputStream os = new FileOutputStream(dst)) {
            byte[] b = new byte[65536]; int n;
            while ((n = in.read(b)) > 0) os.write(b, 0, n);
        }
    }

    /** نسخة في مجلد الموسيقى/Sada ليراها المستخدم في مشغّل الهاتف (أندرويد 10 فأحدث) */
    static boolean savePublic(Context c, File f, String title) {
        if (Build.VERSION.SDK_INT < 29) return false;
        String name = (title == null ? "episode" : title).replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", " ").trim();
        if (name.isEmpty()) name = "episode";
        if (name.length() > 90) name = name.substring(0, 90);
        String e = f.getName().substring(f.getName().lastIndexOf('.') + 1);
        ContentResolver cr = c.getContentResolver();
        ContentValues v = new ContentValues();
        v.put(MediaStore.Audio.Media.DISPLAY_NAME, name + "." + e);
        v.put(MediaStore.Audio.Media.TITLE, name);
        v.put(MediaStore.Audio.Media.MIME_TYPE, e.equals("m4a") || e.equals("mp4") ? "audio/mp4" : e.equals("ogg") || e.equals("opus") ? "audio/ogg" : e.equals("aac") ? "audio/aac" : e.equals("wav") ? "audio/wav" : "audio/mpeg");
        v.put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/Sada");
        v.put(MediaStore.Audio.Media.IS_PENDING, 1);
        Uri u = null;
        try {
            u = cr.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, v);
            if (u == null) return false;
            try (InputStream in = new FileInputStream(f); OutputStream os = cr.openOutputStream(u)) {
                byte[] b = new byte[65536]; int n;
                while ((n = in.read(b)) > 0) os.write(b, 0, n);
            }
            v.clear();
            v.put(MediaStore.Audio.Media.IS_PENDING, 0);
            cr.update(u, v, null, null);
            return true;
        } catch (Exception ex) {
            if (u != null) try { cr.delete(u, null, null); } catch (Exception ignored) {}
            return false;
        }
    }
}
