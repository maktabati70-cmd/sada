package com.alshami.sada;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * وسيط صوت محلي (127.0.0.1 فقط، برمز سري) يعيد بث الحلقات مع ترويسة CORS،
 * حتى يستطيع نمط "صوت أوضح" معالجة الصوت دون أن تصبح الحلقة صامتة.
 * يدعم التقديم (Range) والملفات المنزّلة وقوائم HLS.
 */
final class LocalProxy {
    private static ServerSocket server;
    private static String token;
    private static Context app;
    private static final ExecutorService pool = Executors.newCachedThreadPool(r -> { Thread t = new Thread(r, "sada-proxy"); t.setDaemon(true); return t; });

    /** يشغّل الوسيط عند أول طلب ويعيد عنوانه، أو "" عند الفشل */
    static synchronized String base(Context c) {
        try {
            if (server == null || server.isClosed()) {
                app = c.getApplicationContext();
                byte[] b = new byte[16]; new SecureRandom().nextBytes(b);
                StringBuilder s = new StringBuilder(); for (byte x : b) s.append(String.format(Locale.US, "%02x", x));
                token = s.toString();
                server = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
                final ServerSocket ss = server;
                pool.execute(() -> {
                    while (!ss.isClosed()) {
                        try { Socket so = ss.accept(); so.setSoTimeout(30000); pool.execute(() -> serve(so)); } catch (Exception e) { if (ss.isClosed()) return; }
                    }
                });
            }
            return "http://127.0.0.1:" + server.getLocalPort() + "/" + token + "/";
        } catch (Exception e) { return ""; }
    }

    private static String enc(String s) { try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return ""; } }

    private static void serve(Socket so) {
        try (Socket s = so; InputStream in = s.getInputStream(); OutputStream out = s.getOutputStream()) {
            BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.ISO_8859_1));
            String line = r.readLine();
            if (line == null) return;
            String[] rl = line.split(" ");
            String range = null, h;
            while ((h = r.readLine()) != null && !h.isEmpty()) {
                int i = h.indexOf(':');
                if (i > 0 && h.substring(0, i).trim().equalsIgnoreCase("range")) range = h.substring(i + 1).trim();
            }
            if (rl.length < 2) return;
            if ("OPTIONS".equals(rl[0])) { head(out, 204, "No Content", null, -1, null); return; }
            String path = rl[1];
            String pre = "/" + token + "/";
            if (token == null || !path.startsWith(pre)) { head(out, 403, "Forbidden", null, 0, null); return; }
            String rest = path.substring(pre.length());
            int q = rest.indexOf("?x=");
            if (q < 0) { head(out, 400, "Bad Request", null, 0, null); return; }
            String kind = rest.substring(0, q), arg = URLDecoder.decode(rest.substring(q + 3), "UTF-8");
            if ("f".equals(kind)) file(out, arg, range);
            else if ("u".equals(kind)) remote(out, arg, range);
            else head(out, 400, "Bad Request", null, 0, null);
        } catch (Exception ignored) {}
    }

    private static void head(OutputStream out, int code, String msg, String type, long len, String extra) throws Exception {
        StringBuilder b = new StringBuilder("HTTP/1.1 ").append(code).append(' ').append(msg).append("\r\n")
                .append("Access-Control-Allow-Origin: *\r\nAccess-Control-Allow-Headers: Range\r\n")
                .append("Access-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges\r\nConnection: close\r\n");
        if (type != null) b.append("Content-Type: ").append(type).append("\r\n");
        if (len >= 0) b.append("Content-Length: ").append(len).append("\r\n");
        if (extra != null) b.append(extra);
        out.write(b.append("\r\n").toString().getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
    }

    /** ملف منزّل أو مخزّن: داخل مجلدات التطبيق فقط */
    private static void file(OutputStream out, String p, String range) throws Exception {
        if (p.startsWith("file://")) p = p.substring(7);
        File f = new File(p).getCanonicalFile();
        String fp = f.getPath();
        boolean ok = fp.startsWith(Downloader.dlDir(app).getCanonicalPath() + File.separator)
                || fp.startsWith(app.getCacheDir().getCanonicalPath() + File.separator)
                || fp.startsWith(app.getFilesDir().getCanonicalPath() + File.separator);
        if (!ok || !f.isFile()) { head(out, 404, "Not Found", null, 0, null); return; }
        long total = f.length(), a = 0, z = total - 1;
        boolean part = false;
        if (range != null && range.startsWith("bytes=")) {
            String[] se = range.substring(6).split("-", 2);
            try {
                if (!se[0].isEmpty()) a = Long.parseLong(se[0].trim());
                if (se.length > 1 && !se[1].trim().isEmpty()) z = Math.min(total - 1, Long.parseLong(se[1].trim()));
                part = true;
            } catch (NumberFormatException ignored) {}
        }
        if (a > z || a >= total) { head(out, 416, "Range Not Satisfiable", null, 0, "Content-Range: bytes */" + total + "\r\n"); return; }
        String n = f.getName().toLowerCase(Locale.US);
        String type = n.endsWith(".m4a") || n.endsWith(".mp4") ? "audio/mp4" : n.endsWith(".ogg") || n.endsWith(".opus") ? "audio/ogg" : n.endsWith(".aac") ? "audio/aac" : "audio/mpeg";
        long len = z - a + 1;
        head(out, part ? 206 : 200, part ? "Partial Content" : "OK", type, len,
                "Accept-Ranges: bytes\r\n" + (part ? "Content-Range: bytes " + a + "-" + z + "/" + total + "\r\n" : ""));
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            raf.seek(a);
            byte[] b = new byte[65536];
            while (len > 0) {
                int k = raf.read(b, 0, (int) Math.min(b.length, len));
                if (k <= 0) break;
                out.write(b, 0, k); len -= k;
            }
        }
    }

    /** رابط على الإنترنت: نمرّر Range ونتابع التحويلات (حتى http إلى https) */
    private static void remote(OutputStream out, String u, String range) throws Exception {
        if (!Net.okUrl(u)) { head(out, 400, "Bad Request", null, 0, null); return; }
        HttpURLConnection c = null;
        for (int hop = 0; hop < 6; hop++) {
            c = (HttpURLConnection) new URL(u).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(15000); c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent", "Sada/1.0 (Android podcast app)");
            if (range != null) c.setRequestProperty("Range", range);
            int code = c.getResponseCode();
            if (code >= 300 && code < 400 && c.getHeaderField("Location") != null) {
                u = new URL(new URL(u), c.getHeaderField("Location")).toString();
                c.disconnect();
                if (!Net.okUrl(u)) { head(out, 400, "Bad Request", null, 0, null); return; }
                continue;
            }
            break;
        }
        int code = c.getResponseCode();
        String type = c.getContentType();
        boolean hls = (type != null && type.toLowerCase(Locale.US).contains("mpegurl")) || u.toLowerCase(Locale.US).split("\\?")[0].endsWith(".m3u8");
        InputStream body = code >= 400 ? c.getErrorStream() : c.getInputStream();
        try {
            if (hls && code < 400) {
                // قائمة HLS: نحوّل كل رابط فيها إلى رابط عبر الوسيط
                StringBuilder sb = new StringBuilder();
                BufferedReader br = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8));
                String l; String base = base(app);
                while ((l = br.readLine()) != null) {
                    String t = l.trim();
                    if (!t.isEmpty() && !t.startsWith("#")) l = base + "u?x=" + enc(new URL(new URL(u), t).toString());
                    else if (t.startsWith("#") && t.contains("URI=\"")) {
                        int i = l.indexOf("URI=\"") + 5, j = l.indexOf('"', i);
                        if (j > i) l = l.substring(0, i) + base + "u?x=" + enc(new URL(new URL(u), l.substring(i, j)).toString()) + l.substring(j);
                    }
                    sb.append(l).append('\n');
                }
                byte[] b = sb.toString().getBytes(StandardCharsets.UTF_8);
                head(out, 200, "OK", "application/vnd.apple.mpegurl", b.length, null);
                out.write(b); out.flush();
                return;
            }
            long len = c.getContentLengthLong();
            String cr = c.getHeaderField("Content-Range"), ar = c.getHeaderField("Accept-Ranges");
            head(out, code, code == 206 ? "Partial Content" : code < 400 ? "OK" : "Error", type == null ? "audio/mpeg" : type, len,
                    (cr != null ? "Content-Range: " + cr + "\r\n" : "") + (ar != null ? "Accept-Ranges: " + ar + "\r\n" : ""));
            if (body == null) return;
            byte[] b = new byte[32768]; int k;
            while ((k = body.read(b)) > 0) out.write(b, 0, k);
            out.flush();
        } finally {
            try { if (body != null) body.close(); } catch (Exception ignored) {}
            c.disconnect();
        }
    }
}
