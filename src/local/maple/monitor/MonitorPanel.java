package local.maple.monitor;

import android.content.Context;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

final class MonitorPanel {
    private final Context context;
    private final TextView title, subtitle, duration, count, triggers;
    private final SampleStrip strip;
    private final Button action, saveReport;

    MonitorPanel(View view) {
        context = view.getContext();
        title = view.findViewById(R.id.status);
        subtitle = view.findViewById(R.id.context);
        strip = view.findViewById(R.id.strip);
        TextView caption = view.findViewById(R.id.strip_title);
        caption.setText(context.getString(R.string.strip_title, Engine.SECONDS));
        duration = view.findViewById(R.id.duration);
        count = view.findViewById(R.id.count);
        triggers = view.findViewById(R.id.triggers);
        action = view.findViewById(R.id.action);
        saveReport = view.findViewById(R.id.save_report);
        LinearLayout metrics = view.findViewById(R.id.metrics);
        metrics.addOnLayoutChangeListener((v, left, top, right, bottom, l, t, r, b) -> {
            if (right - left != r - l) arrangeMetrics(metrics, right - left);
        });
    }

    private void arrangeMetrics(LinearLayout metrics, int width) {
        // 空间不足时改用纵排，不缩小系统字体，也不裁掉累计小时数。
        boolean stack = width < duration.getPaint().measureText("00:00:00") * 2.3f;
        int orientation = stack ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL;
        if (metrics.getOrientation() == orientation) return;
        metrics.setOrientation(orientation);
        int gap = context.getResources().getDimensionPixelSize(R.dimen.gutter);
        for (int i = 0; i < metrics.getChildCount(); i++) {
            View group = metrics.getChildAt(i);
            LinearLayout.LayoutParams p = (LinearLayout.LayoutParams) group.getLayoutParams();
            p.width = stack ? LinearLayout.LayoutParams.MATCH_PARENT : 0;
            p.weight = stack ? 0 : i == 0 ? 1.6f : 1f;
            p.topMargin = stack && i > 0 ? gap : 0;
            group.setLayoutParams(p);
        }
    }

    void render(MonitorState state, int checks) {
        int status = status(state);
        setText(title, context.getString(status));
        int color = color(status);
        if (title.getCurrentTextColor() != color) title.setTextColor(color);
        setText(subtitle, explain(state, checks));
        strip.update(state.snapshot, state.now);
        setText(duration, MonitorState.clock(state.now));
        boolean measured = state.snapshot.lastValid >= 0 || !state.snapshot.findings.isEmpty();
        String blank = context.getString(R.string.unknown);
        setText(count, measured ? Integer.toString(state.snapshot.findings.size()) : blank);
        setText(triggers, measured ? Long.toString(state.snapshot.triggers) : blank);
        setText(action, context.getString(actionLabel(state.mode)));
        saveReport.setVisibility(state.mode == Session.Mode.STOPPED ? View.VISIBLE : View.GONE);
    }

    private static int actionLabel(Session.Mode mode) {
        switch (mode) {
            case ACTIVE: return R.string.stop;
            case IDLE: return R.string.start;
            default: return R.string.restart;
        }
    }

    private static int status(MonitorState state) {
        switch (state.mode) {
            case IDLE: return R.string.idle;
            case FAILED: return R.string.failed;
            case STOPPED: return R.string.stopped;
            default: break;
        }
        if (!state.fresh) {
            if (state.snapshot.lastValid >= 0) return R.string.stale;
            return state.warmingUp() ? R.string.collecting : R.string.no_data;
        }
        if (!state.snapshot.findings.isEmpty()) {
            return state.snapshot.findings.get(0).grade == RuleBook.ALERT ? R.string.recorded : R.string.attention;
        }
        if (state.observed) return R.string.observed;
        return state.warmingUp() ? R.string.collecting : R.string.no_trigger;
    }

    private int color(int status) {
        if (status == R.string.failed || status == R.string.recorded) return context.getColor(R.color.alert);
        if (status == R.string.attention || status == R.string.observed || status == R.string.stale
                || status == R.string.no_data) return context.getColor(R.color.watch);
        if (status == R.string.collecting) return context.getColor(R.color.action);
        return context.getColor(R.color.ink);
    }

    private String explain(MonitorState state, int checks) {
        if (state.mode == Session.Mode.IDLE) return context.getString(R.string.local_only);
        if (state.mode == Session.Mode.FAILED) return context.getString(R.string.failed_detail);
        if (!state.fresh) {
            boolean waiting = state.warmingUp() && state.snapshot.lastValid < 0;
            return context.getString(waiting ? R.string.waiting_data : R.string.cannot_judge);
        }
        int format = state.mode == Session.Mode.STOPPED ? R.string.final_coverage : R.string.coverage;
        return context.getString(format, state.valid, checks);
    }

    static void setText(TextView view, String text) {
        if (!text.contentEquals(view.getText())) view.setText(text);
    }
}
