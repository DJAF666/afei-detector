package local.maple.monitor;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Build;
import android.os.PersistableBundle;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.widget.Toast;

/** 展开、独立查看和手动复制使用相同的冻结证据，不在展示时重新读取系统文件。 */
final class FindingDetails {
    private final Context context;

    FindingDetails(Context context) {
        this.context = context;
    }

    String requirement(RuleBook.Rule rule) {
        if (rule.number == GpuWindows.SF) return context.getString(R.string.sf_window_rule);
        if (rule.number == GpuWindows.GPU) return context.getString(R.string.gpu_window_rule);
        if (rule.number == CrossScan.RULE) return context.getString(R.string.cross_window_rule);
        if (rule.number == ProcessStatusReport.PIDFD) {
            return context.getString(R.string.pid_window_rule, rule.rounds, ProcessStatusReport.MIN_SPAN_MS / 1000);
        }
        return context.getString(rule.paired ? R.string.sample_pair : R.string.sample_rule, rule.rounds);
    }

    String grade(Engine.Finding record) {
        return context.getString(record.grade == RuleBook.ALERT ? R.string.grade_alert : R.string.grade_watch);
    }

    String summary(Engine.Finding record) {
        return context.getString(R.string.finding_summary, MonitorState.clock(record.first),
                MonitorState.clock(record.last), record.times);
    }

    CharSequence fields(Engine.Finding record) {
        SpannableStringBuilder out = new SpannableStringBuilder();
        if (DetectionAttribution.supports(record.sample.rule.number)) {
            field(out, R.string.attribution_boundary, DetectionAttribution.boundary(record.sample.rule.number));
        }
        for (Engine.Finding event = record; event != null; event = event.earlierPid) {
            if (record.earlierPid != null) {
                if (out.length() > 0) out.append("\n\n");
                out.append(context.getString(R.string.pid_episode, event.times));
            }
            appendEvent(out, event);
        }
        return out;
    }

    private void appendEvent(SpannableStringBuilder out, Engine.Finding record) {
        Engine.Sample sample = record.sample;
        Engine.Origin origin = sample.value.origin;
        if (sample.process != null) appendTarget(out, sample.process);
        if (sample.cross != null) appendCross(out, sample.cross);
        if (origin != null) {
            field(out, R.string.field_pid, Integer.toString(origin.pid));
            field(out, R.string.field_uid, Integer.toString(origin.uid));
            field(out, R.string.field_selinux, origin.context);
            field(out, R.string.field_caps, origin.capEff);
        }
        if (sample.rule.graphics()) {
            field(out, R.string.gpu_slot, Integer.toString(sample.slot));
            field(out, R.string.gpu_exclusion, context.getString(R.string.gpu_self_excluded));
        }
        field(out, R.string.field_source, sample.rule.source);
        field(out, R.string.field_point, context.getString(R.string.point_id, sample.rule.number, sample.rule.id));
        String scope = sample.cross != null ? context.getString(R.string.cross_feature)
                : sample.process == null ? sample.rule.scope : context.getString(R.string.pid_feature);
        field(out, R.string.field_scope, scope);
        field(out, R.string.field_requirement, requirement(sample.rule));
        field(out, sample.rule.graphics() ? R.string.gpu_windows : R.string.field_count, Integer.toString(sample.count));
        field(out, R.string.field_elapsed, context.getString(R.string.elapsed_ms, sample.confirmationMs()));
        String time = MonitorState.clock(sample.time);
        field(out, R.string.field_time, sample.process == null && sample.cross == null ? time
                : context.getString(R.string.pid_clock, time, sample.time % 1000));
        if (sample.process == null && sample.cross == null) field(out, R.string.field_value, sample.value.detail);
        for (Engine.Sample peer : record.corroboration) {
            field(out, R.string.field_peer, context.getString(R.string.peer_detail,
                    peer.rule.title, peer.rule.source, MonitorState.clock(peer.time), peer.value.detail));
        }
    }

    private void appendTarget(SpannableStringBuilder out, PidWindow.Hit hit) {
        field(out, R.string.pid_origin, pidSource(hit.source));
        field(out, R.string.pid_hint, Integer.toString(hit.pid));
        field(out, R.string.pid_uid, hit.uid < 0 ? context.getString(R.string.pid_uid_unknown)
                : Integer.toString(hit.uid));
        field(out, R.string.field_pid_pair, context.getString(R.string.pid_pair, hit.open, hit.exists));
        field(out, R.string.pid_tid, Integer.toString(hit.tid));
    }

    private void appendCross(SpannableStringBuilder out, CrossScan.Hit hit) {
        field(out, R.string.pid_origin, context.getString(R.string.pid_origin_range));
        field(out, R.string.pid_hint, Integer.toString(hit.pid));
        field(out, R.string.pid_uid, context.getString(R.string.pid_uid_unknown));
        field(out, R.string.pid_tid, Integer.toString(hit.tid));
        field(out, R.string.cross_rechecks, "3");
        field(out, R.string.cross_interfaces, context.getString(R.string.cross_interface_order));
        field(out, R.string.cross_returns, hit.matrix());
        field(out, R.string.cross_scope, context.getString(R.string.cross_scope_limit));
    }

    String pidSource(PidWindow.Source source) {
        switch (source) {
            case SYSTEM: return context.getString(R.string.pid_origin_auto);
            case RANGE: return context.getString(R.string.pid_origin_range);
            case BOTH: return context.getString(R.string.pid_origin_both);
            case MANUAL: return context.getString(R.string.pid_origin_manual);
            default: throw new AssertionError(source);
        }
    }

    private void field(SpannableStringBuilder out, int name, String value) {
        if (out.length() > 0) out.append("\n\n");
        int start = out.length();
        out.append(context.getString(name));
        out.setSpan(new ForegroundColorSpan(context.getColor(R.color.secondary)), start, out.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        out.setSpan(new RelativeSizeSpan(0.85f), start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        out.append("\n").append(value == null ? context.getString(R.string.field_unavailable) : value);
    }

    CharSequence text(Engine.Finding record) {
        return new SpannableStringBuilder(context.getString(R.string.finding_title, grade(record), record.sample.rule.title))
                .append("\n").append(summary(record)).append("\n\n").append(fields(record));
    }

    boolean copy(Engine.Finding record) {
        ClipboardManager clipboard = context.getSystemService(ClipboardManager.class);
        ClipData clip = ClipData.newPlainText(context.getString(R.string.evidence), text(record).toString());
        if (Build.VERSION.SDK_INT >= 33) {
            PersistableBundle extras = new PersistableBundle();
            extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
            clip.getDescription().setExtras(extras);
        }
        try {
            if (clipboard == null) throw new IllegalStateException("Clipboard unavailable");
            clipboard.setPrimaryClip(clip);
            if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show();
        } catch (SecurityException | IllegalStateException unavailable) {
            Toast.makeText(context, R.string.copy_failed, Toast.LENGTH_SHORT).show();
        }
        return true;
    }
}
