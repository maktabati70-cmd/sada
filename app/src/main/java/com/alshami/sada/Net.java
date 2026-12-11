package com.alshami.sada;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

final class Net {
    static boolean okUrl(String u) {
        if (u == null || u.length() > 4000) return false;
        String l = u.toLowerCase();
        return l.startsWith("https://") || l.startsWith("http://");
    }

    /** يفتح اتصالاً ويتبع التحويلات بين http و https (HttpURLConnection لا يفعلها وحده) */
    static HttpURLConnection open(String url) throws IOException {
        String u = url;
        for (int i = 0; i < 6; i++) {
            if (!okUrl(u)) throw new IOException("scheme");
            HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            // يوتيوب يعطي صفحة مختلفة (بلا بيانات النتائج) لمعرّف متصفح غير معروف
            if (u.contains("youtube.com/")) {
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36");
                c.setRequestProperty("Accept-Language", "ar,en;q=0.8");
                c.setRequestProperty("Cookie", "CONSENT=YES+1; SOCS=CAI");
            } else c.setRequestProperty("User-Agent", "Sada/1.0 (Android podcast app)");
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null) throw new IOException("redirect");
                u = new URL(new URL(u), loc).toString();
                continue;
            }
            if (code >= 400) { c.disconnect(); throw new IOException("http " + code); }
            return c;
        }
        throw new IOException("too many redirects");
    }

    static String getText(String url, int max) throws IOException {
        HttpURLConnection c = open(url);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[16384];
            int n, total = 0;
            while ((n = in.read(b)) > 0) {
                total += n;
                if (total > max) throw new IOException("too big");
                bo.write(b, 0, n);
            }
            return new String(bo.toByteArray(), StandardCharsets.UTF_8);
        } finally { c.disconnect(); }
    }
}
