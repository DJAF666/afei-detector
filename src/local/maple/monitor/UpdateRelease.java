package local.maple.monitor;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** 版本名用于显示，单调递增的内部版本号才决定是否更新。 */
final class UpdateRelease {
    static final String PACKAGE = "local.maple.monitor";
    static final String APK_NAME = "afei-detector.apk";
    static final int MAX_METADATA_BYTES = 16 * 1024;
    static final long MAX_APK_BYTES = 64L * 1024 * 1024;
    final long versionCode, apkSize;
    final String versionName, tag, sha256, downloadUrl;

    private UpdateRelease(long code, String name, String tag, long size, String hash, String repository) {
        versionCode = code;
        versionName = name;
        this.tag = tag;
        apkSize = size;
        sha256 = hash;
        downloadUrl = assetUrl(repository, tag, APK_NAME);
    }

    static UpdateRelease parse(String text, String expectedTag, String repository) throws IOException {
        if (!validRepository(repository) || !validTag(expectedTag)) throw new IOException("Invalid release identity");
        Map<String, String> fields = fields(text);
        if (fields.size() != 6 || !PACKAGE.equals(fields.get("packageName"))) {
            throw new IOException("Invalid update package");
        }
        String name = required(fields, "versionName"), tag = required(fields, "tag");
        if (!tag.equals(expectedTag) || !tag.equals("v" + name)) throw new IOException("Update version mismatch");
        long code = positive(required(fields, "versionCode"), 2_100_000_000L);
        long size = positive(required(fields, "apkSize"), MAX_APK_BYTES);
        String hash = required(fields, "sha256").toLowerCase(Locale.ROOT);
        if (!hash.matches("[0-9a-f]{64}")) throw new IOException("Invalid update digest");
        return new UpdateRelease(code, name, tag, size, hash, repository);
    }

    private static Map<String, String> fields(String text) throws IOException {
        if (text == null || text.length() > MAX_METADATA_BYTES) throw new IOException("Update metadata too large");
        Map<String, String> result = new HashMap<>();
        for (String line : text.split("\\r?\\n", -1)) {
            String value = line.trim();
            if (value.isEmpty() || value.startsWith("#")) continue;
            int separator = value.indexOf('=');
            if (separator <= 0) throw new IOException("Malformed update metadata");
            String key = value.substring(0, separator).trim();
            if (result.put(key, value.substring(separator + 1).trim()) != null) {
                throw new IOException("Duplicate update metadata");
            }
        }
        return result;
    }

    private static String required(Map<String, String> fields, String key) throws IOException {
        String value = fields.get(key);
        if (value == null || value.isEmpty()) throw new IOException("Incomplete update metadata");
        return value;
    }

    private static long positive(String text, long maximum) throws IOException {
        if (!text.matches("[1-9][0-9]{0,9}")) throw new IOException("Invalid update number");
        try {
            long value = Long.parseLong(text);
            if (value > maximum) throw new IOException("Update number exceeds limit");
            return value;
        } catch (NumberFormatException malformed) {
            throw new IOException("Invalid update number", malformed);
        }
    }

    static boolean validRepository(String repository) {
        return repository != null && repository.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,99}/[A-Za-z0-9][A-Za-z0-9_.-]{0,99}");
    }

    static boolean validTag(String tag) {
        return tag != null && tag.matches("v[0-9]{1,4}\\.[0-9]{1,4}(?:\\.[0-9]{1,4})?");
    }

    static String assetUrl(String repository, String tag, String file) {
        return "https://github.com/" + repository + "/releases/download/" + tag + "/" + file;
    }

    static String assetApiUrl(String repository, long assetId) throws IOException {
        if (!validRepository(repository) || assetId <= 0) throw new IOException("Invalid release asset identity");
        return "https://api.github.com/repos/" + repository + "/releases/assets/" + assetId;
    }

    boolean newerThan(long installedCode) { return versionCode > installedCode; }

    void verify(File file) throws IOException {
        if (!file.isFile() || file.length() != apkSize) throw new IOException("Downloaded APK size mismatch");
        MessageDigest digest = sha256Digest();
        long count = 0;
        try (InputStream input = Files.newInputStream(file.toPath())) {
            byte[] buffer = new byte[16 * 1024];
            for (int length; (length = input.read(buffer)) != -1;) {
                count += length;
                if (count > apkSize) throw new IOException("Downloaded APK exceeds expected size");
                digest.update(buffer, 0, length);
            }
        }
        if (count != apkSize || !sha256.equals(hex(digest.digest()))) throw new IOException("Downloaded APK digest mismatch");
    }

    private static MessageDigest sha256Digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            result.append(Character.forDigit((value >>> 4) & 15, 16));
            result.append(Character.forDigit(value & 15, 16));
        }
        return result.toString();
    }
}
