package local.maple.monitor;

import android.content.Context;
import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.StyleSpan;
import android.view.View;
import android.widget.TextView;

import java.util.Map;
import java.util.function.Consumer;

/** 点开来源时冻结当时的读数，便于逐项核对；未接入项与实际采样分列。 */
final class EvidencePanel {
    private final Context context;
    private final RuleBook book;
    private final FindingList list;
    final FindingDetails details;
    private final TextView empty, summary, heading, copyHint, pidTarget;
    private final SampleStrip strip;

    EvidencePanel(View view, RuleBook book, Consumer<Engine.Finding> inspect) {
        context = view.getContext();
        this.book = book;
        details = new FindingDetails(context);
        list = new FindingList(view.findViewById(R.id.findings), details, inspect);
        heading = view.findViewById(R.id.evidence_heading);
        copyHint = view.findViewById(R.id.copy_hint);
        empty = view.findViewById(R.id.empty);
        summary = view.findViewById(R.id.source_summary);
        pidTarget = view.findViewById(R.id.pid_target);
        strip = view.findViewById(R.id.strip);
        TextView caption = view.findViewById(R.id.strip_title);
        caption.setText(context.getString(R.string.strip_title, Engine.SECONDS));
        TextView scope = view.findViewById(R.id.scope_summary);
        scope.setText(context.getString(R.string.scope_summary, book.checks, book.inventories,
                book.windows, book.rules.size() - book.checks - book.inventories - book.windows));
    }

    void render(MonitorState state) {
        int size = state.snapshot.findings.size();
        MonitorPanel.setText(heading, context.getString(R.string.evidence_counts, state.groups.size(), size));
        copyHint.setVisibility(size == 0 ? View.GONE : View.VISIBLE);
        empty.setVisibility(size > 0 ? View.GONE : View.VISIBLE);
        if (size == 0) MonitorPanel.setText(empty, hint(state));
        list.render(state.groups, state.round);
        strip.update(state.snapshot, state.now);
        String report = state.snapshot.samples.isEmpty()
                ? context.getString(R.string.source_idle, book.periods.size())
                : context.getString(R.string.source_summary, state.sources, book.periods.size(),
                        state.limited, state.waiting(book.checks));
        Engine.Sample pid = state.snapshot.samples.get(ProcessStatusReport.PIDFD);
        int targetPid = state.snapshot.pid.target;
        boolean active = state.mode == Session.Mode.ACTIVE;
        if (active || pid != null || targetPid != PidWindow.AUTO) {
            report = context.getString(R.string.pid_summary, report, pidLabel(state, false));
        }
        MonitorPanel.setText(summary, report);
        boolean supported = pid == null || !("UNSUPPORTED".equals(pid.value.detail) || "NO_NATIVE".equals(pid.value.detail));
        pidTarget.setVisibility(active && (supported || targetPid != PidWindow.AUTO) ? View.VISIBLE : View.GONE);
        if (active) MonitorPanel.setText(pidTarget, targetPid == PidWindow.AUTO ? context.getString(R.string.pid_choose)
                : context.getString(R.string.pid_change, targetPid));
    }

    private String hint(MonitorState state) {
        switch (state.verdict) {
            case IDLE: return context.getString(R.string.idle_hint);
            case STARTING: case COLLECTING: return context.getString(R.string.collecting_hint);
            case CLEAR: return context.getString(R.string.clear_hint);
            case PENDING:
                String text = context.getString(R.string.observed_hint);
                for (Engine.Sample sample : state.snapshot.samples.values()) {
                    if (sample.count == 0 || !sample.fresh(state.now)) continue;
                    String reason = pendingReason(sample);
                    text = context.getString(R.string.pending_detail, text, sample.rule.title, reason);
                }
                return text;
            default: return context.getString(R.string.data_hint);
        }
    }

    private String pendingReason(Engine.Sample sample) {
        if (sample.process != null) return progress(sample.process);
        if (sample.count >= sample.rule.rounds && sample.rule.paired) return context.getString(R.string.pending_peer);
        return context.getString(R.string.pending_count, sample.count, sample.rule.rounds);
    }

    private String progress(PidWindow.Hit hit) {
        long span = hit.last - hit.first;
        if (hit.confirmed) return context.getString(R.string.pid_confirmed, hit.pid, hit.count, span);
        int count = hit.remainingCount();
        long time = hit.remainingMs();
        String need = count == 0 ? context.getString(R.string.pid_need_time, time)
                : time == 0 ? context.getString(R.string.pid_need_count, count)
                : context.getString(R.string.pid_need_both, count, time);
        return context.getString(R.string.pid_progress, hit.pid, hit.count, span, need);
    }

    private String pidTime(long time) {
        return time < 0 ? context.getString(R.string.not_sampled)
                : context.getString(R.string.pid_clock, MonitorState.clock(time), time % 1000);
    }

    private String pidReason(String code) {
        if ("PID_INTERVAL".equals(code)) return context.getString(R.string.pid_interval, PidWindow.MAX_GAP_MS);
        return context.getString("UNSUPPORTED".equals(code) ? R.string.pid_unsupported : reason(code));
    }

    private String interruption(PidCoverage.View view) {
        String reason = pidReason(view.interruption);
        String time = pidTime(view.interruptedAt);
        if (view.interruptedPid == PidWindow.AUTO) return context.getString(R.string.pid_reset_all, time, reason);
        return context.getString(R.string.pid_reset, time, view.interruptedPid, reason);
    }

    private String comparison(PidCoverage.Check check) {
        switch (check.result) {
            case UNKNOWN: return context.getString(R.string.pid_unknown, pidReason(check.reason));
            case EXCLUDED: return pidReason(check.reason);
            case NOT_LISTED: return check.reason == null ? context.getString(R.string.pid_not_listed)
                    : pidReason(check.reason);
            case UNREADABLE: return context.getString(R.string.pid_unreadable, pidReason(check.reason));
            case CLEAR: return context.getString(R.string.pid_was_clear);
            case PENDING: return context.getString(R.string.pid_was_pending);
            case CONFIRMED: return context.getString(R.string.pid_was_confirmed);
            default: throw new AssertionError(check.result);
        }
    }

    private String scanLabel(PidScan scan) {
        if (!scan.healthy()) return context.getString(R.string.pid_scan_limited, pidReason(scan.problem));
        String state = scan.status == PidScan.HOLDING ? context.getString(R.string.pid_scan_holding)
                : scan.status == PidScan.COOLDOWN
                ? context.getString(R.string.pid_scan_cooling, (scan.cooldownRemainingMs + 999) / 1000)
                : context.getString(R.string.pid_scanning);
        return context.getString(R.string.pid_scan_progress, scan.limit, scan.cursor, scan.rounds,
                scan.visited, state);
    }

    private String automaticComparison(PidCoverage.Check check) {
        String result = comparison(check);
        return check.source == null ? result : result + " · " + details.pidSource(check.source);
    }

    private String pidLabel(MonitorState state, boolean detailed) {
        PidCoverage.View view = state.snapshot.pid;
        Engine.Sample sample = state.snapshot.samples.get(ProcessStatusReport.PIDFD);
        StringBuilder out = new StringBuilder();
        if (view.automatic == null) {
            out.append(context.getString(R.string.pid_automatic, pidTime(view.time)));
            if (view.time >= 0 && view.candidates >= 0) {
                out.append(context.getString(R.string.pid_totals, view.candidates, view.valid));
            }
            if (view.partial()) out.append("\n").append(context.getString(R.string.pid_partial,
                    view.candidates - view.valid, pidReason(view.problem)));
            if (view.scan != null) out.append("\n").append(scanLabel(view.scan));
            if (view.systemUnavailable) out.append("\n").append(context.getString(R.string.pid_system_unavailable));
        } else {
            out.append(context.getString(R.string.pid_manual, view.target, pidTime(view.time)));
        }
        if (sample != null) out.append("\n").append(pidReading(view, sample, state.now));
        if (view.excludedSelf && view.candidates == 0) out.append("\n").append(context.getString(R.string.pid_self));
        if (view.interruption != null) out.append("\n").append(interruption(view));
        if (view.open != null) out.append("\n").append(context.getString(R.string.pid_live_pair, view.open, view.exists));
        if (view.automatic != null) {
            out.append("\n").append(context.getString(R.string.pid_compare, pidTime(view.automatic.time),
                    automaticComparison(view.automatic)));
        }
        if (detailed && view.owner > 0) {
            out.append("\n").append(context.getString(R.string.pid_collector, view.owner, view.tid));
        }
        if (detailed && sample != null && sample.process != null && sample.process.automatic) {
            PidWindow.Hit hit = sample.process;
            String uid = hit.uid < 0 ? context.getString(R.string.pid_uid_unknown) : Integer.toString(hit.uid);
            out.append("\n").append(context.getString(R.string.pid_auto_pair, hit.pid, uid, hit.open, hit.exists));
            out.append("\n").append(details.pidSource(hit.source));
        }
        return out.toString();
    }

    private String pidReading(PidCoverage.View view, Engine.Sample sample, long now) {
        if (view.target == PidWindow.AUTO && view.candidates < 0) {
            return context.getString(R.string.pid_unknown, pidReason(view.problem));
        }
        if (!sample.value.valid() && !view.partial()) return pidReason(sample.value.detail);
        if (!sample.fresh(now)) return context.getString(R.string.expired);
        if (sample.process != null) return progress(sample.process);
        return context.getString(R.string.pid_agree, view.valid);
    }

    CharSequence sourceDetails(MonitorState state) {
        SpannableStringBuilder out = new SpannableStringBuilder();
        for (Map.Entry<String, Long> source : book.periods.entrySet()) {
            String label = source.getKey().equals("native_gpu") ? context.getString(R.string.gpu_source)
                    : context.getString(R.string.source_heading, source.getKey(), source.getValue());
            heading(out, label);
            for (RuleBook.Rule rule : book.rules.values()) {
                if (!rule.enabled() || !rule.source.equals(source.getKey())) continue;
                out.append("\n").append(context.getString(R.string.source_scope, rule.number, rule.title, rule.scope));
                if (!rule.mode.equals("inventory")) {
                    out.append("\n").append(context.getString(R.string.point_rule, level(rule), details.requirement(rule)));
                }
                out.append("\n").append(rule.number == ProcessStatusReport.PIDFD ? pidLabel(state, true)
                        : reading(state.snapshot.samples.get(rule.number), state.now));
                if (DetectionAttribution.supports(rule.number)) {
                    out.append("\n").append(DetectionAttribution.point(rule, state.snapshot, state.now));
                }
            }
        }
        return out;
    }

    CharSequence inactiveDetails() {
        SpannableStringBuilder out = new SpannableStringBuilder(context.getString(R.string.inactive_scope));
        appendInactive(out, "window", R.string.offline_title, book.windows);
        int catalog = book.rules.size() - book.checks - book.inventories - book.windows;
        appendInactive(out, "catalog", R.string.catalog_title, catalog);
        return out;
    }

    String printReason(RuleBook.Rule rule, MonitorState state) {
        Engine.Sample sample = state.snapshot.samples.get(rule.number);
        if (sample == null) return context.getString(R.string.not_sampled);
        String value = rule.number == ProcessStatusReport.PIDFD ? pidLabel(state, true)
                : reading(sample, state.now);
        if (!sample.fresh(state.now)) {
            value += "\n" + context.getString(R.string.print_last_detail, sample.value.detail);
        }
        if (rule.mode.equals("inventory")) return value;
        return value + "\n" + context.getString(R.string.field_requirement) + "：" + details.requirement(rule);
    }

    private void appendInactive(SpannableStringBuilder out, String mode, int title, int count) {
        heading(out, context.getString(title, count));
        for (RuleBook.Rule rule : book.rules.values()) {
            if (!mode.equals(rule.mode)) continue;
            out.append("\n\n").append(context.getString(R.string.inactive_point,
                    rule.number, rule.title, level(rule), rule.source, rule.scope));
        }
    }

    private String level(RuleBook.Rule rule) {
        return context.getString(rule.grade == RuleBook.ALERT ? R.string.point_alert : R.string.point_watch);
    }

    private static void heading(SpannableStringBuilder out, String heading) {
        if (out.length() > 0) out.append("\n\n");
        int start = out.length();
        out.append(heading);
        out.setSpan(new StyleSpan(Typeface.BOLD), start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    static int graphicsStatus(Engine.Sample sample, long now) {
        if (sample == null) return R.string.not_sampled;
        if (!sample.fresh(now)) return R.string.expired;
        if (!sample.value.valid()) return reason(sample.value.detail);
        return sample.value.state == Engine.State.OBSERVED ? R.string.gpu_match : R.string.gpu_clear;
    }

    private String reading(Engine.Sample sample, long now) {
        if (sample == null) return context.getString(R.string.not_sampled);
        if (!sample.fresh(now)) return context.getString(R.string.expired);
        Engine.Reading value = sample.value;
        String label;
        if (sample.rule.graphics()) label = context.getString(graphicsStatus(sample, now));
        else if (!value.valid()) label = context.getString(reason(value.detail));
        else if (sample.rule.mode.equals("inventory")) label = context.getString(R.string.inventory);
        else if (value.state == Engine.State.OBSERVED) label = context.getString(R.string.read_observed, sample.count);
        else label = context.getString(R.string.read_clear);
        return context.getString(R.string.source_value, label, value.detail);
    }

    private static int reason(String code) {
        if (code.startsWith("GPU_PROPERTY:")) return R.string.gpu_property_failed;
        if (code.startsWith("GPU_WARMUP:")) return R.string.gpu_warmup;
        if (code.startsWith("BASELINE:")) return R.string.baseline_wait;
        switch (code) {
            case "CROSS_SCANNING": return R.string.cross_scanning;
            case "CROSS_UNSUPPORTED": return R.string.cross_unsupported;
            case "CROSS_CONTROL": return R.string.cross_control;
            case "CROSS_READ": return R.string.cross_read;
            case "CROSS_FORMAT": return R.string.cross_format;
            case "CROSS_STALE": return R.string.cross_stale;
            case "PID_NOT_CANDIDATE": return R.string.pid_not_candidate;
            case "PID_SCANNING": return R.string.pid_scan_pending;
            case "PID_SCAN_COOLDOWN": return R.string.pid_scan_cooldown;
            case "PID_SCAN_UNSUPPORTED": return R.string.pid_scan_unsupported;
            case "PID_SCAN_CONTROL": return R.string.pid_control;
            case "PID_SCAN_READ": return R.string.pid_scan_read;
            case "PID_SCAN_FORMAT": return R.string.pid_scan_format;
            case "PID_LIST": return R.string.pid_no_list;
            case "PID_NO_AUTO": return R.string.pid_no_auto;
            case "PID_EMPTY": return R.string.pid_empty;
            case "PID_UID": return R.string.pid_uid_changed;
            case "PID_RESULT": return R.string.pid_result_changed;
            case "PID_LOST": return R.string.pid_lost;
            case "PID_AGREE": return R.string.pid_agreed;
            case "PID_NONE": return R.string.pid_none;
            case "PID_SELF": return R.string.pid_self;
            case "PID_CONTROL": return R.string.pid_control;
            case "PID_GONE": return R.string.pid_gone;
            case "PID_CHANGED": return R.string.pid_changed;
            case "PID_GAP": return R.string.pid_gap;
            case "GPU_GAP": return R.string.gpu_gap;
            case "GPU_OPEN": return R.string.gpu_open;
            case "GPU_PROPERTY": return R.string.gpu_property;
            case "GPU_PROPERTY_EPERM": return R.string.gpu_property_eperm;
            case "GPU_PROPERTY_EACCES": return R.string.gpu_property_eacces;
            case "GPU_MAP": return R.string.gpu_map;
            case "GPU_FORMAT": return R.string.gpu_format;
            case "GPU_SELF": return R.string.gpu_self;
            case "GPU_IDLE": return R.string.gpu_idle;
            case "GPU_UNSUPPORTED": return R.string.gpu_unsupported;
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
