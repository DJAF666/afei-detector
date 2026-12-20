package local.maple.monitor;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.UUID;

/** 固定下载文件的本地发布器；先写完临时文件，不截断上次打印。 */
final class DetectionPrintStore {
    static final String FILE_NAME = "检测打印.txt";
    private static final String DIRECTORY = Environment.DIRECTORY_DOWNLOADS + "/";
    private static final String PREFERENCES = "detection_print";
    private static final String STAGING = "staging_uri";
    private static final String PREVIOUS = "previous_uri";
    private static final String LEGACY_HASH = "legacy_hash";
    private static final String NEXT_HASH = "next_hash";

    private DetectionPrintStore() {}

    /** 仅由工作线程调用。API 26–28 由调用者先取得 WRITE_EXTERNAL_STORAGE。 */
    static synchronized void write(Context app, byte[] utf8) throws IOException {
        if (utf8.length == 0) throw new IOException("Empty print document");
        SharedPreferences preferences = app.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
        if (Build.VERSION.SDK_INT >= 29) writeMedia(app, preferences, utf8);
        else writeLegacy(preferences, utf8);
    }

    private static void writeMedia(Context app, SharedPreferences preferences, byte[] bytes) throws IOException {
        recover(app, preferences);
        ContentResolver resolver = app.getContentResolver();
        Uri previous = findPrevious(app);
        File target = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), FILE_NAME);
        if (previous == null && target.exists()) throw new FileAlreadyExistsException(FILE_NAME);
        Uri staging = createStaging(resolver);
        if (!preferences.edit().putString(STAGING, staging.toString())
                .putString(PREVIOUS, previous == null ? "" : previous.toString()).commit()) {
            deleteOwned(app, staging);
            throw new IOException("Cannot record pending print");
        }
        try {
            writeBytes(resolver, staging, bytes);
            // 旧完整备份不设 pending，避免进程中断后被 MediaStore 的过期清理删除。
            if (previous != null) rename(app, previous, temporaryName(), false);
            rename(app, staging, FILE_NAME, false);
        } catch (IOException | RuntimeException failure) {
            try { recover(app, preferences); }
            catch (IOException | RuntimeException rollback) { failure.addSuppressed(rollback); }
            throw failure;
        }
        // 清理失败保留恢复登记并报错；已发布的新文件仍然完整，下一次打印先恢复。
        recover(app, preferences);
    }

    private static Uri createStaging(ContentResolver resolver) throws IOException {
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, temporaryName());
        values.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, DIRECTORY);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = resolver.insert(collection(), values);
        if (uri == null) throw new IOException("Downloads provider unavailable");
        return uri;
    }

    private static void writeBytes(ContentResolver resolver, Uri uri, byte[] bytes) throws IOException {
        ParcelFileDescriptor descriptor = resolver.openFileDescriptor(uri, "w");
        if (descriptor == null) throw new IOException("Downloads stream unavailable");
        try (FileOutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(descriptor)) {
            out.write(bytes);
            out.flush();
            out.getFD().sync();
        }
    }

    private static Uri findPrevious(Context app) throws IOException {
        String selection = MediaStore.MediaColumns.DISPLAY_NAME + "=? AND "
                + MediaStore.MediaColumns.RELATIVE_PATH + "=?";
        String[] columns = {MediaStore.MediaColumns._ID, MediaStore.MediaColumns.OWNER_PACKAGE_NAME};
        Uri found = null;
        try (Cursor rows = app.getContentResolver().query(collection(), columns, selection,
                new String[]{FILE_NAME, DIRECTORY}, null)) {
            if (rows == null) throw new IOException("Downloads query unavailable");
            while (rows.moveToNext()) {
                if (!app.getPackageName().equals(rows.getString(1))) throw new FileAlreadyExistsException(FILE_NAME);
                if (found != null) throw new IOException("Ambiguous print document");
                found = Uri.withAppendedPath(collection(), Long.toString(rows.getLong(0)));
            }
        }
        if (found != null) {
            StoredRow row = ownedRow(app, found);
            if (row != null && !row.published(FILE_NAME)) throw new FileAlreadyExistsException(FILE_NAME);
        }
        return found;
    }

    private static void rename(Context app, Uri uri, String name, boolean pending) throws IOException {
        StoredRow current = ownedRow(app, uri);
        if (current == null) throw new IOException("Print document disappeared");
        File target = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), name);
        if (!pending && target.exists() && !current.published(name)) throw new FileAlreadyExistsException(name);
        if (!pending && name.equals(current.name) && !current.published(name)) {
            rename(app, uri, temporaryName(), false);
        }
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        values.put(MediaStore.MediaColumns.IS_PENDING, pending ? 1 : 0);
        if (app.getContentResolver().update(uri, values, null, null) != 1) {
            throw new IOException("Cannot publish print document");
        }
        StoredRow updated = ownedRow(app, uri);
        if (updated == null || !name.equals(updated.name) || updated.pending != pending
                || !pending && !updated.published(name)) {
            if (FILE_NAME.equals(name)) throw new FileAlreadyExistsException(FILE_NAME);
            throw new IOException("Print document rename mismatch");
        }
    }

    // 两次元数据更新不是事务：保留 URI 登记，进程中断后先完成发布清理或恢复旧文件。
    private static void recover(Context app, SharedPreferences preferences) throws IOException {
        Uri staging = remembered(preferences, STAGING);
        Uri previous = remembered(preferences, PREVIOUS);
        if (staging == null && previous == null) return;
        StoredRow latest = staging == null ? null : ownedRow(app, staging);
        if (latest != null && latest.published(FILE_NAME)) {
            deleteOwned(app, previous);
        } else {
            deleteOwned(app, staging);
            StoredRow old = previous == null ? null : ownedRow(app, previous);
            if (old != null && !old.published(FILE_NAME)) rename(app, previous, FILE_NAME, false);
        }
        if (!preferences.edit().remove(STAGING).remove(PREVIOUS).commit()) {
            throw new IOException("Cannot clear print recovery record");
        }
    }

    private static Uri remembered(SharedPreferences preferences, String key) throws IOException {
        String value = preferences.getString(key, "");
        if (value.isEmpty()) return null;
        Uri uri = Uri.parse(value);
        if (!"content".equals(uri.getScheme()) || !"media".equals(uri.getAuthority())) {
            throw new IOException("Invalid print recovery record");
        }
        return uri;
    }

    @SuppressWarnings("deprecation")
    private static StoredRow ownedRow(Context app, Uri uri) throws IOException {
        String[] columns = {MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.OWNER_PACKAGE_NAME, MediaStore.MediaColumns.IS_PENDING,
                MediaStore.MediaColumns.DATA};
        try (Cursor row = app.getContentResolver().query(uri, columns, null, null, null)) {
            if (row == null) throw new IOException("Downloads query unavailable");
            if (!row.moveToFirst()) return null;
            if (!DIRECTORY.equals(row.getString(1)) || !app.getPackageName().equals(row.getString(2))) {
                throw new IOException("Print document is not owned by this application");
            }
            String path = row.getString(4);
            if (path == null) throw new IOException("Cannot verify Downloads file name");
            File file = new File(path);
            File directory = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            if (file.getParentFile() == null
                    || !directory.getCanonicalFile().equals(file.getParentFile().getCanonicalFile())) {
                throw new IOException("Print document is outside Downloads");
            }
            return new StoredRow(row.getString(0), row.getInt(3) != 0, file.getName());
        }
    }

    private static void deleteOwned(Context app, Uri uri) throws IOException {
        if (uri == null || ownedRow(app, uri) == null) return;
        if (app.getContentResolver().delete(uri, null, null) != 1) throw new IOException("Cannot remove print temporary");
    }

    private static Uri collection() {
        return MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
    }

    private static String temporaryName() { return "afei-print-" + UUID.randomUUID() + ".tmp.txt"; }

    private static final class StoredRow {
        final String name, fileName;
        final boolean pending;

        StoredRow(String name, boolean pending, String fileName) {
            this.name = name;
            this.pending = pending;
            this.fileName = fileName;
        }

        boolean published(String expected) { return !pending && expected.equals(name) && expected.equals(fileName); }
    }

    @SuppressWarnings("deprecation")
    private static void writeLegacy(SharedPreferences preferences, byte[] bytes) throws IOException {
        File directory = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Downloads directory unavailable");
        Path target = new File(directory, FILE_NAME).toPath();
        String previous = checkLegacyOwner(preferences, target);
        Path staging = Files.createTempFile(directory.toPath(), ".afei-print-", ".tmp");
        try {
            writeLegacyBytes(staging, bytes);
            String fingerprint = digest(staging);
            if (!preferences.edit().putString(LEGACY_HASH, previous == null ? "" : previous)
                    .putString(NEXT_HASH, fingerprint).commit()) {
                throw new IOException("Cannot record print ownership");
            }
            checkLegacyOwner(preferences, target);
            Files.move(staging, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            // NEXT_HASH 已在发布前落盘；末次 commit 失败仍可识别刚发布的文件。
            preferences.edit().putString(LEGACY_HASH, fingerprint).remove(NEXT_HASH).commit();
        } finally {
            Files.deleteIfExists(staging);
        }
    }

    private static void writeLegacyBytes(Path path, byte[] bytes) throws IOException {
        try (FileOutputStream out = new FileOutputStream(path.toFile())) {
            out.write(bytes);
            out.flush();
            out.getFD().sync();
        }
    }

    private static String checkLegacyOwner(SharedPreferences preferences, Path target) throws IOException {
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) return null;
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) throw new FileAlreadyExistsException(FILE_NAME);
        String fingerprint = digest(target);
        if (!fingerprint.equals(preferences.getString(LEGACY_HASH, ""))
                && !fingerprint.equals(preferences.getString(NEXT_HASH, ""))) {
            throw new FileAlreadyExistsException(FILE_NAME);
        }
        return fingerprint;
    }

    private static String digest(Path file) throws IOException {
        final MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
        try (InputStream input = Files.newInputStream(file)) {
            byte[] buffer = new byte[8192];
            for (int length; (length = input.read(buffer)) != -1;) digest.update(buffer, 0, length);
        }
        StringBuilder hex = new StringBuilder(64);
        for (byte value : digest.digest()) {
            hex.append(Character.forDigit((value >>> 4) & 15, 16)).append(Character.forDigit(value & 15, 16));
        }
        return hex.toString();
    }
}
