package com.chargewatch;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Hands the one downloaded update to the system installer as content://(package).updates/ChargeWatch.apk, read-only.
 * Not exported: the installer reads it only through the grant on Updater's ACTION_VIEW intent. The file path never
 * comes from the request, and any other URI or mode is refused.
 */
public final class UpdateFileProvider extends ContentProvider {
    static final String MIME = "application/vnd.android.package-archive";

    static String authority(Context c) { return c.getPackageName() + ".updates"; }
    static File dir(Context c) { return new File(c.getCacheDir(), "updates"); }
    static File file(Context c) { return new File(dir(c), UpdateLogic.ASSET_NAME); }

    static Uri uri(Context c) {
        return new Uri.Builder().scheme("content").authority(authority(c)).appendPath(UpdateLogic.ASSET_NAME).build();
    }

    @Override public void attachInfo(Context context, ProviderInfo info) {
        super.attachInfo(context, info);
        if (info.exported) throw new SecurityException("The update provider must not be exported");
        if (!info.grantUriPermissions) throw new SecurityException("The update provider must grant URI permissions");
    }

    @Override public boolean onCreate() { return true; }

    private boolean ours(Uri uri) {
        return uri != null && "content".equals(uri.getScheme()) && authority(getContext()).equals(uri.getAuthority())
                && ("/" + UpdateLogic.ASSET_NAME).equals(uri.getEncodedPath())
                && uri.getEncodedQuery() == null && uri.getEncodedFragment() == null;
    }

    @Override public String getType(Uri uri) { return ours(uri) ? MIME : null; }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!ours(uri)) throw new FileNotFoundException("Unknown update URI");
        if (!"r".equals(mode)) throw new FileNotFoundException("The update file is read-only");
        return ParcelFileDescriptor.open(file(getContext()), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    /** Name and size, as some installers ask for them before reading. */
    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        if (!ours(uri)) return null;
        String[] wanted = projection != null ? projection : new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        String[] columns = new String[wanted.length];
        Object[] values = new Object[wanted.length];
        int n = 0;
        for (String column : wanted) {
            if (OpenableColumns.DISPLAY_NAME.equals(column)) {
                columns[n] = column;
                values[n++] = UpdateLogic.ASSET_NAME;
            } else if (OpenableColumns.SIZE.equals(column)) {
                columns[n] = column;
                values[n++] = file(getContext()).length();
            }
        }
        String[] foundColumns = new String[n];
        Object[] foundValues = new Object[n];
        System.arraycopy(columns, 0, foundColumns, 0, n);
        System.arraycopy(values, 0, foundValues, 0, n);
        MatrixCursor cursor = new MatrixCursor(foundColumns, 1);
        cursor.addRow(foundValues);
        return cursor;
    }

    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) { return 0; }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }
}
