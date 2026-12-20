package local.maple.monitor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;
import java.util.function.Supplier;

/** 每次切换目标或重新开始都创建独立窗口；候选来源与连续复核结果分别记录。 */
final class PidWindow {
    enum Source { SYSTEM, RANGE, BOTH, MANUAL }
    static final int AUTO = 0;
    static final long INTERVAL_MS = 1000, MAX_GAP_MS = 2500;
    private static final int ABSENT = -3, DENIED = -1, UNSUPPORTED = -38;
    final int target;
    private long lastTime = -1;
    private Map<Integer, Hit> previous = Collections.emptyMap();

    PidWindow(int target) {
        if (target < AUTO || target > ProcessStatusReport.MAX_PID) throw new IllegalArgumentException("Invalid PID");
        this.target = target;
    }

    /** 0 仅由「恢复自动」使用，不能由文本输入选择。 */
    static int parseTarget(String text) {
        if (text == null) return -1;
        try {
            int pid = Integer.parseInt(text.trim());
            return pid > AUTO && pid <= ProcessStatusReport.MAX_PID ? pid : -1;
        } catch (NumberFormatException invalid) {
            return -1;
        }
    }

    static final class Hit {
        final int pid, uid, open, exists, count, owner, tid;
        final long first, last;
        final boolean automatic, confirmed, newlyConfirmed;
        final Source source;

        Hit(PidCoverage batch, int pid, int uid, Source source, int[] pair, Hit prior) {
            this.pid = pid;
            this.uid = uid;
            owner = batch.owner;
            tid = batch.tid;
            automatic = batch.target == AUTO;
            this.source = source;
            open = pair[0];
            exists = pair[1];
            last = batch.time;
            String reset = resetReason(prior);
            if (reset != null) batch.interrupt(pid, reset);
            boolean continued = prior != null && reset == null;
            first = continued ? prior.first : last;
            count = continued ? Math.min(prior.count + 1, 1_000_000) : 1;
            confirmed = ProcessStatusReport.confirmed(count, last - first);
            newlyConfirmed = confirmed && (!continued || !prior.confirmed);
        }

        private String resetReason(Hit prior) {
            if (prior == null) return null;
            if (prior.uid != uid) return "PID_UID";
            if (prior.exists != exists) return "PID_RESULT";
            return last <= prior.last || last - prior.last > MAX_GAP_MS ? "PID_INTERVAL" : null;
        }

        int remainingCount() { return Math.max(0, ProcessStatusReport.MIN_CONFIRMATIONS - count); }
        long remainingMs() { return Math.max(0, ProcessStatusReport.MIN_SPAN_MS - (last - first)); }
    }

    static final class Frame {
        final Engine.Reading status;
        final List<Hit> hits;
        final Engine.Origin origin;
        final PidCoverage coverage;

        Frame(Engine.Reading status, List<Hit> hits, Engine.Origin origin, PidCoverage coverage) {
            this.status = status;
            this.hits = hits;
            this.origin = origin;
            this.coverage = coverage;
        }
    }

    boolean due(long now) {
        if (lastTime >= 0 && now - lastTime < INTERVAL_MS) return false;
        lastTime = now;
        return true;
    }

    Frame unavailable(long now, String reason) {
        return failed(new PidCoverage(now, target, -1, -1), reason);
    }

    private Frame failed(PidCoverage batch, String reason) {
        if (!previous.isEmpty()) batch.interrupt(target, reason);
        previous = Collections.emptyMap();
        batch.unavailable(reason);
        return new Frame(batch.status(false), Collections.emptyList(), null, batch);
    }

    /** 用采集进程作接口正对照，但它和采集线程绝不成为告警对象。 */
    Frame collect(long now, int owner, int tid, Map<Integer, Integer> visible,
                  IntFunction<int[]> read, Supplier<Engine.Origin> origin) {
        return collect(now, owner, tid, visible, null, read, origin);
    }

    Frame collect(long now, int owner, int tid, Map<Integer, Integer> visible, PidScan scan,
                  IntFunction<int[]> read, Supplier<Engine.Origin> origin) {
        PidCoverage batch = new PidCoverage(now, target, owner, tid, scan);
        batch.systemList(visible != null);
        if (target == owner || target == tid) return failed(batch, "PID_SELF");
        if (target == AUTO && scan != null && scan.status == PidScan.CONTROL_FAILED) {
            return failed(batch, "PID_SCAN_CONTROL");
        }
        if (target == AUTO && visible == null && (scan == null || !scan.healthy())) {
            return failed(batch, scan == null ? "PID_LIST" : scan.problem);
        }
        int[] control = read.apply(owner);
        if (control == null || control.length != 2 || control[0] == UNSUPPORTED) return failed(batch, "UNSUPPORTED");
        if (control[0] != 0 || control[1] != 0) return failed(batch, "PID_CONTROL");
        Map<Integer, Integer> candidates = candidates(visible, scan);
        Map<Integer, Hit> current = new LinkedHashMap<>();
        for (int pid : previous.keySet()) {
            if (!candidates.containsKey(pid)) batch.interrupt(pid, "PID_LOST");
        }
        for (Map.Entry<Integer, Integer> entry : candidates.entrySet()) {
            int pid = entry.getKey();
            Source source = source(pid, entry.getValue(), scan);
            if (!batch.eligible(pid, entry.getValue(), source)) {
                if (previous.containsKey(pid)) batch.interrupt(pid, "PID_LOST");
                continue;
            }
            Hit hit = observe(batch, pid, entry.getValue(), source, read);
            if (hit != null) current.put(pid, hit);
        }
        previous = current;
        if (current.isEmpty()) return new Frame(batch.status(candidates.isEmpty()), Collections.emptyList(), null, batch);
        return new Frame(null, new ArrayList<>(current.values()), origin.get(), batch);
    }

    private Map<Integer, Integer> candidates(Map<Integer, Integer> visible, PidScan scan) {
        // 指定模式不借用系统列表或采集应用的 UID，未知身份用 -1 表示。
        if (target != AUTO) return Collections.singletonMap(target, -1);
        Map<Integer, Integer> result = new LinkedHashMap<>();
        if (visible != null) {
            for (Map.Entry<Integer, Integer> entry : visible.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) result.put(entry.getKey(), entry.getValue());
            }
        }
        if (scan != null && scan.healthy() && scan.candidate > 0) {
            Integer uid = result.get(scan.candidate);
            if (uid == null || uid < 0) result.put(scan.candidate, -1);
        }
        return result;
    }

    private Source source(int pid, int uid, PidScan scan) {
        if (target != AUTO) return Source.MANUAL;
        if (scan == null || !scan.healthy() || scan.candidate != pid) return Source.SYSTEM;
        return uid >= 0 ? Source.BOTH : Source.RANGE;
    }

    private Hit observe(PidCoverage batch, int pid, int uid, Source source, IntFunction<int[]> read) {
        int[] pair = null;
        String reason;
        try {
            pair = read.apply(pid);
            reason = invalid(pair);
        } catch (SecurityException denied) {
            // 一个目标受限不能抹掉同帧其他目标的有效证据。
            reason = "ACCESS";
        }
        Hit prior = previous.get(pid);
        Hit hit = null;
        if (reason == null && ProcessStatusReport.conflict(pair[0], pair[1])) {
            hit = new Hit(batch, pid, uid, source, pair, prior);
        } else if (prior != null) {
            batch.interrupt(pid, reason == null ? "PID_AGREE" : reason);
        }
        batch.observe(pid, pair, reason, hit, source);
        return hit;
    }

    private static String invalid(int[] pair) {
        if (pair == null || pair.length != 2 || pair[0] == UNSUPPORTED) return "UNSUPPORTED";
        if (pair[0] == ABSENT && pair[1] == ABSENT) return "PID_GONE";
        if (pair[0] == 0 && pair[1] == ABSENT) return "PID_CHANGED";
        if (pair[0] != ABSENT && pair[0] != 0) return "ACCESS";
        return pair[1] == 0 || pair[1] == DENIED ? null : "ACCESS";
    }
}
