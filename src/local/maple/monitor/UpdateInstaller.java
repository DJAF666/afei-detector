package local.maple.monitor;

import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import java.io.File;
import java.io.IOException;
import java.util.HashSet;
import java.util.Set;

/** 元信息与 APK 一致后才交给系统安装器；不绕过用户安装确认。 */
final class UpdateInstaller {
    private static final String PACKAGE = "local.maple.monitor";

    private UpdateInstaller() {}

    static boolean allowed(Context app) { return app.getPackageManager().canRequestPackageInstalls(); }

    static Intent settings(Context app) {
        return new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + app.getPackageName()));
    }

    static void verify(Context app, File apk, UpdateRelease release) throws IOException {
        requireFile(app, apk);
        release.verify(apk);
        PackageManager packages = app.getPackageManager();
        int flags = signatureFlags();
        PackageInfo archive = packages.getPackageArchiveInfo(apk.getAbsolutePath(), flags);
        if (archive == null || !PACKAGE.equals(app.getPackageName()) || !PACKAGE.equals(archive.packageName)) {
            throw new IOException("Downloaded APK package mismatch");
        }
        try {
            PackageInfo installed = packages.getPackageInfo(app.getPackageName(), flags);
            if (version(archive) != release.versionCode || version(archive) <= version(installed)
                    || !release.versionName.equals(archive.versionName)) {
                throw new IOException("Downloaded APK version mismatch");
            }
            if (!signers(archive).equals(signers(installed))) throw new IOException("Downloaded APK signer mismatch");
        } catch (PackageManager.NameNotFoundException impossible) {
            throw new IOException("Installed package information unavailable", impossible);
        }
    }

    static Intent install(Context app, File apk) throws IOException {
        requireFile(app, apk);
        Uri uri = ApkProvider.uri();
        Intent intent = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, ApkProvider.MIME_TYPE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        intent.setClipData(ClipData.newRawUri("阿飞检测更新", uri));
        return intent;
    }

    private static void requireFile(Context app, File apk) throws IOException {
        if (!ApkProvider.file(app).equals(apk.getCanonicalFile()) || !apk.isFile()) {
            throw new IOException("Downloaded APK unavailable");
        }
    }

    @SuppressWarnings("deprecation")
    private static int signatureFlags() {
        return Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
    }

    @SuppressWarnings("deprecation")
    private static long version(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }

    @SuppressWarnings("deprecation")
    private static Set<Signature> signers(PackageInfo info) throws IOException {
        Signature[] signatures = Build.VERSION.SDK_INT >= 28
                ? info.signingInfo == null ? null : info.signingInfo.getApkContentsSigners() : info.signatures;
        if (signatures == null || signatures.length == 0) throw new IOException("APK signer unavailable");
        Set<Signature> result = new HashSet<>();
        for (Signature signature : signatures) {
            if (signature == null || !result.add(signature)) throw new IOException("Invalid APK signer set");
        }
        return result;
    }
}
