package local.maple.monitor;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

/** 离线核验版本 1 的进程状态文本。仅解析给定的报告，不查询进程或调用报告中的接口。 */
final class ProcessStatusReport {
    enum State { INVALID, STALE, VALID }
    private static final int MAX_CHARS = 262_144, MAX_RECORDS = 42;
    static final int MAX_PID = 4_194_304, PIDFD = 113;
    static final int MIN_CONFIRMATIONS = 5;
    static final long MIN_SPAN_MS = 4000;
    private static final int DOMAIN = 112, CROSS = 114;
    private static final int PIDFD_MASK = 15, CROSS_MASK = 127;
    private static final long REPORT_AGE_MS = 2500, MAX_AGE_MS = 10_000, MIN_STEP_MS = 75;
    private static final Pattern ROOT_CONTEXT = Pattern.compile(
            "u:r:(?:su|magisk|zygisk):s[0-9]+(?::c[0-9]+(?:[,.]c?[0-9]+)*)?");
    private final Set<Integer> domains = new HashSet<>(), pidfds = new HashSet<>(), crosses = new HashSet<>();
    private final Set<Integer> matches = new HashSet<>();
    private final long at;
    private final int ownPid, tid, pidfdMask, crossMask;
    final State state;

    private ProcessStatusReport(State state) {
        this.state = state;
        at = ownPid = tid = pidfdMask = crossMask = 0;
    }

    private ProcessStatusReport(String[] header, long receivedAt) {
        require(header.length == 8 && header[0].equals("HEADER") && header[1].equals("1"));
        at = value(header[2], 1, Long.MAX_VALUE);
        ownPid = pid(header[3]);
        tid = pid(header[4]);
        pidfdMask = number(header[5], 0, PIDFD_MASK);
        crossMask = number(header[6], 0, CROSS_MASK);
        value(header[7], 0, 0xffff_ffffL);
        state = receivedAt >= at && receivedAt - at <= REPORT_AGE_MS ? State.VALID : State.STALE;
    }

    /** 格式、计数或标识重复出错时整份作废，不能保留此前已经解析出的命中。 */
    static ProcessStatusReport parse(String raw, long receivedAt) {
        try {
            require(raw != null && raw.length() <= MAX_CHARS && raw.endsWith(";"));
            String[] rows = raw.substring(0, raw.length() - 1).split(";", MAX_RECORDS + 1);
            require(rows.length >= 2 && rows.length <= MAX_RECORDS);
            ProcessStatusReport report = new ProcessStatusReport(fields(rows[0]), receivedAt);
            for (int i = 1; i < rows.length - 1; i++) report.accept(fields(rows[i]));
            String[] end = fields(rows[rows.length - 1]);
            require(end.length == 4 && end[0].equals("END"));
            require(number(end[1], 0, 32) == report.domains.size());
            require(number(end[2], 0, 4) == report.pidfds.size());
            require(number(end[3], 0, 3) == report.crosses.size());
            return report;
        } catch (IllegalArgumentException invalid) {
            return new ProcessStatusReport(State.INVALID);
        }
    }

    boolean matched(int rule) { return state == State.VALID && matches.contains(rule); }

    private void accept(String[] row) {
        require(row.length >= 2);
        int pid = pid(row[1]);
        int rule;
        boolean confirmed;
        switch (row[0]) {
            case "DOMAIN":
                require(row.length == 12 && domains.add(pid));
                rule = DOMAIN;
                confirmed = domain(row);
                break;
            case "PIDFD":
                require(row.length == 8 && pidfds.add(pid));
                rule = PIDFD;
                confirmed = pidfd(row);
                break;
            case "CROSS":
                require(row.length == 23 && crosses.add(pid));
                rule = CROSS;
                confirmed = cross(row);
                break;
            default: throw new IllegalArgumentException("record");
        }
        if (confirmed && pid != ownPid && pid != tid) matches.add(rule);
    }

    private boolean domain(String[] row) {
        long start = value(row[2], 0, Long.MAX_VALUE);
        number(row[3], -1, Integer.MAX_VALUE);
        number(row[4], -1, Integer.MAX_VALUE);
        int source = number(row[5], 0, 4);
        String context = decodeContext(row[6]);
        boolean verified = number(row[7], 0, 1) == 1;
        int count = number(row[8], 0, Integer.MAX_VALUE);
        long first = value(row[9], 0, at), last = value(row[10], first, at);
        boolean pinned = number(row[11], 0, 1) == 1;
        require(!verified || start > 0 || pinned);
        return verified && source >= 1 && source <= 3 && count >= 2 && last - first >= MIN_STEP_MS
                && at - last <= MAX_AGE_MS && ROOT_CONTEXT.matcher(context).matches();
    }

    private boolean pidfd(String[] row) {
        int open = number(row[2], -4095, Integer.MAX_VALUE);
        int exists = number(row[3], -4095, Integer.MAX_VALUE);
        int count = number(row[4], 0, Integer.MAX_VALUE);
        long first = value(row[5], 0, at), last = value(row[6], first, at);
        int mask = number(row[7], 0, PIDFD_MASK);
        return pidfdMask == PIDFD_MASK && mask == PIDFD_MASK && at - last <= MAX_AGE_MS
                && conflict(open, exists) && confirmed(count, last - first);
    }

    // 离线报告和实时采样都使用负 errno；-1 在这里专指 EPERM，不是所有失败的统称。
    static boolean conflict(int open, int exists) {
        return open == -3 && (exists == 0 || exists == -1);
    }

    static boolean confirmed(int count, long spanMs) {
        return count >= MIN_CONFIRMATIONS && spanMs >= MIN_SPAN_MS;
    }

    // CROSS 使用正 errno；与 PIDFD 的负 errno 编码分开，离线和实时共用同一组合。
    static boolean crossValues(long before, long exists, long clock, long after) {
        return before == 13 && exists == 3 && (clock == 0 || clock == 22) && after == 13;
    }

    private boolean cross(String[] row) {
        int mask = number(row[2], 0, CROSS_MASK);
        boolean hit = crossMask == CROSS_MASK && mask == CROSS_MASK;
        long previous = -1;
        // 初次读数和三次复核各占五列。即使已不可能命中，余下字段仍须通过格式校验。
        for (int i = 3; i < row.length; i += 5) {
            long time = value(row[i], -1, at);
            int before = number(row[i + 1], -1, 4095), exists = number(row[i + 2], -1, 4095);
            int clock = number(row[i + 3], -1, 4095), after = number(row[i + 4], -1, 4095);
            require(time != -1 || (before == -1 && exists == -1 && clock == -1 && after == -1));
            hit &= time > 0 && crossValues(before, exists, clock, after);
            if (i > 3) hit &= previous > 0 && time - previous >= MIN_STEP_MS && time - previous <= MAX_AGE_MS;
            previous = time;
        }
        return hit && at - previous <= MAX_AGE_MS;
    }

    private static String decodeContext(String hex) {
        require(hex.length() <= 158 && hex.length() % 2 == 0);
        StringBuilder result = new StringBuilder(hex.length() / 2);
        for (int i = 0; i < hex.length(); i += 2) {
            int high = Character.digit(hex.charAt(i), 16), low = Character.digit(hex.charAt(i + 1), 16);
            require(high >= 0 && low >= 0);
            result.append((char) (high * 16 + low));
        }
        return result.toString();
    }

    private static String[] fields(String row) { return row.split("\\|", 24); }
    private static int pid(String text) { return number(text, 1, MAX_PID); }
    private static int number(String text, int min, int max) { return (int) value(text, min, max); }
    private static long value(String text, long min, long max) {
        long parsed = Long.parseLong(text);
        require(parsed >= min && parsed <= max);
        return parsed;
    }
    private static void require(boolean condition) {
        if (!condition) throw new IllegalArgumentException("Invalid process report");
    }
}
