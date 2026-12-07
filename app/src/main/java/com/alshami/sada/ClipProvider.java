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

/** يشارك ملف المقتطف الوحيد مع تطبيق آخر (واتساب...) بإذن قراءة مؤقت فقط */
public class ClipProvider extends ContentProvider {
    static final String AUTH = "com.alshami.sada.clips";

    static File clipFile(android.content.Context c) {
        File d = new File(c.getCacheDir(), "clips");
        d.mkdirs();
        return new File(d, "sada-clip.mp3");
    }

    @Override public boolean onCreate() { return true; }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        // ملف واحد ثابت للقراءة فقط: لا يمكن طلب أي مسار آخر
        if (!"sada-clip.mp3".equals(uri.getLastPathSegment())) throw new FileNotFoundException();
        return ParcelFileDescriptor.open(clipFile(getContext()), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public String getType(Uri uri) { return "audio/mpeg"; }

    @Override
    public Cursor query(Uri uri, String[] p, String s, String[] a, String o) {
        File f = clipFile(getContext());
        MatrixCursor c = new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
        c.addRow(new Object[]{"مقتطف-صدى.mp3", f.length()});
        return c;
    }

    @Override public Uri insert(Uri uri, ContentValues v) { return null; }
    @Override public int delete(Uri uri, String s, String[] a) { return 0; }
    @Override public int update(Uri uri, ContentValues v, String s, String[] a) { return 0; }
}
