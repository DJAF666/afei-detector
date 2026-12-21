package local.maple.monitor;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 原生跨调用窗口的不可变证据；时间为开机毫秒，目标 UID 不由采集者推断。 */
final class CrossScan {
    static final int RULE = 114, INTERVAL_MS = 200;
    static final long MAX_REPORT_AGE_MS = 2500, MAX_SAMPLE_AGE_MS = 10_000, MIN_STEP_MS = 75;
    private static final int HEADER = 11, STRIDE = 22, MASK = 127, MAX_HITS = 3;
    final int owner, tid, limit, cursor, rounds;
    final long visited, at, receivedAt;
    final List<Hit> hits;
    final Engine.Reading status;
    final Engine.Origin origin;

    static final class Hit {
        final int pid, owner, tid;
        final long episode, first, last;
        private final long[] points;

        private Hit(long[] frame, int offset, int owner, int tid) {
            pid = (int) frame[offset];
            episode = frame[offset + 1];
            this.owner = owner;
            this.tid = tid;
            points = Arrays.copyOfRange(frame, offset + 2, offset + STRIDE);
            first = points[0];
            last = points[15];
        }

        long spanMs() { return last - first; }

        String matrix() {
            StringBuilder out = new StringBuilder();
            for (int round = 0; round < 4; round++) {
                int offset = round * 5;
                if (round > 0) out.append('\n');
                out.append(round == 0 ? "初次" : "复核 " + round).append(" +")
                        .append(points[offset] - first).append(" ms：");
                for (int field = 1; field <= 4; field++) {
                    if (field > 1) out.append(" / ");
                    out.append(points[offset + field]);
                }
            }
            return out.toString();
        }
    }

    private CrossScan(String reason) {
        owner = tid = limit = cursor = rounds = 0;
        visited = at = receivedAt = 0;
        hits = Collections.emptyList();
        status = Engine.Reading.missing(reason);
        origin = null;
    }

    private CrossScan(long[] frame, long receivedAt, Engine.Origin origin, List<Hit> hits) {
        owner = (int) frame[2];
        tid = (int) frame[3];
        limit = (int) frame[4];
        cursor = (int) frame[5];
        rounds = (int) frame[6];
        visited = frame[7];
        at = frame[9];
        this.receivedAt = receivedAt;
        this.origin = origin;
        this.hits = Collections.unmodifiableList(new ArrayList<>(hits));
        status = Engine.Reading.waiting("CROSS_SCANNING");
    }

    static CrossScan unavailable(String reason) { return new CrossScan(reason); }

    /** 全帧校验后才发布命中；尾部错误不得保留前面已解析的记录。 */
    static CrossScan decode(long[] frame, long receivedAt, Engine.Origin origin) {
        try {
            header(frame);
            if (receivedAt < frame[9] || receivedAt - frame[9] > MAX_REPORT_AGE_MS) {
                return unavailable("CROSS_STALE");
            }
            if (origin != null) require(origin.pid == frame[2]);
            if (frame[1] != 0) return unavailable(problem((int) frame[1]));
            if (frame[8] != MASK) return unavailable("CROSS_CONTROL");
            List<Hit> hits = new ArrayList<>();
            Set<Integer> seen = new HashSet<>();
            for (int offset = HEADER; offset < frame.length; offset += STRIDE) {
                Hit hit = hit(frame, offset);
                require(seen.add(hit.pid));
                hits.add(hit);
            }
            return new CrossScan(frame, receivedAt, origin, hits);
        } catch (IllegalArgumentException invalid) {
            return unavailable("CROSS_FORMAT");
        }
    }

    private static void header(long[] frame) {
        require(frame != null && frame.length >= HEADER && frame[0] == 1);
        require(frame[1] >= 0 && frame[1] <= 3);
        require(pid(frame[2]) && pid(frame[3]));
        require(frame[4] >= 2 && frame[4] <= ProcessStatusReport.MAX_PID);
        require(frame[5] >= 1 && frame[5] <= frame[4]);
        require(frame[6] >= 0 && frame[6] <= Integer.MAX_VALUE && frame[7] >= 0);
        require(frame[8] >= 0 && frame[8] <= MASK && frame[9] > 0);
        require(frame[10] >= 0 && frame[10] <= MAX_HITS);
        require(frame.length == HEADER + frame[10] * STRIDE);
        require(frame[1] == 0 || frame[10] == 0);
    }

    private static Hit hit(long[] frame, int offset) {
        require(pid(frame[offset]) && frame[offset] <= frame[4]);
        require(frame[offset] != frame[2] && frame[offset] != frame[3]);
        long episode = frame[offset + 1], previous = -1;
        require(episode > 0 && episode <= frame[offset + 2]);
        for (int point = offset + 2; point < offset + STRIDE; point += 5) {
            long time = frame[point];
            require(time > 0 && time <= frame[9]);
            require(ProcessStatusReport.crossValues(frame[point + 1], frame[point + 2],
                    frame[point + 3], frame[point + 4]));
            if (previous >= 0) require(time - previous >= MIN_STEP_MS && time - previous <= MAX_SAMPLE_AGE_MS);
            previous = time;
        }
        require(frame[9] - previous <= MAX_SAMPLE_AGE_MS);
        return new Hit(frame, offset, (int) frame[2], (int) frame[3]);
    }

    private static boolean pid(long value) { return value > 0 && value <= ProcessStatusReport.MAX_PID; }

    private static String problem(int code) {
        return code == 1 ? "CROSS_UNSUPPORTED" : code == 2 ? "CROSS_CONTROL" : "CROSS_READ";
    }

    private static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException("Invalid cross-call frame");
    }
}
