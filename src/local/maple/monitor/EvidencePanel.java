package local.maple.monitor;

import android.content.Context;
import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.StyleSpan;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Map;

/** 实时列表只更新发生变化的记录。展开来源时冻结当时的读数，方便逐项阅读。 */
final class EvidencePanel {
    private final Context context;
    private final RuleBook book;
    private final LinearLayout list;
    private final TextView empty, summary;

    EvidencePanel(View view, RuleBook book) {
        context = view.getContext();
        this.book = book;
        list = view.findViewById(R.id.findings);
        empty = view.findViewById(R.id.empty);
        summary = view.findViewById(R.id.source_summary);
        TextView scope = view.findViewById(R.id.scope_summary);
        scope.setText(context.getString(R.string.scope_summary, book.checks, book.inventories,
                book.windows, book.rules.size() - book.checks - book.inventories - book.windows));
    }

    void render(MonitorState state) {
        int size = state.snapshot.findings.size();
        empty.setVisibility(size > 0 ? View.GONE : View.VISIBLE);
        if (size == 0) MonitorPanel.setText(empty, context.getString(hint(state)));
        while (list.getChildCount() > size) list.removeViewAt(list.getChildCount() - 1);
        for (int i = 0; i < size; i++) {
            if (i == list.getChildCount()) LayoutInflater.from(context).inflate(R.layout.finding, list);
            View row = list.getChildAt(i);
            Engine.Finding finding = state.snapshot.findings.get(i);
            if (row.getTag() != finding) bind(row, finding);
        }
        String report = state.snapshot.samples.isEmpty()
                ? context.getString(R.string.source_idle, book.periods.size())
                : context.getString(R.string.source_summary, state.sources, book.periods.size(),
                        state.limited, book.checks - state.valid - state.limited);
        MonitorPanel.setText(summary, report);
    }

    private static int hint(MonitorState state) {
        if (state.mode == Session.Mode.IDLE) return R.string.idle_hint;
        if (state.warmingUp() && state.snapshot.lastValid < 0) return R.string.collecting_hint;
        if (!state.fresh || state.mode == Session.Mode.FAILED) return R.string.data_hint;
        if (state.observed) return R.string.observed_hint;
        return state.warmingUp() ? R.string.collecting_hint : R.string.clear_hint;
    }

    private void bind(View row, Engine.Finding finding) {
        Engine.Sample sample = finding.sample;
        boolean alert = finding.grade == RuleBook.ALERT;
        TextView title = row.findViewById(R.id.finding_title);
        title.setTextColor(context.getColor(alert ? R.color.alert : R.color.watch));
        title.setText(context.getString(R.string.finding_title,
                context.getString(alert ? R.string.grade_alert : R.string.grade_watch), sample.rule.title));
        TextView summary = row.findViewById(R.id.finding_summary);
        summary.setText(context.getString(R.string.finding_summary, MonitorState.clock(finding.first),
                MonitorState.clock(finding.last), finding.times));
        TextView detail = row.findViewById(R.id.finding_detail);
        String text = context.getString(R.string.finding_detail, sample.rule.scope, sample.rule.source, sample.value.detail);
        if (!finding.partners.isEmpty()) {
            StringBuilder titles = new StringBuilder();
            for (int id : finding.partners) {
                if (titles.length() > 0) titles.append(context.getString(R.string.partner_separator));
                titles.append(book.rules.get(id).title);
            }
            text = context.getString(R.string.paired_detail, text, titles);
        }
        detail.setText(text);
        row.setTag(finding);
    }

    CharSequence sourceDetails(MonitorState state) {
        SpannableStringBuilder out = new SpannableStringBuilder();
        for (Map.Entry<String, Long> source : book.periods.entrySet()) {
            if (out.length() > 0) out.append("\n\n");
            int start = out.length();
            out.append(context.getString(R.string.source_heading, source.getKey(), source.getValue()));
            out.setSpan(new StyleSpan(Typeface.BOLD), start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            for (RuleBook.Rule rule : book.rules.values()) {
                if (!rule.enabled() || !rule.source.equals(source.getKey())) continue;
                out.append("\n").append(context.getString(R.string.source_scope, rule.number, rule.scope));
                out.append("\n").append(reading(state.snapshot.samples.get(rule.number), state.now));
            }
        }
        return out;
    }

    private String reading(Engine.Sample sample, long now) {
        if (sample == null) return context.getString(R.string.not_sampled);
        if (!sample.fresh(now)) return context.getString(R.string.expired);
        Engine.Reading value = sample.value;
        String label;
        if (!value.valid()) label = context.getString(reason(value.detail));
        else if (sample.rule.mode.equals("inventory")) label = context.getString(R.string.inventory);
        else if (value.state == Engine.State.OBSERVED) label = context.getString(R.string.read_observed, sample.count);
        else label = context.getString(R.string.read_clear);
        return context.getString(R.string.source_value, label, value.detail);
    }

    private static int reason(String code) {
        if (code.startsWith("BASELINE:")) return R.string.baseline_wait;
        switch (code) {
            case "TOUCH": return R.string.touch_wait;
            case "CLOCK_WINDOWS": return R.string.clock_wait;
            case "NO_NATIVE": return R.string.no_native;
            case "ACCESS": return R.string.limited;
            case "PARTIAL": return R.string.partial;
            case "API29": case "UNSUPPORTED": return R.string.unsupported;
            case "NO_TOUCHSCREEN": return R.string.no_screen;
            default: return R.string.no_reading;
        }
    }
}
