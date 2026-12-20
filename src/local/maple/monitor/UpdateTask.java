package local.maple.monitor;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;

import java.io.File;
import java.io.IOException;

/** 应用级单次检查/下载，不持有页面，不自动安装或上传检测记录。 */
final class UpdateTask {
    enum State { IDLE, CHECKING, LATEST, AVAILABLE, DOWNLOADING, READY, ERROR }

    static final class View {
        final State state;
        final UpdateRelease release;
        final File apk;
        final String error;

        View(State state, UpdateRelease release, File apk, String error) {
            this.state = state;
            this.release = release;
            this.apk = apk;
            this.error = error;
        }

        boolean busy() { return state == State.CHECKING || state == State.DOWNLOADING; }
    }

    private final Context app;
    private View view = new View(State.IDLE, null, null, null);
    private boolean installOffer;

    UpdateTask(Context app) { this.app = app.getApplicationContext(); }

    synchronized View view() { return view; }
    synchronized boolean pendingOffer() { return installOffer; }
    synchronized void consumeOffer() { installOffer = false; }

    void installationFailed(Exception failure) { fail(failure); }

    synchronized void check() {
        if (view.busy()) return;
        installOffer = false;
        view = new View(State.CHECKING, null, null, null);
        start(() -> {
            UpdateRelease release = GitHubUpdates.check();
            State result = release.newerThan(installedCode()) ? State.AVAILABLE : State.LATEST;
            complete(new View(result, release, null, null), false);
        });
    }

    synchronized void download() {
        if (view.state != State.AVAILABLE) return;
        UpdateRelease release = view.release;
        view = new View(State.DOWNLOADING, release, null, null);
        start(() -> {
            File apk = GitHubUpdates.download(app, release);
            UpdateInstaller.verify(app, apk, release);
            complete(new View(State.READY, release, apk, null), true);
        });
    }

    private interface Work { void run() throws IOException; }

    private void start(Work work) {
        Thread worker = new Thread(() -> {
            try { work.run(); }
            catch (IOException | RuntimeException failure) { fail(failure); }
        }, "阿飞检测-更新");
        try { worker.start(); }
        catch (RuntimeException failure) { fail(failure); }
    }

    private synchronized void complete(View result, boolean offer) {
        view = result;
        installOffer = offer;
    }

    private void fail(Exception failure) {
        complete(new View(State.ERROR, null, null, failure.getMessage()), false);
    }

    @SuppressWarnings("deprecation")
    private long installedCode() throws IOException {
        try {
            PackageInfo info = app.getPackageManager().getPackageInfo(app.getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
        } catch (PackageManager.NameNotFoundException failure) {
            throw new IOException("Cannot read installed version", failure);
        }
    }
}
