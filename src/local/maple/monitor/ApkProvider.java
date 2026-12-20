package local.maple.monitor;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

/** 安装器只能读取这一份缓存 APK，不能通过 URI 选择任意文件。 */
public final class ApkProvider extends ContentProvider {
    static final String AUTHORITY = "local.maple.monitor.updates";
    static final String FILE_NAME = "afei-detector.apk";
    static final String MIME_TYPE = "application/vnd.android.package-archive";

    static Uri uri() { return Uri.parse("content://" + AUTHORITY + "/" + FILE_NAME); }

    static File file(Context context) throws IOException {
        File root = context.getCacheDir().getCanonicalFile();
        File expected = new File(new File(root, "updates"), FILE_NAME);
        if (!expected.equals(expected.getCanonicalFile())) throw new IOException("APK cache path changed");
        return expected;
    }

    @Override
    public boolean onCreate() { return true; }

    private static void requireUri(Uri candidate) {
        if (!uri().equals(candidate)) throw new IllegalArgumentException("Unsupported APK URI");
    }

    @Override
    public String getType(Uri candidate) {
        requireUri(candidate);
        return MIME_TYPE;
    }

    @Override
    public Cursor query(Uri candidate, String[] projection, String selection,
            String[] selectionArgs, String sortOrder) {
        requireUri(candidate);
        String[] columns = projection == null
                ? new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE} : projection.clone();
        Object[] values = new Object[columns.length];
        for (int i = 0; i < columns.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(columns[i])) values[i] = FILE_NAME;
            else if (OpenableColumns.SIZE.equals(columns[i])) values[i] = length();
            else throw new IllegalArgumentException("Unsupported APK column");
        }
        MatrixCursor cursor = new MatrixCursor(columns, 1);
        cursor.addRow(values);
        return cursor;
    }

    private long length() {
        try {
            File apk = file(attachedContext());
            return apk.isFile() ? apk.length() : 0;
        } catch (IOException failure) {
            throw new IllegalStateException("APK cache unavailable", failure);
        }
    }

    private Context attachedContext() {
        Context context = getContext();
        if (context == null) throw new IllegalStateException("APK provider is not attached");
        return context;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri candidate, String mode) throws FileNotFoundException {
        requireUri(candidate);
        if (!"r".equals(mode)) throw new FileNotFoundException("APK is read-only");
        try {
            File apk = file(attachedContext());
            if (!apk.isFile()) throw new FileNotFoundException("Downloaded APK unavailable");
            return ParcelFileDescriptor.open(apk, ParcelFileDescriptor.MODE_READ_ONLY);
        } catch (IOException failure) {
            FileNotFoundException unavailable = new FileNotFoundException("Downloaded APK unavailable");
            unavailable.initCause(failure);
            throw unavailable;
        }
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException("Read-only APK provider"); }

    @Override
    public int delete(Uri uri, String selection, String[] args) {
        throw new UnsupportedOperationException("Read-only APK provider");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] args) {
        throw new UnsupportedOperationException("Read-only APK provider");
    }
}
