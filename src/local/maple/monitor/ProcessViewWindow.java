package local.maple.monitor;

import java.util.HashMap;
import java.util.Map;

/** 仅接收已规范化的离线进程元数据。每个窗口实例属于一轮会话，无系统查询或跨进程操作。 */
final class ProcessViewWindow {
    enum Result { SKIPPED, COLLECTING, PROC_MISSING, GPU_CONFLICT, BOTH }
    private static final long MAX_GAP_MS = 2500;
    private static final int PROC_THRESHOLD = 3, GPU_THRESHOLD = 2;
    private final Map<String, Track> tracks = new HashMap<>();

    /** identity 表示已核验的句柄身份。完整基线还须由输入端核实目录类型、inode、文件系统和凭据。 */
    static final class View {
        final String identity;
        final long sequence, timeMs, startTicks;
        final int pid, uid, pidfdUid, pidfdTgid;
        final boolean verified, completeBaseline, gpuPresent;
        final int stat, statfs, access;

        View(String identity, long sequence, long timeMs, long startTicks, int pid, int uid, int pidfdUid,
             int pidfdTgid, boolean verified, boolean completeBaseline, boolean gpuPresent,
             int stat, int statfs, int access) {
            this.identity = identity;
            this.sequence = sequence;
            this.timeMs = timeMs;
            this.startTicks = startTicks;
            this.pid = pid;
            this.uid = uid;
            this.pidfdUid = pidfdUid;
            this.pidfdTgid = pidfdTgid;
            this.verified = verified;
            this.completeBaseline = completeBaseline;
            this.gpuPresent = gpuPresent;
            this.stat = stat;
            this.statfs = statfs;
            this.access = access;
        }

        boolean consistent() {
            return verified && startTicks > 0 && pid > 0 && pid == pidfdTgid && uid >= 0 && uid == pidfdUid
                    && identity.startsWith("pidfd:" + pid + ":") && known(stat) && known(statfs) && known(access);
        }

        // 拒绝访问、未采样等不能算目录消失。
        private static boolean missing(int status) { return status == 2 || status == 3; }
        private static boolean known(int status) { return status == 0 || missing(status); }
    }

    private static final class Track {
        long sequence, previous;
        View baseline;
        int proc, gpu;

        Result accept(View view) {
            if (view.sequence <= sequence || view.timeMs < previous) return Result.SKIPPED;
            sequence = view.sequence;
            if (view.timeMs - previous > MAX_GAP_MS || !view.consistent() || baseline != null
                    && (baseline.startTicks != view.startTicks || baseline.uid != view.uid)) baseline = null;
            previous = view.timeMs;
            if (view.completeBaseline && view.consistent() && view.stat == 0 && view.statfs == 0 && view.access == 0) {
                baseline = view;
            }
            boolean missing = baseline != null && View.missing(view.stat) && View.missing(view.statfs)
                    && View.missing(view.access);
            proc = missing ? Math.min(proc + 1, 1_000_000) : 0;
            gpu = missing && view.gpuPresent ? Math.min(gpu + 1, 1_000_000) : 0;
            if (proc == PROC_THRESHOLD) return gpu == GPU_THRESHOLD ? Result.BOTH : Result.PROC_MISSING;
            return gpu == GPU_THRESHOLD ? Result.GPU_CONFLICT : Result.COLLECTING;
        }
    }

    Result accept(long receivedAt, View view) {
        if (view == null || view.identity == null || view.identity.isEmpty() || view.sequence <= 0
                || view.timeMs <= 0 || receivedAt < view.timeMs || receivedAt - view.timeMs > MAX_GAP_MS) {
            return Result.SKIPPED;
        }
        return tracks.computeIfAbsent(view.identity, ignored -> new Track()).accept(view);
    }
}
