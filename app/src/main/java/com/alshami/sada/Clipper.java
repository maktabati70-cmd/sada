package com.alshami.sada;

import android.content.Intent;
import android.net.Uri;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * مقتطف صوتي: يقص جزءاً من حلقة MP3 بالبايتات (ملفات MP3 تُشغَّل من أي إطار)،
 * من الملف المحمّل إن وُجد أو بطلب جزئي (Range) من الخادم، ثم يشاركه.
 */
final class Clipper {
    static final long MAX = 4L * 1024 * 1024;

    static void clip(MainActivity a, String localPath, String url, double start, double end, double dur, String text) {
        new Thread(() -> {
            String st = "fail", msg = "تعذر إنشاء المقتطف";
            try {
                if (!(dur > 0) || !(end > start) || end - start > 61) throw new IOException("range");
                File out = ClipProvider.clipFile(a);
                File local = localPath == null || localPath.isEmpty() ? null : new File(localPath);
                if (local != null && local.exists() && local.getAbsolutePath().startsWith(a.getApplicationContext().getExternalFilesDir(null) + "")) {
                    long total = local.length(), from = (long) (total * start / dur), to = Math.min(total, (long) (total * end / dur));
                    if (to - from > MAX) to = from + MAX;
                    try (RandomAccessFile r = new RandomAccessFile(local, "r"); OutputStream os = new FileOutputStream(out)) {
                        r.seek(from);
                        byte[] b = new byte[65536];
                        long left = to - from;
                        int n;
                        while (left > 0 && (n = r.read(b, 0, (int) Math.min(b.length, left))) > 0) { os.write(b, 0, n); left -= n; }
                    }
                } else {
                    if (!Net.okUrl(url)) throw new IOException("url");
                    long total = totalLength(url);
                    long from = (long) (total * start / dur), to = Math.min(total - 1, (long) (total * end / dur));
                    if (to - from > MAX) to = from + MAX;
                    HttpURLConnection c = open(url, "bytes=" + from + "-" + to);
                    if (c.getResponseCode() != 206) { c.disconnect(); throw new IOException("no range"); }
                    try (InputStream in = c.getInputStream(); OutputStream os = new FileOutputStream(out)) {
                        byte[] b = new byte[65536];
                        long got = 0;
                        int n;
                        while ((n = in.read(b)) > 0 && got < MAX) { os.write(b, 0, n); got += n; }
                    } finally { c.disconnect(); }
                }
                if (out.length() < 2048) throw new IOException("small");
                a.runOnUiThread(() -> share(a, text));
                st = "ok"; msg = "";
            } catch (Exception e) {
                if ("no range".equals(e.getMessage())) msg = "خادم هذه الحلقة لا يسمح بالمقتطفات، نزّل الحلقة أولاً ثم جرّب";
            }
            a.js("window.__clip&&__clip(" + JSONObject.quote(st) + "," + JSONObject.quote(msg) + ")");
        }).start();
    }

    static void share(MainActivity a, String text) {
        Uri u = Uri.parse("content://" + ClipProvider.AUTH + "/sada-clip.mp3");
        Intent i = new Intent(Intent.ACTION_SEND).setType("audio/mpeg")
                .putExtra(Intent.EXTRA_STREAM, u)
                .putExtra(Intent.EXTRA_TEXT, text == null ? "" : text)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { a.startActivity(Intent.createChooser(i, "مشاركة المقتطف").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)); } catch (Exception ignored) {}
    }

    /** حجم الملف الكامل من ترويسة Content-Range */
    static long totalLength(String url) throws IOException {
        HttpURLConnection c = open(url, "bytes=0-0");
        try {
            String cr = c.getHeaderField("Content-Range");
            if (c.getResponseCode() == 206 && cr != null && cr.contains("/")) return Long.parseLong(cr.substring(cr.lastIndexOf('/') + 1).trim());
            throw new IOException("no range");
        } finally { c.disconnect(); }
    }

    /** اتصال بترويسة Range مع اتباع التحويلات يدوياً */
    static HttpURLConnection open(String url, String range) throws IOException {
        String u = url;
        for (int i = 0; i < 6; i++) {
            if (!Net.okUrl(u)) throw new IOException("scheme");
            HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent", "Sada/1.0 (Android podcast app)");
            c.setRequestProperty("Range", range);
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null) throw new IOException("redirect");
                u = new URL(new URL(u), loc).toString();
                continue;
            }
            return c;
        }
        throw new IOException("redirects");
    }
}
