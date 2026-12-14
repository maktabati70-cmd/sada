package com.alshami.sada;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/** يشارك ملف المقتطف، أو حلقة منزّلة بعينها، مع تطبيق آخر (واتساب...) بإذن قراءة مؤقت فقط */
public class ClipProvider extends ContentProvider {
    static final String AUTH = "com.alshami.sada.clips";

    static File clipFile(android.content.Context c) {
        File d = new File(c.getCacheDir(), "clips");
        d.mkdirs();
        return new File(d, "sada-clip.mp3");
    }

    /** اسم الحلقة التي تُشارك الآن (يظهر للتطبيق المستقبِل) */
    static volatile String epName = "حلقة.mp3";

    /** ملف حلقة منزّلة: الاسم حروف وأرقام فقط، ويجب أن يكون داخل مجلد التنزيلات نفسه */
    static File epFile(android.content.Context c, String name) throws FileNotFoundException {
        if (name == null || !name.matches("[\\w.-]{1,120}") || name.endsWith(".part") || name.endsWith(".json")) throw new FileNotFoundException();
        try {
            File dir = Downloader.dlDir(c).getCanonicalFile(), f = new File(dir, name).getCanonicalFile();
            if (!dir.equals(f.getParentFile()) || !f.isFile()) throw new FileNotFoundException();
            return f;
        } catch (java.io.IOException e) { throw new FileNotFoundException(); }
    }

    static boolean isEp(Uri u) { return u.getPathSegments().size() == 2 && "ep".equals(u.getPathSegments().get(0)); }

    @Override public boolean onCreate() { return true; }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        // ملف واحد ثابت للقراءة فقط: لا يمكن طلب أي مسار آخر
        if (isEp(uri)) return ParcelFileDescriptor.open(epFile(getContext(), uri.getLastPathSegment()), ParcelFileDescriptor.MODE_READ_ONLY);
        if (!"sada-clip.mp3".equals(uri.getLastPathSegment())) throw new FileNotFoundException();
        return ParcelFileDescriptor.open(clipFile(getContext()), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public String getType(Uri uri) {
        String n = uri.getLastPathSegment() == null ? "" : uri.getLastPathSegment().toLowerCase();
        return n.endsWith(".m4a") || n.endsWith(".mp4") ? "audio/mp4" : n.endsWith(".ogg") || n.endsWith(".opus") ? "audio/ogg" : "audio/mpeg";
    }

    @Override
    public Cursor query(Uri uri, String[] p, String s, String[] a, String o) {
        MatrixCursor c = new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
        try {
            if (isEp(uri)) { File f = epFile(getContext(), uri.getLastPathSegment()); c.addRow(new Object[]{epName, f.length()}); }
            else c.addRow(new Object[]{"مقتطف-صدى.mp3", clipFile(getContext()).length()});
        } catch (FileNotFoundException ignored) {}
        return c;
    }

    @Override public Uri insert(Uri uri, ContentValues v) { return null; }
    @Override public int delete(Uri uri, String s, String[] a) { return 0; }
    @Override public int update(Uri uri, ContentValues v, String s, String[] a) { return 0; }
}
