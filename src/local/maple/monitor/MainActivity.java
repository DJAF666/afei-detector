package local.maple.monitor;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** 会话只属于当前前台页面；离开后不自动重新采集。 */
public final class MainActivity extends Activity {
    private static final int TWO_PANES_DP = 640;
    private static final int REFRESH_MS = 500;
    private static final int SAVE_REPORT = 1;
    private boolean choosingFile;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable refresh = this::render;
    private Session session;
    private MonitorPanel panel;
    private EvidencePanel evidence;
    private AlertDialog dialog;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_main);
        findViewById(R.id.help).setOnClickListener(v -> showHelp());
        LinearLayout panes = findViewById(R.id.panes);
        boolean wide = getResources().getConfiguration().screenWidthDp >= TWO_PANES_DP;
        LinearLayout first = column(panes, false, wide);
        View summary = getLayoutInflater().inflate(R.layout.summary, first, false);
        first.addView(summary);
        Button action = summary.findViewById(R.id.action);
        try {
            session = (Session) getLastNonConfigurationInstance();
            choosingFile = session != null;
            if (!choosingFile) session = new Session(this, readBook());
        } catch (IOException failure) {
            showLoadError(summary, action);
            return;
        }
        LinearLayout last = wide ? column(panes, true, false) : first;
        View results = getLayoutInflater().inflate(R.layout.results, last, false);
        if (!wide) results.setPadding(0, getResources().getDimensionPixelSize(R.dimen.gutter) * 3 / 2, 0, 0);
        last.addView(results);
        panel = new MonitorPanel(summary);
        evidence = new EvidencePanel(results, session.book);
        action.setOnClickListener(v -> toggle());
        summary.findViewById(R.id.save_report).setOnClickListener(v -> chooseFile());
        results.findViewById(R.id.sources).setOnClickListener(v -> showSources());
    }

    private LinearLayout column(LinearLayout panes, boolean sharedStart, boolean sharedEnd) {
        int gutter = getResources().getDimensionPixelSize(R.dimen.gutter);
        ScrollView scroll = new ScrollView(this);
        panes.addView(scroll, new LinearLayout.LayoutParams(0, MATCH_PARENT, 1));
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPaddingRelative(sharedStart ? gutter / 2 : gutter, gutter / 2,
                sharedEnd ? gutter / 2 : gutter, 2 * gutter);
        scroll.addView(column, MATCH_PARENT, WRAP_CONTENT);
        return column;
    }

    private RuleBook readBook() throws IOException {
        try (InputStream rules = getAssets().open("rules.tsv");
             InputStream families = getAssets().open("families.tsv")) {
            return new RuleBook(rules, families);
        }
    }

    private void showLoadError(View summary, Button action) {
        TextView status = summary.findViewById(R.id.status);
        status.setText(R.string.rule_error);
        status.setTextColor(getColor(R.color.alert));
        ((TextView) summary.findViewById(R.id.context)).setText(R.string.rule_error_detail);
        summary.findViewById(R.id.metrics).setVisibility(View.GONE);
        summary.findViewById(R.id.strip_title).setVisibility(View.GONE);
        summary.findViewById(R.id.strip).setVisibility(View.GONE);
        summary.findViewById(R.id.strip_legend).setVisibility(View.GONE);
        action.setText(R.string.retry);
        action.setOnClickListener(v -> recreate());
    }

    private void showHelp() {
        dialog = new AlertDialog.Builder(this).setTitle(R.string.instructions_title)
                .setMessage(getString(R.string.instructions, Engine.WARMUP_MS / 1000))
                .setPositiveButton(android.R.string.ok, null).show();
    }

    private void showSources() {
        MonitorState state = MonitorState.capture(session);
        dialog = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.source_snapshot, MonitorState.clock(state.now)))
                .setMessage(evidence.sourceDetails(state))
                .setPositiveButton(android.R.string.ok, null).show();
    }

    private void chooseFile() {
        if (choosingFile || session.mode() != Session.Mode.STOPPED) return;
        Intent create = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("text/plain").putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                .putExtra(Intent.EXTRA_TITLE, getString(R.string.app_name) + ".txt");
        choosingFile = true;
        try {
            startActivityForResult(create, SAVE_REPORT);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            choosingFile = false;
            Toast.makeText(this, R.string.picker_unavailable, Toast.LENGTH_LONG).show();
        }
    }

    // 文件选择器会暂停本页。只跨配置变化保留这份停止的会话，不把读数存入系统状态包。
    @Override
    public Object onRetainNonConfigurationInstance() {
        return choosingFile ? session : null;
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != SAVE_REPORT) return;
        boolean ready = choosingFile && session != null && session.mode() == Session.Mode.STOPPED;
        choosingFile = false;
        if (result != RESULT_OK) return;
        Uri uri = data == null ? null : data.getData();
        if (!ready || uri == null || !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) {
            Toast.makeText(this, ready ? R.string.save_failed : R.string.report_lost, Toast.LENGTH_LONG).show();
            return;
        }
        Context app = getApplicationContext();
        RuleBook book = session.book;
        Engine.Snapshot frozen = session.snapshot();
        new Thread(() -> saveReport(app, uri, book, frozen), "MapleReport").start();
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

    private void toggle() {
        if (choosingFile) return;
        Session.Mode mode = session.mode();
        if (mode == Session.Mode.ACTIVE) {
            session.finish(Session.Mode.STOPPED);
            render();
        } else if (mode == Session.Mode.STOPPED || mode == Session.Mode.FAILED) {
            dialog = new AlertDialog.Builder(this).setTitle(R.string.restart_title)
                    .setMessage(R.string.restart_message)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.restart, (d, which) -> start()).show();
        } else {
            start();
        }
    }

    private void start() {
        session.start();
        render();
    }

    private void render() {
        main.removeCallbacks(refresh);
        MonitorState state = MonitorState.capture(session);
        panel.render(state, session.book.checks);
        evidence.render(state);
        if (state.mode == Session.Mode.ACTIVE) main.postDelayed(refresh, REFRESH_MS);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (session != null) session.touch(event);
        return super.dispatchTouchEvent(event);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (session != null) render();
    }

    @Override
    protected void onPause() {
        if (dialog != null) {
            dialog.dismiss();
            dialog = null;
        }
        if (session != null && !choosingFile) {
            session.finish(Session.Mode.IDLE);
            render();
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacks(refresh);
        if (session != null && !(choosingFile && isChangingConfigurations())) session.close();
        super.onDestroy();
    }
}
