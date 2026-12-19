package local.maple.monitor;

import android.content.Context;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;

import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** 仅在本页面前台运行。锁只保护结果提交；文件读取绝不持有界面线程需要的锁。 */
final class Session {
    enum Mode { IDLE, ACTIVE, STOPPED, FAILED }
    private static final long DEFAULT_GAP_MS = 30_000;
    private final Context app;
    final RuleBook book;
    private final ScheduledThreadPoolExecutor worker = new ScheduledThreadPoolExecutor(1);
    private ScheduledFuture<?> pending;
    private long started, elapsed, epoch;
    private final Engine engine;
    private Sampler sampler;
    private Engine.Snapshot snapshot;
    private Mode mode = Mode.IDLE;

    Session(Context context, RuleBook book) {
        this.app = context.getApplicationContext();
        this.book = book;
        worker.setRemoveOnCancelPolicy(true);
        engine = new Engine(book);
        snapshot = engine.snapshot(0);
    }

    synchronized Mode mode() { return mode; }
    synchronized Engine.Snapshot snapshot() { return snapshot; }
    synchronized long age() {
        return mode == Mode.ACTIVE ? SystemClock.elapsedRealtime() - started : elapsed;
    }

    synchronized void start() {
        if (mode == Mode.ACTIVE) return;
        engine.reset();
        elapsed = 0;
        started = SystemClock.elapsedRealtime();
        mode = Mode.ACTIVE;
        snapshot = engine.snapshot(elapsed);
        sampler = new Sampler(app, book);
        schedule(++epoch, sampler, 0);
    }

    private void schedule(long token, Sampler collector, long delay) {
        pending = worker.schedule(() -> sample(token, collector), delay, TimeUnit.MILLISECONDS);
    }

    private void sample(long token, Sampler collector) {
        try {
            long begin = age();
            String subject = currentSubject();
            Map<Integer, Engine.Reading> frame = collector.collect(begin);
            if (!subject.equals(currentSubject())) throw new IllegalStateException("Subject changed during collection");
            synchronized (this) {
                if (token != epoch) return;
                long now = age();
                engine.accept(subject, begin, frame, DEFAULT_GAP_MS);
                snapshot = engine.snapshot(now);
                schedule(token, collector, collector.nextDelay(now));
            }
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException failure) {
            // 调度器吞掉未处理的任务异常会让页面一直显示上一次的正常结果。
            android.util.Log.e("MapleMonitor", "Sampler stopped: " + failure.getClass().getSimpleName());
            synchronized (this) {
                if (token == epoch) finish(Mode.FAILED);
            }
        }
    }

    synchronized void finish(Mode target) {
        if (mode == Mode.ACTIVE) {
            ++epoch;
            elapsed = age();
            pending.cancel(true);
            pending = null;
            sampler = null;
        } else if (target != Mode.IDLE) {
            return;
        }
        if (target == Mode.IDLE) {
            engine.reset();
            elapsed = 0;
        }
        mode = target;
        snapshot = engine.snapshot(elapsed);
    }

    synchronized void touch(MotionEvent event) {
        if (mode != Mode.ACTIVE || event.getPointerCount() < 1) return;
        int action = event.getActionMasked();
        if (action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_MOVE
                && action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_POINTER_DOWN
                && action != MotionEvent.ACTION_POINTER_UP) return;
        boolean touchscreen = event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN);
        if (!touchscreen && event.getSource() != InputDevice.SOURCE_UNKNOWN) return;
        int flags = MotionEvent.FLAG_WINDOW_IS_OBSCURED | MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED;
        sampler.input.observe(SystemClock.uptimeMillis(), event.getEventTime(), touchscreen, (event.getFlags() & flags) != 0);
    }

    private static String currentSubject() {
        return Engine.identity(android.os.Process.myPid(), android.os.Process.myUid(),
                android.os.Process.getStartElapsedRealtime());
    }

    synchronized void close() {
        finish(Mode.STOPPED);
        worker.shutdownNow();
    }
}
