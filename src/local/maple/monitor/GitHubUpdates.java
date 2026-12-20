package local.maple.monitor;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/** 无令牌的公开 Release 更新。网络失败与“已经是新版”严格分开。 */
final class GitHubUpdates {
    static final String REPOSITORY = "DJAF666/afei-detector";
    private static final String METADATA_NAME = "update.properties";
    private static final int MAX_RELEASE_BYTES = 256 * 1024;
    private static final long DOWNLOAD_TIMEOUT_NS = 120_000_000_000L;

    private GitHubUpdates() {}

    static UpdateRelease check() throws IOException {
        String endpoint = "https://api.github.com/repos/" + REPOSITORY + "/releases/latest";
        try {
            JSONObject release = new JSONObject(readText(endpoint, MAX_RELEASE_BYTES));
            if (release.getBoolean("draft") || release.getBoolean("prerelease")) {
                throw new IOException("Release is not stable");
            }
            String tag = release.getString("tag_name");
            if (!UpdateRelease.validTag(tag)) throw new IOException("Unsupported release tag");
            JSONObject metadata = asset(release, METADATA_NAME);
            String metadataUrl = UpdateRelease.assetUrl(REPOSITORY, tag, METADATA_NAME);
            String metadataApi = validateAsset(metadata, metadataUrl, UpdateRelease.MAX_METADATA_BYTES);
            UpdateRelease result = UpdateRelease.parse(readText(metadataApi, UpdateRelease.MAX_METADATA_BYTES), tag, REPOSITORY);
            JSONObject apk = asset(release, UpdateRelease.APK_NAME);
            validateAsset(apk, result.downloadUrl, UpdateRelease.MAX_APK_BYTES);
            if (apk.getLong("size") != result.apkSize) throw new IOException("Release APK size mismatch");
            return result;
        } catch (JSONException malformed) {
            throw new IOException("Malformed GitHub release", malformed);
        }
    }

    private static JSONObject asset(JSONObject release, String name) throws JSONException, IOException {
        JSONArray assets = release.getJSONArray("assets");
        JSONObject result = null;
        for (int i = 0; i < assets.length(); i++) {
            JSONObject candidate = assets.getJSONObject(i);
            if (!name.equals(candidate.getString("name"))) continue;
            if (result != null) throw new IOException("Duplicate release asset");
            result = candidate;
        }
        if (result == null) throw new IOException("Required release asset is missing");
        return result;
    }

    private static String validateAsset(JSONObject asset, String url, long maximum) throws JSONException, IOException {
        long size = asset.getLong("size");
        if (size <= 0 || size > maximum || !url.equals(asset.getString("browser_download_url"))) {
            throw new IOException("Invalid release asset");
        }
        String apiUrl = UpdateRelease.assetApiUrl(REPOSITORY, asset.getLong("id"));
        if (!apiUrl.equals(asset.getString("url"))) throw new IOException("Invalid release asset API URL");
        return apiUrl;
    }

    private static String apkApiUrl(UpdateRelease expected) throws IOException {
        String endpoint = "https://api.github.com/repos/" + REPOSITORY + "/releases/tags/" + expected.tag;
        try {
            JSONObject release = new JSONObject(readText(endpoint, MAX_RELEASE_BYTES));
            if (release.getBoolean("draft") || release.getBoolean("prerelease")
                    || !expected.tag.equals(release.getString("tag_name"))) {
                throw new IOException("Downloaded release identity changed");
            }
            JSONObject apk = asset(release, UpdateRelease.APK_NAME);
            String apiUrl = validateAsset(apk, expected.downloadUrl, UpdateRelease.MAX_APK_BYTES);
            if (apk.getLong("size") != expected.apkSize) throw new IOException("Release APK size changed");
            return apiUrl;
        } catch (JSONException malformed) {
            throw new IOException("Malformed GitHub release", malformed);
        }
    }

    static synchronized File download(Context app, UpdateRelease release) throws IOException {
        if (!release.downloadUrl.equals(UpdateRelease.assetUrl(REPOSITORY, release.tag, UpdateRelease.APK_NAME))) {
            throw new IOException("Update repository mismatch");
        }
        File directory = new File(app.getCacheDir(), "updates");
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Update cache unavailable");
        File target = new File(directory, UpdateRelease.APK_NAME);
        File staging = File.createTempFile("afei-update-", ".part", directory);
        try {
            downloadFile(release, apkApiUrl(release), staging);
            release.verify(staging);
            Files.move(staging.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
            return target;
        } finally {
            Files.deleteIfExists(staging.toPath());
        }
    }

    private static void downloadFile(UpdateRelease release, String apiUrl, File staging) throws IOException {
        HttpURLConnection connection = open(apiUrl);
        try {
            long length = connection.getContentLengthLong();
            if (length >= 0 && length != release.apkSize) throw new IOException("Download length mismatch");
            try (InputStream input = connection.getInputStream(); FileOutputStream output = new FileOutputStream(staging)) {
                byte[] buffer = new byte[16 * 1024];
                long total = 0, started = System.nanoTime();
                for (int count; (count = input.read(buffer)) != -1;) {
                    checkDeadline(started);
                    total += count;
                    if (total > release.apkSize) throw new IOException("Download exceeds expected size");
                    output.write(buffer, 0, count);
                }
                if (total != release.apkSize) throw new IOException("Incomplete APK download");
                output.flush();
                output.getFD().sync();
            }
        } finally { connection.disconnect(); }
    }

    private static String readText(String url, int maximum) throws IOException {
        HttpURLConnection connection = open(url);
        try {
            if (connection.getContentLengthLong() > maximum) throw new IOException("Update response too large");
            try (InputStream input = connection.getInputStream(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[4096];
                long started = System.nanoTime();
                for (int count; (count = input.read(buffer)) != -1;) {
                    checkDeadline(started);
                    if (output.size() + count > maximum) throw new IOException("Update response too large");
                    output.write(buffer, 0, count);
                }
                return new String(output.toByteArray(), StandardCharsets.UTF_8);
            }
        } finally { connection.disconnect(); }
    }

    private static HttpURLConnection open(String address) throws IOException {
        URL current = new URL(address);
        for (int redirects = 0; redirects <= 5; redirects++) {
            validateUrl(current);
            HttpURLConnection connection = (HttpURLConnection) current.openConnection();
            connection.setConnectTimeout(15_000);
            connection.setReadTimeout(20_000);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("User-Agent", "AfeiDetector-Updater");
            connection.setRequestProperty("Accept", accept(current));
            connection.setRequestProperty("Accept-Encoding", "identity");
            try {
                int status = connection.getResponseCode();
                if (status == HttpURLConnection.HTTP_OK) return connection;
                if (!redirect(status)) throw new IOException("GitHub HTTP " + status);
                String location = connection.getHeaderField("Location");
                if (location == null) throw new IOException("GitHub redirect is incomplete");
                current = new URL(current, location);
            } catch (IOException | RuntimeException failure) {
                connection.disconnect();
                throw failure;
            }
            connection.disconnect();
        }
        throw new IOException("GitHub redirect limit exceeded");
    }

    private static boolean redirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    private static String accept(URL url) {
        boolean assetApi = "api.github.com".equals(url.getHost())
                && url.getPath().matches("/repos/" + REPOSITORY + "/releases/assets/[1-9][0-9]*");
        return "api.github.com".equals(url.getHost()) && !assetApi
                ? "application/vnd.github+json" : "application/octet-stream";
    }

    private static void validateUrl(URL url) throws IOException {
        String host = url.getHost();
        boolean trusted = "github.com".equals(host) || "api.github.com".equals(host)
                || "release-assets.githubusercontent.com".equals(host) || "objects.githubusercontent.com".equals(host);
        if (!"https".equals(url.getProtocol()) || !trusted || url.getUserInfo() != null
                || url.getPort() != -1 && url.getPort() != 443 || url.getRef() != null) {
            throw new IOException("Untrusted update URL");
        }
    }

    private static void checkDeadline(long started) throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted() || System.nanoTime() - started > DOWNLOAD_TIMEOUT_NS) {
            throw new InterruptedIOException("Update transfer interrupted or timed out");
        }
    }
}
