package local.maple.monitor;

import java.util.HashMap;
import java.util.Map;

/** 每次采样独立建索引。仅会话内保留最近的自动索引，快照只带摘要与指定号码的对照。 */
final class PidCoverage {
    enum Result { UNKNOWN, EXCLUDED, NOT_LISTED, UNREADABLE, CLEAR, PENDING, CONFIRMED }

    static final class Check {
        final long time;
        final Result result;
        final String reason;
        final PidWindow.Source source;

        private Check(long time, Result result, String reason) {
            this(time, result, reason, null);
        }

        private Check(long time, Result result, String reason, PidWindow.Source source) {
            this.time = time;
            this.result = result;
            this.reason = reason;
            this.source = source;
        }
    }

    static final class View {
        final int target, owner, tid, candidates, valid;
        final long time, interruptedAt;
        final int interruptedPid;
        final String problem, interruption;
        final boolean excludedSelf, systemUnavailable;
        final Integer open, exists;
        final Check automatic;
        final PidScan scan;

        private View(PidCoverage batch, Check automatic, View previous) {
            target = batch.target;
            time = batch.time;
            owner = batch.owner;
            tid = batch.tid;
            candidates = batch.failure == null ? batch.candidates : -1;
            valid = batch.valid;
            excludedSelf = batch.excludedSelf;
            systemUnavailable = batch.systemUnavailable;
            problem = batch.failure == null ? batch.problem : batch.failure;
            // 界面重回前台时中断帧可能已经过去；保留本窗口最近一次，不跨模式或目标。
            boolean retain = batch.interruption == null && previous != null && previous.target == target;
            interruption = retain ? previous.interruption : batch.interruption;
            interruptedAt = retain ? previous.interruptedAt : batch.time;
            interruptedPid = retain ? previous.interruptedPid : batch.interruptedPid;
            open = batch.open;
            exists = batch.exists;
            this.automatic = automatic;
            scan = batch.scan;
        }

        boolean partial() { return valid > 0 && valid < candidates; }
    }

    final int target, owner, tid;
    final long time;
    final PidScan scan;
    private final Map<Integer, Check> results = new HashMap<>();
    private int candidates, valid, interruptedPid;
    private boolean excludedSelf, systemUnavailable;
    private String failure, problem, interruption;
    private Integer open, exists;

    PidCoverage(long time, int target, int owner, int tid) {
        this(time, target, owner, tid, null);
    }

    PidCoverage(long time, int target, int owner, int tid, PidScan scan) {
        this.time = time;
        this.target = target;
        this.owner = owner;
        this.tid = tid;
        this.scan = target == PidWindow.AUTO ? scan : null;
        if (this.scan != null && !this.scan.healthy()) problem = this.scan.problem;
    }

    static View waiting(int target, PidCoverage latestAuto) {
        return new PidCoverage(-1, target, -1, -1).view(latestAuto, null);
    }

    View view(PidCoverage latestAuto, View previous) {
        if (target == PidWindow.AUTO) return new View(this, null, previous);
        Check comparison = latestAuto == null ? new Check(-1, Result.UNKNOWN, "PID_NO_AUTO")
                : latestAuto.compare(target);
        return new View(this, comparison, previous);
    }

    private Check compare(int pid) {
        if (failure != null) return new Check(time, Result.UNKNOWN, failure);
        if (pid == owner || pid == tid) return new Check(time, Result.EXCLUDED, "PID_SELF");
        Check check = results.get(pid);
        return check != null ? check : new Check(time, Result.NOT_LISTED, scan == null ? null : "PID_NOT_CANDIDATE");
    }

    boolean eligible(int pid, int uid) {
        return eligible(pid, uid, target == PidWindow.AUTO ? PidWindow.Source.SYSTEM : PidWindow.Source.MANUAL);
    }

    boolean eligible(int pid, int uid, PidWindow.Source source) {
        if (pid == owner || pid == tid) {
            excludedSelf = true;
            return false;
        }
        return pid > 0 && pid <= ProcessStatusReport.MAX_PID
                && (target != PidWindow.AUTO || uid >= 0 || source == PidWindow.Source.RANGE);
    }

    void unavailable(String reason) { failure = reason; }

    void systemList(boolean available) {
        if (target == PidWindow.AUTO) systemUnavailable = !available;
    }

    void interrupt(int pid, String reason) {
        if (interruption != null) return;
        interruption = reason;
        interruptedPid = pid;
    }

    void observe(int pid, int[] pair, String reason, PidWindow.Hit hit) {
        observe(pid, pair, reason, hit, hit == null ? PidWindow.Source.SYSTEM : hit.source);
    }

    void observe(int pid, int[] pair, String reason, PidWindow.Hit hit, PidWindow.Source source) {
        candidates++;
        if (reason == null) valid++;
        else if (problem == null || scan != null && problem.equals(scan.problem)) problem = reason;
        if (target != PidWindow.AUTO) {
            if (pair != null && pair.length == 2) {
                open = pair[0];
                exists = pair[1];
            }
            return;
        }
        Result result = reason != null ? Result.UNREADABLE : hit == null ? Result.CLEAR
                : hit.confirmed ? Result.CONFIRMED : Result.PENDING;
        results.put(pid, new Check(time, result, reason, source));
    }

    Engine.Reading status(boolean emptyList) {
        if (failure != null) return Engine.Reading.missing(failure);
        if (problem != null) return Engine.Reading.missing(valid == 0 ? problem : "PARTIAL");
        if (valid == 0 && scan != null && scan.healthy()) {
            return Engine.Reading.missing(scan.status == PidScan.COOLDOWN ? "PID_SCAN_COOLDOWN" : "PID_SCANNING");
        }
        if (valid == 0) return Engine.Reading.missing(emptyList ? "PID_EMPTY" : "PID_NONE");
        String label = scan == null ? "visible=" : "reviewed=";
        return Engine.Reading.of(false, target == PidWindow.AUTO ? label + valid : "PID=" + target);
    }
}
