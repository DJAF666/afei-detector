package local.maple.monitor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** 共享版本元信息及文件完整性检查；无联网和 Android 安装行为。 */
final class UpdateReleaseTest {
    private static final String REPOSITORY = "DJAF666/afei-detector";
    private static final String HASH = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
    private static final String VALID = "packageName=local.maple.monitor\nversionCode=4\nversionName=1.00\n"
            + "tag=v1.00\napkSize=3\nsha256=" + HASH + "\n";
    private int assertions;

    static int run() throws IOException {
        UpdateReleaseTest suite = new UpdateReleaseTest();
        suite.versions();
        suite.malformed();
        suite.identity();
        suite.assetApi();
        suite.downloadedFiles();
        return suite.assertions;
    }

    private void check(boolean value, String label) {
        if (!value) throw new AssertionError("update release: " + label);
        assertions++;
    }

    private static UpdateRelease parse(String text) throws IOException {
        return UpdateRelease.parse(text, "v1.00", REPOSITORY);
    }

    private void versions() throws IOException {
        UpdateRelease release = parse(VALID);
        check(release.versionCode == 4 && release.versionName.equals("1.00"), "display baseline independent of code");
        check(release.newerThan(3), "newer than prior 1.2 with code 3");
        check(!release.newerThan(4), "same code current");
        check(!release.newerThan(5), "older remote never downgrades");
        check(release.downloadUrl.equals("https://github.com/" + REPOSITORY
                + "/releases/download/v1.00/afei-detector.apk"), "fixed repository asset URL");
        check(release.apkSize == 3 && release.sha256.equals(HASH), "size and digest preserved");
        check(parse("# publication metadata\r\n\r\n" + VALID.replace("\n", "\r\n")).versionCode == 4, "CRLF and comments");
        check(parse(VALID.replace(HASH, HASH.toUpperCase(java.util.Locale.ROOT))).sha256.equals(HASH), "digest case canonical");
        check(parse(VALID.replace("versionCode=4", "versionCode=2100000000")).versionCode == 2_100_000_000L,
                "maximum installable version code");
        check(parse(VALID.replace("apkSize=3", "apkSize=67108864")).apkSize == UpdateRelease.MAX_APK_BYTES,
                "APK upper boundary inclusive");
    }

    private void malformed() throws IOException {
        invalid(VALID + "versionCode=5\n", "duplicate key rejected");
        invalid(VALID + "unexpected=value\n", "unknown extra key rejected");
        invalid(VALID.replace("packageName=local.maple.monitor", "packageName=other.package"), "package mismatch");
        invalid(VALID.replace("versionName=1.00\n", ""), "missing required field");
        invalid(VALID.replace("versionCode=4", "versionCode=0"), "zero code");
        invalid(VALID.replace("versionCode=4", "versionCode=-4"), "negative code");
        invalid(VALID.replace("versionCode=4", "versionCode=4.5"), "fractional code");
        invalid(VALID.replace("versionCode=4", "versionCode=04"), "ambiguous padded code");
        invalid(VALID.replace("versionCode=4", "versionCode=2100000001"), "code bound");
        invalid(VALID.replace("versionCode=4", "versionCode=999999999999999999999"), "code overflow");
        invalid(VALID.replace("apkSize=3", "apkSize=0"), "empty APK");
        invalid(VALID.replace("apkSize=3", "apkSize=67108865"), "APK too large");
        invalid(VALID.replace(HASH, "z" + HASH.substring(1)), "non-hex digest");
        invalid(VALID.replace(HASH, HASH.substring(1)), "short digest");
        invalid(VALID.replace("tag=v1.00", "tag=v1.01"), "release tag mismatch");
        invalid(VALID.replace("versionName=1.00", "versionName=1.0"), "display name tag mismatch");
        invalid(VALID.replace("apkSize=3", "apkSize"), "malformed assignment");
        char[] huge = new char[UpdateRelease.MAX_METADATA_BYTES + 1];
        Arrays.fill(huge, ' ');
        invalid(new String(huge), "oversized metadata");
        invalid("", "empty metadata");
        invalid(null, "missing metadata");
    }

    private void identity() throws IOException {
        String[] repositories = {"../repo", "owner/../repo", "owner/repo?x", "owner/repo#x", "https://github.com/a/b", "a/b/c", null};
        for (String repository : repositories) {
            try { UpdateRelease.parse(VALID, "v1.00", repository); throw new AssertionError("unsafe repository accepted"); }
            catch (IOException expected) { check(true, "repository identity bounded"); }
        }
        String[] tags = {"v1.00/../other", "v1.00?x", "v1.00#x", "v1.00-beta", "v1", null};
        for (String tag : tags) {
            try { UpdateRelease.parse(VALID, tag, REPOSITORY); throw new AssertionError("unsafe tag accepted"); }
            catch (IOException expected) { check(true, "stable tag bounded"); }
        }
        check(UpdateRelease.validTag("v1.01.2"), "patch tags supported");
    }

    private void invalid(String text, String label) throws IOException {
        try { parse(text); throw new AssertionError(label); }
        catch (IOException expected) { check(true, label); }
    }

    private void assetApi() throws IOException {
        check(UpdateRelease.assetApiUrl(REPOSITORY, 123).equals(
                "https://api.github.com/repos/DJAF666/afei-detector/releases/assets/123"), "official asset API URL");
        check(UpdateRelease.assetApiUrl(REPOSITORY, Long.MAX_VALUE).endsWith("/9223372036854775807"),
                "asset identifier is not truncated to int");
        for (long id : new long[]{0, -1}) {
            try { UpdateRelease.assetApiUrl(REPOSITORY, id); throw new AssertionError("invalid asset id accepted"); }
            catch (IOException expected) { check(true, "positive asset identifier required"); }
        }
        for (String repository : new String[]{null, "owner/repo/other"}) {
            try { UpdateRelease.assetApiUrl(repository, 123); throw new AssertionError("invalid API repository accepted"); }
            catch (IOException expected) { check(true, "asset API repository bounded"); }
        }
    }

    private void downloadedFiles() throws IOException {
        Path directory = Files.createTempDirectory("afei-update-test-");
        Path file = directory.resolve("afei-detector.apk");
        UpdateRelease release = parse(VALID);
        try {
            rejectsFile(release, file, "missing file rejected");
            Files.write(file, "abc".getBytes(StandardCharsets.UTF_8));
            release.verify(file.toFile());
            check(true, "exact downloaded bytes accepted");
            Files.write(file, "abd".getBytes(StandardCharsets.UTF_8));
            rejectsFile(release, file, "same size tamper rejected");
            Files.write(file, "ab".getBytes(StandardCharsets.UTF_8));
            rejectsFile(release, file, "truncation rejected");
            Files.write(file, "abcd".getBytes(StandardCharsets.UTF_8));
            rejectsFile(release, file, "extra trailing bytes rejected");
            rejectsFile(release, directory, "directory rejected");
        } finally {
            Files.deleteIfExists(file);
            Files.delete(directory);
        }
    }

    private void rejectsFile(UpdateRelease release, Path file, String label) throws IOException {
        try { release.verify(file.toFile()); throw new AssertionError(label); }
        catch (IOException expected) { check(true, label); }
    }
}
