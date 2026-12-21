package local.maple.monitor;

import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** 一轮检测跨越页面生命周期。锁只保护状态和结果提交，文件读取不持锁。 */
final class Session {
    enum Mode { IDLE, STARTING, ACTIVE, STOPPED, FAILED }

    interface Collector {
        Map<Integer, Engine.Reading> collect(long now) throws InterruptedException;
        /** 与 collect 并行；没有独立的图形来源时返回 null。 */
        default GpuWindows.Frame collectGraphics() throws InterruptedException { return null; }
        default PidWindow.Frame collectPids(long now, PidWindow window) { return null; }
        default CrossScan collectCross(long now) { return null; }
        default void selectPid(PidWindow window) { }
        default void close() { }
        long nextDelay(long now);
        InputWindow input();
    }

    private static final long DEFAULT_GAP_MS = 30_000;
    private final LongSupplier clock;
    private final String subject;
    final RuleBook book;
    private final ScheduledThreadPoolExecutor worker = new ScheduledThreadPoolExecutor(2);
    private ScheduledFuture<?> pending, graphics;
    private long started, elapsed, epoch;
    private final Engine engine;
    private Collector sampler;
    private PidWindow pids;
    private Runnable onFailure;
    private Engine.Snapshot snapshot;
    private Mode mode = Mode.IDLE, beforeStart;

    Session(RuleBook book, String subject, LongSupplier clock) {
        this.subject = subject;
        this.clock = clock;
        this.book = book;
        worker.setRemoveOnCancelPolicy(true);
        worker.setKeepAliveTime(2, TimeUnit.SECONDS);
        worker.allowCoreThreadTimeOut(true);
        engine = new Engine(book);
        snapshot = engine.snapshot(0);
    }

    synchronized Mode mode() { return mode; }
    synchronized Engine.Snapshot snapshot() { return snapshot; }
    synchronized long age() {
        return mode == Mode.ACTIVE ? clock.getAsLong() - started : elapsed;
    }

    synchronized long epoch() { return epoch; }
    synchronized int targetPid() { return pids == null ? PidWindow.AUTO : pids.target; }

    synchronized boolean selectPid(long token, int pid) {
        if (token != epoch || mode != Mode.ACTIVE) return false;
        if (pid < PidWindow.AUTO || pid > ProcessStatusReport.MAX_PID) return false;
        if (pids.target != pid) {
            pids = new PidWindow(pid);
            sampler.selectPid(pids);
            engine.selectPid(subject, pid);
            snapshot = engine.snapshot(age());
        }
        return true;
    }
    synchronized InputWindow input() { return mode == Mode.ACTIVE ? sampler.input() : null; }

    // 等前台服务真正启动后才替换上一轮，系统拒绝时保留可导出的快照。
    synchronized long prepareStart() {
        if (mode == Mode.STARTING || mode == Mode.ACTIVE) return 0;
        beforeStart = mode;
        mode = Mode.STARTING;
        return ++epoch;
    }

    synchronized boolean starting(long token) {
        return mode == Mode.STARTING && token == epoch;
    }

    synchronized void start(long token, Collector collector, Runnable failure) {
        if (!starting(token)) return;
        engine.reset();
        elapsed = 0;
        started = clock.getAsLong();
        mode = Mode.ACTIVE;
        snapshot = engine.snapshot(elapsed);
        sampler = collector;
        pids = new PidWindow(PidWindow.AUTO);
        collector.selectPid(pids);
        onFailure = failure;
        schedule(token, collector, 0);
        scheduleGraphics(token, collector, 0);
    }

    // 每次原生读取本身就占一整个时间窗；不能挤占常规采样的周期或按旧时间补采。
    private void scheduleGraphics(long token, Collector collector, long delay) {
        graphics = worker.schedule(() -> {
            try {
                GpuWindows.Frame frame = collector.collectGraphics();
                if (frame == null) return;
                synchronized (this) {
                    if (token != epoch || mode != Mode.ACTIVE) return;
                    long now = age();
                    engine.acceptGraphics(subject, now, frame);
                    snapshot = engine.snapshot(now);
                    scheduleGraphics(token, collector, frame.delayMs);
                }
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
                fail(token);
            } catch (RuntimeException failure) {
                fail(token);
            }
        }, delay, TimeUnit.MILLISECONDS);
    }

    private void schedule(long token, Collector collector, long delay) {
        pending = worker.schedule(() -> sample(token, collector), delay, TimeUnit.MILLISECONDS);
    }

    private void sample(long token, Collector collector) {
        try {
            long begin = age();
            Map<Integer, Engine.Reading> frame = collector.collect(begin);
            PidWindow watch;
            synchronized (this) {
                if (token != epoch || mode != Mode.ACTIVE) return;
                watch = pids;
            }
            long sampledAt = age();
            PidWindow.Frame process = watch.due(sampledAt) ? collector.collectPids(sampledAt, watch) : null;
            CrossScan cross = collector.collectCross(age());
            synchronized (this) {
                if (token != epoch || mode != Mode.ACTIVE) return;
                long now = age();
                engine.accept(subject, begin, frame, DEFAULT_GAP_MS);
                // 目标切换、停止或重启期间返回的读数不能混入新窗口。
                if (process != null && watch == pids) {
                    if (now - sampledAt > PidWindow.MAX_GAP_MS) process = watch.unavailable(sampledAt, "PID_GAP");
                    engine.acceptPids(subject, sampledAt, process);
                }
                if (cross != null) acceptCross(cross, now);
                snapshot = engine.snapshot(now);
                schedule(token, collector, collector.nextDelay(now));
            }
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
            fail(token);
        } catch (RuntimeException failure) {
            fail(token);
        }
    }

    // Session 和 native 都用开机时钟；不能把元数据读取或锁等待后的时刻当成原始接收时刻。
    private void acceptCross(CrossScan scan, long now) {
        if (scan.at <= 0) {
            engine.acceptCross(subject, now, scan);
            return;
        }
        long committedAt = clock.getAsLong();
        if (scan.at < started || scan.receivedAt < started || committedAt < scan.receivedAt
                || committedAt < scan.at || committedAt - scan.at > CrossScan.MAX_REPORT_AGE_MS) {
            engine.acceptCross(subject, now, CrossScan.unavailable("CROSS_STALE"));
            return;
        }
        engine.acceptCross(subject, scan.receivedAt - started, scan);
    }

    private void fail(long token) {
        Runnable callback;
        synchronized (this) {
            if (token != epoch || mode != Mode.ACTIVE) return;
            callback = onFailure;
            finish(Mode.FAILED);
        }
        callback.run();
    }

    synchronized void stop(long token) {
        if (token != epoch) return;
        if (mode == Mode.STARTING) mode = beforeStart;
        else if (mode == Mode.ACTIVE) finish(Mode.STOPPED);
    }

    synchronized void clear() {
        if (mode == Mode.ACTIVE || mode == Mode.STARTING) return;
        engine.reset();
        elapsed = 0;
        snapshot = engine.snapshot(0);
        mode = Mode.IDLE;
    }

    private void finish(Mode target) {
        elapsed = age();
        mode = target;
        pending.cancel(true);
        graphics.cancel(true);
        pending = null;
        graphics = null;
        onFailure = null;
        sampler.close();
        sampler = null;
        pids = null;
        engine.releasePidIndex(subject);
        snapshot = engine.snapshot(elapsed);
    }
}
