package local.maple.monitor;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;
import android.os.Debug;
import android.os.Process;
import android.os.SystemClock;
import android.view.InputDevice;

import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import local.maple.monitor.Engine.Reading;

/** 每轮检测独立调度；切换页面不重置基线，慢来源不会被追赶式补采。 */
final class Sampler implements Session.Collector {
    private final Context app;
    private final RuleBook book;
    private final Map<String, Long> due = new HashMap<>();
    private final ClockWindows clocks = new ClockWindows();
    private final GpuWindows graphics = new GpuWindows();
    // 空闲时由本轮持有；读取时句柄只在图形线程栈上，停止检测不等待整个窗口。
    private long idleGraphics;
    private boolean graphicsClosed;
    private final Timing calls = new Timing(50_000L);
    private final InputWindow input = new InputWindow();
    private long crossDue;
    private final CrossScanner crossScanner = new CrossScanner(new CrossScanner.Backend() {
        @Override public long start() { return NativeRead.crossScanStart(); }
        @Override public long[] snapshot(long handle) { return NativeRead.crossScanSnapshot(handle); }
        @Override public void stop(long handle) { NativeRead.crossScanStop(handle); }
    });
    private final PidScanner scanner = new PidScanner(new PidScanner.Backend() {
        @Override public long start() { return NativeRead.pidScanStart(); }
        @Override public long[] snapshot(long handle) { return NativeRead.pidScanSnapshot(handle); }
        @Override public void release(long handle, int candidate) { NativeRead.pidScanRelease(handle, candidate); }
        @Override public void stop(long handle) { NativeRead.pidScanStop(handle); }
    });

    @Override public InputWindow input() { return input; }

    Sampler(Context context, RuleBook book) {
        this.app = context.getApplicationContext();
        this.book = book;
    }

    @Override
    public GpuWindows.Frame collectGraphics() {
        if (!NativeRead.READY) return graphics.unavailable("NO_NATIVE");
        long handle;
        synchronized (graphics) {
            if (graphicsClosed) return null;
            handle = idleGraphics;
            idleGraphics = 0;
        }
        try {
            if (handle == 0) handle = NativeRead.graphicsStart();
            if (handle == 0) return graphics.unavailable("GPU_FORMAT");
            long[] frame = NativeRead.graphicsWindow(handle);
            return graphics.decode(frame, SystemClock.elapsedRealtimeNanos());
        } catch (LinkageError missing) {
            return graphics.unavailable("NO_NATIVE");
        } catch (SecurityException denied) {
            return graphics.unavailable("ACCESS");
        } finally {
            synchronized (graphics) {
                if (!graphicsClosed) idleGraphics = handle;
                else if (handle != 0) NativeRead.graphicsStop(handle);
            }
        }
    }

    @Override
    public synchronized PidWindow.Frame collectPids(long now, PidWindow window) {
        if (!scanner.accepts(window)) return window.unavailable(now, "PID_CHANGED");
        if (Build.VERSION.SDK_INT < 31) return window.unavailable(now, "UNSUPPORTED");
        if (!NativeRead.READY) return window.unavailable(now, "NO_NATIVE");
        try {
            PidScan scan = scanner.read(window);
            Map<Integer, Integer> visible = window.target == PidWindow.AUTO
                    ? visibleProcesses() : Collections.emptyMap();
            PidWindow.Frame frame = window.collect(now, Process.myPid(), Process.myTid(), visible, scan,
                    NativeRead::pidStatus, () -> new LocalFiles().origin());
            releaseFinished(window, scan, frame);
            return frame;
        } catch (LinkageError missing) {
            return window.unavailable(now, "NO_NATIVE");
        } catch (SecurityException denied) {
            return window.unavailable(now, "ACCESS");
        }
    }

    @Override public synchronized void selectPid(PidWindow window) { scanner.select(window); }
    @Override public synchronized void close() {
        synchronized (graphics) {
            graphicsClosed = true;
            if (idleGraphics != 0) NativeRead.graphicsStop(idleGraphics);
            idleGraphics = 0;
        }
        scanner.close();
        crossScanner.close();
    }

    @Override public synchronized CrossScan collectCross(long now) {
        if (now < crossDue) return null;
        crossDue = now + CrossScan.INTERVAL_MS;
        if (!NativeRead.READY) return CrossScan.unavailable("NO_NATIVE");
        try {
            long[] values = crossScanner.read();
            Engine.Origin origin = new LocalFiles().origin();
            return CrossScan.decode(values, SystemClock.elapsedRealtime(), origin);
        } catch (LinkageError missing) {
            return CrossScan.unavailable("NO_NATIVE");
        } catch (SecurityException denied) {
            return CrossScan.unavailable("ACCESS");
        }
    }

    private void releaseFinished(PidWindow window, PidScan scan, PidWindow.Frame frame) {
        if (scan == null || scan.candidate == 0) return;
        for (PidWindow.Hit hit : frame.hits) {
            if (hit.pid == scan.candidate) return;
        }
        scanner.release(window, scan.candidate);
    }

    // null 表示来源不可用，不能当作成功取得空列表，更不能推断某个号码缺失。
    private Map<Integer, Integer> visibleProcesses() {
        try {
            return systemProcesses();
        } catch (SecurityException denied) {
            // 系统列表失败不能遮蔽独立数值探测的候选。
            return null;
        }
    }

    private Map<Integer, Integer> systemProcesses() {
        ActivityManager manager = app.getSystemService(ActivityManager.class);
        List<ActivityManager.RunningAppProcessInfo> processes = manager == null ? null : manager.getRunningAppProcesses();
        if (processes == null) return null;
        Map<Integer, Integer> result = new LinkedHashMap<>();
        for (ActivityManager.RunningAppProcessInfo process : processes) {
            if (process != null && process.uid >= 0) result.put(process.pid, process.uid);
        }
        return result;
    }

    @Override
    public Map<Integer, Reading> collect(long now) throws InterruptedException {
        Map<Integer, Reading> results = new LinkedHashMap<>();
        if (now >= clocks.nextAt()) collectClocks(now, results);
        LocalFiles files = new LocalFiles();
        RuntimeView runtime = new RuntimeView(app);
        for (RuleBook.Rule rule : book.rules.values()) {
            if (!rule.enabled() || rule.multiTarget() || rule.number == 107 || rule.number == 108) continue;
            if (due.getOrDefault(rule.source, 0L) > now) continue;
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            results.put(rule.number, read(rule.number, files, runtime));
        }
        Engine.Origin origin = null;
        for (Map.Entry<Integer, Reading> entry : results.entrySet()) {
            if (entry.getValue().state == Engine.State.OBSERVED) {
                if (origin == null) origin = files.origin();
                entry.setValue(entry.getValue().withOrigin(origin));
            }
            int n = entry.getKey();
            RuleBook.Rule rule = book.rules.get(n);
            if (n != 107 && n != 108) due.put(rule.source, now + rule.collectorPeriod);
        }
        return results;
    }

    @Override
    public long nextDelay(long now) {
        long earliest = clocks.nextAt();
        for (long time : due.values()) earliest = Math.min(time, earliest);
        return Math.max(20, earliest - now);
    }

    private Reading read(int n, LocalFiles files, RuntimeView runtime) {
        try {
            switch (n) {
                case 1: case 10: case 22: case 23: return files.threads(n);
                case 3: case 11: case 19: case 21: return ProcessView.tracer(files.status("TracerPid"));
                case 8:
                    Reading tracer = ProcessView.tracer(files.status("TracerPid"));
                    return tracer.state == Engine.State.CLEAR ? files.mappings().result(8, false) : tracer;
                case 13:
                    boolean attached = Debug.isDebuggerConnected(), waiting = Debug.waitingForDebugger();
                    return Reading.of(attached || waiting, "connected=" + attached + ", waiting=" + waiting);
                case 14: return files.cgroup();
                case 28: case 29: case 32: case 33: case 34: case 35: case 36:
                case 37: case 38: case 49: case 51: case 53: case 64: case 65: case 68: case 83: case 96:
                    return files.mappings().result(n, false);
                case 30: case 41: return files.dirty(n);
                case 31: case 46: case 47: case 52: case 98: case 99: return files.descriptor(n);
                case 45: return LocalFiles.mappingFile();
                case 50: return LocalFiles.deletionMarker(app.getCacheDir());
                case 55: return LocalFiles.verifyPackage(app.getApplicationInfo().sourceDir);
                case 85: return RuntimeChecks.proxies(app, app.getClassLoader(), app.getPackageManager());
                case 103: case 105: return inputDevices(n);
                case 104: return input.drain();
                case 112: return files.domain();
                case 95: return files.signalMasks();
                case 43: case 63: case 109: case 110: return nativeSample(n, files);
                default: return runtime.sample(n);
            }
        } catch (SecurityException | IOException ex) {
            return Reading.missing("ACCESS");
        } catch (NumberFormatException ex) {
            return Reading.missing("FORMAT");
        } catch (ReflectiveOperationException | LinkageError ex) {
            return Reading.missing("UNSUPPORTED");
        }
    }

    private Reading nativeSample(int n, LocalFiles files) throws IOException {
        if (!NativeRead.READY) return Reading.missing("NO_NATIVE");
        switch (n) {
            case 43: case 63:
                int mask = NativeRead.libraries();
                if (mask < 0) return Reading.missing("EMPTY");
                if (n == 63) return Reading.of((mask & 8) != 0, "linker marker=" + ((mask & 8) != 0));
                ProcessView maps = files.mappings();
                String[] names = {"libc.so", "libdl.so", "libm.so"};
                int view = 0;
                for (int i = 0; i < names.length; i++) if (maps.hasLibrary(names[i])) view |= 1 << i;
                if (view == 0 || (mask & 7) == 0) return Reading.missing("EMPTY");
                return Reading.of(view != (mask & 7), "maps=" + view + ", linker=" + (mask & 7));
            case 109: return calls.latency(NativeRead.clockCost());
            case 110: return Timing.threadCreation(NativeRead.threadCreationMicros());
            default: throw new IllegalArgumentException("Unexpected observation " + n);
        }
    }

    private void collectClocks(long now, Map<Integer, Reading> results) {
        long period = book.rules.get(107).collectorPeriod;
        boolean available = NativeRead.READY;
        ClockWindows.Point point;
        try {
            point = clockPoint(available);
        } catch (SecurityException | LinkageError failure) {
            available = false;
            point = clockPoint(false);
        }
        if (!clocks.accept(now, period, point)) return;
        results.put(107, clocks.divergence());
        results.put(108, available ? clocks.cross() : Reading.missing("NO_NATIVE"));
    }

    private static ClockWindows.Point clockPoint(boolean available) {
        ClockWindows.Pair mono = new ClockWindows.Pair(available ? NativeRead.monotonic(false) : -1,
                System.nanoTime(), available ? NativeRead.monotonic(false) : -1);
        ClockWindows.Pair boot = new ClockWindows.Pair(available ? NativeRead.monotonic(true) : -1,
                SystemClock.elapsedRealtimeNanos(), available ? NativeRead.monotonic(true) : -1);
        return new ClockWindows.Point(mono, boot, SystemClock.uptimeMillis(),
                available ? NativeRead.wallSources() : null);
    }

    private static Reading inputDevices(int number) {
        boolean external = number == 103;
        if (external && Build.VERSION.SDK_INT < 29) return Reading.missing("API29");
        int checked = 0, matches = 0;
        boolean partial = false;
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice device = InputDevice.getDevice(id);
            if (device == null) {
                partial = true;
                continue;
            }
            if (external) {
                if (!device.supportsSource(InputDevice.SOURCE_TOUCHSCREEN)) continue;
                if (device.isExternal()) matches++;
            } else {
                String name = device.getName();
                if (name == null || name.trim().isEmpty()) {
                    partial = true;
                    continue;
                }
                if (InputWindow.nameMatches(name)) matches++;
            }
            checked++;
        }
        if (partial && matches == 0) return Reading.missing("PARTIAL");
        if (checked == 0) return Reading.missing(external ? "NO_TOUCHSCREEN" : "EMPTY");
        String kind = external ? "touchscreens=" : "devices=";
        return Reading.of(matches != 0, kind + checked + ", matches=" + matches + (partial ? ", partial" : ""));
    }
}
