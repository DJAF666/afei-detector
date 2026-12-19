package local.maple.monitor;

/** 四点构成一轮，窗口内的重复判据与矩阵跨轮计数相互独立。所有时钟值非负，缺失为 -1。 */
final class ClockWindows {
    static final long STEP_NS = 200_000_003L;
    private static final long STEP_MS = (STEP_NS + 999_999) / 1_000_000;
    private static final long MAX_SPAN_NS = 3 * STEP_NS;
    private static final long MARGIN_NS = 20_000_000L;
    private static final long BOOT_MARGIN_NS = 50_000_000L;
    private static final int POINTS = 4, REQUIRED = 2;
    private final PairRun mono = new PairRun(), boot = new PairRun();
    private final WallRun wall = new WallRun();
    private Point previous;
    private long start, due;
    private int points, evaluated, exceedsBoot, differsUptime, comparable, bootMismatch;
    private int ratios, confirmedRatio;

    /** 两次原生库读数夹住一次 Android 系统读数；不声称原生库读数是独立内核报告。 */
    static final class Pair {
        final long before, system, after;

        Pair(long before, long system, long after) {
            this.before = before;
            this.system = system;
            this.after = after;
        }

        boolean usable() {
            return before >= 0 && system >= 0 && after >= before && after - before <= MARGIN_NS;
        }

        int direction() {
            if (before - system > MARGIN_NS) return -1;
            return system - after > MARGIN_NS ? 1 : 0;
        }
    }

    static final class Point {
        final Pair mono, boot;
        final long uptimeMs;
        final long[] wall;

        Point(Pair mono, Pair boot, long uptimeMs, long[] wall) {
            this.mono = mono;
            this.boot = boot;
            this.uptimeMs = uptimeMs;
            this.wall = wall == null || wall.length != 4 ? null : wall.clone();
        }
    }

    /** 读取过程被抢占、窗口相交或方向改变时，不能延续之前的同向偏差。 */
    private static final class PairRun {
        int valid, best, last, streak;

        void reset() { valid = best = last = streak = 0; }

        void compare(Pair a, Pair b) {
            if (!a.usable() || !b.usable() || b.before <= a.after || b.after - a.before > MAX_SPAN_NS) {
                last = streak = 0;
                return;
            }
            valid++;
            int sign = a.direction();
            if (sign == 0 || sign != b.direction()) {
                long span = b.after - a.before;
                double tolerance = span * 0.1 + MARGIN_NS;
                long progress = b.system - a.system;
                if (progress < b.before - a.after - tolerance) sign = -1;
                else sign = progress > span + tolerance ? 1 : 0;
            }
            streak = sign == 0 ? 0 : sign == last ? streak + 1 : 1;
            last = sign;
            best = Math.max(best, streak);
        }
    }

    // 原始单调时钟与日历时钟的比值历史跨轮保留；切换会话时随采样器一并丢弃。
    private static final class WallRun {
        private long[] previous;
        private int count, ratio;

        int compare(long[] next) {
            if (next == null) return -1;
            for (long value : next) if (value < 0) return -1;
            long[] old = previous;
            previous = next;
            if (old == null || old[0] == 0) return -1;
            long raw = next[0] - old[0];
            long realtime = next[1] - old[1], micros = next[2] - old[2], seconds = next[3] - old[3];
            if (raw < STEP_NS || realtime <= 0 || micros <= 0 || seconds <= 0) return -1;
            if (raw > 20_000_000_000L) {
                count = ratio = 0;
                return -1;
            }
            double advance = outside(micros * 1_000.0, raw) ? micros * 1_000.0
                    : outside(seconds * 1_000_000_000.0, raw) ? seconds * 1_000_000_000.0
                    : outside(realtime, raw) ? realtime : 0;
            int percent = (int) (advance * 100 / raw);
            long relative = ratio == 0 ? 100 : percent * 100L / ratio;
            if (percent == 0 || relative < 90 || relative >= 111) {
                count = ratio = 0;
                return 0;
            }
            ratio = percent;
            if (++count < 3 || percent > 1999) return 0;
            count = ratio = 0;
            return percent;
        }

        private static boolean outside(double advance, long raw) {
            return advance < 0.8 * raw || advance > 1.2 * raw;
        }
    }

    long nextAt() { return due; }

    /** 仅第四个点提交两条读数，中间点不向引擎发送会打断连续计数的等待值。 */
    boolean accept(long now, long period, Point next) {
        if (now < due) return false;
        if (points == 0) {
            start = now;
            mono.reset();
            boot.reset();
            evaluated = exceedsBoot = differsUptime = comparable = bootMismatch = 0;
            ratios = confirmedRatio = 0;
        } else {
            compare(previous, next);
            mono.compare(previous.mono, next.mono);
            boot.compare(previous.boot, next.boot);
        }
        int ratio = wall.compare(next.wall);
        if (ratio >= 0) ratios++;
        if (ratio > 0) confirmedRatio = ratio;
        previous = next;
        if (++points < POINTS) {
            due = now + STEP_MS;
            return false;
        }
        points = 0;
        due = start + period > now ? start + period : now + period;
        return true;
    }

    private void compare(Point a, Point b) {
        if (a.mono.system < 0 || a.boot.system < 0 || a.uptimeMs < 0 || b.uptimeMs < 0
                || b.mono.system <= a.mono.system || b.boot.system <= a.boot.system) return;
        long m = b.mono.system - a.mono.system, elapsed = b.boot.system - a.boot.system;
        if (m > MAX_SPAN_NS) return;
        evaluated++;
        if (m > elapsed * 1.05 + MARGIN_NS) exceedsBoot++;
        double uptime = (b.uptimeMs - a.uptimeMs) * 1_000_000.0;
        if (Math.abs(m - uptime) > m * 0.1 + MARGIN_NS) differsUptime++;
        if (a.boot.before < 0 || b.boot.before <= a.boot.before) return;
        comparable++;
        long delta = b.boot.before - a.boot.before;
        if (Math.abs(delta - elapsed) > elapsed * 0.1 + BOOT_MARGIN_NS) bootMismatch++;
    }

    Engine.Reading divergence() {
        boolean hit = exceedsBoot >= REQUIRED || differsUptime >= REQUIRED || confirmedRatio > 0;
        if (!hit && evaluated < REQUIRED && ratios < POINTS - 1) return Engine.Reading.missing("CLOCK_WINDOWS");
        return Engine.Reading.of(hit, "windows=" + evaluated + ", mono>boot=" + exceedsBoot
                + ", uptime_diff=" + differsUptime + ", wall_windows=" + ratios + ", ratio_pct=" + confirmedRatio);
    }

    Engine.Reading cross() {
        boolean hit = mono.best >= REQUIRED || boot.best >= REQUIRED || bootMismatch >= REQUIRED;
        if (!hit && (comparable < REQUIRED || mono.valid < REQUIRED || boot.valid < REQUIRED)) {
            return Engine.Reading.missing("CLOCK_WINDOWS");
        }
        return Engine.Reading.of(hit, "mono_run=" + mono.best + "/" + mono.valid + ", boot_run="
                + boot.best + "/" + boot.valid + ", boot_diff=" + bootMismatch + "/" + comparable);
    }
}
