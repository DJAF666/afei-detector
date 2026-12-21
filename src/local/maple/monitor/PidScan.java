package local.maple.monitor;

/** 一个原生扫描窗口的不可变快照；候选仍须通过 Java 连续复核，不代表已确认。 */
final class PidScan {
    static final int SCANNING = 0, HOLDING = 1, COOLDOWN = 2;
    static final int UNSUPPORTED = 3, CONTROL_FAILED = 4, READ_FAILED = 5;
    private static final int MIN_LIMIT = 65_536, MAX_LIMIT = 262_144;
    private static final long MAX_COOLDOWN_MS = 300_000;
    final int status, limit, cursor, rounds, candidate;
    final long visited, cooldownRemainingMs;
    final String problem;

    private PidScan(long[] frame) {
        status = (int) frame[1];
        limit = (int) frame[2];
        cursor = (int) frame[3];
        rounds = (int) frame[4];
        visited = frame[5];
        cooldownRemainingMs = frame[6];
        candidate = (int) frame[7];
        problem = status == UNSUPPORTED ? "PID_SCAN_UNSUPPORTED"
                : status == CONTROL_FAILED ? "PID_SCAN_CONTROL"
                : status == READ_FAILED ? "PID_SCAN_READ" : null;
    }

    private PidScan() {
        status = -1;
        limit = cursor = rounds = candidate = 0;
        visited = cooldownRemainingMs = 0;
        problem = "PID_SCAN_FORMAT";
    }

    static PidScan decode(long[] frame) {
        if (frame == null || frame.length != 8 || frame[0] != 1) return new PidScan();
        if (frame[1] < SCANNING || frame[1] > READ_FAILED) return new PidScan();
        if (frame[2] < MIN_LIMIT || frame[2] > MAX_LIMIT) return new PidScan();
        if (frame[3] < 1 || frame[3] > frame[2]) return new PidScan();
        if (frame[4] < 0 || frame[4] > Integer.MAX_VALUE || frame[5] < 0
                || frame[6] < 0 || frame[6] > MAX_COOLDOWN_MS) return new PidScan();
        boolean candidateValid = frame[1] == HOLDING
                ? frame[7] >= 1 && frame[7] <= frame[2] : frame[7] == 0;
        return candidateValid ? new PidScan(frame) : new PidScan();
    }

    boolean healthy() { return status >= SCANNING && status <= COOLDOWN; }
}
