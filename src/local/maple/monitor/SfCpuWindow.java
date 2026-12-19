package local.maple.monitor;

/** 只接收已完成身份及原始计时校验的离线样本；不采集系统进程数据。 */
final class SfCpuWindow {
    enum State { SKIPPED, COLLECTING, MATCH }

    private static final int WINDOW = 10, REQUIRED = 8;
    private static final long RATIO = 60, MAX_GAP_MS = 2000, MAX_GAP_NS = 2_000_000_000L;
    private final long sessionStartMs;
    private String identity;
    private long lastMs = -1, startNs = -1, endNs = -1;
    private int history;

    SfCpuWindow(long sessionStartMs) {
        this.sessionStartMs = sessionStartMs;
    }

    /** nowMs 是本轮收件时间，计量区间和两次 CPU 增量均为纳秒。 */
    State accept(long nowMs, String subject, long startedNs, long endedNs, long sfNs, long selfNs) {
        if (nowMs < sessionStartMs || subject == null || subject.trim().isEmpty() || startedNs < 0
                || endedNs < startedNs || sfNs < 0 || selfNs < 0) return State.SKIPPED;
        if (startedNs == startNs && endedNs == endNs) return State.SKIPPED;
        boolean reordered = startedNs <= startNs || startedNs < endNs;
        if (reordered || !subject.equals(identity) || nowMs < lastMs || nowMs - lastMs > MAX_GAP_MS
                || startedNs - endNs > MAX_GAP_NS) history = 0;
        lastMs = nowMs;
        identity = subject;
        startNs = startedNs;
        endNs = endedNs;
        if (reordered) return State.SKIPPED;

        // 空增量占一个未命中位置；必须是当前样本命中，不能靠窗口旧值重复触发。
        boolean hit = selfNs > 0 && selfNs <= Long.MAX_VALUE / RATIO && sfNs > selfNs * RATIO;
        history = ((history << 1) | (hit ? 1 : 0)) & ((1 << WINDOW) - 1);
        return hit && Integer.bitCount(history) >= REQUIRED ? State.MATCH : State.COLLECTING;
    }
}
