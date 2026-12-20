package com.alshami.sada;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.TrafficStats;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    static final String ASSET_HOME = "file:///android_asset/index.html";
    String HOME = ASSET_HOME;
    static MainActivity inst;
    WebView web;
    final Handler ui = new Handler(Looper.getMainLooper());
    final ExecutorService pool = Executors.newFixedThreadPool(4);
    AudioManager am;
    AudioFocusRequest focusReq;
    boolean hasFocus = false;
    volatile long startedAt = 0;
    boolean webFocus = false; // هل يدير المتصفح الداخلي تركيز الصوت بنفسه على هذا الجهاز
    long focusAt = 0;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        inst = this;
        getWindow().setStatusBarColor(Color.parseColor("#0C0D11"));
        getWindow().setNavigationBarColor(Color.parseColor("#0C0D11"));
        if (Build.VERSION.SDK_INT >= 33)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        am = (AudioManager) getSystemService(AUDIO_SERVICE);
        webFocus = getSharedPreferences("app", MODE_PRIVATE).getBoolean("webFocus", false);

        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#0C0D11"));
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        // ملفات التطبيق فقط: تشغيل الحلقات المحمّلة. لا وصول من الصفحة لقراءة ملفات أخرى عبر JS
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(false);
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        s.setGeolocationEnabled(false);
        s.setSupportMultipleWindows(false);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        web.addJavascriptInterface(new Bridge(), "Android");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                openExternal(r.getUrl().toString());
                return true; // لا تنتقل الصفحة أبداً خارج واجهة التطبيق
            }
        });
        setContentView(web);
        loadUi();
        pool.execute(() -> Updater.check(getApplicationContext()));
        SadaWidget.refresh(getApplicationContext());
        handleIntent(getIntent());
    }

    /* ===== أوامر تأتي من الإشعارات والويدجت ===== */
    final java.util.List<String> pendingJs = new java.util.ArrayList<>();

    /* ===== النسخة الاحتياطية: حفظ/فتح ملف عبر منتقي ملفات النظام (لا يحتاج صلاحيات) ===== */
    static android.media.audiofx.LoudnessEnhancer loud;
    static int volBefore = -1;
    static final int REQ_SAVE = 41, REQ_OPEN = 42;
    String backupJson;

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_SAVE && req != REQ_OPEN) return;
        Uri u = data == null ? null : data.getData();
        if (res != RESULT_OK || u == null) { js("window.__bk&&__bk('cancel','')"); backupJson = null; return; }
        if (req == REQ_SAVE) {
            final String j = backupJson; backupJson = null;
            pool.execute(() -> {
                try (java.io.OutputStream os = getContentResolver().openOutputStream(u, "wt")) {
                    os.write(j.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    js("window.__bk&&__bk('saved','')");
                } catch (Exception e) { js("window.__bk&&__bk('error','')"); }
            });
        } else {
            pool.execute(() -> {
                try (java.io.InputStream in = getContentResolver().openInputStream(u)) {
                    java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                    byte[] b = new byte[16384]; int n;
                    while ((n = in.read(b)) > 0) { bo.write(b, 0, n); if (bo.size() > 8 * 1024 * 1024) throw new java.io.IOException("big"); }
                    js("window.__bk&&__bk('data'," + JSONObject.quote(bo.toString("UTF-8")) + ")");
                } catch (Exception e) { js("window.__bk&&__bk('error','')"); }
            });
        }
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        handleIntent(i);
    }

    void handleIntent(Intent i) {
        if (i == null) return;
        String pod = i.getStringExtra("openPod"), ctl = i.getStringExtra("ctl");
        String code = null;
        if (pod != null && pod.matches("[A-Za-z0-9_.-]{1,60}")) code = "window.__open&&__open('pod'," + JSONObject.quote(pod) + ")";
        else if ("resume".equals(ctl)) code = "window.__ctl&&__ctl('resume')";
        i.removeExtra("openPod");
        i.removeExtra("ctl");
        if (code == null) return;
        if (uiReady) js(code); else synchronized (pendingJs) { pendingJs.add(code); }
    }

    int loadedV = 0;

    /** يحمّل الواجهة (المحدَّثة إن وُجدت) مع حماية: إن لم تقلع خلال 12 ثانية نعود للنسخة المدمجة */
    void loadUi() {
        HOME = Updater.startUrl(this);
        loadedV = Updater.currentVersion(this);
        uiReady = false;
        web.loadUrl(HOME);
        if (!HOME.equals(ASSET_HOME)) {
            ui.postDelayed(() -> {
                if (!uiReady && web != null) {
                    Updater.rollback(this);
                    HOME = ASSET_HOME;
                    loadedV = Updater.currentVersion(this);
                    web.loadUrl(HOME);
                }
            }, 12000);
        }
    }

    volatile boolean uiReady = false;

    void openExternal(String u) {
        Uri uri = Uri.parse(u);
        String sc = uri.getScheme();
        if (!"https".equals(sc) && !"http".equals(sc)) return;
        try { startActivity(new Intent(Intent.ACTION_VIEW, uri)); } catch (Exception ignored) {}
    }

    void js(String code) {
        ui.post(() -> { if (web != null) web.evaluateJavascript(code, null); });
    }

    // الجسر يعمل فقط والصفحة هي واجهة التطبيق المحلية
    boolean trusted() {
        final String[] u = {null};
        if (Looper.myLooper() == Looper.getMainLooper()) return web != null && HOME.equals(web.getUrl());
        java.util.concurrent.CountDownLatch l = new java.util.concurrent.CountDownLatch(1);
        ui.post(() -> { u[0] = web != null ? web.getUrl() : null; l.countDown(); });
        try { l.await(); } catch (InterruptedException e) { return false; }
        return HOME.equals(u[0]);
    }

    /* ===== تركيز الصوت: إيقاف مؤقت عند صوت آخر ثم استئناف ===== */
    final AudioManager.OnAudioFocusChangeListener focusL = ch -> {
        switch (ch) {
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK:
                js("window.__focus&&__focus('pause')"); break;
            case AudioManager.AUDIOFOCUS_GAIN:
                js("window.__focus&&__focus('resume')"); break;
            case AudioManager.AUDIOFOCUS_LOSS: {
                hasFocus = false;
                final long n = System.currentTimeMillis();
                // ننتظر لحظة: إن كان الصوت قد بدأ للتو فالمتصفح الداخلي هو من أخذ التركيز (يحدث في بعض الأجهزة).
                // عندها نتعلم ذلك ونتوقف عن منافسته نهائياً، وإلا ينقطع الصوت بعد كلمة.
                ui.postDelayed(() -> {
                    if (Math.abs(startedAt - n) < 5000 || n - focusAt < 4000) {
                        webFocus = true;
                        getSharedPreferences("app", MODE_PRIVATE).edit().putBoolean("webFocus", true).apply();
                    } else js("window.__focus&&__focus('stop')");
                }, 1500);
                break;
            }
        }
    };

    void requestFocus() {
        if (hasFocus) return;
        focusAt = System.currentTimeMillis();
        int r;
        if (Build.VERSION.SDK_INT >= 26) {
            focusReq = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setWillPauseWhenDucked(true)
                    .setOnAudioFocusChangeListener(focusL).build();
            r = am.requestAudioFocus(focusReq);
        } else {
            r = am.requestAudioFocus(focusL, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        }
        hasFocus = r == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    void abandonFocus() {
        if (!hasFocus) return;
        if (Build.VERSION.SDK_INT >= 26 && focusReq != null) am.abandonAudioFocusRequest(focusReq);
        else am.abandonAudioFocus(focusL);
        hasFocus = false;
    }

    String netType() {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        if (cm == null) return "none";
        Network n = cm.getActiveNetwork();
        NetworkCapabilities c = n == null ? null : cm.getNetworkCapabilities(n);
        if (c == null) return "none";
        if (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return "wifi";
        if (c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return "cellular";
        return "wifi";
    }

    @Override protected void onPause() { super.onPause(); } // الصوت يستمر في الخلفية

    @Override
    public void onBackPressed() {
        web.evaluateJavascript("window.onBack&&window.onBack()", r -> {
            if (!"true".equals(r)) moveTaskToBack(true);
        });
    }

    @Override
    protected void onDestroy() {
        abandonFocus();
        try { if (loud != null) { loud.release(); loud = null; } } catch (Throwable ignored) {}
        if (PlayService.inst != null) PlayService.inst.stopAll();
        Downloader.cancelAll();
        pool.shutdownNow();
        inst = null;
        SadaWidget.refresh(getApplicationContext());
        web.destroy();
        web = null;
        super.onDestroy();
    }

    class Bridge {
        @JavascriptInterface
        public void fetch(String id, String url) {
            if (!trusted() || !Net.okUrl(url)) { js("__net(" + JSONObject.quote(id) + ",false,'bad')"); return; }
            pool.execute(() -> {
                String code;
                try {
                    String t = Net.getText(url, 6 * 1024 * 1024);
                    code = "__net(" + JSONObject.quote(id) + ",true," + JSONObject.quote(t) + ")";
                } catch (Exception e) {
                    code = "__net(" + JSONObject.quote(id) + ",false,'net')";
                }
                js(code);
            });
        }

        @JavascriptInterface
        public String net() {
            JSONObject o = new JSONObject();
            try {
                long rx = TrafficStats.getUidRxBytes(Process.myUid()), tx = TrafficStats.getUidTxBytes(Process.myUid());
                o.put("t", netType());
                o.put("b", (rx < 0 ? 0 : rx) + (tx < 0 ? 0 : tx));
            } catch (Exception ignored) {}
            return o.toString();
        }

        @JavascriptInterface
        public void playing(boolean on, String title, String sub) {
            if (!trusted()) return;
            ui.post(() -> {
                String t = title == null ? "" : title.length() > 120 ? title.substring(0, 120) : title;
                String s = sub == null ? "" : sub.length() > 120 ? sub.substring(0, 120) : sub;
                PlayService ps = PlayService.inst;
                if (on) {
                    if (!webFocus) requestFocus();
                    if (ps != null) ps.update(t, s, true);
                    else {
                        Intent i = new Intent(MainActivity.this, PlayService.class).putExtra("t", t).putExtra("p", s);
                        try { if (Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i); } catch (Exception ignored) {}
                    }
                } else {
                    abandonFocus();
                    // يبقى إشعار الإيقاف المؤقت لتستأنف منه بعد الخروج من التطبيق
                    if (ps != null) ps.update(t, s, false);
                }
            });
        }

        @JavascriptInterface
        public void download(String id, String url, String title) {
            if (!trusted()) return;
            Downloader.download(MainActivity.this, Downloader.cleanId(id), url, title);
        }

        @JavascriptInterface
        public void dlCancel(String id) {
            if (!trusted()) return;
            Downloader.cancelDl(Downloader.cleanId(id));
        }

        @JavascriptInterface
        public void cache(String id, String url) {
            if (!trusted()) return;
            Downloader.cache(MainActivity.this, Downloader.cleanId(id), url);
        }

        @JavascriptInterface
        public String cached(String id) {
            File f = Downloader.cachedFile(MainActivity.this, Downloader.cleanId(id));
            return f == null ? "" : f.getAbsolutePath();
        }

        @JavascriptInterface
        public String files() {
            JSONArray a = new JSONArray();
            for (String s : Downloader.downloadedIds(MainActivity.this)) a.put(s);
            return a.toString();
        }

        @JavascriptInterface
        public void del(String id) {
            if (!trusted()) return;
            Downloader.delete(MainActivity.this, Downloader.cleanId(id));
        }

        @JavascriptInterface
        public void ready() {
            uiReady = true;
            synchronized (pendingJs) { for (String c : pendingJs) js(c); pendingJs.clear(); }
        }

        /** المفضلة + إعدادات الإشعار والتنزيل التلقائي للمهمة الخلفية */
        @JavascriptInterface
        public void setBg(String favsJson, boolean notify, boolean autoDl) {
            if (!trusted() || favsJson == null || favsJson.length() > 200000) return;
            NewEpJob.configure(getApplicationContext(), favsJson, notify, autoDl);
        }

        @JavascriptInterface
        public String dlMeta(String id) {
            String c = Downloader.cleanId(id), m = Downloader.readMeta(MainActivity.this, c);
            java.io.File f = Downloader.find(Downloader.dlDir(MainActivity.this), c);
            if (m.isEmpty() || f == null) return "";
            try { return new JSONObject(m).put("path", f.getAbsolutePath()).put("size", f.length()).toString(); } catch (Exception e) { return ""; }
        }

        /** إبقاء الشاشة مضاءة (وضع السيارة) */
        @JavascriptInterface
        public void keepScreen(boolean on) {
            ui.post(() -> {
                if (on) getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            });
        }

        /** مقتطف صوتي من الحلقة للمشاركة */
        @JavascriptInterface
        public void clip(String localPath, String url, double start, double end, double dur, String text) {
            if (!trusted()) return;
            Clipper.clip(MainActivity.this, localPath, url, start, end, dur, text == null || text.length() > 800 ? "" : text);
        }

        /** بدأ الصوت فعلاً */
        @JavascriptInterface
        public void started() { startedAt = System.currentTimeMillis(); }

        /** هل يوجد صوت من تطبيق آخر الآن (واتساب، إشعار، مكالمة...) */
        @JavascriptInterface
        public boolean otherAudio() { return am != null && (am.isMusicActive() || am.getMode() != AudioManager.MODE_NORMAL); }

        @JavascriptInterface
        public boolean webFocus() { return webFocus; }

        @JavascriptInterface
        public void cacheCancel() { Downloader.cancelCache(); }

        @JavascriptInterface
        public void ytAudioResult(boolean ok, String msg) {
            if (!trusted()) return;
            YtActivity y = YtActivity.inst;
            if (y != null) y.audioResult(ok, msg == null || msg.length() > 200 ? "" : msg);
        }

        @JavascriptInterface
        public int loadedVersion() { return loadedV; }

        /** فحص يدوي من الإعدادات */
        @JavascriptInterface
        public void checkUpdate() {
            if (!trusted()) return;
            pool.execute(() -> {
                int r = Updater.check(getApplicationContext(), true);
                int cur = Updater.currentVersion(MainActivity.this);
                js("window.__upd&&__upd(" + r + "," + cur + ")");
            });
        }

        /** تطبيق التحديث المنزَّل فوراً بإعادة تحميل الواجهة */
        @JavascriptInterface
        public void applyUpdate() {
            if (!trusted()) return;
            ui.post(() -> { if (web != null) loadUi(); });
        }

        @JavascriptInterface
        public String uiVersion() { return String.valueOf(Updater.currentVersion(MainActivity.this)); }

        @JavascriptInterface
        public void bars(String color, boolean light) {
            if (color == null || !color.matches("#[0-9a-fA-F]{6}")) return;
            ui.post(() -> {
                int c = Color.parseColor(color);
                getWindow().setStatusBarColor(c);
                getWindow().setNavigationBarColor(c);
                if (web != null) web.setBackgroundColor(c);
                int f = getWindow().getDecorView().getSystemUiVisibility();
                int L = android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | (Build.VERSION.SDK_INT >= 26 ? android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0);
                getWindow().getDecorView().setSystemUiVisibility(light ? (f | L) : (f & ~L));
            });
        }

        @JavascriptInterface
        public void copy(String text) {
            if (!trusted() || text == null || text.length() > 200) return;
            ui.post(() -> {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("code", text));
            });
        }

        /** يشغّل بودكست يوتيوب داخل التطبيق بالمشغّل الرسمي */
        @JavascriptInterface
        public void playYT(String id, String title, String acc, String ch, boolean fav, String folds) {
            if (!trusted() || id == null || !id.matches("[A-Za-z0-9_-]{11}")) return;
            ui.post(() -> startActivity(new Intent(MainActivity.this, YtActivity.class)
                    .putExtra("id", id).putExtra("t", title == null ? "" : title).putExtra("acc", acc)
                    .putExtra("ch", ch == null ? "" : ch).putExtra("fav", fav)
                    .putExtra("folds", folds == null || folds.length() > 20000 ? "[]" : folds)));
        }

        /** يفتح الفيديو في تطبيق يوتيوب مباشرة، وإن لم يوجد ففي المتصفح */
        @JavascriptInterface
        public void openYT(String id) {
            if (!trusted() || id == null || !id.matches("[A-Za-z0-9_-]{11}")) return;
            ui.post(() -> {
                Intent app = new Intent(Intent.ACTION_VIEW, Uri.parse("vnd.youtube:" + id)).setPackage("com.google.android.youtube");
                try { startActivity(app); }
                catch (Exception e) { openExternal("https://www.youtube.com/watch?v=" + id); }
            });
        }

        /** مشاركة نص (اسم الحلقة ورابطها) عبر تطبيقات الهاتف */
        @JavascriptInterface
        public void share(String text) {
            if (!trusted() || text == null) return;
            final String t = text.length() > 1000 ? text.substring(0, 1000) : text;
            ui.post(() -> {
                Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t);
                try { startActivity(Intent.createChooser(i, "مشاركة")); } catch (Exception ignored) {}
            });
        }

        /** تضخيم الصوت على مستوى مخرج الهاتف (يشمل صوت الواجهة) بالـ millibel، و0 لإيقافه. يعيد false إن رفضه الجهاز */
        @JavascriptInterface
        public boolean boost(int mB) {
            if (!trusted()) return false;
            synchronized (MainActivity.class) {
                try {
                    if (mB <= 0) { if (loud != null) { loud.setEnabled(false); loud.release(); loud = null; } return true; }
                    if (loud == null) loud = new android.media.audiofx.LoudnessEnhancer(0);
                    loud.setTargetGain(Math.min(mB, 1500));
                    loud.setEnabled(true);
                    return loud.getEnabled();
                } catch (Throwable t) {
                    try { if (loud != null) loud.release(); } catch (Throwable ignored) {}
                    loud = null; return false;
                }
            }
        }

        /** رفع صوت الوسائط في الهاتف للأقصى (true) أو إرجاعه لما كان عليه (false) */
        @JavascriptInterface
        public void volMax(boolean on) {
            if (!trusted()) return;
            try {
                android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
                if (on) {
                    if (volBefore < 0) volBefore = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC);
                    am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC), android.media.AudioManager.FLAG_SHOW_UI);
                } else if (volBefore >= 0) {
                    am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, volBefore, android.media.AudioManager.FLAG_SHOW_UI);
                    volBefore = -1;
                }
            } catch (Throwable ignored) {}
        }

        /** عنوان وسيط الصوت المحلي (لنمط "صوت أوضح") */
        @JavascriptInterface
        public String proxyBase() { return trusted() ? LocalProxy.base(MainActivity.this) : ""; }

        /** حفظ نسخة احتياطية: يفتح منتقي الملفات ليختار المستخدم المكان (التنزيلات، Drive...) */
        @JavascriptInterface
        public void backupSave(String json, String name) {
            if (!trusted() || json == null || json.length() > 8 * 1024 * 1024) return;
            backupJson = json;
            ui.post(() -> {
                Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("application/json").putExtra(Intent.EXTRA_TITLE, name == null ? "sada-backup.json" : name.replaceAll("[^\\w.-]", "_"));
                try { startActivityForResult(i, REQ_SAVE); } catch (Exception e) { js("window.__bk&&__bk('error','')"); }
            });
        }

        /** استعادة نسخة احتياطية: يختار المستخدم الملف */
        @JavascriptInterface
        public void backupOpen() {
            if (!trusted()) return;
            ui.post(() -> {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                        .putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/json", "text/plain", "application/octet-stream"});
                try { startActivityForResult(i, REQ_OPEN); } catch (Exception e) { js("window.__bk&&__bk('error','')"); }
            });
        }

        /** إرسال ملف حلقة منزّلة (واتساب وغيره) */
        @JavascriptInterface
        public void shareFile(String id, String title) {
            if (!trusted() || id == null) return;
            File f = Downloader.find(Downloader.dlDir(MainActivity.this), Downloader.cleanId(id));
            if (f == null) { js("__toast('الملف غير موجود، نزّل الحلقة من جديد')"); return; }
            String ext = f.getName().contains(".") ? f.getName().substring(f.getName().lastIndexOf('.')) : ".mp3";
            String n = (title == null ? "حلقة" : title).replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", " ").trim();
            if (n.length() > 80) n = n.substring(0, 80);
            ClipProvider.epName = (n.isEmpty() ? "حلقة" : n) + ext;
            Uri u = Uri.parse("content://" + ClipProvider.AUTH + "/ep/" + f.getName());
            ui.post(() -> {
                Intent i = new Intent(Intent.ACTION_SEND).setType(getContentResolver().getType(u)).putExtra(Intent.EXTRA_STREAM, u)
                        .putExtra(Intent.EXTRA_TEXT, (title == null ? "" : title) + "\nعبر تطبيق صدى").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                i.setClipData(android.content.ClipData.newRawUri("", u));
                try { startActivity(Intent.createChooser(i, "أرسل الحلقة")); } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public void open(String url) {
            if (!trusted()) return;
            ui.post(() -> openExternal(url));
        }
    }
}
