package com.alshami.sada;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * مشغّل يوتيوب داخل التطبيق باستخدام المشغّل الرسمي (IFrame API).
 * الفيديو يبقى ظاهراً بالحجم الأدنى المسموح، والتشغيل يتوقف عند مغادرة الشاشة، وفق شروط يوتيوب.
 */
public class YtActivity extends Activity {
    static YtActivity inst;
    private WebView web;
    private String vid, title = "", ch = "";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        inst = this;
        vid = getIntent().getStringExtra("id");
        if (vid == null || !vid.matches("[A-Za-z0-9_-]{11}")) { finish(); return; }
        title = getIntent().getStringExtra("t");
        if (title == null) title = "";
        if (title.length() > 200) title = title.substring(0, 200);
        ch = getIntent().getStringExtra("ch");
        if (ch == null) ch = "";
        if (ch.length() > 80) ch = ch.substring(0, 80);
        boolean fav = getIntent().getBooleanExtra("fav", false);
        String folds = getIntent().getStringExtra("folds");
        try { new JSONArray(folds == null ? "[]" : folds); } catch (Exception e) { folds = "[]"; }
        if (folds == null) folds = "[]";
        String acc = getIntent().getStringExtra("acc");
        if (acc == null || !acc.matches("#[0-9a-fA-F]{6}")) acc = "#2fd3a5";
        getWindow().setStatusBarColor(Color.parseColor("#0C0D11"));
        getWindow().setNavigationBarColor(Color.parseColor("#0C0D11"));

        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#0C0D11"));
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setSupportMultipleWindows(false);
        web.setWebChromeClient(new WebChromeClient());
        // الجسر هنا محدود عمداً: فتح نفس الفيديو في يوتيوب، وإغلاق الشاشة فقط
        web.addJavascriptInterface(new Object() {
            @JavascriptInterface public void openApp() { runOnUiThread(YtActivity.this::openInApp); }
            @JavascriptInterface public void close() { runOnUiThread(YtActivity.this::finish); }
            // المفضلة/القوائم/انتهاء الحلقة: تُحفظ في التطبيق الرئيسي
            @JavascriptInterface public void act(String kind, String arg) {
                if (kind == null || !kind.matches("fav|folder|newfolder|done|audio")) return;
                String a = arg == null ? "" : (arg.length() > 60 ? arg.substring(0, 60) : arg);
                MainActivity m = MainActivity.inst;
                if (m != null) m.js("window.__ytAct&&__ytAct(" + JSONObject.quote(kind) + "," + JSONObject.quote(a) + "," + JSONObject.quote(vid) + "," + JSONObject.quote(title) + "," + JSONObject.quote(ch) + ")");
            }
        }, "Yt");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                // أي رابط داخل المشغّل (شعار يوتيوب، اسم القناة) يفتح خارج التطبيق
                String u = r.getUrl().toString();
                if (u.startsWith("https://")) try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(u))); } catch (Exception ignored) {}
                return true;
            }
        });
        setContentView(web);
        String html = readAsset("yt.html")
                .replace("__ID__", vid)
                .replace("__ACC__", acc)
                .replace("__TITLE__", TextUtils.htmlEncode(title))
                .replace("__FAV__", fav ? "true" : "false")
                .replace("__FOLD__", folds.replace("</", "<\\/"));
        // أصل https ثابت ليقبل يوتيوب تشغيل المشغّل المضمَّن
        web.loadDataWithBaseURL("https://sada.app/", html, "text/html", "utf-8", null);
    }

    /** نتيجة البحث عن النسخة الصوتية: نجاح = نغلق ونعود للتطبيق وهو يشغّل الصوت */
    void audioResult(boolean ok, String msg) {
        runOnUiThread(() -> {
            if (ok) { finish(); return; }
            if (web != null) web.evaluateJavascript("window.audioRes&&audioRes(" + JSONObject.quote(msg == null ? "" : msg) + ")", null);
        });
    }

    void openInApp() {
        Intent app = new Intent(Intent.ACTION_VIEW, Uri.parse("vnd.youtube:" + vid)).setPackage("com.google.android.youtube");
        try { startActivity(app); }
        catch (Exception e) {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=" + vid))); } catch (Exception ignored) {}
        }
        finish();
    }

    String readAsset(String name) {
        try (InputStream in = getAssets().open(name)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192]; int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return new String(bo.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) { return "<html><body>خطأ</body></html>"; }
    }

    @Override
    protected void onStop() {
        // لا تشغيل في الخلفية لفيديوهات يوتيوب
        if (web != null) web.evaluateJavascript("window.pauseAll&&pauseAll()", null);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (inst == this) inst = null;
        if (web != null) { web.destroy(); web = null; }
        super.onDestroy();
    }
}
