package local.maple.monitor;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Set;

/** 同一次绘制用同一份单调时钟和引擎快照，运行状态与本轮结论分开。 */
final class MonitorState {
    enum Verdict { IDLE, STARTING, COLLECTING, INSUFFICIENT, STALE, CLEAR, PENDING, WATCH, ALERT, FAILED }

    static final class Group {
        final List<Engine.Finding> records = new ArrayList<>();
        final Set<Integer> collectorPids = new HashSet<>();
        long triggers;

        void add(Engine.Finding record) {
            records.add(record);
            triggers += record.times;
            Engine.Origin origin = record.sample.value.origin;
            if (origin != null) collectorPids.add(origin.pid);
        }
    }

    final Map<String, Group> groups = new LinkedHashMap<>();
    final Verdict verdict;
    final Session.Mode mode;
    final Engine.Snapshot snapshot;
    final long now, round;
    final int sources, valid, limited;
    final boolean observed, fresh, partialPid;

    static MonitorState capture(Session session) {
        Session.Mode mode;
        Engine.Snapshot snapshot;
        long now, round;
        synchronized (session) {
            mode = session.mode();
            snapshot = session.snapshot();
            now = session.age();
            round = session.epoch();
        }
        return new MonitorState(mode, snapshot, now, round);
    }

    MonitorState(Session.Mode mode, Engine.Snapshot snapshot, long now) {
        this(mode, snapshot, now, 0);
    }

    private MonitorState(Session.Mode mode, Engine.Snapshot snapshot, long now, long round) {
        this.mode = mode;
        this.snapshot = snapshot;
        this.now = now;
        this.round = round;
        Set<String> readable = new HashSet<>();
        int checks = 0, blocked = 0;
        boolean signal = false;
        for (Engine.Sample sample : snapshot.samples.values()) {
            if (!sample.fresh(now)) continue;
            Engine.Reading value = sample.value;
            if (value.valid()) readable.add(sample.rule.source);
            if (sample.rule.mode.equals("inventory")) continue;
            if (value.valid()) checks++;
            if (value.state == Engine.State.UNAVAILABLE) blocked++;
            if (value.state == Engine.State.OBSERVED) signal = true;
        }
        sources = readable.size();
        valid = checks;
        Engine.Sample pid = snapshot.samples.get(ProcessStatusReport.PIDFD);
        partialPid = snapshot.pid.partial() && pid != null && pid.fresh(now) && pid.value.valid();
        limited = blocked + (partialPid ? 1 : 0);
        observed = signal;
        fresh = snapshot.fresh(now) && checks > 0;
        for (Engine.Finding finding : snapshot.findings) {
            groups.computeIfAbsent(finding.point, ignored -> new Group()).add(finding);
        }
        verdict = verdict();
    }

    // 第 113 项可能同时有有效读数和受限目标，等待项不能把它减两次。
    int waiting(int total) { return total - valid - limited + (partialPid ? 1 : 0); }

    // SF 和 GPU 各自独立成组。最近窗口即使已过期或被清除，整轮次数仍以详情为准。
    long graphicsTriggers(int number) {
        for (Group group : groups.values()) {
            if (group.records.get(0).sample.rule.number == number) return group.triggers;
        }
        return 0;
    }

    private Verdict verdict() {
        if (mode == Session.Mode.IDLE) return Verdict.IDLE;
        if (mode == Session.Mode.STARTING) return Verdict.STARTING;
        // 停止或读数过期不抹掉已确认的历史记录，卡片另行显示运行状态。
        if (!snapshot.findings.isEmpty()) {
            return snapshot.findings.get(0).grade == RuleBook.ALERT ? Verdict.ALERT : Verdict.WATCH;
        }
        if (mode == Session.Mode.FAILED) return Verdict.FAILED;
        if (!fresh) {
            if (snapshot.lastValid >= 0) return Verdict.STALE;
            return warmingUp() ? Verdict.COLLECTING : Verdict.INSUFFICIENT;
        }
        if (observed) return Verdict.PENDING;
        if (now < Engine.WARMUP_MS) return warmingUp() ? Verdict.COLLECTING : Verdict.INSUFFICIENT;
        return Verdict.CLEAR;
    }

    boolean warmingUp() {
        return mode == Session.Mode.ACTIVE && (now < Engine.WARMUP_MS || snapshot.samples.isEmpty()
                && now - snapshot.time < Engine.WARMUP_MS);
    }

    static String clock(long millis) {
        long seconds = millis / 1000;
        if (seconds < 3600) return String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60);
        return String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
    }
}
