package local.maple.monitor;

import android.content.Context;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

final class MonitorPanel {
    private final Context context;
    private final TextView phase, title, subtitle, duration, count, triggers, guidance;
    private final Button action, stop, reset, saveReport, printDetection;

    MonitorPanel(View view) {
        context = view.getContext();
        phase = view.findViewById(R.id.phase);
        title = view.findViewById(R.id.status);
        subtitle = view.findViewById(R.id.context);
        guidance = view.findViewById(R.id.guidance);
        duration = view.findViewById(R.id.duration);
        count = view.findViewById(R.id.count);
        triggers = view.findViewById(R.id.triggers);
        action = view.findViewById(R.id.action);
        stop = view.findViewById(R.id.stop_action);
        reset = view.findViewById(R.id.reset);
        saveReport = view.findViewById(R.id.save_report);
        printDetection = view.findViewById(R.id.print_detection);
        LinearLayout metrics = view.findViewById(R.id.metrics);
        metrics.addOnLayoutChangeListener((v, left, top, right, bottom, l, t, r, b) -> {
            if (right - left != r - l) arrangeMetrics(metrics, right - left);
        });
    }

    private void arrangeMetrics(LinearLayout metrics, int width) {
        // 窄屏和大字号下让数据换行排列，保留完整小时数和系统字号。
        boolean stack = width < duration.getPaint().measureText("00:00:00") * 2.3f;
        int orientation = stack ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL;
        int gap = context.getResources().getDimensionPixelSize(R.dimen.gutter);
        metrics.setOrientation(orientation);
        for (int i = 0; i < metrics.getChildCount(); i++) {
            View group = metrics.getChildAt(i);
            LinearLayout.LayoutParams p = (LinearLayout.LayoutParams) group.getLayoutParams();
            p.width = stack ? LinearLayout.LayoutParams.MATCH_PARENT : 0;
            p.weight = stack ? 0 : i == 0 && width < duration.getPaint().measureText("00:00:00") * 3 ? 1.6f : 1f;
            p.topMargin = stack && i > 0 ? gap : 0;
            group.setLayoutParams(p);
        }
    }

    void render(MonitorState state, int checks) {
        boolean active = state.mode == Session.Mode.ACTIVE;
        boolean starting = state.mode == Session.Mode.STARTING;
        boolean stopped = state.mode == Session.Mode.STOPPED;
        setText(phase, context.getString(phase(state.mode)));
        phase.setTextColor(context.getColor(state.mode == Session.Mode.FAILED ? R.color.alert
                : active ? R.color.action : R.color.secondary));
        setText(title, context.getString(status(state.verdict)));
        int color = context.getColor(color(state.verdict));
        if (title.getCurrentTextColor() != color) title.setTextColor(color);
        setText(subtitle, explain(state, checks));
        setText(guidance, context.getString(guide(state.mode)));
        setText(duration, MonitorState.clock(state.now));
        boolean measured = state.snapshot.lastValid >= 0 || !state.groups.isEmpty();
        String blank = context.getString(R.string.unknown);
        setText(count, measured ? Integer.toString(state.groups.size()) : blank);
        setText(triggers, measured ? Long.toString(state.snapshot.triggers) : blank);
        count.setTextColor(state.groups.isEmpty() ? context.getColor(R.color.ink) : color);
        action.setEnabled(!active && !starting);
        stop.setEnabled(active);
        reset.setEnabled(!starting && state.mode != Session.Mode.IDLE);
        reset.setTextColor(context.getColor(reset.isEnabled() ? R.color.action : R.color.secondary));
        saveReport.setVisibility(stopped ? View.VISIBLE : View.GONE);
        printDetection.setVisibility(View.VISIBLE);
    }

    void printing(boolean busy) {
        printDetection.setEnabled(!busy);
        printDetection.setText(busy ? R.string.print_busy : R.string.print_detection);
    }

    static int phase(Session.Mode mode) {
        switch (mode) {
            case ACTIVE: return R.string.running;
            case STARTING: return R.string.service_starting;
            case FAILED: return R.string.failed;
            case STOPPED: return R.string.stopped;
            default: return R.string.ready;
        }
    }

    private static int guide(Session.Mode mode) {
        switch (mode) {
            case STARTING: return R.string.guide_starting;
            case ACTIVE: return R.string.guide_active;
            case STOPPED: return R.string.guide_stopped;
            case FAILED: return R.string.failed_detail;
            default: return R.string.guide_idle;
        }
    }

    private static int status(MonitorState.Verdict verdict) {
        switch (verdict) {
            case IDLE: return R.string.idle;
            case STARTING: case COLLECTING: return R.string.collecting;
            case FAILED: return R.string.failed;
            case INSUFFICIENT: return R.string.no_data;
            case STALE: return R.string.stale;
            case PENDING: return R.string.observed;
            case WATCH: return R.string.grade_watch;
            case ALERT: return R.string.grade_alert;
            case CLEAR: return R.string.no_trigger;
            default: throw new AssertionError(verdict);
        }
    }

    private static int color(MonitorState.Verdict verdict) {
        switch (verdict) {
            case FAILED: case ALERT: return R.color.alert;
            case WATCH: case PENDING: case STALE: case INSUFFICIENT: return R.color.watch;
            case COLLECTING: case STARTING: return R.color.action;
            default: return R.color.ink;
        }
    }

    private String explain(MonitorState state, int checks) {
        if (state.mode == Session.Mode.IDLE) return context.getString(R.string.local_only);
        if (state.mode == Session.Mode.STARTING) return context.getString(R.string.waiting_data);
        String info;
        if (!state.fresh) {
            boolean waiting = state.warmingUp() && state.snapshot.lastValid < 0;
            info = context.getString(waiting ? R.string.waiting_data : R.string.cannot_judge);
        } else {
            int format = state.mode == Session.Mode.ACTIVE ? R.string.coverage : R.string.final_coverage;
            info = context.getString(format, state.valid, checks);
        }
        return context.getString(R.string.graphics_summary, info,
                graphicsResult(state, GpuWindows.SF), graphicsResult(state, GpuWindows.GPU));
    }

    private String graphicsResult(MonitorState state, int number) {
        Engine.Sample sample = state.snapshot.samples.get(number);
        String latest = context.getString(EvidencePanel.graphicsStatus(sample, state.now));
        long triggers = state.graphicsTriggers(number);
        return triggers == 0 ? latest : context.getString(R.string.graphics_total, triggers, latest);
    }

    static void setText(TextView view, String text) {
        if (!text.contentEquals(view.getText())) view.setText(text);
    }
}
