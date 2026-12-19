package local.maple.monitor;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.StringReader;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** 与 APK 共用 Java 实现；不用 Android 的桩方法代替实机读数。 */
public final class Regression {
    private final RuleBook book;
    private int assertions;
    private static final Engine.Reading HIT = Engine.Reading.of(true, "sample");
    private static final Engine.Reading CLEAR = Engine.Reading.of(false, "sample");

    private Regression() throws IOException {
        book = new RuleBook(new FileInputStream("assets/rules.tsv"), new FileInputStream("assets/families.tsv"));
    }

    public static void main(String[] args) throws Exception {
        Regression suite = new Regression();
        suite.catalog();
        suite.thresholds();
        suite.correlation();
        suite.multiplePartners();
        suite.records();
        suite.noData();
        suite.files();
        suite.deletionMarkers();
        suite.mappingEvidence();
        suite.signalMasks();
        suite.runtimeChecks();
        suite.classEvidence();
        suite.inputs();
        suite.graphics();
        suite.sfCpu();
        suite.timing();
        suite.distinctRelationships();
        suite.subjects();
        suite.methodIdentity();
        suite.clockWindows();
        suite.wallRatios();
        suite.reports();
        suite.selfCgroup();
        suite.processReports();
        suite.crossReports();
        suite.processViews();
        System.out.println("PASS assertions=" + suite.assertions + " checks=" + suite.book.checks
                + " inventories=" + suite.book.inventories + " matrix=" + suite.book.rules.size());
    }

    private void check(boolean test, String name) {
        if (!test) throw new AssertionError(name);
        assertions++;
    }

    private static void feed(Engine e, long time, int n, Engine.Reading reading) {
        e.accept(time, Collections.singletonMap(n, reading), 0);
    }

    private void catalog() throws IOException {
        Set<String> ids = new HashSet<>(), sources = new HashSet<>();
        for (RuleBook.Rule r : book.rules.values()) {
            check(ids.add(r.id), "unique " + r.number);
            check(r.rounds >= 1 && r.rounds <= 8, "rounds " + r.number);
            check(r.gap(0) == (r.number == 14 ? 2500 : r.period * 2 + 500), "gap " + r.number);
            if (!r.enabled()) {
                try {
                    feed(new Engine(book), 0, r.number, HIT);
                    throw new AssertionError("inactive rule used");
                } catch (IllegalArgumentException expected) { check(true, "catalog excluded"); }
            }
            sources.add(r.source);
        }
        check(sources.size() == 45 && ids.size() == 115, "total");
        check(book.rules.get(3).gap(99999) == 30000, "slack cap");
        check(book.periods.get("runtime_process") == 250 && book.rules.get(3).gap(0) == 2500, "distinct periods");
        check(book.rules.get(25).collectorPeriod == 100 && book.rules.get(106).collectorPeriod == 100, "offline cadence");
        check(book.checks == 67 && book.inventories == 2 && book.periods.size() == 32, "active catalog");
        check(book.windows == 7 && book.rules.size() - book.checks - book.inventories - book.windows == 39,
                "offline windows separate from unbound catalog");
        check(book.rules.get(109).gap(30000) == 60500, "slow source");
        try {
            new RuleBook(new ByteArrayInputStream(new byte[0]), new FileInputStream("assets/families.tsv"));
            throw new AssertionError("empty catalog");
        } catch (IOException expected) { check(true, "empty rejected"); }
    }

    private void thresholds() {
        for (RuleBook.Rule r : book.rules.values()) {
            if (!r.enabled()) continue;
            Engine e = new Engine(book);
            for (int i = 0; i < r.rounds; i++) {
                feed(e, r.period * i, r.number, HIT);
                boolean eligible = i + 1 >= r.rounds && !r.paired && !r.mode.equals("inventory");
                check(e.snapshot(i * r.period).findings.size() == (eligible ? 1 : 0), "round " + r.number);
            }
        }
        Engine e = new Engine(book);
        feed(e, 0, 3, HIT);
        feed(e, 2501, 3, HIT);
        check(e.snapshot(2501).findings.isEmpty(), "gap break");
        feed(e, 5001, 3, HIT);
        check(e.snapshot(5001).triggers == 1, "inclusive cutoff");
        feed(e, 5002, 3, CLEAR);
        feed(e, 5003, 3, HIT);
        check(e.snapshot(5003).triggers == 1, "negative resets");
    }

    private void correlation() {
        Engine e = new Engine(book);
        for (int i = 0; i < 4; i++) feed(e, i * 2000L, 32, HIT);
        check(e.snapshot(6000).findings.isEmpty(), "no corroboration");
        feed(e, 6001, 103, HIT);
        feed(e, 6002, 103, HIT);
        check(e.snapshot(6002).findings.isEmpty(), "incompatible group");
        feed(e, 6003, 31, HIT);
        check(e.snapshot(6003).findings.isEmpty(), "peer once");
        feed(e, 6004, 31, HIT);
        Engine.Snapshot snap = e.snapshot(6004);
        check(snap.triggers == 1 && snap.findings.get(0).partners.equals(Collections.singletonList(31)), "delayed match");
        feed(e, 6005, 31, HIT);
        check(e.snapshot(6005).triggers == 2, "peer reaches own threshold");
        feed(e, 6006, 3, CLEAR);
        check(e.snapshot(6006).triggers == 2, "no repetition from other sources");
        e.interrupt();
        feed(e, 6100, 32, HIT);
        check(e.snapshot(6100).triggers == 2 && e.snapshot(6100).samples.get(32).count == 1, "pause splits streak");
        e = new Engine(book);
        feed(e, 0, 31, HIT);
        feed(e, 100, 31, HIT);
        for (int i = 0; i < 4; i++) feed(e, 8000 + i * 2000L, 32, HIT);
        check(e.snapshot(14000).findings.isEmpty(), "expired partner");
    }

    private void multiplePartners() {
        Engine e = new Engine(book);
        Map<Integer, Engine.Reading> frame = new LinkedHashMap<>();
        frame.put(32, HIT);
        for (int i = 0; i < 4; i++) {
            if (i == 2) {
                frame.put(31, HIT);
                frame.put(46, HIT);
                frame.put(103, HIT);
            }
            e.accept(i * 2000L, frame, 0);
        }
        Engine.Snapshot first = e.snapshot(6000);
        check(first.triggers == 1 && first.findings.size() == 1, "one event for two partners");
        Engine.Finding saved = first.findings.get(0);
        check(saved.partners.equals(Arrays.asList(31, 46)), "all compatible peers");
        feed(e, 6100, 46, CLEAR);
        check(e.snapshot(6100).triggers == 1, "peer change alone is not a trigger");
        feed(e, 6200, 32, HIT);
        Engine.Snapshot next = e.snapshot(6200);
        check(next.triggers == 2 && next.findings.get(0).partners.equals(Collections.singletonList(31)), "updated peers");
        check(saved.partners.equals(Arrays.asList(31, 46)), "previous peers frozen");
        try {
            saved.partners.clear();
            throw new AssertionError("mutable partners");
        } catch (UnsupportedOperationException expected) { check(true, "read-only peers"); }
    }

    private void records() {
        Engine e = new Engine(book);
        Map<Integer, Engine.Reading> batch = new LinkedHashMap<>();
        batch.put(3, HIT);
        batch.put(11, HIT);
        batch.put(21, HIT);
        e.accept(10, batch, 0);
        e.accept(10, batch, 0);
        e.accept(9, batch, 0);
        check(e.snapshot(10).triggers == 0, "out of order");
        e.accept(2010, batch, 0);
        Engine.Snapshot old = e.snapshot(2010);
        e.accept(4010, batch, 0);
        Engine.Snapshot next = e.snapshot(4010);
        check(old.triggers == 1 && next.triggers == 2 && next.findings.size() == 1, "aliases coalesce");
        check(next.findings.get(0).first == 2010 && next.findings.get(0).last == 4010, "time bounds");
        check(next.seconds[29] == Engine.EVENT && next.seconds[28] == Engine.UNKNOWN, "strip");
        check(e.snapshot(34010).seconds[29] == Engine.UNKNOWN, "ring wrap");
        check(!next.fresh(7011), "stale");
        e.reset();
        Engine.Snapshot idle = e.snapshot(4010);
        check(idle.triggers == 0 && idle.findings.isEmpty() && idle.samples.isEmpty() && idle.lastValid < 0, "new session");
        for (int mark : idle.seconds) check(mark == Engine.UNKNOWN, "cleared strip");
        e.accept(10, batch, 0);
        check(e.snapshot(10).triggers == 0, "no inherited hit");
        e.accept(2010, batch, 0);
        check(e.snapshot(2010).triggers == 1, "no inherited deduplication");
    }

    private void noData() {
        Engine e = new Engine(book);
        feed(e, 20, 3, Engine.Reading.missing("ACCESS"));
        check(!e.snapshot(20).fresh(20), "missing");
        feed(e, 30, 98, CLEAR);
        check(!e.snapshot(30).fresh(30), "inventory is not verdict");
        feed(e, 40, 3, HIT);
        feed(e, 50, 3, Engine.Reading.of(true, "  "));
        feed(e, 60, 3, HIT);
        check(e.snapshot(60).triggers == 0, "missing evidence resets");
        check(e.snapshot(60).fresh(60), "valid");
    }

    private void files() throws IOException {
        ProcessView v = new ProcessView();
        v.parseMaps(new StringReader("aa-bb rwxp 0000 00:00 1 /memfd:jit-cache (deleted)\n"
                + "bb-cc r-xp 0000 00:00 2 /system/lib64/libc.so\n"), false);
        check(!hit(v, 32) && !hit(v, 33) && !hit(v, 36) && v.hasLibrary("libc.so"), "standard JIT");
        v.parseMaps(new StringReader("cc-dd rwxp 0000 00:00 3 /memfd:other (deleted)\n"
                + "dd-ee r-xp 0000 00:00 4 /data/local/tmp/sample.so\n"), false);
        v.descriptor("/data/local/tmp/sample.so");
        check(hit(v, 32) && hit(v, 33) && hit(v, 46), "maps and fd");
        ProcessView smaps = new ProcessView();
        smaps.parseMaps(new StringReader("11-22 r-xp 0 00:00 0 /apex/libart.so\nPrivate_Dirty:  4 kB\n"), true);
        check(hit(smaps, 30) && hit(smaps, 41), "dirty");
        v.thread("RenderThread");
        check(!hit(v, 23) && !v.result(23, true).valid(), "incomplete threads");
        check(v.result(10, false).state == Engine.State.CLEAR, "ordinary thread");
        for (String name : new String[]{"Zygisk", "Magisk", "Riru", "Xposed"}) {
            ProcessView marker = new ProcessView();
            marker.thread("worker-" + name);
            check(hit(marker, 10) && !hit(marker, 23), "thread class " + name);
        }
        v.thread("gum-js-loop");
        check(hit(v, 23), "named thread");
        check(!ProcessView.tracer("-1").valid() && ProcessView.tracer("0").state == Engine.State.CLEAR, "tracer");
        check(ProcessView.tracer("18").state == Engine.State.OBSERVED, "attached");
        try {
            new ProcessView().parseMaps(new StringReader("denied"), false);
            throw new AssertionError("bad maps");
        } catch (IOException expected) { check(true, "missing maps"); }
    }

    private static boolean hit(ProcessView view, int n) { return view.result(n, false).state == Engine.State.OBSERVED; }

    private void deletionMarkers() {
        String file = "/cache/file.tmp";
        check(ProcessView.deletionMarker("file.tmp", file + " (deleted)", false).state == Engine.State.CLEAR, "deleted");
        check(ProcessView.deletionMarker("file.tmp", file, false).state == Engine.State.OBSERVED, "no marker");
        check(ProcessView.deletionMarker("file.tmp", file + " (deleted)", true).state == Engine.State.OBSERVED, "still linked");
        check(!ProcessView.deletionMarker("file.tmp", "/cache/other-file.tmp", false).valid(), "different descriptor");
        check(!ProcessView.deletionMarker("file.tmp", null, false).valid(), "no descriptor");
    }

    private void mappingEvidence() throws IOException {
        ProcessView view = new ProcessView();
        view.parseMaps(new StringReader("11-22 r-xp 0 00:00 1 /data/local/tmp/sample.so\n"
                + "22-33 r--p 0 00:00 2 /memfd:jit-cache (deleted)\n"), false);
        check(!hit(view, 45) && !hit(view, 53) && !hit(view, 65), "path alone is not a file mismatch");
        view.descriptor("/memfd:frida-agent (deleted)");
        check(view.result(53, false).state == Engine.State.CLEAR, "descriptor is not a mapping");
        view.parseMaps(new StringReader("33-44 r--p 0 00:00 3 /memfd:frida-agent (deleted)\n"
                + "44-55 r-xp 0 00:00 4 /data/app/sample/ShadowHook.so\n"), false);
        check(hit(view, 53) && hit(view, 65), "non-executable name and mixed case");
        check(ProcessView.mappingFile(true, 0, 0, 0).state == Engine.State.CLEAR, "matching metadata");
        check(ProcessView.mappingFile(false, 0, 0, 0).state == Engine.State.OBSERVED, "link mismatch");
        check(ProcessView.mappingFile(true, 1, 0, 0).state == Engine.State.OBSERVED, "path mismatch");
        check(!ProcessView.mappingFile(true, -1, 0, 0).valid(), "bad metadata");
        Engine e = new Engine(book);
        for (int n = 0; n < 3; n++) feed(e, n * 10000L, 45, ProcessView.mappingFile(true, 1, 1, 1));
        check(e.snapshot(20000).findings.isEmpty(), "metadata alone still needs a peer");
    }

    private void signalMasks() {
        check(ProcessView.signalMasks("0", "0", "410").state == Engine.State.CLEAR, "caught is not blocked");
        check(ProcessView.signalMasks("10", "0", null).state == Engine.State.OBSERVED, "blocked");
        check(ProcessView.signalMasks("0", "400", "0").state == Engine.State.OBSERVED, "ignored");
        check(ProcessView.signalMasks("8000000000000000", "1", null).state == Engine.State.CLEAR, "unrelated bits");
        check(!ProcessView.signalMasks("0", null, "0").valid(), "partial masks");
        check(!ProcessView.signalMasks("bad data", "0", null).valid(), "unreadable masks");
        check(ProcessView.signalMasks(null, "10", "0").state == Engine.State.OBSERVED, "positive partial mask");
    }

    private static final class Declaration {
        private static final boolean disableHooks = failOnInit();
        private static boolean failOnInit() { throw new AssertionError("unexpected initialization"); }
        private static native void sample();
    }

    private void runtimeChecks() throws NoSuchMethodException {
        check(!RuntimeChecks.nativeFlag(Throwable.class, "getStackTrace"), "JVM stacktrace is Java");
        check(RuntimeChecks.nativeFlag(Declaration.class, "sample"), "native declaration");
        check(RuntimeChecks.bridgeMembers(Declaration.class).state == Engine.State.OBSERVED, "declaration only");
        check(RuntimeChecks.bridgeMembers(String.class).state == Engine.State.CLEAR, "no bridge members");
        check(RuntimeChecks.callbackMarker("pkg.EdXpHandler") && !RuntimeChecks.callbackMarker("pkg.Handler"), "handler");
        RuntimeChecks set = new RuntimeChecks();
        check(!set.result().valid(), "empty method set");
        set.method(String.class, "contains", CharSequence.class);
        set.method(String.class, "startsWith", String.class);
        set.method(String.class, "notPresent");
        set.method(String.class, "contains", Integer.class);
        check(!set.result().valid(), "below 60 percent");
        set.method(Throwable.class, "getStackTrace");
        check(set.result().state == Engine.State.CLEAR, "60 percent inclusive");
        set.method(String.class, "unknown");
        set.method(Declaration.class, "sample");
        check(set.result().state == Engine.State.OBSERVED, "hit before coverage gate");
        check(!RuntimeChecks.owners(null).valid(), "host JVM lacks Android core classes");
        Object proxy = Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Runnable.class},
                (instance, method, args) -> { throw new AssertionError("proxy invoked"); });
        check(RuntimeChecks.proxies(this, this, this).state == Engine.State.CLEAR, "ordinary objects");
        check(!RuntimeChecks.proxies(this, null, this).valid(), "missing object");
        check(RuntimeChecks.proxies(this, null, proxy).state == Engine.State.OBSERVED, "explicit proxy");
        Engine e = new Engine(book);
        Map<Integer, Engine.Reading> frame = new LinkedHashMap<>();
        for (int i : new int[]{72, 82, 73}) frame.put(i, HIT);
        for (int i = 0; i < 3; i++) e.accept(i * 5000L, frame, 0);
        Engine.Snapshot result = e.snapshot(10000);
        check(result.triggers == 2 && result.findings.size() == 2, "two handlers plus one stack coalesce");
    }

    private void classEvidence() {
        check(RuntimeChecks.frameMarker("de.robv.android.xposed.XposedBridge", 71), "known frame");
        check(RuntimeChecks.frameMarker("ORG.LSPOSED.Test", 73), "folded prefix");
        check(!RuntimeChecks.frameMarker("ORG.LSPOSED.Test", 84), "exact prefix");
        check(RuntimeChecks.frameMarker("Vector_Sample", 84), "generated frame");
        check(!RuntimeChecks.frameMarker("org.lsposed.hiddenapibypass.Sample", 71), "ordinary library");
        check(!RuntimeChecks.frameMarker("example.org.lsposed.Test", 82), "not a prefix");
        check(RuntimeChecks.frameMarker("example.XC_MethodHook", 58), "broad stack check");
        check(RuntimeChecks.ownCode("/app/base.apk", "/app/base.apk", null), "base source");
        check(RuntimeChecks.ownCode("/app/split.apk!/classes.dex", null, new String[]{"/app/split.apk"}), "split source");
        check(!RuntimeChecks.ownCode(null, "/app/base.apk", null), "no source");
        check(!RuntimeChecks.ownCode("/other.apk", "", new String[]{null}), "missing paths");
    }

    private void inputs() {
        check(InputWindow.nameMatches("VirtIO touch") && InputWindow.nameMatches("QEMU Input"), "device names");
        check(!InputWindow.nameMatches(null) && !InputWindow.nameMatches("USB Touch"), "unmatched device names");
        InputWindow w = new InputWindow();
        w.observe(1200, 199, false, true);
        w.observe(1200, 1201, true, true);
        check(!w.drain().valid(), "old / future touch");
        w.observe(1200, 200, true, false);
        w.observe(1200, 200, false, true);
        check(w.drain().state == Engine.State.CLEAR, "ignore duplicate");
        w.observe(1250, 1250, true, true);
        check(w.drain().state == Engine.State.OBSERVED && !w.drain().valid(), "obscured / drained");
    }

    private void graphics() {
        GpuWindows g = new GpuWindows();
        for (int i = 1; i <= 6; i++) check(g.accept(3, 100, 98, true) == (i == 6 ? 106 : 0), "SF " + i);
        g.reset();
        for (int i = 1; i <= 12; i++) check(g.accept(1, 100, 0, true) == (i == 12 ? 111 : 0), "median " + i);
        check(g.accept(1, 120, 0, false) == 0, "reset");
        for (int i = 0; i < 20; i++) check(g.accept(100, 100, 100, true) == 0, "invalid slot");
        g.reset();
        for (int i = 0; i < 10; i++) check(g.accept(1 + i % 2, 100, 98, true) == 0, "independent streak");
        check(g.accept(1, 100, 98, false) == 0 && g.accept(2, 100, 98, true) == 106, "per-slot reset");
        g.reset();
        for (int i = 0; i < 22; i++) check(g.accept(1 + i % 2, 120, 0, true) == 0, "independent median");
        check(g.accept(1, Double.NaN, 0, true) == 0 && g.accept(2, 120, 0, true) == 111, "isolated gap");
    }

    private void sfCpu() {
        SfCpuWindow w = new SfCpuWindow(10);
        SfCpuWindow.State wait = SfCpuWindow.State.COLLECTING, hit = SfCpuWindow.State.MATCH;
        SfCpuWindow.State skip = SfCpuWindow.State.SKIPPED;
        check(w.accept(9, "A", 1, 2, 61, 1) == skip, "before session");
        check(w.accept(10, "A", 2, 1, 61, 1) == skip, "reversed interval");
        for (int i = 1; i <= 7; i++) check(w.accept(i * 10, "A", i, i + 1, 61, 1) == wait, "seven hits");
        check(w.accept(71, "A", 7, 8, 61, 1) == skip, "ignore repeated sample");
        check(w.accept(80, "A", 8, 9, 60, 1) == wait, "equal ratio excluded");
        check(w.accept(90, "A", 9, 10, 61, 0) == wait, "empty self delta");
        check(w.accept(100, "A", 10, 11, 61, 1) == hit, "eight of ten");
        check(w.accept(110, "A", 11, 12, 60, 1) == wait, "current miss");
        check(w.accept(120, "A", 12, 13, 61, 1) == wait, "oldest dropped");
        for (int i = 13; i <= 21; i++) w.accept(i * 10, "A", i, i + 1, 61, 1);
        check(w.accept(220, "A", 22, 23, 60, 1) == wait, "old hits alone insufficient");
        check(w.accept(230, "A", 23, 24, 61, 1) == hit, "current hit");
        check(w.accept(240, "B", 24, 25, 61, 1) == wait, "identity changed");
        for (int i = 25; i <= 30; i++) w.accept(i * 10, "B", i, i + 1, 61, 1);
        check(w.accept(2300, "B", 31, 32, 61, 1) == hit, "gap inclusive");
        check(w.accept(4301, "B", 32, 33, 61, 1) == wait, "arrival gap");
        for (int i = 33; i <= 38; i++) w.accept(4300 + i, "B", i, i + 1, 61, 1);
        check(w.accept(4350, "B", 2_000_000_040L, 2_000_000_041L, 61, 1) == wait, "measurement gap");
        check(w.accept(4360, "B", 1, 3, 61, 1) == skip, "out of order");
        check(w.accept(4370, "B", 2, 4, 61, 1) == skip, "overlapping");
        check(w.accept(4380, "B", 4, 5, Long.MAX_VALUE, Long.MAX_VALUE) == wait, "no multiplication overflow");
    }

    private void timing() {
        check(!Timing.threadCreation(null).valid() && !Timing.threadCreation(new long[]{1}).valid(), "missing clocks");
        check(!Timing.threadCreation(new long[]{-1, 23}).valid(), "wall clock rollback");
        check(Timing.threadCreation(new long[]{5_000_000, 5_000_001}).state == Engine.State.CLEAR, "wall boundary");
        check(Timing.threadCreation(new long[]{5_000_001, 5_000_000}).state == Engine.State.CLEAR, "mono boundary");
        check(Timing.threadCreation(new long[]{5_000_001, 5_000_001}).state == Engine.State.OBSERVED, "both clocks");
        Timing t = new Timing(1000);
        for (int i = 0; i < 5; i++) check(!t.latency(100).valid(), "latency warmup");
        check(t.latency(101).state == Engine.State.CLEAR && t.latency(2000).state == Engine.State.OBSERVED, "latency");
    }

    private void methodIdentity() {
        MethodIdentity checks = new MethodIdentity();
        checks.check(String.class, "length", int.class, false);
        checks.check(Integer.class, "parseInt", int.class, true, String.class);
        check(checks.result().state == Engine.State.CLEAR, "method signatures without invocation");
        checks.check(String.class, "missing", boolean.class, true);
        check(!checks.result().valid(), "unknown method is not clear");
        checks.check(String.class, "length", long.class, true);
        Engine.Reading mismatch = checks.result();
        check(mismatch.state == Engine.State.OBSERVED && mismatch.detail.contains("length:6"), "static and type masks");
        Engine e = new Engine(book);
        feed(e, 0, 88, mismatch);
        MethodIdentity other = new MethodIdentity();
        other.check(String.class, "isEmpty", int.class, false);
        feed(e, 10_000, 88, other.result());
        check(e.snapshot(10_000).triggers == 0, "distinct method mismatch resets");
        feed(e, 20_000, 88, other.result());
        check(e.snapshot(20_000).triggers == 1, "stable method mismatch");
    }

    private static ClockWindows.Pair pair(long ms, long offset) {
        long t = ms * 1_000_000L;
        return new ClockWindows.Pair(t, t + offset, t);
    }

    private ClockWindows series(long stepMs, long uptimeStep, long... offsets) {
        ClockWindows clocks = new ClockWindows();
        for (int i = 0; i < 4; i++) {
            long t = 1000 + stepMs * i;
            ClockWindows.Point p = new ClockWindows.Point(pair(t, offsets[i]), pair(1000 + 200L * i, 0),
                    1000 + uptimeStep * i, null);
            boolean complete = clocks.accept(i * 201L, 15_000, p);
            check(complete == (i == 3), "submit on fourth point only");
            check(!clocks.accept(i * 201L + 200, 15_000, p), "not due, ignore repeat");
        }
        check(clocks.nextAt() == 15_000, "period anchored to round start");
        return clocks;
    }

    private void clockWindows() {
        long high = 20_000_001L;
        ClockWindows normal = series(200, 200, 0, 0, 0, 0);
        check(normal.divergence().state == Engine.State.CLEAR && normal.cross().state == Engine.State.CLEAR, "clock control");
        check(series(230, 230, 0, 0, 0, 0).divergence().state == Engine.State.CLEAR, "strict ratio boundary");
        check(series(231, 231, 0, 0, 0, 0).divergence().state == Engine.State.OBSERVED, "monotonic faster than boot");
        check(series(200, 160, 0, 0, 0, 0).divergence().state == Engine.State.CLEAR, "uptime boundary");
        check(series(200, 159, 0, 0, 0, 0).divergence().state == Engine.State.OBSERVED, "uptime differs");
        check(series(200, 200, high, high, high, 0).cross().state == Engine.State.OBSERVED, "two same-direction offsets");
        check(series(200, 200, high - 1, high - 1, high - 1, 0).cross().state == Engine.State.CLEAR, "offset at tolerance");
        // 同一偏移切换在 200 ms 跨越推进下界 2 ns，201 ms 则未跨界。
        check(series(200, 200, high, high, -high, -high).cross().state == Engine.State.OBSERVED, "progress below lower bound");
        check(series(201, 200, high, high, -high, -high).cross().state == Engine.State.CLEAR, "sign change within tolerance");
        ClockWindows slow = series(601, 601, 0, 0, 0, 0);
        check(!slow.divergence().valid() && !slow.cross().valid(), "interrupted windows not clear");
        ClockWindows missing = new ClockWindows();
        for (int i = 0; i < 4; i++) {
            ClockWindows.Pair absent = new ClockWindows.Pair(-1, 201_000_000L * i, -1);
            missing.accept(i * 201L, 15_000, new ClockWindows.Point(absent, absent, i * 201L, null));
        }
        check(missing.divergence().state == Engine.State.CLEAR && !missing.cross().valid(), "no native pair");
        check(!new ClockWindows.Pair(5, 6, 4).usable(), "reversed bracket");
        check(!new ClockWindows.Pair(1, 2, high + 1).usable(), "preempted bracket");
    }

    private void wallRatios() {
        for (int pct : new int[]{80, 100, 120, 121, 140}) {
            ClockWindows clocks = new ClockWindows();
            for (int i = 0; i < 4; i++) {
                long[] wall = {(i + 1) * 1_000_000_000L, (i + 1) * 1_000_000_000L,
                        (i + 1) * pct * 10_000L, i + 1};
                clocks.accept(i * 201L, 15_000, new ClockWindows.Point(pair(i * 201L, 0),
                        pair(i * 201L, 0), i * 201L, wall));
            }
            check(clocks.divergence().state == (pct > 120 ? Engine.State.OBSERVED : Engine.State.CLEAR),
                    "wall ratio " + pct);
        }
        ClockWindows drift = new ClockWindows();
        for (int i = 0; i < 4; i++) {
            long boot = i * 201_000_000L;
            ClockWindows.Pair shifted = new ClockWindows.Pair(boot + i * 100_000_000L, boot, -1);
            drift.accept(i * 201L, 15_000, new ClockWindows.Point(pair(i * 201L, 0), shifted, i * 201L, null));
        }
        check(drift.cross().state == Engine.State.OBSERVED, "positive advance mismatch despite incomplete pair");
    }

    private void subjects() {
        Engine e = new Engine(book);
        String first = Engine.identity(101, 10001, 0);
        String second = Engine.identity(102, 10001, 0);
        String reused = Engine.identity(101, 10001, 1);
        for (int i = 0; i < 4; i++) e.accept(first, i * 100L, Collections.singletonMap(32, HIT), 0);
        for (String id : Arrays.asList(second, reused)) {
            e.accept(id, 400, Collections.singletonMap(31, HIT), 0);
            e.accept(id, 500, Collections.singletonMap(31, HIT), 0);
        }
        check(e.snapshot(500).findings.isEmpty(), "foreign subjects cannot corroborate");
        e.accept(first, 400, Collections.singletonMap(31, HIT), 0);
        e.accept(first, 500, Collections.singletonMap(31, HIT), 0);
        Engine.Snapshot saved = e.snapshot(500);
        check(saved.triggers == 1 && saved.valid == 2, "same subject, coverage by rule");
        e.accept(first, 600, Collections.singletonMap(31, CLEAR), 0);
        Engine.Sample fact = saved.findings.get(0).corroboration.get(0);
        check(fact.time == 500 && fact.count == 2 && fact.value == HIT, "corroborating fact frozen");
        e.reset();
        for (String id : Arrays.asList(first, second, reused)) {
            e.accept(id, 50, Collections.singletonMap(3, HIT), 0);
            e.accept(id, 60, Collections.singletonMap(3, HIT), 0);
        }
        check(e.snapshot(60).findings.size() == 3 && e.snapshot(60).triggers == 3, "isolated logs and dedup");
        e.reset();
        check(e.snapshot(61).samples.isEmpty(), "all subjects cleared");
    }

    private void distinctRelationships() {
        Engine e = new Engine(book);
        feed(e, 250, 3, ProcessView.tracer("17"));
        feed(e, 500, 3, ProcessView.tracer("18"));
        Engine.Snapshot split = e.snapshot(500);
        check(split.triggers == 0 && split.samples.get(3).count == 1, "different tracer starts new streak");
        feed(e, 750, 3, ProcessView.tracer("018"));
        check(e.snapshot(750).triggers == 1, "same numeric tracer");
        e.reset();
        String[] ids = {"17", "17", "18", "18"};
        for (int i = 0; i < ids.length; i++) {
            Map<Integer, Engine.Reading> frame = new LinkedHashMap<>();
            for (int n : new int[]{3, 11, 19, 21}) frame.put(n, ProcessView.tracer(ids[i]));
            e.accept((i + 1) * 250L, frame, 0);
        }
        Engine.Snapshot snap = e.snapshot(1000);
        check(snap.triggers == 2 && snap.findings.size() == 2, "two tracers, not eight aliases");
        check(snap.findings.get(0).last == 500 && snap.findings.get(1).first == 1000, "per-tracer bounds");
        check(snap.findings.get(0).sample.value.detail.equals("TracerPid=17"), "prior tracer facts retained");
        feed(e, 1250, 3, ProcessView.tracer("17"));
        feed(e, 1500, 3, ProcessView.tracer("17"));
        check(e.snapshot(1500).findings.get(0).times == 2 && snap.triggers == 2, "same evidence resumed");
    }

    private String report(Engine.Snapshot snapshot) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        SessionReport.write(bytes, book, snapshot, "自检快照");
        return bytes.toString("UTF-8");
    }

    private void reports() throws IOException {
        Engine e = new Engine(book);
        String empty = report(e.snapshot(0));
        check(empty.startsWith("自检快照\nformat=") && empty.contains("state=STOPPED\n"), "report utf8");
        check(empty.contains("fresh=false\nvalid=0/" + book.checks), "no fresh data");
        check(empty.contains("findings=UNKNOWN\ntriggers=UNKNOWN"), "no false clear in report");
        check(empty.split("\tNOT_SAMPLED\t", -1).length == 1 + book.checks + book.inventories, "only active items");
        feed(e, 0, 3, CLEAR);
        Engine.Reading sensitive = Engine.Reading.of(true, "private-data\n\t", "private-key");
        for (int i = 0; i < 4; i++) feed(e, i * 2000L, 32, sensitive);
        feed(e, 6001, 31, sensitive);
        feed(e, 6002, 31, sensitive);
        feed(e, 6003, 104, Engine.Reading.waiting("TOUCH"));
        feed(e, 6004, 112, Engine.Reading.missing("ACCESS"));
        feed(e, 6005, 31, CLEAR);
        Engine.Snapshot frozen = e.snapshot(6006);
        e.reset();
        String text = report(frozen);
        check(text.contains("elapsedMs=6006\nfresh=true\nvalid=2/" + book.checks), "frozen report");
        check(text.contains("findings=1\ntriggers=1") && text.contains("\t31:6002:2\t"), "confirmation peers");
        check(text.contains("\tCLEAR\t6005\t") && text.contains("\tOBSERVED\t6000\t4\t"), "last readings");
        check(text.contains("\tEXPIRED\t0\t") && text.contains("\tWAITING\t6003\t")
                && text.contains("\tUNAVAILABLE\t6004\t"), "non-negative states");
        check(!text.contains("private-") && !text.contains("self/"), "omit raw observations and keys");
        try {
            SessionReport.write(new OutputStream() {
                @Override public void write(int value) throws IOException { throw new IOException("full"); }
            }, book, frozen, "");
            throw new AssertionError("write failure suppressed");
        } catch (IOException error) { check("full".equals(error.getMessage()), "report write failure"); }
    }

    private static BufferedReader lines(String data) {
        return new BufferedReader(new StringReader(data));
    }

    private void selfCgroup() throws IOException {
        String own = "0::/uid_10001/pid_42\n";
        SelfCgroup group = SelfCgroup.parse(lines("2:cpu:/top-app\n" + own), 42);
        check(group != null && group.memberFile().equals("/sys/fs/cgroup/uid_10001/pid_42/cgroup.procs"), "own group");
        check(group.verify(lines("42\n"), 10001).state == Engine.State.CLEAR, "matching effective uid");
        check(!group.verify(lines("142\n420\n"), 10002).valid(), "substring is not membership");
        check(!group.verify(lines("42\n"), -1).valid(), "missing effective uid");
        for (String data : Arrays.asList("", "0::/", own + own, "0::/uid_10001", "0::/uid_10001/pid_43",
                "0::/../uid_10001/pid_42", "0::/uid_10001/pid_42/child", "2:cpu:/uid_10001/pid_42")) {
            check(SelfCgroup.parse(lines(data), 42) == null, "unverified cgroup: " + data);
        }
        Engine.Reading mismatch = group.verify(lines("42\n"), 10002);
        SelfCgroup apps = SelfCgroup.parse(lines("0::/apps/uid_10003/pid_42"), 42);
        Engine.Reading other = apps.verify(lines("42\n"), 10002);
        check(mismatch.state == Engine.State.OBSERVED && other.state == Engine.State.OBSERVED, "member mismatch");
        Engine e = new Engine(book);
        feed(e, 0, 14, mismatch);
        feed(e, 50, 14, other);
        check(e.snapshot(50).triggers == 0, "different uid conflict");
        e.accept(2551, Collections.singletonMap(14, other), 30000);
        check(e.snapshot(2551).triggers == 0, "cgroup gap independent of matrix slack");
        e.accept(5051, Collections.singletonMap(14, other), 30000);
        check(e.snapshot(5051).triggers == 1, "cgroup gap inclusive");
        feed(e, 5052, 14, group.verify(lines(""), 10002));
        feed(e, 5053, 14, other);
        check(e.snapshot(5053).triggers == 1, "lost membership resets");
    }

    private static final String HEADER = "HEADER|1|15000|42|43|15|127|0;";
    private static final String DOMAIN = "DOMAIN|51|100|10001|10001|1|753a723a73753a7330|1|2|4925|5000|0;";
    private static final String PIDFD = "PIDFD|51|-3|0|5|1000|5000|15;";
    private static final String CROSS = "CROSS|51|127|4775|13|3|22|13|4850|13|3|0|13|4925|13|3|22|13|5000|13|3|0|13;";

    private void processReports() {
        String all = HEADER + DOMAIN + PIDFD + CROSS + "END|1|1|1;";
        ProcessStatusReport report = ProcessStatusReport.parse(all, 17500);
        check(report.state == ProcessStatusReport.State.VALID, "status age limit");
        for (int n = 112; n <= 114; n++) check(report.matched(n), "status branch " + n);
        for (long received : new long[]{14999, 17501}) {
            report = ProcessStatusReport.parse(all, received);
            check(report.state == ProcessStatusReport.State.STALE && !report.matched(113), "stale result");
        }
        for (String invalid : Arrays.asList(null, "", all + ";", all.substring(0, all.length() - 1),
                all.replace("HEADER|1", "HEADER|2"), all.replace("END|1", "END|0"), all.replace("753a", "7x3a"),
                all.replace("51|100|", "51|0|"), all.replace("PIDFD|51", "PIDFD|0"), all.replace("|5000|15;", "|999|15;"),
                all.replace("|4775|", "|-1|"), HEADER + DOMAIN + DOMAIN + "END|2|0|0;", all.replace("CROSS", "X"))) {
            report = ProcessStatusReport.parse(invalid, 15000);
            check(report.state == ProcessStatusReport.State.INVALID && !report.matched(112), "reject entire report");
        }
        for (String change : Arrays.asList(all.replace("|51|", "|42|"), all.replace("|51|", "|43|"))) {
            report = ProcessStatusReport.parse(change, 15000);
            check(!report.matched(112) && !report.matched(113) && !report.matched(114), "exclude report owner and tid");
        }
        check(!ProcessStatusReport.parse(all.replace("4925|5000", "4926|5000"), 15000).matched(112), "domain span");
        check(ProcessStatusReport.parse(all.replace("51|100|", "51|0|").replace("|5000|0;", "|5000|1;"), 15000)
                .matched(112), "pinned domain");
        check(!ProcessStatusReport.parse(all.replace("7375", "7378"), 15000).matched(112), "unlisted domain");
        check(ProcessStatusReport.parse(all.replace("-3|0|5", "-3|-1|5"), 15000).matched(113), "alternate return");
        for (String row : Arrays.asList(PIDFD.replace("|5|", "|4|"), PIDFD.replace("|1000|", "|1001|"),
                PIDFD.replace("|15;", "|14;"), PIDFD.replace("-3|0", "-3|1"), PIDFD.replace("-3|0", "-2|0"))) {
            check(!ProcessStatusReport.parse(HEADER + row + "END|0|1|0;", 15000).matched(113), "pidfd control");
        }
    }

    private void crossReports() {
        String all = HEADER + CROSS + "END|0|0|1;";
        for (String control : Arrays.asList(all.replace("4775", "4776"), all.replace("CROSS|51|127", "CROSS|51|1"),
                all.replace("|127|0;", "|126|0;"), all.replace("4850|13", "4850|12"), all.replace("|3|22|", "|3|23|"),
                all.replace("|3|0|", "|2|0|"), all.replace("|5000|13|3|0|13", "|-1|-1|-1|-1|-1"),
                all.replace("15000", "15001"), all.replace("|5000|", "|14926|"))) {
            ProcessStatusReport report = ProcessStatusReport.parse(control, 15001);
            check(report.state == ProcessStatusReport.State.VALID && !report.matched(114), "cross timing or fields");
        }
        check(ProcessStatusReport.parse(all.replace("|5000|", "|14925|"), 15000).matched(114), "max recheck gap");
    }

    private static ProcessViewWindow.View view(int seq, long time, int status, boolean gpu) {
        return new ProcessViewWindow.View("pidfd:51:1", seq, time, 123, 51, 10001, 10001, 51,
                true, status == 0, gpu, status, status, status);
    }

    private void processViews() {
        ProcessViewWindow w = new ProcessViewWindow();
        ProcessViewWindow.Result wait = ProcessViewWindow.Result.COLLECTING, skip = ProcessViewWindow.Result.SKIPPED;
        check(w.accept(1, view(1, 1, 2, true)) == wait, "no proc baseline");
        check(w.accept(2, view(2, 2, 0, false)) == wait, "establish baseline");
        check(w.accept(3, view(3, 3, 2, true)) == wait, "first missing");
        check(w.accept(4, view(3, 4, 2, true)) == skip, "duplicate metadata");
        check(w.accept(4, view(4, 2, 2, true)) == skip, "late metadata");
        check(w.accept(4, view(4, 4, 3, true)) == ProcessViewWindow.Result.GPU_CONFLICT, "gpu second");
        check(w.accept(5, view(5, 5, 2, true)) == ProcessViewWindow.Result.PROC_MISSING, "proc third");
        check(w.accept(6, view(6, 6, 2, true)) == wait, "no duplicate signals");
        check(w.accept(7, view(7, 7, 13, true)) == wait, "denied is not missing");
        for (int i = 8; i <= 10; i++) check(w.accept(i, view(i, i, 2, true)) == wait, "baseline lost");
        w.accept(11, view(11, 11, 0, false));
        w.accept(2511, view(12, 2511, 3, false));
        w.accept(2512, view(13, 2512, 2, true));
        check(w.accept(2513, view(14, 2513, 2, true)) == ProcessViewWindow.Result.BOTH, "both exact thresholds");
        check(w.accept(5014, view(15, 2513, 2, true)) == skip, "metadata expired");
        check(w.accept(5014, view(15, 5014, 2, true)) == wait, "baseline expired");
        check(w.accept(5015, view(16, 5015, 2, true)) == wait, "expired baseline cannot recover without visibility");
        w.accept(5016, view(17, 5016, 0, false));
        w.accept(5017, view(18, 5017, 2, true));
        check(w.accept(5018, new ProcessViewWindow.View("pidfd:51:1", 19, 5018, 124, 51, 10001, 10001, 51,
                true, false, true, 2, 2, 2)) == wait, "different start ticks");
        check(w.accept(5019, view(20, 5019, 2, true)) == wait, "prior baseline cleared");
    }
}
