package local.maple.monitor;

import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** 四组读数、整帧拒绝、按号码与 episode 去重及会话生命周期的确定性回归。 */
final class CrossScanTest {
    private static final Engine.Origin ORIGIN = new Engine.Origin(42, 10281, "u:r:untrusted_app:s0", "0");
    private final RuleBook book;
    private int assertions;

    private CrossScanTest(RuleBook book) { this.book = book; }

    static int run(RuleBook book) throws InterruptedException {
        CrossScanTest suite = new CrossScanTest(book);
        suite.validFrames();
        suite.invalidFrames();
        suite.pidLimits();
        suite.timing();
        suite.episodes();
        suite.scannerLifecycle();
        suite.sessionDelivery();
        suite.sessionCommitAge(22_500, true);
        suite.sessionCommitAge(22_501, false);
        suite.lateSession();
        return suite.assertions;
    }

    private void check(boolean passed, String label) {
        if (!passed) throw new AssertionError("cross-call: " + label);
        assertions++;
    }

    private static long[] raw(long at, long episode, int... pids) {
        long[] frame = new long[11 + 22 * pids.length];
        long[] header = {1, 0, 42, 43, 65_536, 14313, 0, 14312, 127, at, pids.length};
        System.arraycopy(header, 0, frame, 0, header.length);
        for (int index = 0; index < pids.length; index++) {
            int offset = 11 + index * 22;
            frame[offset] = pids[index];
            frame[offset + 1] = episode;
            for (int round = 0; round < 4; round++) {
                long[] point = {at - (3 - round) * 75, 13, 3, round % 2 == 0 ? 22 : 0, 13};
                System.arraycopy(point, 0, frame, offset + 2 + round * 5, point.length);
            }
        }
        return frame;
    }

    private static CrossScan decode(long[] frame) { return CrossScan.decode(frame, frame[9], ORIGIN); }

    private void validFrames() {
        long[] frame = raw(20_000, 19_775, 12095, 12096, 14312);
        CrossScan scan = decode(frame);
        check(scan.hits.size() == 3 && scan.origin == ORIGIN, "three independent targets and collector identity");
        CrossScan.Hit hit = scan.hits.get(2);
        check(hit.pid == 14312 && hit.owner == 42 && hit.tid == 43, "target and observer not conflated");
        check(hit.spanMs() == 225 && hit.episode == 19_775 && scan.at == 20_000, "complete timing retained");
        String matrix = hit.matrix();
        check(matrix.contains("初次 +0 ms：13 / 3 / 22 / 13")
                && matrix.contains("复核 3 +225 ms：13 / 3 / 0 / 13"), "all four readings presented");
        Arrays.fill(frame, 0);
        check(hit.matrix().equals(matrix) && scan.hits.size() == 3, "input mutation cannot change frozen evidence");
        try { scan.hits.clear(); throw new AssertionError("mutable list"); }
        catch (UnsupportedOperationException expected) { check(true, "immutable hit list"); }
        CrossScan empty = decode(raw(20_000, 0));
        check(empty.hits.isEmpty() && empty.status.state == Engine.State.WAITING, "empty discovery not universal clear");
        for (int state = 1; state <= 3; state++) {
            long[] failed = raw(20_000, 0);
            failed[1] = state;
            check(decode(failed).status.state == Engine.State.UNAVAILABLE, "failure state " + state);
        }
    }

    private void invalidFrames() {
        check(CrossScan.decode(null, 20_000, ORIGIN).status.detail.equals("CROSS_FORMAT"), "null rejected");
        long[] good = raw(20_000, 19_775, 51, 52);
        int[] positions = {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 33};
        long[] values = {2, 4, 0, 0, 1, 0, -1, -1, 128, 0, 4, 42, 19_776, 51};
        for (int i = 0; i < positions.length; i++) {
            long[] bad = good.clone();
            bad[positions[i]] = values[i];
            check(decode(bad).hits.isEmpty() && decode(bad).status.state == Engine.State.UNAVAILABLE,
                    "invalid field rejected as entire frame " + positions[i]);
        }
        long[] lastBad = good.clone();
        lastBad[lastBad.length - 1] = 0;
        check(decode(lastBad).hits.isEmpty(), "bad last record cannot preserve earlier valid record");
        check(decode(Arrays.copyOf(good, good.length - 1)).hits.isEmpty(), "truncated rejected");
        long[] mask = good.clone();
        mask[8] = 126;
        check(decode(mask).status.detail.equals("CROSS_CONTROL"), "partial controls reject all hits");
        Engine.Origin other = new Engine.Origin(99, 10281, "u:r:untrusted_app:s0", "0");
        check(CrossScan.decode(good, 20_000, other).hits.isEmpty(), "mismatched observer rejected");
        long[] denied = good.clone();
        denied[14] = -13;
        check(decode(denied).hits.isEmpty(), "negative errno encoding is not CROSS");
    }

    private void timing() {
        long[] frame = raw(20_000, 19_775, 51);
        check(CrossScan.decode(frame, 22_500, ORIGIN).hits.size() == 1, "2500 ms report boundary inclusive");
        check(CrossScan.decode(frame, 22_501, ORIGIN).status.detail.equals("CROSS_STALE"), "stale report rejected");
        check(CrossScan.decode(frame, 19_999, ORIGIN).status.detail.equals("CROSS_STALE"), "future report rejected");
        frame[18] = 19_849;
        check(decode(frame).hits.isEmpty(), "74 ms between readings insufficient");
        frame = raw(50_000, 19_775, 51);
        for (int i = 0; i < 4; i++) frame[13 + i * 5] = 19_775 + i * 10_000;
        check(decode(frame).hits.size() == 1, "10000 ms adjacent gap inclusive");
        frame[28]++;
        check(decode(frame).hits.isEmpty(), "10001 ms adjacent gap rejected");
        frame = raw(20_000, 19_775, 51);
        frame[9] = 30_000;
        check(decode(frame).hits.size() == 1, "last reading age 10000 ms inclusive");
        frame[9]++;
        check(decode(frame).hits.isEmpty(), "old final reading rejected");
    }

    private void pidLimits() {
        long[] maximum = raw(20_000, 19_775, ProcessStatusReport.MAX_PID);
        maximum[4] = ProcessStatusReport.MAX_PID;
        maximum[5] = ProcessStatusReport.MAX_PID;
        check(decode(maximum).hits.size() == 1, "full pid_max target and cursor accepted");
        maximum[4]++;
        check(decode(maximum).status.detail.equals("CROSS_FORMAT"), "limit above pid_max rejected");
        maximum[4]--;
        maximum[5]++;
        check(decode(maximum).status.detail.equals("CROSS_FORMAT"), "cursor above limit rejected");
        maximum[5]--;
        maximum[11]++;
        check(decode(maximum).status.detail.equals("CROSS_FORMAT"), "target above maximum rejected");
        long[] minimum = raw(20_000, 19_775, 2);
        minimum[4] = 2;
        minimum[5] = 2;
        check(decode(minimum).hits.size() == 1, "limit two includes target two and last cursor");
        minimum[5] = 1;
        minimum[11] = 1;
        check(decode(minimum).hits.size() == 1, "limit two includes first target and cursor");
        minimum[5] = 3;
        check(decode(minimum).status.detail.equals("CROSS_FORMAT"), "small-limit cursor outside range rejected");
        minimum[5] = 1;
        minimum[11] = 3;
        check(decode(minimum).status.detail.equals("CROSS_FORMAT"), "small-limit target outside range rejected");
    }

    private void episodes() {
        Engine engine = new Engine(book);
        engine.acceptCross("self", 1000, decode(raw(20_000, 19_775, 51, 52, 53)));
        Engine.Snapshot first = engine.snapshot(1000);
        check(first.findings.size() == 3 && first.triggers == 3 && first.valid == 1, "three records one coverage slot");
        check(first.findings.get(0).sample.time == 1000 && first.findings.get(0).sample.confirmationMs() == 225,
                "boottime converted to session time");
        engine.acceptCross("self", 2000, decode(raw(21_000, 19_775, 51, 52, 53)));
        check(engine.snapshot(2000).triggers == 3, "rolling four samples do not duplicate one episode");
        engine.acceptCross("self", 3000, decode(raw(22_000, 0)));
        check(engine.snapshot(3000).findings.size() == 3
                && engine.snapshot(3000).samples.get(114).value.state == Engine.State.WAITING, "no hit preserves history");
        engine.acceptCross("self", 4000, decode(raw(23_000, 22_775, 51)));
        Engine.Finding next = engine.snapshot(4000).findings.get(0);
        check(next.times == 2 && next.earlierPid != null && next.earlierPid.sample == first.findings.get(0).sample,
                "new episode increments target and retains original evidence");
        check(first.triggers == 3 && first.findings.get(0).times == 1, "old snapshot frozen");
        engine.acceptCross("self", 5000, decode(raw(24_000, 19_775, 51)));
        check(engine.snapshot(5000).triggers == 4, "older episode cannot be replayed into history");
        engine.acceptCross("self", 6000, CrossScan.unavailable("CROSS_CONTROL"));
        check(engine.snapshot(6000).samples.get(114).value.state == Engine.State.UNAVAILABLE, "failed current read not clear");
        Engine foreign = new Engine(book);
        foreign.acceptCross("self", 100, decode(raw(20_000, 19_775, 51)));
        check(foreign.snapshot(100).findings.isEmpty(), "pre-session samples rejected");
        engine.reset();
        engine.acceptCross("self", 1000, decode(raw(20_000, 19_775, 51)));
        check(engine.snapshot(1000).triggers == 1, "reset starts independent episode history");
    }

    private static final class Backend implements CrossScanner.Backend {
        int starts, reads, stops;
        boolean failStart;
        @Override public long start() { starts++; return failStart ? 0 : 11; }
        @Override public long[] snapshot(long handle) {
            if (handle != 11) throw new AssertionError("wrong native handle");
            reads++;
            return raw(20_000, 0);
        }
        @Override public void stop(long handle) {
            if (handle != 11) throw new AssertionError("wrong close handle");
            stops++;
        }
    }

    private void scannerLifecycle() {
        Backend backend = new Backend();
        CrossScanner scanner = new CrossScanner(backend);
        check(scanner.read() != null && scanner.read() != null && backend.starts == 1 && backend.reads == 2,
                "read starts once and reuses handle");
        scanner.close();
        scanner.close();
        check(scanner.read() == null && backend.stops == 1 && backend.starts == 1, "closed read cannot restart");
        Backend failed = new Backend();
        failed.failStart = true;
        try (CrossScanner unavailable = new CrossScanner(failed)) {
            check(unavailable.read() == null && failed.reads == 0, "startup failure never snapshots zero");
        }
        check(failed.stops == 0, "startup failure owns no resource");
        Backend unused = new Backend();
        new CrossScanner(unused).close();
        check(unused.starts == 0 && unused.stops == 0, "closing unused scanner creates no worker");
    }

    private static class BasicCollector implements Session.Collector {
        @Override public InputWindow input() { return null; }
        @Override public Map<Integer, Engine.Reading> collect(long now) { return Collections.emptyMap(); }
        @Override public long nextDelay(long now) { return 60_000; }
    }

    private void sessionDelivery() throws InterruptedException {
        check(new BasicCollector().collectCross(0) == null, "optional collector preserves existing sessions");
        AtomicLong clock = new AtomicLong(19_000);
        CountDownLatch done = new CountDownLatch(1);
        Session session = new Session(book, "self", clock::get);
        BasicCollector collector = new BasicCollector() {
            @Override public CrossScan collectCross(long now) {
                clock.set(20_000);
                return decode(raw(20_000, 19_775, 51, 52, 53));
            }
            @Override public long nextDelay(long now) { done.countDown(); return 60_000; }
        };
        long token = session.prepareStart();
        session.start(token, collector, done::countDown);
        try {
            check(done.await(3, TimeUnit.SECONDS), "session completes cross delivery");
            check(session.snapshot().findings.size() == 3 && session.snapshot().triggers == 3,
                    "session accepts all cross targets without scalar fallback");
        } finally { session.stop(token); }
        check(session.snapshot().triggers == 3, "stopped session retains cross evidence");
    }

    private void sessionCommitAge(long commitAt, boolean accepted) throws InterruptedException {
        AtomicLong clock = new AtomicLong(19_000);
        CountDownLatch done = new CountDownLatch(1);
        Session session = new Session(book, "self", clock::get);
        BasicCollector collector = new BasicCollector() {
            @Override public CrossScan collectCross(long now) {
                CrossScan received = decode(raw(20_000, 19_775, 51));
                clock.set(commitAt);
                return received;
            }
            @Override public long nextDelay(long now) { done.countDown(); return 60_000; }
        };
        long token = session.prepareStart();
        session.start(token, collector, done::countDown);
        try {
            check(done.await(3, TimeUnit.SECONDS), "delayed cross submitted at " + commitAt);
            Engine.Snapshot snapshot = session.snapshot();
            check(snapshot.findings.size() == (accepted ? 1 : 0), "total report age checked at commit " + commitAt);
            Engine.Sample sample = snapshot.samples.get(CrossScan.RULE);
            check(sample != null && (accepted ? sample.time == 1000
                    : sample.value.state == Engine.State.UNAVAILABLE && sample.value.detail.equals("CROSS_STALE")),
                    "receive time stays anchored or expired report rejected " + commitAt);
        } finally { session.stop(token); }
    }

    private void lateSession() throws InterruptedException {
        AtomicLong clock = new AtomicLong(19_000);
        CountDownLatch entered = new CountDownLatch(1), resume = new CountDownLatch(1), returned = new CountDownLatch(1);
        AtomicInteger closes = new AtomicInteger();
        Session session = new Session(book, "self", clock::get);
        BasicCollector collector = new BasicCollector() {
            @Override public CrossScan collectCross(long now) {
                entered.countDown();
                finishNativeRead(resume);
                clock.set(20_000);
                returned.countDown();
                return decode(raw(20_000, 19_775, 51));
            }
            @Override public void close() { closes.incrementAndGet(); }
        };
        long token = session.prepareStart();
        session.start(token, collector, returned::countDown);
        try {
            check(entered.await(3, TimeUnit.SECONDS), "cross read in flight");
            session.stop(token);
            resume.countDown();
            check(returned.await(3, TimeUnit.SECONDS), "late read finishes after stop");
            check(session.mode() == Session.Mode.STOPPED && session.snapshot().findings.isEmpty()
                    && closes.get() == 1, "late cross cannot enter stopped session");
        } finally { resume.countDown(); session.stop(token); }
    }

    // 模拟已经进入 native 的不可中断读取，退出时恢复 Java 中断标志。
    private static void finishNativeRead(CountDownLatch resume) {
        boolean interrupted = false, released = false;
        while (!released) {
            try { resume.await(); released = true; }
            catch (InterruptedException cancelled) { interrupted = true; }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }
}
