package local.maple.monitor;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;

/** 仅由用户点击触发下载；下载后仍由系统安装页请求安装确认。 */
final class UpdatePanel {
    private static final String PERMISSION_PENDING = "update_permission_pending";
    private final Activity activity;
    private final Session session;
    private final Runnable print;
    private final Runnable refresh;
    private final UpdateTask task;
    private final Button button;
    private final TextView status;
    private AlertDialog dialog;
    private boolean permissionPending;

    UpdatePanel(Activity activity, Runnable print, Runnable refresh, Bundle saved) {
        this.activity = activity;
        this.session = ((MonitorApplication) activity.getApplication()).currentSession();
        this.print = print;
        this.refresh = refresh;
        task = ((MonitorApplication) activity.getApplication()).updates();
        button = activity.findViewById(R.id.update_button);
        status = activity.findViewById(R.id.update_status);
        permissionPending = saved != null && saved.getBoolean(PERMISSION_PENDING);
        TextView version = activity.findViewById(R.id.update_version);
        version.setText(activity.getString(R.string.update_version, installedName()));
        button.setOnClickListener(v -> click());
    }

    void resume() {
        if (permissionPending) {
            permissionPending = false;
            if (UpdateInstaller.allowed(activity)) launchInstaller();
            else Toast.makeText(activity, R.string.update_not_allowed, Toast.LENGTH_LONG).show();
        }
        if (task.view().state == UpdateTask.State.IDLE) task.check();
    }

    void pause() {
        if (dialog != null) dialog.dismiss();
        dialog = null;
    }

    void save(Bundle state) { state.putBoolean(PERMISSION_PENDING, permissionPending); }

    boolean render(boolean canPrompt) {
        UpdateTask.View view = task.view();
        button.setEnabled(!view.busy() && !((MonitorApplication) activity.getApplication()).printing());
        button.setText(label(view.state));
        String info = view.state == UpdateTask.State.ERROR
                ? activity.getString(R.string.update_error, view.error == null ? "未知错误" : view.error)
                : view.release == null ? activity.getString(R.string.update_source)
                : activity.getString(R.string.update_remote, view.release.versionName);
        MonitorPanel.setText(status, info);
        if (canPrompt && task.pendingOffer() && (dialog == null || !dialog.isShowing())) {
            task.consumeOffer();
            confirmInstall();
        }
        return view.busy() || task.pendingOffer();
    }

    private void click() {
        UpdateTask.State state = task.view().state;
        if (state == UpdateTask.State.READY) confirmInstall();
        else if (state == UpdateTask.State.AVAILABLE) task.download();
        else task.check();
        refresh.run();
    }

    private static int label(UpdateTask.State state) {
        switch (state) {
            case CHECKING: return R.string.update_checking;
            case DOWNLOADING: return R.string.update_downloading;
            case LATEST: return R.string.update_latest;
            case AVAILABLE: return R.string.update_available;
            case READY: return R.string.update_ready;
            case ERROR: return R.string.update_retry;
            default: return R.string.update_check;
        }
    }

    private void confirmInstall() {
        if (task.view().state != UpdateTask.State.READY) return;
        boolean records = session.mode() == Session.Mode.ACTIVE || session.mode() == Session.Mode.STARTING
                || !session.snapshot().samples.isEmpty();
        if (!records) {
            requestInstaller();
            return;
        }
        AlertDialog.Builder prompt = new AlertDialog.Builder(activity).setTitle(R.string.update_install_title)
                .setMessage(R.string.update_install_records)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.update_install, (d, which) -> requestInstaller())
                .setNeutralButton(R.string.update_print_first, (d, which) -> print.run());
        dialog = prompt.show();
    }

    private void requestInstaller() {
        if (printing()) return;
        if (UpdateInstaller.allowed(activity)) {
            launchInstaller();
            return;
        }
        try {
            permissionPending = true;
            activity.startActivity(UpdateInstaller.settings(activity));
        } catch (ActivityNotFoundException | SecurityException failure) {
            permissionPending = false;
            Toast.makeText(activity, R.string.update_install_failed, Toast.LENGTH_LONG).show();
        }
    }

    private void launchInstaller() {
        if (printing()) return;
        UpdateTask.View ready = task.view();
        if (ready.state != UpdateTask.State.READY) return;
        try {
            UpdateInstaller.verify(activity, ready.apk, ready.release);
            activity.startActivity(UpdateInstaller.install(activity, ready.apk));
        } catch (IOException | RuntimeException failure) {
            task.installationFailed(failure);
            Toast.makeText(activity, R.string.update_install_failed, Toast.LENGTH_LONG).show();
            refresh.run();
        }
    }

    private String installedName() {
        try { return activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0).versionName; }
        catch (PackageManager.NameNotFoundException failure) { return "未知"; }
    }

    private boolean printing() {
        boolean busy = ((MonitorApplication) activity.getApplication()).printing();
        if (busy) Toast.makeText(activity, R.string.update_wait_print, Toast.LENGTH_LONG).show();
        return busy;
    }
}
