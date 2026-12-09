package com.carobd.kushaq;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.List;

/**
 * Serves the car-screen pictures drawn by {@link CarArt}: content://com.carobd.kushaq.art/<name>/<version>.
 * Android Auto loads media artwork only from content:// URIs. The version part changes on every refresh
 * so Android Auto fetches the new picture instead of its cached copy; the provider always serves the
 * latest <name>.png. Read-only, and only those generated pictures.
 */
public class CarArtProvider extends ContentProvider {
    static final String AUTHORITY = "com.carobd.kushaq.art";

    static Uri uri(String name, long version) {
        return Uri.parse("content://" + AUTHORITY + "/" + name + "/" + version);
    }

    @Override public boolean onCreate() { return true; }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        List<String> seg = uri.getPathSegments();
        if (seg.isEmpty() || !seg.get(0).matches("[a-z0-9_]{1,40}")) throw new FileNotFoundException("unknown picture");
        File f = new File(CarArt.dir(getContext()), seg.get(0) + ".png");
        if (!f.exists()) throw new FileNotFoundException("not drawn yet");
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public String getType(Uri uri) { return "image/png"; }
    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
