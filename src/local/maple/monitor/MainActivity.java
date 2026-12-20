package local.maple.monitor;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** 页面拥有刷新回调，不拥有采样任务。 */
public final class MainActivity extends Activity {
    private static final int REFRESH_MS = 500;
    private static final int SAVE_REPORT = 1;
    private static final int NOTIFICATIONS = 2;
    private static final int PRINT_STORAGE = 3;
    private static final String ASKED = "asked_notifications";
    private boolean resumed, startOnResume;
    private PendingExports pending = new PendingExports();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable refresh = this::render;
    private Session session;
    private MonitorPanel panel;
    private EvidencePanel evidence;
    private UpdatePanel updates;
    private AlertDialog dialog;

    // 不把带读数的文本放入 Bundle；仅跨配置变化保留尚未完成的显式保存请求。
    private static final class PendingExports {
        Engine.Snapshot report;
        byte[] print;
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_main);
        findViewById(R.id.help).setOnClickListener(v -> showHelp());
        findViewById(R.id.back).setOnClickListener(v -> finish());
        View summary = findViewById(R.id.overview);
        View results = findViewById(R.id.results);
        Button action = summary.findViewById(R.id.action);
        try {
            session = ((MonitorApplication) getApplication()).session();
            PendingExports retained = (PendingExports) getLastNonConfigurationInstance();
            if (retained != null) pending = retained;
        } catch (IOException failure) {
            results.setVisibility(View.GONE);
            showLoadError(summary, action);
            return;
        }
        panel = new MonitorPanel(summary);
        evidence = new EvidencePanel(results, session.book, this::inspect);
        updates = new UpdatePanel(this, this::printDetection, this::render, state);
        action.setOnClickListener(v -> requestStart());
        summary.findViewById(R.id.stop_action).setOnClickListener(v -> {
            if (session.mode() == Session.Mode.ACTIVE) stopService(new Intent(this, MonitorService.class));
        });
        summary.findViewById(R.id.reset).setOnClickListener(v -> confirmReset());
        summary.findViewById(R.id.save_report).setOnClickListener(v -> chooseFile());
        summary.findViewById(R.id.print_detection).setOnClickListener(v -> printDetection());
        results.findViewById(R.id.pid_target).setOnClickListener(v -> choosePid());
        results.findViewById(R.id.sources).setOnClickListener(v -> showSources());
        results.findViewById(R.id.inactive).setOnClickListener(v -> showInactive());
        results.findViewById(R.id.attribution).setOnClickListener(v -> showAttribution());
    }

    private void showLoadError(View summary, Button action) {
        TextView status = summary.findViewById(R.id.status);
        status.setText(R.string.rule_error);
        status.setTextColor(getColor(R.color.alert));
        ((TextView) summary.findViewById(R.id.context)).setText(R.string.rule_error_detail);
        summary.findViewById(R.id.metrics).setVisibility(View.GONE);
        summary.findViewById(R.id.phase_row).setVisibility(View.GONE);
        summary.findViewById(R.id.stop_action).setVisibility(View.GONE);
        summary.findViewById(R.id.guidance).setVisibility(View.GONE);
        action.setText(R.string.retry);
        action.setOnClickListener(v -> recreate());
    }

    private void showHelp() {
        dialog = new AlertDialog.Builder(this).setTitle(R.string.instructions_title)
                .setMessage(getString(R.string.instructions, Engine.WARMUP_MS / 1000))
                .setPositiveButton(android.R.string.ok, null).show();
    }

    private void choosePid() {
        long token = session.epoch();
        if (session.mode() != Session.Mode.ACTIVE) return;
        int current = session.targetPid();
        EditText input = new EditText(this);
        // 仅提示数字键盘，不让数字过滤器把粘贴的负数或小数改成另一个有效号码。
        input.setRawInputType(InputType.TYPE_CLASS_NUMBER);
        input.setSingleLine(true);
        input.setSaveEnabled(false);
        input.setHint(R.string.pid_hint);
        AlertDialog.Builder prompt = new AlertDialog.Builder(this).setTitle(R.string.pid_choose)
                .setMessage(R.string.pid_prompt).setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, null);
        if (current != PidWindow.AUTO) {
            input.setText(Integer.toString(current));
            input.selectAll();
            prompt.setNeutralButton(R.string.pid_auto, (d, which) -> applyPid(token, PidWindow.AUTO));
        }
        AlertDialog picker = prompt.create();
        int inset = getResources().getDimensionPixelSize(R.dimen.panel_inset);
        picker.setView(input, inset, 0, inset, 0);
        dialog = picker;
        picker.show();
        picker.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            int pid = PidWindow.parseTarget(input.getText().toString());
            if (pid < 0) {
                input.setError(getString(R.string.pid_invalid, ProcessStatusReport.MAX_PID));
                return;
            }
            if (pid == android.os.Process.myPid()) {
                input.setError(getString(R.string.pid_self));
                return;
            }
            picker.dismiss();
            applyPid(token, pid);
        });
    }

    private void applyPid(long token, int pid) {
        if (!session.selectPid(token, pid)) Toast.makeText(this, R.string.pid_ended, Toast.LENGTH_SHORT).show();
        render();
    }

    private void showSources() {
        MonitorState state = MonitorState.capture(session);
        dialog = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.source_snapshot, MonitorState.clock(state.now)))
                .setMessage(evidence.sourceDetails(state))
                .setPositiveButton(android.R.string.ok, null).show();
    }

    private void showInactive() {
        dialog = new AlertDialog.Builder(this).setTitle(R.string.inactive)
                .setMessage(evidence.inactiveDetails()).setPositiveButton(android.R.string.ok, null).show();
    }

    private void showAttribution() {
        MonitorState state = MonitorState.capture(session);
        String text = getString(R.string.attribution_snapshot, getString(MonitorPanel.phase(state.mode)),
                MonitorState.clock(state.now)) + "\n\n"
                + DetectionAttribution.report(session.book, state.snapshot, state.now);
        dialog = new AlertDialog.Builder(this).setTitle(R.string.attribution_title)
                .setMessage(text).setPositiveButton(android.R.string.ok, null).show();
    }

    private void inspect(Engine.Finding finding) {
        dialog = new AlertDialog.Builder(this).setTitle(R.string.evidence)
                .setMessage(evidence.details.text(finding))
                .setNeutralButton(R.string.copy, (d, which) -> evidence.details.copy(finding))
                .setPositiveButton(android.R.string.ok, null).show();
    }

    private void chooseFile() {
        if (pending.report != null || session.mode() != Session.Mode.STOPPED) return;
        Intent create = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("text/plain").putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                .putExtra(Intent.EXTRA_TITLE, getString(R.string.app_name) + ".txt");
        pending.report = session.snapshot();
        try {
            startActivityForResult(create, SAVE_REPORT);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            pending.report = null;
            Toast.makeText(this, R.string.picker_unavailable, Toast.LENGTH_LONG).show();
        }
    }

    // 始终保存用户打开选择器时选定的那一轮，不把原始读数写入系统状态包。
    @Override
    public Object onRetainNonConfigurationInstance() {
        return pending;
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != SAVE_REPORT) return;
        Engine.Snapshot frozen = pending.report;
        boolean ready = frozen != null && session != null;
        pending.report = null;
        if (result != RESULT_OK) return;
        Uri uri = data == null ? null : data.getData();
        if (!ready || uri == null || !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) {
            Toast.makeText(this, ready ? R.string.save_failed : R.string.report_lost, Toast.LENGTH_LONG).show();
            return;
        }
        Context app = getApplicationContext();
        RuleBook book = session.book;
        new Thread(() -> saveReport(app, uri, book, frozen), "阿飞检测").start();
    }

    private static void saveReport(Context app, Uri uri, RuleBook book, Engine.Snapshot frozen) {
        int message;
        try (OutputStream out = app.getContentResolver().openOutputStream(uri, "wt")) {
            if (out == null) throw new IOException("Document provider unavailable");
            SessionReport.write(out, book, frozen, app.getString(R.string.report_intro, app.getString(R.string.app_name)));
            message = R.string.save_done;
        } catch (IOException | RuntimeException failure) {
            message = R.string.save_failed;
        }
        int feedback = message;
        new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(app, feedback, Toast.LENGTH_LONG).show());
    }

    private void printDetection() {
        MonitorApplication app = (MonitorApplication) getApplication();
        if (pending.print != null || app.printing()) return;
        MonitorState state = MonitorState.capture(session);
        String text = DetectionPrint.render(session.book, state.snapshot, state.now,
                getString(MonitorPanel.phase(state.mode)), rule -> evidence.printReason(rule, state),
                finding -> evidence.details.text(finding).toString());
        pending.print = text.getBytes(StandardCharsets.UTF_8);
        if (Build.VERSION.SDK_INT < 29 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            render();
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, PRINT_STORAGE);
            return;
        }
        finishPrint();
    }

    private void finishPrint() {
        byte[] frozen = pending.print;
        pending.print = null;
        if (frozen == null) {
            Toast.makeText(this, R.string.print_lost, Toast.LENGTH_LONG).show();
            return;
        }
        MonitorApplication app = (MonitorApplication) getApplication();
        if (!app.printDetection(frozen)) Toast.makeText(this, R.string.print_busy, Toast.LENGTH_SHORT).show();
        render();
    }

    private void requestStart() {
        if (pending.report != null) return;
        Session.Mode mode = session.mode();
        if (mode == Session.Mode.IDLE) start();
        else if (mode == Session.Mode.STOPPED || mode == Session.Mode.FAILED) {
            dialog = new AlertDialog.Builder(this).setTitle(R.string.restart_title)
                    .setMessage(R.string.restart_message)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.restart, (d, which) -> start()).show();
        }
    }

    private void confirmReset() {
        if (pending.report != null) return;
        long token = session.epoch();
        dialog = new AlertDialog.Builder(this).setTitle(R.string.reset_title)
                .setMessage(R.string.reset_message).setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.reset, (d, which) -> {
                    if (session.epoch() != token || session.mode() == Session.Mode.STARTING) return;
                    if (session.mode() == Session.Mode.ACTIVE) {
                        stopService(new Intent(this, MonitorService.class));
                        session.stop(token);
                    }
                    session.clear();
                    render();
                }).show();
    }

    private void start() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                && !getPreferences(MODE_PRIVATE).getBoolean(ASKED, false)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean(ASKED, true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATIONS);
            return;
        }
        MonitorService.launch(this, session);
        render();
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        if (request == PRINT_STORAGE) {
            if (grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED) finishPrint();
            else {
                pending.print = null;
                Toast.makeText(this, R.string.print_permission, Toast.LENGTH_LONG).show();
                if (session != null) render();
            }
            return;
        }
        if (request != NOTIFICATIONS || session == null) return;
        if (resumed) start();
        else startOnResume = true;
    }

    private void render() {
        main.removeCallbacks(refresh);
        if (!resumed) return;
        MonitorState state = MonitorState.capture(session);
        panel.render(state, session.book.checks);
        boolean printing = ((MonitorApplication) getApplication()).printing();
        panel.printing(printing || pending.print != null);
        evidence.render(state);
        boolean updating = updates.render((dialog == null || !dialog.isShowing()) && !printing
                && pending.print == null && pending.report == null);
        if (printing || updating || state.mode == Session.Mode.ACTIVE || state.mode == Session.Mode.STARTING) {
            main.postDelayed(refresh, REFRESH_MS);
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        InputWindow input = session == null ? null : session.input();
        if (input != null && event.getPointerCount() > 0) observe(input, event);
        return super.dispatchTouchEvent(event);
    }

    private static void observe(InputWindow input, MotionEvent event) {
        int action = event.getActionMasked();
        if (action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_MOVE
                && action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_POINTER_DOWN
                && action != MotionEvent.ACTION_POINTER_UP) return;
        boolean touchscreen = event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN);
        if (!touchscreen && event.getSource() != InputDevice.SOURCE_UNKNOWN) return;
        int flags = MotionEvent.FLAG_WINDOW_IS_OBSCURED | MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED;
        input.observe(SystemClock.uptimeMillis(), event.getEventTime(), touchscreen, (event.getFlags() & flags) != 0);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        if (session == null) return;
        updates.resume();
        if (startOnResume) {
            startOnResume = false;
            start();
        } else render();
    }

    @Override
    protected void onPause() {
        if (updates != null) updates.pause();
        if (dialog != null) {
            dialog.dismiss();
            dialog = null;
        }
        resumed = false;
        main.removeCallbacks(refresh);
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        if (updates != null) updates.save(state);
        super.onSaveInstanceState(state);
    }
}
