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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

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
        suite.continuity();
        suite.groupsAndVerdicts();
        suite.serviceErrors();
        suite.noData();
        suite.files();
        suite.deletionMarkers();
        suite.mappingEvidence();
        suite.signalMasks();
        suite.runtimeChecks();
        suite.classEvidence();
        suite.inputs();
        suite.graphics();
        suite.renderTolerance();
        suite.renderIdle(0);
        suite.renderIdle(1);
        suite.renderSfGroups();
        suite.renderBoundaries();
        suite.renderDelivery();
        suite.renderEnvelope();
        suite.renderPortCases();
        suite.renderPropertyFailure();
        suite.renderReplay();
        suite.renderSummary();
        suite.renderGaps();
        suite.renderSession();
        suite.sfCpu();
        suite.timing();
        suite.distinctRelationships();
        suite.subjects();
        suite.methodIdentity();
        suite.clockWindows();
        suite.wallRatios();
        suite.reports();
        suite.assertions += DetectionPrintTest.run(suite.book);
        suite.assertions += DetectionAttributionTest.run(suite.book);
        suite.assertions += UpdateReleaseTest.run();
        suite.selfCgroup();
        suite.processReports();
        suite.pidChecks();
        suite.crossReports();
        suite.assertions += CrossScanTest.run(suite.book);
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
        check(book.rules.get(25).collectorPeriod == 100 && book.rules.get(106).collectorPeriod == 100, "declared cadence");
        check(book.rules.get(106).enabled() && book.rules.get(111).enabled()
                && book.periods.get("native_gpu") == 100, "both rendering points are live");
        RuleBook.Rule pid = book.rules.get(113);
        check(book.rules.get(112).enabled() && pid.enabled() && pid.multiTarget() && pid.rounds == 5
                && pid.grade == RuleBook.ALERT && !pid.paired && book.rules.get(114).enabled()
                && book.rules.get(114).multiTarget() && book.periods.get("process_status") == 200,
                "own domain, PID and cross-call checks live");
        check(book.checks == 71 && book.inventories == 2 && book.periods.size() == 33, "active catalog");
        check(book.windows == 3 && book.rules.size() - book.checks - book.inventories - book.windows == 39,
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
            if (r.multiTarget()) {
                try {
                    feed(e, 1, r.number, HIT);
                    throw new AssertionError("scalar input accepted for window " + r.number);
                } catch (IllegalArgumentException expected) { check(true, "no generic threshold " + r.number); }
                continue;
            }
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

    private static final class TestCollector implements Session.Collector {
        final AtomicLong clock = new AtomicLong();
        final InputWindow input = new InputWindow();
        final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        final CountDownLatch committed = new CountDownLatch(1);
        int calls;

        @Override public InputWindow input() { return input; }

        @Override public Map<Integer, Engine.Reading> collect(long now) throws InterruptedException {
            if (++calls == 2) {
                entered.countDown();
                release.await();
            }
            clock.addAndGet(1000);
            return Collections.singletonMap(3, HIT);
        }

        @Override public long nextDelay(long now) {
            if (calls < 3) return 1;
            committed.countDown();
            return 60_000;
        }
    }

    private void continuity() throws InterruptedException {
        TestCollector collector = new TestCollector();
        Session session = new Session(book, "self", collector.clock::get);
        long first = session.prepareStart();
        check(session.prepareStart() == 0 && session.starting(first), "one service request");
        session.start(first, collector, () -> { throw new AssertionError("unexpected sampling failure"); });
        check(collector.entered.await(3, TimeUnit.SECONDS), "first sample committed");
        MonitorState front = MonitorState.capture(session);
        check(front.snapshot.lastValid == 0 && front.mode == Session.Mode.ACTIVE, "front sample");
        collector.release.countDown();
        check(collector.committed.await(3, TimeUnit.SECONDS), "samples with no page attached");
        MonitorState back = MonitorState.capture(session);
        check(back.now == 3000 && back.snapshot.lastValid == 2000 && back.snapshot.triggers == 2,
                "return to same round with new evidence, not just elapsed time");
        check(front.snapshot.triggers == 0 && session.prepareStart() == 0, "no duplicate collector");
        session.stop(first);
        Engine.Snapshot frozen = session.snapshot();
        collector.clock.addAndGet(9000);
        check(session.age() == 3000 && session.input() == null && session.mode() == Session.Mode.STOPPED, "stop freezes");
        check(MonitorState.capture(session).verdict == MonitorState.Verdict.ALERT, "verdict after stop");
        long denied = session.prepareStart();
        session.stop(denied);
        check(session.mode() == Session.Mode.STOPPED && session.snapshot() == frozen, "startup rejection keeps report");
        long next = session.prepareStart();
        session.start(next, new TestCollector(), () -> { throw new AssertionError("cancel is not failure"); });
        session.stop(first);
        check(session.mode() == Session.Mode.ACTIVE && session.snapshot().triggers == 0, "old stop cannot cancel restart");
        session.stop(next);
        session.clear();
        check(session.mode() == Session.Mode.IDLE && session.snapshot().samples.isEmpty(), "manual reset");
    }

    private void serviceErrors() throws InterruptedException {
        Session session = new Session(book, "self", () -> 0L);
        CountDownLatch failed = new CountDownLatch(1);
        Session.Collector broken = new Session.Collector() {
            @Override public InputWindow input() { return null; }
            @Override public long nextDelay(long now) { return 1; }
            @Override public Map<Integer, Engine.Reading> collect(long now) { throw new IllegalStateException(); }
        };
        long round = session.prepareStart();
        session.start(round, broken, failed::countDown);
        check(failed.await(3, TimeUnit.SECONDS), "service receives failure without activity");
        session.stop(round);
        check(MonitorState.capture(session).verdict == MonitorState.Verdict.FAILED, "failure survives service teardown");
    }

    private void groupsAndVerdicts() throws IOException {
        Engine e = new Engine(book);
        Session.Mode mode = Session.Mode.ACTIVE;
        check(new MonitorState(mode, e.snapshot(0), 0).verdict == MonitorState.Verdict.COLLECTING, "warmup");
        feed(e, 5000, 3, Engine.Reading.missing("ACCESS"));
        check(new MonitorState(mode, e.snapshot(5000), 5000).verdict == MonitorState.Verdict.INSUFFICIENT, "no data");
        feed(e, 5100, 3, CLEAR);
        check(new MonitorState(mode, e.snapshot(5100), 5100).verdict == MonitorState.Verdict.CLEAR, "valid sample");
        check(new MonitorState(mode, e.snapshot(5100), 8200).verdict == MonitorState.Verdict.STALE, "sampling gap");
        Engine.Origin origin = new Engine.Origin(42, 10001, "private-context", "private-caps");
        Engine.Reading a = Engine.Reading.of(true, "a", "a").withOrigin(origin);
        Engine.Reading b = Engine.Reading.of(true, "b", "b").withOrigin(origin);
        feed(e, 9000, 104, a);
        check(new MonitorState(mode, e.snapshot(9000), 9000).verdict == MonitorState.Verdict.PENDING, "unconfirmed");
        feed(e, 10001, 104, a);
        feed(e, 11010, 104, a);
        feed(e, 12000, 104, b);
        feed(e, 13000, 104, b);
        MonitorState state = new MonitorState(mode, e.snapshot(13000), 13000);
        MonitorState.Group group = state.groups.get(book.rules.get(104).id);
        check(state.verdict == MonitorState.Verdict.WATCH && state.groups.size() == 1, "watch group");
        check(group.records.size() == 2 && group.triggers == 3 && group.collectorPids.size() == 1, "distinct records");
        check(group.records.get(0).sample.confirmationMs() == 2010 && group.records.get(1).sample.confirmationMs() == 1000,
                "actual streak durations split by object");
        feed(e, 13100, 112, HIT);
        MonitorState alert = new MonitorState(mode, e.snapshot(13100), 13100);
        check(alert.verdict == MonitorState.Verdict.ALERT && alert.groups.size() == 2, "alert precedes watch");
        check(alert.snapshot.triggers == 4 && alert.snapshot.findings.size() == 3, "totals");
        check(!report(alert.snapshot).contains("private-"), "origin is local, not exported");
        check(MonitorState.clock(59_999).equals("00:59") && MonitorState.clock(3_600_000).equals("01:00:00"), "hours");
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

    private static final int GPU_HEADER = 7;

    private static long[] gpuEnvelope(long start, long duration, long sequence) {
        long[] frame = new long[GPU_HEADER + 99 * 5];
        frame[0] = start;
        frame[1] = start + duration;
        frame[2] = 2_000_000L;
        frame[3] = sequence;
        frame[4] = start / 1_000_000L;
        frame[5] = frame[1] / 1_000_000L;
        frame[6] = 99;
        return frame;
    }

    private static long[] gpuFrame(long[] counters, long duration, long completed, long changes) {
        long[] frame = gpuEnvelope(counters[0], duration, ++counters[3]);
        int p = GPU_HEADER;
        frame[p] = counters[1];
        frame[p + 1] = counters[2];
        frame[p + 2] = frame[p] + Math.max(completed, changes);
        frame[p + 3] = frame[p + 1] + completed;
        frame[p + 4] = changes;
        counters[0] = frame[1];
        counters[1] = frame[p + 2];
        counters[2] = frame[p + 3];
        return frame;
    }

    private void renderTolerance() {
        // duration, completed, difference, accepted: fixed 2/s inclusive, independent of window length.
        long[][] cases = {
                {300_000_000L, 30, 0, 1}, {300_000_000L, 30, 1, 0}, {300_000_000L, 30, 2, 0},
                {500_000_000L, 50, 1, 1}, {500_000_000L, 50, 2, 0},
                {1_000_000_000L, 100, 1, 1}, {1_000_000_000L, 100, 2, 1},
                {1_000_000_000L, 100, 3, 0},
                {333_333_333L, 33, 1, 0}, {333_333_333L, 33, 2, 0},
                {999_999_999L, 100, 1, 1}, {999_999_999L, 100, 2, 0}
        };
        for (long[] point : cases) {
            GpuWindows windows = new GpuWindows();
            long[] counters = {1_000_000_000L, 10, 10, 0};
            for (int index = 0; index < 6; index++) {
                GpuWindows.Frame frame = windows.decode(gpuFrame(counters, point[0], point[1], point[1] - point[2]));
                int expected = point[3] == 1 && index == 5 ? 1 : 0;
                check(frame.hits.size() == expected,
                        "SF fixed tolerance ns=" + point[0] + " difference=" + point[2] + " frame=" + index);
                if (expected != 0) check(frame.hits.get(0).number == GpuWindows.SF
                        && frame.hits.get(0).slot == 1, "tolerance confirms SF, not GPU");
            }
        }
    }

    private void renderIdle(long idleChanges) {
        Engine engine = new Engine(book);
        GpuWindows windows = new GpuWindows();
        long[] counters = {1_000_000_000L, 10, 10, 0};
        for (int index = 0; index < 12; index++) {
            engine.acceptGraphics("self", (index + 1) * 300L,
                    windows.decode(gpuFrame(counters, 300_000_000L, 30, 0)));
        }
        check(engine.snapshot(3600).triggers == 1 && engine.snapshot(3600).findings.size() == 1,
                "GPU history ready before zero completion, SOP changes=" + idleChanges);
        for (int index = 0; index < 4; index++) {
            GpuWindows.Frame idle = windows.decode(gpuFrame(counters, 300_000_000L, 0, idleChanges));
            check(idle.hits.size() == 1 && idle.hits.get(0).number == GpuWindows.GPU,
                    "valid zero completion uses rolling median, SOP changes=" + idleChanges);
            long now = 3900L + index * 300L;
            engine.acceptGraphics("self", now, idle);
            Engine.Snapshot snapshot = engine.snapshot(now);
            check(snapshot.triggers == index + 2 && snapshot.findings.size() == 1
                    && snapshot.findings.get(0).times == index + 2, "zero completion counts until median falls");
        }
        GpuWindows.Frame active = windows.decode(gpuFrame(counters, 300_000_000L, 30, 0));
        check(active.hits.size() == 1 && active.hits.get(0).number == GpuWindows.GPU,
                "positive completion can still confirm a valid historical median");
        engine.acceptGraphics("self", 5100, active);
        check(engine.snapshot(5100).triggers == 6 && engine.snapshot(5100).findings.size() == 1
                && engine.snapshot(5100).findings.get(0).times == 6, "resumed GPU updates existing history");
        for (int index = 0; index < 6; index++) {
            GpuWindows.Frame idle = windows.decode(gpuFrame(counters, 300_000_000L, 0, idleChanges));
            check(idle.hits.isEmpty(), "idle samples age the rolling median without triggering");
            engine.acceptGraphics("self", 5400L + index * 300L, idle);
        }
        GpuWindows.Frame cooled = windows.decode(gpuFrame(counters, 300_000_000L, 30, 0));
        check(cooled.hits.isEmpty(), "one positive window cannot revive the median after six idle samples");
        engine.acceptGraphics("self", 7200, cooled);
        check(engine.snapshot(7200).triggers == 6 && engine.snapshot(7200).findings.size() == 1
                && engine.snapshot(7200).findings.get(0).times == 6, "aged median preserves earlier history without new triggers");
    }

    private void renderDelivery() {
        GpuWindows windows = new GpuWindows();
        Engine engine = new Engine(book);
        for (int i = 0; i < 9; i++) {
            long[] f = gpuFrame(i);
            slot(f, 26, 100 + i * 30L, 30);
            GpuWindows.Frame next = windows.decode(f);
            long now = (i + 1) * 300L;
            engine.acceptGraphics("self", now, next);
            check(next.hits.size() == (i == 5 || i == 8 ? 1 : 0), "duplicates preserve SF progress");
            engine.acceptGraphics("self", now + 1, windows.decode(f));
            check(engine.snapshot(now + 1).samples.get(106).time == now, "duplicate must not refresh status");
            if (i == 4) engine.acceptGraphics("self", now + 2, windows.decode(gpuFrame(1)));
        }
        check(engine.snapshot(2701).triggers == 2, "duplicate and old sequence cannot trigger");
        long[] delayed = gpuFrame(7);
        delayed[3] = 25;
        check(windows.decode(delayed) == GpuWindows.SKIPPED, "old timestamp cannot advance the watermark");
        for (int i = 9; i < 12; i++) {
            long[] next = gpuFrame(i);
            slot(next, 26, 100 + i * 30L, 30);
            check(windows.decode(next).hits.size() == (i == 11 ? 1 : 0), "delayed frame preserves valid history");
        }
        windows.reset();
        for (int i = 0; i < 11; i++) {
            long[] f = gpuFrame(i);
            if (i >= 5) f[3]++;
            slot(f, 26, 100 + i * 30L, 30);
            check(windows.decode(f).hits.size() == (i == 10 ? 1 : 0), "jump breaks history, keeps new window");
        }
    }

    private void renderEnvelope() {
        for (int field : new int[]{3, 4, 5, 6}) {
            long[] f = gpuFrame(0);
            slot(f, 26, 100, 30);
            if (field == 3) f[field] = 0;
            if (field == 4) f[field]++;
            if (field == 5) f[field]--;
            if (field == 6) f[field] = 25;
            GpuWindows.Frame frame = new GpuWindows().decode(f);
            String reason = field == 4 || field == 5 ? "GPU_SELF" : "GPU_FORMAT";
            check(frame.hits.isEmpty() && reason.equals(frame.sf.detail) && reason.equals(frame.gpu.detail),
                    "invalid native metadata " + field);
        }
        GpuWindows windows = new GpuWindows();
        for (int i = 0; i < 6; i++) {
            long[] f = gpuFrame(i);
            f[2] = 0;
            f[6] = 26;
            slot(f, 26, 100 + i * 30L, 30);
            check(windows.decode(f).hits.size() == (i == 5 ? 1 : 0), "zero poll gap and last valid slot");
        }
        long[] old = new long[3 + 99 * 5];
        check(windows.decode(old).sf.detail.equals("GPU_FORMAT"), "reject old JNI layout");
    }

    private void renderBoundaries() {
        for (long pause : new long[]{100_000_000L, 100_000_001L}) {
            GpuWindows windows = new GpuWindows();
            long[] counters = {1_000_000_000L, 10, 10, 0};
            for (int i = 0; i < 6; i++) {
                if (i == 3) counters[0] += pause;
                long[] frame = gpuFrame(counters, 300_000_000L, 30, 30);
                frame[2] = 50_000_000L;
                check(windows.decode(frame).hits.size() == (i == 5 && pause == 100_000_000L ? 1 : 0),
                        "SF pause and poll boundaries");
            }
        }
        GpuWindows windows = new GpuWindows();
        for (int i = 0; i < 5; i++) {
            long[] frame = gpuFrame(i);
            frame[GPU_HEADER + 4] = -3;
            windows.decode(frame);
        }
        // Five explicit zeros and five 160/s windows have median 80. Missing rows have no history.
        for (int i = 5; i < 12; i++) {
            long[] frame = gpuFrame(i);
            for (int id = 1; id <= 2; id++) {
                int p = GPU_HEADER + (id - 1) * 5;
                frame[p] = frame[p + 1] = 1 + 48L * i;
                frame[p + 2] = frame[p + 3] = frame[p] + 48;
            }
            GpuWindows.Frame result = windows.decode(frame);
            check(result.hits.size() == (i == 11 ? 1 : 0), "zero slot versus missing slot");
            if (i == 11) check(result.hits.get(0).slot == 1, "only observed zero slots seed the median");
        }
        long[] stale = gpuFrame(12);
        check(windows.decode(stale, stale[1] + 1_500_000_001L).sf.detail.equals("GPU_GAP"), "stale frame");
    }

    private void renderPropertyFailure() {
        long[][] values = {{-6, -1, 1}, {-6, -1, 13}, {-6, -1, 22}, {-6, 1, 0},
                {-6, 1, 13}, {-6, 0, 0}, {-6, -1}, {-7, -1, 13}};
        String[] reasons = {"GPU_PROPERTY_EPERM", "GPU_PROPERTY_EACCES", "GPU_PROPERTY:rc=-1,errno=22",
                "GPU_PROPERTY:rc=1,errno=0", "GPU_FORMAT", "GPU_FORMAT", "GPU_FORMAT", "GPU_FORMAT"};
        for (int n = 0; n < values.length; n++) {
            GpuWindows w = new GpuWindows();
            long[] counters = {1_000_000_000L, 40, 40, 0};
            for (int i = 0; i < 5; i++) w.decode(gpuFrame(counters, 300_000_000L, 30, 30));
            GpuWindows.Frame missing = w.decode(values[n]);
            check(missing.sf.state == Engine.State.UNAVAILABLE && missing.gpu.state == Engine.State.UNAVAILABLE
                    && reasons[n].equals(missing.sf.detail) && reasons[n].equals(missing.gpu.detail),
                    "property status distinct " + n);
            check(missing.hits.isEmpty() && missing.delayMs == 3000, "no property result is a hit " + n);
            check(w.decode(gpuFrame(counters, 300_000_000L, 30, 30)).hits.isEmpty(),
                    "cannot bridge a failed property read " + n);
        }
    }

    private void renderPortCases() {
        GpuWindows windows = new GpuWindows();
        long[] errors = {-2, -6, -7, -3, -4};
        String[] reasons = {"GPU_OPEN", "GPU_PROPERTY", "GPU_MAP", "GPU_FORMAT", "GPU_SELF"};
        for (int i = 0; i < errors.length; i++) {
            GpuWindows.Frame frame = windows.decode(new long[]{errors[i]});
            check(frame.hits.isEmpty() && frame.sf.state == Engine.State.UNAVAILABLE
                    && frame.gpu.state == Engine.State.UNAVAILABLE && reasons[i].equals(frame.sf.detail)
                    && reasons[i].equals(frame.gpu.detail), "unavailable at " + reasons[i]);
        }
        for (int rate : new int[]{79, 80, 160, 161}) {
            windows.reset();
            for (int i = 0; i < 14; i++) {
                // Matching SF rates on windows 11 and 13 must not erase earlier GPU hits.
                int sop = i == 10 || i == 12 ? rate : 0;
                int result = windows.accept(29, rate, sop, true);
                boolean hit = rate >= 80 && rate <= 160 && i == 13;
                check(result == (hit ? GpuWindows.GPU : 0), "inclusive median, non-adjacent hits " + rate);
            }
        }
        for (int rate : new int[]{19, 20, 170, 171}) {
            windows.reset();
            for (int i = 0; i < 6; i++) {
                boolean hit = rate >= 20 && rate <= 170 && i == 5;
                check(windows.accept(29, rate, rate, true) == (hit ? GpuWindows.SF : 0), "SF bounds " + rate);
            }
        }
    }

    private void renderSfGroups() {
        GpuWindows windows = new GpuWindows();
        long[] counters = {1_000_000_000L, 10, 10, 0};
        for (int index = 0; index < 7; index++) {
            GpuWindows.Frame frame = windows.decode(gpuFrame(counters, 300_000_000L, 30, index == 3 ? 0 : 30));
            check(frame.hits.size() == (index == 6 ? 1 : 0), "completed SF groups survive a valid non-SF window");
        }
        windows.reset();
        for (int index = 0; index < 3; index++) {
            check(windows.decode(gpuFrame(counters, 300_000_000L, 30, 30)).hits.isEmpty(), "first SF group after reset");
        }
        check(windows.decode(new long[]{-5}).sf.state == Engine.State.UNAVAILABLE, "sampling gap remains unavailable");
        for (int index = 0; index < 6; index++) {
            GpuWindows.Frame frame = windows.decode(gpuFrame(counters, 300_000_000L, 30, 30));
            check(frame.hits.size() == (index == 5 ? 1 : 0), "sampling gap discards previously completed SF groups");
        }
    }

    // 300 ms 内完成 30 次，SOP 可逐次变化，也可合并变化。未填槽保持全零。
    private static long[] gpuFrame(int index) {
        return gpuEnvelope(1_000_000_000L + index * 300_000_000L, 300_000_000L, index + 1L);
    }

    private static void slot(long[] data, int id, long counter, long changes) {
        int p = GPU_HEADER + (id - 1) * 5;
        data[p] = data[p + 1] = counter;
        data[p + 2] = data[p + 3] = counter + 30;
        data[p + 4] = changes;
    }

    private void renderReplay() throws IOException {
        Engine e = new Engine(book);
        GpuWindows windows = new GpuWindows();
        for (int i = 0; i < 184; i++) {
            long[] data = gpuFrame(i);
            long counter = 10 + 30L * i;
            if (i >= 16) slot(data, 1, counter, 30);
            slot(data, 2, counter, 10);
            if (i >= 160) slot(data, 3, counter, 10);
            if (i >= 171) slot(data, 4, counter, 10);
            slot(data, 5, counter, -1);
            long now = (i + 1) * 300L;
            e.acceptGraphics("self", now, windows.decode(data));
            if (i == 10) check(e.snapshot(now).findings.isEmpty(), "median not ready after two hits");
            if (i == 11) check(e.snapshot(now).triggers == 1, "no second confirmation threshold");
        }
        Engine.Snapshot snap = e.snapshot(55200);
        MonitorState state = new MonitorState(Session.Mode.ACTIVE, snap, 55200);
        MonitorState.Group sf = state.groups.get(book.rules.get(106).id);
        MonitorState.Group gpu = state.groups.get(book.rules.get(111).id);
        check(state.verdict == MonitorState.Verdict.ALERT && state.groups.size() == 2, "SF precedes GPU");
        check(sf.records.size() == 1 && sf.triggers == 55 && sf.records.get(0).grade == RuleBook.ALERT, "SF group");
        check(gpu.records.size() == 3 && gpu.triggers == 188 && gpu.records.get(0).grade == RuleBook.WATCH, "GPU group");
        check(gpu.records.get(0).times == 173 && gpu.records.get(1).times == 13 && gpu.records.get(2).times == 2,
                "same-frame slots stay distinct");
        check(snap.valid == 2 && snap.triggers == 243 && snap.seconds[29] == Engine.EVENT, "render coverage by rule");
        feed(e, 55201, 3, CLEAR);
        check(e.snapshot(55201).triggers == 243, "other sources cannot replay confirmed render samples");
        String text = report(snap);
        check(text.contains("findings=4\ntriggers=243") && !text.contains("slot="), "no raw GPU evidence exported");
    }

    private void renderSummary() {
        Engine e = new Engine(book);
        GpuWindows windows = new GpuWindows();
        for (int i = 0; i < 13; i++) {
            long[] data = gpuFrame(i);
            long counter = 10 + 30L * i;
            slot(data, 1, counter, 30);
            slot(data, 2, counter, 30);
            slot(data, 3, counter, 10);
            e.acceptGraphics("self", 300L * (i + 1), windows.decode(data));
        }
        MonitorState live = new MonitorState(Session.Mode.ACTIVE, e.snapshot(3900), 3900);
        check(live.snapshot.samples.get(GpuWindows.SF).value.state == Engine.State.CLEAR
                && live.graphicsTriggers(GpuWindows.SF) == 6, "SF history survives a clear window");
        check(live.snapshot.samples.get(GpuWindows.GPU).value.state == Engine.State.OBSERVED
                && live.graphicsTriggers(GpuWindows.GPU) == 2, "GPU summary stays independent");
        e.acceptGraphics("self", 4200, windows.decode(new long[]{-2}));
        MonitorState stopped = new MonitorState(Session.Mode.STOPPED, e.snapshot(4200), 4200);
        check(stopped.valid == 0 && stopped.graphicsTriggers(GpuWindows.SF) == 6
                && stopped.graphicsTriggers(GpuWindows.GPU) == 2, "lost access does not erase round totals");
        e.reset();
        MonitorState reset = new MonitorState(Session.Mode.IDLE, e.snapshot(0), 0);
        check(reset.graphicsTriggers(GpuWindows.SF) == 0 && reset.graphicsTriggers(GpuWindows.GPU) == 0,
                "reset clears both graphics summaries");
    }

    private void renderGaps() {
        Engine e = new Engine(book);
        GpuWindows windows = new GpuWindows();
        for (int i = 0; i < 12; i++) {
            long[] data = gpuFrame(i);
            slot(data, 1, 10 + 30L * i, i == 0 ? -1 : 30);
            slot(data, 2, (i % 5) * 30L + 10, 30);
            slot(data, 3, 100 + 30L * i, i == 5 ? -2 : 10);
            if (i == 8) data[2] = 50_000_001;
            e.acceptGraphics("self", 300L * (i + 1), windows.decode(data));
        }
        check(e.snapshot(3600).findings.isEmpty(), "exclude own, reset rolled-back, partial and interrupted slots");
        e.acceptGraphics("self", 3900, windows.decode(gpuFrame(12)));
        check(e.snapshot(3900).valid == 0, "empty shadow not a negative result");
        e.acceptGraphics("self", 4000, windows.decode(new long[]{-4}));
        check(e.snapshot(4000).samples.get(106).value.state == Engine.State.UNAVAILABLE, "ownership unknown");
        check(e.snapshot(4000).samples.get(111).value.detail.equals("GPU_SELF"), "ownership reason");
        for (int i = 0; i < 6; i++) {
            long[] data = gpuFrame(i + 14);
            slot(data, 99, 30L * i + 1, 30);
            GpuWindows.Frame frame = windows.decode(data);
            e.acceptGraphics("self", 4500L + 300L * i, frame);
            e.acceptGraphics("self", 4500L + 300L * i, frame);
        }
        Engine.Snapshot confirmed = e.snapshot(6000);
        check(confirmed.triggers == 1 && confirmed.findings.get(0).sample.confirmationMs() == 1800, "six valid windows");
        e.acceptGraphics("self", 6300, windows.decode(new long[]{-2}));
        check(e.snapshot(6300).valid == 0 && e.snapshot(6300).triggers == 1, "access lost, history retained");
    }

    private void renderSession() throws InterruptedException {
        CountDownLatch committed = new CountDownLatch(1);
        CountDownLatch cancelled = new CountDownLatch(1);
        AtomicLong clock = new AtomicLong();
        Session.Collector collector = new Session.Collector() {
            private final GpuWindows windows = new GpuWindows();
            private int index;
            @Override public InputWindow input() { return null; }
            @Override public long nextDelay(long now) { return 60_000; }
            @Override public Map<Integer, Engine.Reading> collect(long now) { return Collections.emptyMap(); }
            @Override public GpuWindows.Frame collectGraphics() throws InterruptedException {
                if (index == 6) {
                    committed.countDown();
                    try { new CountDownLatch(1).await(); }
                    finally { cancelled.countDown(); }
                }
                long[] data = gpuFrame(index);
                slot(data, 1, 10 + 30L * index++, 30);
                clock.addAndGet(300);
                return windows.decode(data);
            }
        };
        Session session = new Session(book, "self", clock::get);
        long token = session.prepareStart();
        session.start(token, collector, () -> { throw new AssertionError("graphics worker failure"); });
        boolean ready = committed.await(3, TimeUnit.SECONDS);
        session.stop(token);
        check(ready && cancelled.await(3, TimeUnit.SECONDS), "independent graphics task stopped");
        check(session.snapshot().triggers == 1 && session.mode() == Session.Mode.STOPPED, "frozen render findings");
        session.clear();
        check(session.snapshot().findings.isEmpty(), "clear render findings");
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

    private static final Engine.Origin PID_ORIGIN = new Engine.Origin(42, 10281,
            "u:r:untrusted_app:s0:c25,c257,c512,c768", "0000000000000000");

    private void pidChecks() throws IOException, InterruptedException {
        pidReplay();
        pidControls();
        pidContinuity();
        pidSession();
        pidSources();
        pidComparison();
        pidFailures();
        pidInputs();
        pidThresholds();
        pidBreaks();
        pidPartial();
        pidMixedCoverage();
        pidHistory();
        pidScanFrames();
        pidScanSources();
        pidScanCoverage();
        pidContinuousCoverage();
        pidScanFailures();
        pidScanHistory();
        pidScannerLifecycle();
        pidCollectorLifecycle();
    }

    private static PidScan scanFrame(int status, int candidate) {
        boolean cooling = status == PidScan.COOLDOWN;
        return PidScan.decode(new long[]{1, status, 65536, candidate > 0 ? candidate + 1 : 1,
                cooling ? 3 : 0, candidate > 0 ? candidate : cooling ? 196608 : 0,
                cooling ? 300000 : 0, candidate});
    }

    private static PidWindow.Frame scanned(PidWindow window, long now, Map<Integer, Integer> visible,
                                            PidScan scan, int... pair) {
        return window.collect(now, PID_ORIGIN.pid, 43, visible, scan,
                pid -> pid == PID_ORIGIN.pid ? new int[]{0, 0} : pair, () -> PID_ORIGIN);
    }

    private static PidWindow.Hit pidHit(PidWindow.Frame frame, int pid) {
        for (PidWindow.Hit hit : frame.hits) if (hit.pid == pid) return hit;
        throw new AssertionError("missing PID hit " + pid);
    }

    private void pidScanFrames() {
        long[] raw = {1, PidScan.HOLDING, 65536, 52, 0, 51, 0, 51};
        PidScan held = PidScan.decode(raw);
        raw[7] = 52;
        check(held.healthy() && held.candidate == 51 && held.cursor == 52 && held.visited == 51,
                "native snapshot is immutable and still requires confirmation");
        for (int status = PidScan.SCANNING; status <= PidScan.READ_FAILED; status++) {
            PidScan sample = scanFrame(status, status == PidScan.HOLDING ? 51 : 0);
            check(sample.status == status && sample.healthy() == (status <= PidScan.COOLDOWN),
                    "scan protocol status " + status);
        }
        long[][] malformed = {null, {}, {1, 0, 65536, 1, 0, 0, 0}, {1, 0, 65536, 1, 0, 0, 0, 0, 0},
                {2, 0, 65536, 1, 0, 0, 0, 0}, {1, -1, 65536, 1, 0, 0, 0, 0},
                {1, 6, 65536, 1, 0, 0, 0, 0}, {1, 0, 65535, 1, 0, 0, 0, 0},
                {1, 0, 262145, 1, 0, 0, 0, 0}, {1, 0, 65536, 0, 0, 0, 0, 0},
                {1, 0, 65536, 65537, 0, 0, 0, 0}, {1, 0, 65536, 1, -1, 0, 0, 0},
                {1, 0, 65536, 1, Integer.MAX_VALUE + 1L, 0, 0, 0}, {1, 0, 65536, 1, 0, -1, 0, 0},
                {1, 2, 65536, 1, 3, 196608, -1, 0}, {1, 2, 65536, 1, 3, 196608, 300001, 0},
                {1, 2, 65536, 1, 3, 196608, Long.MAX_VALUE, 0}, {1, 1, 65536, 52, 0, 51, 0, 0},
                {1, 1, 65536, 52, 0, 51, 0, -1}, {1, 1, 65536, 52, 0, 51, 0, 65537},
                {1, 0, 65536, 52, 0, 51, 0, 51}};
        for (long[] invalid : malformed) {
            PidScan sample = PidScan.decode(invalid);
            check(sample.status == -1 && !sample.healthy() && "PID_SCAN_FORMAT".equals(sample.problem),
                    "reject malformed native snapshot");
        }
        check(scanFrame(PidScan.COOLDOWN, 0).cooldownRemainingMs == 300000, "legacy cooldown frame remains compatible");
        check(PidScan.decode(new long[]{1, 0, 262144, 262144, 3, Long.MAX_VALUE, 0, 0}).healthy(),
                "bounded cursor and cumulative 64-bit visit count");
        for (int rounds : new int[]{4, 100, Integer.MAX_VALUE}) {
            PidScan continuous = PidScan.decode(new long[]{1, 0, 65536, 1, rounds, Long.MAX_VALUE, 0, 0});
            check(continuous.healthy() && continuous.rounds == rounds && continuous.cooldownRemainingMs == 0,
                    "continuous scan accepts cumulative rounds without cooldown " + rounds);
        }
    }

    private void pidScanSources() {
        PidWindow auto = new PidWindow(PidWindow.AUTO);
        PidScan scan = scanFrame(PidScan.HOLDING, 51);
        PidWindow.Frame range = scanned(auto, 0, null, scan, -3, -1);
        PidWindow.Hit hit = pidHit(range, 51);
        check(hit.automatic && hit.source == PidWindow.Source.RANGE && hit.uid == -1 && hit.count == 1,
                "native discovery works without a system list or invented UID");
        PidCoverage.View view = range.coverage.view(null, null);
        check(view.systemUnavailable && view.scan == scan && view.candidates == 1 && view.valid == 1,
                "scan and system availability are separate evidence");
        Map<Integer, Integer> visible = new LinkedHashMap<>();
        visible.put(51, 10051);
        visible.put(52, 10052);
        PidWindow.Frame both = scanned(auto, 1000, visible, scan, -3, -1);
        check(both.hits.size() == 2 && pidHit(both, 51).source == PidWindow.Source.BOTH
                && pidHit(both, 51).uid == 10051 && pidHit(both, 51).count == 1
                && pidHit(both, 52).source == PidWindow.Source.SYSTEM,
                "deduplicate matching sources and restart on newly known UID");
        PidWindow.Frame unknown = scanned(new PidWindow(0), 0, Collections.singletonMap(51, -1),
                scanFrame(PidScan.SCANNING, 0), -3, -1);
        check(unknown.hits.isEmpty() && unknown.coverage.view(null, null).candidates == 0,
                "unknown system UID alone cannot grant range provenance");
        PidWindow.Frame manual = scanned(new PidWindow(52), 0, visible, scan, -3, -1);
        check(manual.hits.size() == 1 && pidHit(manual, 52).source == PidWindow.Source.MANUAL
                && pidHit(manual, 52).uid == -1 && manual.coverage.view(null, null).scan == null,
                "manual mode ignores range candidates and system identity");
        for (int self : new int[]{42, 43}) {
            PidWindow.Frame excluded = scanned(new PidWindow(0), 0, null,
                    scanFrame(PidScan.HOLDING, self), -3, -1);
            check(excluded.hits.isEmpty() && excluded.coverage.view(null, null).excludedSelf,
                    "native candidate cannot include collector or sampling thread");
        }
    }

    private void pidScanCoverage() {
        Engine engine = new Engine(book);
        PidWindow auto = new PidWindow(0);
        PidScan scan = scanFrame(PidScan.SCANNING, 0);
        engine.acceptPids("self", 1000, scanned(auto, 1000, null, scan, -3, -1));
        Engine.Snapshot searching = engine.snapshot(1000);
        check(searching.valid == 0 && searching.triggers == 0 && searching.pid.candidates == 0
                && "PID_SCANNING".equals(searching.samples.get(113).value.detail),
                "zero native candidates means searching, not clear or a missing list");
        engine.selectPid("self", 51);
        PidCoverage.Check comparison = engine.snapshot(1001).pid.automatic;
        check(comparison.result == PidCoverage.Result.NOT_LISTED && comparison.source == null
                && "PID_NOT_CANDIDATE".equals(comparison.reason),
                "range discovery absence is not described as system list absence");
        PidWindow manual = new PidWindow(51);
        for (long time = 2000; time <= 6000; time += 1000) {
            engine.acceptPids("self", time, scanned(manual, time, null, scan, -3, -1));
        }
        check(engine.snapshot(6000).pid.automatic.time == 1000 && comparison.source == null
                && engine.snapshot(6000).triggers == 1,
                "manual samples cannot backfill range discovery coverage");
        engine.selectPid("self", 0);
        engine.acceptPids("self", 7000, scanned(new PidWindow(0), 7000, Collections.emptyMap(),
                scanFrame(PidScan.COOLDOWN, 0), -3, -1));
        check("PID_SCAN_COOLDOWN".equals(engine.snapshot(7000).samples.get(113).value.detail)
                && engine.snapshot(7000).pid.scan.rounds == 3, "cooldown remains limited, not normal");
        engine.acceptPids("self", 8000, scanned(new PidWindow(0), 8000, null,
                scanFrame(PidScan.HOLDING, 51), -3, 0));
        engine.selectPid("self", 51);
        PidCoverage.Check found = engine.snapshot(8001).pid.automatic;
        check(found.result == PidCoverage.Result.PENDING && found.source == PidWindow.Source.RANGE,
                "automatic comparison freezes the actual candidate source");
    }

    private void pidContinuousCoverage() {
        Engine engine = new Engine(book);
        PidWindow auto = new PidWindow(0);
        long now = 1000;
        for (int rounds : new int[]{3, 4, 20, Integer.MAX_VALUE}) {
            PidScan scan = PidScan.decode(new long[]{1, PidScan.SCANNING, 65536, 52,
                    rounds, 65536L * rounds + 51, 0, 0});
            engine.acceptPids("self", now, scanned(auto, now, null, scan, -3, -1));
            Engine.Snapshot snapshot = engine.snapshot(now);
            check(snapshot.pid.scan.rounds == rounds && snapshot.pid.candidates == 0
                    && snapshot.valid == 0 && snapshot.triggers == 0
                    && "PID_SCANNING".equals(snapshot.samples.get(113).value.detail),
                    "continuous discovery stays searching rather than clear or malformed " + rounds);
            now += 1000;
        }
    }

    private void pidScanFailures() {
        PidWindow auto = new PidWindow(0);
        Map<Integer, Integer> visible = Collections.singletonMap(51, 10051);
        scanned(auto, 0, visible, scanFrame(PidScan.HOLDING, 51), -3, -1);
        PidWindow.Frame control = auto.collect(1000, 42, 43, visible,
                scanFrame(PidScan.CONTROL_FAILED, 0), pid -> { throw new AssertionError("failed control read"); },
                () -> PID_ORIGIN);
        check(control.hits.isEmpty() && "PID_SCAN_CONTROL".equals(control.status.detail),
                "native self-test failure cannot be hidden by a usable system list");
        check(pidHit(scanned(auto, 2000, visible, scanFrame(PidScan.HOLDING, 51), -3, -1), 51).count == 1,
                "native self-test failure breaks prior confirmation");
        for (int status : new int[]{PidScan.UNSUPPORTED, PidScan.READ_FAILED}) {
            PidWindow.Frame partial = scanned(new PidWindow(0), 0, visible, scanFrame(status, 0), 0, 0);
            PidCoverage.View view = partial.coverage.view(null, null);
            check("PARTIAL".equals(partial.status.detail) && view.valid == 1 && view.scan.problem != null,
                    "independent list remains usable but cannot mask failed discovery " + status);
            PidWindow.Frame absent = scanned(new PidWindow(0), 0, null, scanFrame(status, 0), 0, 0);
            check(absent.hits.isEmpty() && absent.status.detail.equals(view.scan.problem),
                    "both discovery sources unavailable " + status);
        }
        PidWindow.Frame denied = scanned(new PidWindow(0), 0, visible,
                scanFrame(PidScan.READ_FAILED, 0), -13, 0);
        PidCoverage.View mixed = denied.coverage.view(null, null);
        check("ACCESS".equals(mixed.problem) && "PID_SCAN_READ".equals(mixed.scan.problem),
                "candidate read failure and scanner failure retain separate attribution");
        PidWindow.Frame manual = scanned(new PidWindow(51), 0, null,
                scanFrame(PidScan.CONTROL_FAILED, 0), -3, -1);
        check(manual.hits.size() == 1 && manual.coverage.view(null, null).scan == null,
                "manual path runs its own control, not stale automatic scanner controls");
    }

    private void pidScanHistory() throws IOException {
        Engine engine = new Engine(book);
        PidWindow auto = new PidWindow(0);
        PidScan scan = scanFrame(PidScan.HOLDING, 51001);
        for (long time = 0; time <= 4000; time += 1000) {
            engine.acceptPids("self", time, scanned(auto, time, null, scan, -3, -1));
        }
        Engine.Snapshot confirmed = engine.snapshot(4000);
        PidWindow.Hit frozen = confirmed.findings.get(0).sample.process;
        check(confirmed.triggers == 1 && frozen.source == PidWindow.Source.RANGE
                && frozen.uid == -1 && frozen.count == 5 && frozen.last - frozen.first == 4000,
                "automatically discovered unknown UID passes unchanged five sample threshold");
        engine.acceptPids("self", 5000, scanned(auto, 5000, null, scan, -3, -1));
        check(engine.snapshot(5000).triggers == 1 && engine.snapshot(5000).samples.get(113).count == 6,
                "existing continuous confirmation is retained, not copied native freeze behavior");
        engine.selectPid("self", 51);
        engine.acceptPids("self", 6000, scanned(new PidWindow(51), 6000, null, scan, 0, 0));
        check(frozen.source == PidWindow.Source.RANGE && frozen.uid == -1 && confirmed.pid.scan == scan,
                "switching target cannot rewrite automatic discovery history");
        String text = report(confirmed);
        check(!text.contains("51001") && !text.contains("10281") && !text.contains("pidfd/kill="),
                "range discovery does not leak identity or raw pair in summary export");
    }

    private static final class ScanBackend implements PidScanner.Backend {
        int starts, stops, reads, releases;
        long active;
        boolean failStart;
        @Override public long start() { starts++; return active = failStart ? 0 : starts; }
        @Override public long[] snapshot(long handle) {
            if (handle != active || handle == 0) throw new AssertionError("stale scanner handle");
            reads++;
            return new long[]{1, PidScan.HOLDING, 65536, 52, 0, 51, 0, 51};
        }
        @Override public void release(long handle, int pid) {
            if (handle != active || handle == 0 || pid != 51) throw new AssertionError("invalid release");
            releases++;
        }
        @Override public void stop(long handle) {
            if (handle != active || handle == 0) throw new AssertionError("duplicate scanner stop");
            stops++;
            active = 0;
        }
    }

    private void pidScannerLifecycle() {
        ScanBackend backend = new ScanBackend();
        PidScanner scanner = new PidScanner(backend);
        PidWindow first = new PidWindow(0), manual = new PidWindow(51), second = new PidWindow(0);
        check(scanner.read(first) == null && backend.starts == 0, "unselected window cannot start native work");
        scanner.select(first);
        check(scanner.accepts(first) && scanner.read(first).candidate == 51 && backend.starts == 1,
                "first automatic read lazily starts native discovery");
        scanner.select(first);
        scanner.read(first);
        scanner.release(first, 51);
        check(backend.starts == 1 && backend.reads == 2 && backend.releases == 1, "same window reuses handle");
        scanner.select(manual);
        scanner.release(first, 51);
        check(backend.stops == 1 && scanner.read(manual) == null && scanner.read(first) == null
                && backend.releases == 1, "manual selection closes scanner and rejects late old work");
        scanner.select(second);
        check(scanner.read(first) == null && scanner.read(second).candidate == 51 && backend.starts == 2,
                "AUTO manual AUTO rejects the first AUTO identity");
        scanner.close();
        scanner.close();
        scanner.select(first);
        check(backend.stops == 2 && scanner.read(first) == null && scanner.read(second) == null
                && !scanner.accepts(second) && backend.starts == 2, "closed scanner never reopens");
        ScanBackend unavailable = new ScanBackend();
        unavailable.failStart = true;
        try (PidScanner retry = new PidScanner(unavailable)) {
            retry.select(first);
            check(!retry.read(first).healthy() && unavailable.reads == 0, "start failure is not an empty success");
            unavailable.failStart = false;
            check(retry.read(first).healthy() && unavailable.starts == 2, "later read can retry failed allocation");
        }
        check(unavailable.stops == 1, "successful retried handle is released once");
    }

    private void pidCollectorLifecycle() {
        AtomicLong selections = new AtomicLong(), closes = new AtomicLong();
        Session.Collector collector = new Session.Collector() {
            @Override public InputWindow input() { return null; }
            @Override public Map<Integer, Engine.Reading> collect(long now) { return Collections.emptyMap(); }
            @Override public long nextDelay(long now) { return 60000; }
            @Override public void selectPid(PidWindow window) { selections.incrementAndGet(); }
            @Override public void close() { closes.incrementAndGet(); }
        };
        Session session = new Session(book, "self", () -> 0L);
        long token = session.prepareStart();
        session.start(token, collector, () -> { throw new AssertionError("unexpected close failure"); });
        try {
            long started = selections.get();
            check(started == 1 && session.selectPid(token, 51) && selections.get() == started + 1,
                    "start and actual target change notify the native lifecycle owner");
            check(session.selectPid(token, 51) && !session.selectPid(token, -1)
                    && !session.selectPid(token - 1, 52) && selections.get() == started + 1,
                    "same target and rejected selections cannot reset native discovery");
            check(session.selectPid(token, 0) && selections.get() == started + 2, "restore automatic notifies collector");
        } finally { session.stop(token); }
        session.stop(token);
        check(closes.get() == 1 && !session.selectPid(token, 51), "session stop closes collector exactly once");
    }

    private static PidWindow.Frame pidFrame(PidWindow window, long now, Map<Integer, Integer> visible, int... pair) {
        return window.collect(now, PID_ORIGIN.pid, 43, visible,
                pid -> pid == PID_ORIGIN.pid ? new int[]{0, 0} : pair, () -> PID_ORIGIN);
    }

    private void pidReplay() throws IOException {
        PidWindow window = new PidWindow(10428);
        Engine engine = new Engine(book);
        for (long t : new long[]{17000, 18001, 19002, 20003, 21004}) {
            check(window.due(t) && !window.due(t + 999), "once per second, no catch-up");
            engine.acceptPids("self", t, pidFrame(window, t, Collections.emptyMap(), -3, -1));
            MonitorState state = new MonitorState(Session.Mode.ACTIVE, engine.snapshot(t), t);
            if (t < 21004) check(state.verdict == MonitorState.Verdict.PENDING && state.snapshot.triggers == 0,
                    "no alert before fifth confirmation");
        }
        Engine.Snapshot frozen = engine.snapshot(21004);
        MonitorState state = new MonitorState(Session.Mode.ACTIVE, frozen, 21004);
        check(state.verdict == MonitorState.Verdict.ALERT && frozen.triggers == 1 && frozen.valid == 1
                && frozen.seconds[29] == Engine.EVENT, "confirmed PID alert");
        Engine.Sample fact = frozen.findings.get(0).sample;
        check(fact.rule.number == 113 && fact.process.pid == 10428 && fact.process.uid == -1
                && fact.process.open == -3 && fact.process.exists == -1 && fact.value.origin == PID_ORIGIN
                && fact.value.origin.uid == 10281 && fact.count == 5 && fact.confirmationMs() == 4004,
                "target and collector are distinct in frozen evidence");
        engine.acceptPids("self", 22005, pidFrame(window, 22005, Collections.emptyMap(), -3, -1));
        feed(engine, 22006, 112, CLEAR);
        check(engine.snapshot(22006).triggers == 1 && engine.snapshot(22006).findings.get(0).sample == fact,
                "one event for uninterrupted conflict, no scalar replay");
        String exported = report(frozen);
        check(exported.contains("113\tRED\t21004\t21004\t1\t21004\t") && !exported.contains("10428")
                && !exported.contains("10281"), "report omits identities");
        engine.acceptPids("self", 23005, pidFrame(window, 23005, Collections.emptyMap(), -3, -3));
        for (long t = 24005; t <= 28005; t += 1000) {
            engine.acceptPids("self", t, pidFrame(window, t, Collections.emptyMap(), -3, 0));
        }
        check(engine.snapshot(28005).findings.get(0).times == 2 && frozen.triggers == 1 && fact.count == 5,
                "new episode increments once without rewriting prior snapshots");
    }

    private void pidControls() {
        PidWindow window = new PidWindow(10428);
        Map<Integer, Integer> none = Collections.emptyMap();
        check(pidFrame(window, 0, none, 0, -1).status.state == Engine.State.CLEAR, "EPERM alone is not a conflict");
        check(pidFrame(window, 0, none, 0, 0).status.state == Engine.State.CLEAR, "both interfaces agree");
        int[][] bad = {null, {-3}, {-38, 0}, {-3, -3}, {0, -3}, {-1, -1}, {-3, -13}};
        String[] reasons = {"UNSUPPORTED", "UNSUPPORTED", "UNSUPPORTED", "PID_GONE", "PID_CHANGED", "ACCESS", "ACCESS"};
        for (int i = 0; i < bad.length; i++) {
            PidWindow.Frame frame = pidFrame(window, 1000, none, bad[i]);
            check(frame.hits.isEmpty() && frame.status.state == Engine.State.UNAVAILABLE
                    && frame.status.detail.equals(reasons[i]), "unavailable PID reading " + i);
        }
        for (int pid : new int[]{42, 43}) {
            check(pidFrame(new PidWindow(pid), 0, none, -3, -1).status.detail.equals("PID_SELF"), "exclude self");
        }
        PidWindow auto = new PidWindow(PidWindow.AUTO);
        check(auto.collect(0, 42, 43, none, p -> new int[]{-3, -1}, () -> PID_ORIGIN).status.detail
                .equals("PID_CONTROL"), "positive control must pass");
        check(auto.collect(0, 42, 43, none, p -> null, () -> PID_ORIGIN).status.detail
                .equals("UNSUPPORTED"), "missing pidfd");
        Map<Integer, Integer> visible = new LinkedHashMap<>();
        for (int pid : new int[]{0, -1, 42, 43, 4194305}) visible.put(pid, 10281);
        Engine engine = new Engine(book);
        engine.acceptPids("self", 6000, pidFrame(auto, 6000, visible, -3, -1));
        MonitorState state = new MonitorState(Session.Mode.ACTIVE, engine.snapshot(6000), 6000);
        check(state.valid == 0 && state.limited == 1 && state.verdict == MonitorState.Verdict.INSUFFICIENT
                && state.snapshot.samples.get(113).value.detail.equals("PID_NONE"), "no eligible targets is not clear");
        visible.put(51, 10101);
        visible.put(52, 10102);
        check(auto.collect(7000, 42, 43, visible, p -> p == 51 ? new int[]{-13, 0} : new int[]{0, 0},
                () -> PID_ORIGIN).status.detail.equals("PARTIAL"), "partial access is not clear");
    }

    private void pidContinuity() {
        Map<Integer, Integer> visible = new LinkedHashMap<>();
        visible.put(51, 10101);
        visible.put(52, 10102);
        PidWindow window = new PidWindow(PidWindow.AUTO);
        Engine engine = new Engine(book);
        for (long t : new long[]{0, 1000, 2000, 3000, 3999}) {
            engine.acceptPids("self", t, pidFrame(window, t, visible, -3, 0));
        }
        check(engine.snapshot(3999).samples.get(113).count == 5 && engine.snapshot(3999).triggers == 0,
                "five readings spanning 3999 ms insufficient");
        engine.acceptPids("self", 5000, pidFrame(window, 5000, visible, -3, 0));
        Engine.Snapshot two = engine.snapshot(5000);
        check(two.triggers == 2 && two.findings.size() == 2 && two.valid == 1
                && two.findings.get(0).sample.process.pid != two.findings.get(1).sample.process.pid,
                "concurrent targets independent, one coverage slot");
        visible.put(51, 10103);
        PidWindow.Frame changed = pidFrame(window, 6000, visible, -3, 0);
        check(changed.hits.get(0).count == 1 && changed.hits.get(1).count == 7, "UID change splits only that PID");
        check(pidFrame(window, 8501, visible, -3, 0).hits.get(1).count == 1, "long gap splits streak");
        pidFrame(window, 9501, Collections.emptyMap(), -3, 0);
        check(pidFrame(window, 10501, visible, -3, 0).hits.get(0).count == 1, "absent from view");
        pidFrame(window, 11501, visible, -13, 0);
        check(pidFrame(window, 12501, visible, -3, 0).hits.get(0).count == 1, "access lost");
        PidWindow fixed = new PidWindow(51);
        for (long t : new long[]{0, 1500, 3000, 4000}) {
            check(!pidFrame(fixed, t, visible, -3, -1).hits.get(0).confirmed, "four readings insufficient");
        }
    }

    private void pidSession() throws InterruptedException {
        AtomicLong clock = new AtomicLong();
        Session session = new Session(book, "self", clock::get);
        CountDownLatch entered = new CountDownLatch(1), resume = new CountDownLatch(1), done = new CountDownLatch(1);
        Session.Collector collector = new Session.Collector() {
            @Override public InputWindow input() { return null; }
            @Override public Map<Integer, Engine.Reading> collect(long now) { return Collections.emptyMap(); }
            @Override public PidWindow.Frame collectPids(long now, PidWindow window) {
                if (now == 0) {
                    entered.countDown();
                    try { resume.await(); }
                    catch (InterruptedException ex) { Thread.currentThread().interrupt(); return null; }
                }
                return pidFrame(window, now, Collections.singletonMap(51, 10101), -3, -1);
            }
            @Override public long nextDelay(long now) {
                if (now >= 5005) { done.countDown(); return 60000; }
                clock.addAndGet(1001);
                return 1;
            }
        };
        long token = session.prepareStart();
        session.start(token, collector, done::countDown);
        try {
            check(entered.await(3, TimeUnit.SECONDS) && session.selectPid(token, 10428), "switch with read in flight");
            resume.countDown();
            check(done.await(3, TimeUnit.SECONDS), "session delivered PID frame");
            checkPidSelection(session, token);
            check(session.selectPid(token, 0) && !session.snapshot().samples.containsKey(113)
                    && session.snapshot().triggers == 1, "switch clears current sample, not evidence");
        } finally { resume.countDown(); session.stop(token); }
        check(!session.selectPid(token, 10428) && session.snapshot().triggers == 1, "stop freezes evidence");
        long next = session.prepareStart();
        session.start(next, new TestCollector(), () -> {});
        try {
            check(!session.selectPid(token, 10428) && session.targetPid() == PidWindow.AUTO
                    && session.snapshot().findings.isEmpty(), "restart drops old selection and evidence");
        } finally { session.stop(next); }
    }

    private void checkPidSelection(Session session, long token) {
        Engine.Snapshot snap = session.snapshot();
        check(snap.triggers == 1 && snap.findings.get(0).sample.process.pid == 10428
                && snap.findings.get(0).sample.confirmationMs() == 4004 && snap.seconds[24] == Engine.UNKNOWN,
                "old frame discarded and new target confirmed");
        check(snap.pid.automatic.result == PidCoverage.Result.UNKNOWN && snap.pid.automatic.time < 0,
                "L03 in-flight old sample must not update the comparison");
        check(!session.selectPid(token, -1) && !session.selectPid(token, ProcessStatusReport.MAX_PID + 1)
                && session.targetPid() == 10428 && session.snapshot().samples.get(113).count == 5,
                "L04 invalid selections leave current progress intact");
        check(session.selectPid(token, 10428) && session.snapshot().samples.get(113).count == 5,
                "L11 same target does not reset progress");
    }

    private void pidSources() {
        Engine engine = new Engine(book);
        PidWindow auto = new PidWindow(PidWindow.AUTO);
        engine.acceptPids("self", 6000, pidFrame(auto, 6000, null, 0, 0));
        Engine.Snapshot missing = engine.snapshot(6000);
        check(missing.valid == 0 && missing.pid.candidates == -1 && "PID_LIST".equals(missing.pid.problem),
                "L01 missing process list has unknown coverage");
        engine.acceptPids("self", 7000, pidFrame(auto, 7000, Collections.emptyMap(), 0, 0));
        Engine.Snapshot empty = engine.snapshot(7000);
        check(empty.valid == 0 && empty.pid.candidates == 0 && !empty.pid.excludedSelf
                && empty.samples.get(113).value.detail.equals("PID_EMPTY"), "L01 successful empty list");
        engine.acceptPids("self", 8000, pidFrame(auto, 8000, Collections.singletonMap(42, 10281), 0, 0));
        Engine.Snapshot self = engine.snapshot(8000);
        check(self.valid == 0 && self.pid.candidates == 0 && self.pid.excludedSelf && self.triggers == 0
                && self.samples.get(113).value.detail.equals("PID_NONE"), "L01 collector only is not clear");
        engine.selectPid("self", 42);
        check(engine.snapshot(8001).pid.automatic.result == PidCoverage.Result.EXCLUDED, "L05 excluded owner");
        engine.selectPid("self", 43);
        check(engine.snapshot(8002).pid.automatic.result == PidCoverage.Result.EXCLUDED, "L05 excluded thread");
    }

    private void pidComparison() {
        Engine engine = new Engine(book);
        PidWindow auto = new PidWindow(PidWindow.AUTO);
        Map<Integer, Integer> visible = new LinkedHashMap<>();
        visible.put(51, 10051);
        engine.acceptPids("self", 15, pidFrame(auto, 15, visible, 0, 0));
        visible.put(52, 10052);
        engine.selectPid("self", 52);
        check(engine.snapshot(20).pid.automatic.result == PidCoverage.Result.NOT_LISTED,
                "L02 launcher coverage does not imply target coverage");
        PidWindow manual = new PidWindow(52);
        for (long t = 1000; t <= 5000; t += 1000) {
            engine.acceptPids("self", t, pidFrame(manual, t, visible, -3, -1));
        }
        Engine.Snapshot manualOnly = engine.snapshot(5000);
        PidWindow.Hit hit = manualOnly.findings.get(0).sample.process;
        check(manualOnly.pid.automatic.time == 15 && manualOnly.pid.automatic.result == PidCoverage.Result.NOT_LISTED
                && manualOnly.pid.time == 5000 && manualOnly.pid.target == 52 && manualOnly.pid.open == -3
                && manualOnly.pid.exists == -1, "L02 manual confirmation never backfills automatic coverage");
        check(!hit.automatic && hit.uid == -1 && hit.pid == 52 && hit.owner == 42 && hit.tid == 43,
                "L05 manual identity is not borrowed from system or collector");
        engine.selectPid("self", 51);
        check(engine.snapshot(5001).pid.automatic.result == PidCoverage.Result.CLEAR,
                "L02 changing manual PID uses the same frozen automatic result");
        engine.selectPid("self", PidWindow.AUTO);
        engine.acceptPids("self", 6000, pidFrame(auto, 6000, visible, 0, 0));
        engine.selectPid("self", 52);
        PidCoverage.Check now = engine.snapshot(6001).pid.automatic;
        check(now.time == 6000 && now.result == PidCoverage.Result.CLEAR && manualOnly.pid.automatic.time == 15,
                "L02 same PID included and effectively reviewed");
    }

    private void pidFailures() {
        Engine engine = new Engine(book);
        PidWindow auto = new PidWindow(PidWindow.AUTO);
        Map<Integer, Integer> visible = Collections.singletonMap(51, 10051);
        engine.acceptPids("self", 0, pidFrame(auto, 0, visible, 0, 0));
        engine.acceptPids("self", 1000, pidFrame(auto, 1000, null, 0, 0));
        engine.selectPid("self", 51);
        PidCoverage.Check failed = engine.snapshot(1001).pid.automatic;
        check(failed.time == 1000 && failed.result == PidCoverage.Result.UNKNOWN && "PID_LIST".equals(failed.reason),
                "L03 latest failed attempt supersedes an older successful list");
        engine.acceptPids("self", 2000, pidFrame(new PidWindow(51), 2000, null, 0, 0));
        check(engine.snapshot(2000).pid.automatic.result == PidCoverage.Result.UNKNOWN,
                "L03 manual success cannot turn unknown into clear");
        engine.selectPid("self", PidWindow.AUTO);
        engine.selectPid("self", 51);
        PidCoverage.Check pending = engine.snapshot(2001).pid.automatic;
        check(pending.time < 0 && "PID_NO_AUTO".equals(pending.reason), "L11 restore automatic waits for a new sample");
        engine.selectPid("self", PidWindow.AUTO);
        engine.acceptPids("self", 3000, auto.collect(3000, 42, 43, visible, p -> new int[]{-1, 0}, () -> PID_ORIGIN));
        engine.selectPid("self", 51);
        PidCoverage.Check rejected = engine.snapshot(3001).pid.automatic;
        check(rejected.result == PidCoverage.Result.UNKNOWN && "PID_CONTROL".equals(rejected.reason),
                "L03 failed self-test is unknown, not unlisted");
        engine.reset();
        engine.selectPid("self", 51);
        check(engine.snapshot(0).pid.automatic.time < 0, "L11 new session has no previous automatic coverage");
    }

    private void pidInputs() {
        for (String bad : Arrays.asList(null, "", " ", "0", "-1", "1.5", "1e3", "abc", "4194305", "2147483648")) {
            check(PidWindow.parseTarget(bad) < 0, "L04 invalid PID " + bad);
        }
        check(PidWindow.parseTarget(" 1 ") == 1 && PidWindow.parseTarget("4194304") == ProcessStatusReport.MAX_PID,
                "L04 both bounds accepted");
    }

    private void pidThresholds() {
        long[][] times = {{0, 1500, 3000, 4000}, {0, 1000, 2000, 3000, 3999}, {0, 1000, 2000, 3000, 4000}};
        for (int i = 0; i < times.length; i++) {
            Engine engine = new Engine(book);
            PidWindow window = new PidWindow(51);
            for (long t : times[i]) engine.acceptPids("self", t, pidFrame(window, t, null, -3, 0));
            PidWindow.Hit hit = engine.snapshot(4000).samples.get(113).process;
            check(hit.remainingCount() == (i == 0 ? 1 : 0) && hit.remainingMs() == (i == 1 ? 1 : 0),
                    "L07 show only missing conditions " + i);
            check(hit.newlyConfirmed == (i == 2) && engine.snapshot(4001).triggers == (i == 2 ? 1 : 0)
                    && engine.snapshot(4500).samples.get(113).count == times[i].length,
                    "L07 exact threshold, no progress from refresh " + i);
        }
    }

    private void pidBreaks() {
        PidWindow window = new PidWindow(PidWindow.AUTO);
        Engine engine = new Engine(book);
        Map<Integer, Integer> visible = new LinkedHashMap<>();
        visible.put(51, 10051);
        engine.acceptPids("self", 0, pidFrame(window, 0, visible, -3, 0));
        engine.acceptPids("self", 2500, pidFrame(window, 2500, visible, -3, 0));
        check(engine.snapshot(2500).samples.get(113).count == 2 && engine.snapshot(2500).pid.interruption == null,
                "L08 exactly 2500 ms is continuous");
        engine.acceptPids("self", 5001, pidFrame(window, 5001, visible, -3, 0));
        check(engine.snapshot(5001).samples.get(113).count == 1
                && "PID_INTERVAL".equals(engine.snapshot(5001).pid.interruption), "L08 2501 ms restarts");
        visible.put(51, 10052);
        engine.acceptPids("self", 6001, pidFrame(window, 6001, visible, -3, 0));
        check("PID_UID".equals(engine.snapshot(6001).pid.interruption)
                && engine.snapshot(6001).pid.interruptedPid == 51, "L08 UID change");
        engine.acceptPids("self", 7001, pidFrame(window, 7001, visible, -3, -1));
        check("PID_RESULT".equals(engine.snapshot(7001).pid.interruption)
                && engine.snapshot(7001).samples.get(113).count == 1, "L08 existence result changed");
        engine.acceptPids("self", 8001, pidFrame(window, 8001, Collections.emptyMap(), -3, -1));
        check("PID_LOST".equals(engine.snapshot(8001).pid.interruption), "L08 candidate removed");
        engine.acceptPids("self", 9001, pidFrame(window, 9001, visible, -3, -1));
        engine.acceptPids("self", 10001, pidFrame(window, 10001, visible, -13, 0));
        check("ACCESS".equals(engine.snapshot(10001).pid.interruption), "L08 access lost");
        engine.acceptPids("self", 11001, pidFrame(window, 11001, visible, -3, -1));
        engine.acceptPids("self", 12001, window.unavailable(12001, "PID_CONTROL"));
        engine.acceptPids("self", 13001, pidFrame(window, 13001, visible, -3, -1));
        check(engine.snapshot(13001).samples.get(113).count == 1, "L06 control loss interrupts all targets");
        PidCoverage.View resumed = engine.snapshot(13001).pid;
        check("PID_CONTROL".equals(resumed.interruption) && resumed.interruptedAt == 12001,
                "L08 retain time and reason when returning after a missed interruption frame");
        engine.selectPid("self", 51);
        check(engine.snapshot(13002).pid.interruption == null, "L11 no break reason from previous window");
    }

    private void pidPartial() {
        Engine engine = new Engine(book);
        PidWindow window = new PidWindow(PidWindow.AUTO);
        Map<Integer, Integer> visible = new LinkedHashMap<>();
        for (int pid : new int[]{0, 42, 43, 51, 52, 53, 4194305}) visible.put(pid, 10000 + pid);
        for (long t = 0; t <= 4000; t += 1000) {
            PidWindow.Frame frame = window.collect(t, 42, 43, visible, pid -> {
                if (pid == 53) throw new SecurityException();
                if (pid == 42) return new int[]{0, 0};
                if (pid != 51 && pid != 52) throw new AssertionError("ineligible PID read");
                return new int[]{-3, 0};
            }, () -> PID_ORIGIN);
            engine.acceptPids("self", t, frame);
        }
        Engine.Snapshot snap = engine.snapshot(4000);
        MonitorState state = new MonitorState(Session.Mode.ACTIVE, snap, 4000);
        check(snap.pid.candidates == 3 && snap.pid.valid == 2 && snap.pid.partial() && "ACCESS".equals(snap.pid.problem)
                && snap.triggers == 2 && snap.findings.size() == 2, "L09 restricted target does not erase others");
        check(state.groups.size() == 1 && state.limited == 1 && state.valid == 1 && state.waiting(book.checks) == book.checks - 1,
                "L09 one rule, mixed access, counted once");
        engine.selectPid("self", 53);
        PidCoverage.Check denied = engine.snapshot(4001).pid.automatic;
        check(denied.time == 4000 && denied.result == PidCoverage.Result.UNREADABLE && "ACCESS".equals(denied.reason),
                "L02 listed but unreadable");
        engine.selectPid("self", 52);
        check(engine.snapshot(4002).pid.automatic.result == PidCoverage.Result.CONFIRMED,
                "L09 non-primary automatic hit also available");
        engine.acceptPids("self", 5000, pidFrame(new PidWindow(52), 5000, visible, -3, 0));
        check(engine.snapshot(5000).samples.get(113).count == 1 && engine.snapshot(5000).triggers == 2,
                "L11 prior automatic progress does not transfer");
    }

    private void pidMixedCoverage() {
        Engine engine = new Engine(book);
        PidWindow auto = new PidWindow(PidWindow.AUTO);
        Map<Integer, Integer> visible = new LinkedHashMap<>();
        visible.put(51, 10051);
        visible.put(52, 10052);
        visible.put(53, 10053);
        engine.acceptPids("self", 1000, auto.collect(1000, 42, 43, visible, pid -> {
            if (pid == 52) return new int[]{-3, -1};
            if (pid == 53) return new int[]{-3, -3};
            return new int[]{0, 0};
        }, () -> PID_ORIGIN));
        engine.selectPid("self", 51);
        check(engine.snapshot(1010).pid.automatic.result == PidCoverage.Result.CLEAR,
                "L02 the consistent target is not the leading conflict");
        engine.selectPid("self", 52);
        check(engine.snapshot(1020).pid.automatic.result == PidCoverage.Result.PENDING,
                "L02 pending result is not a confirmed alert");
        engine.selectPid("self", 53);
        PidCoverage.Check gone = engine.snapshot(1030).pid.automatic;
        check(gone.result == PidCoverage.Result.UNREADABLE && "PID_GONE".equals(gone.reason),
                "L06 same batch, target exited, not a clear result");
        engine.selectPid("self", PidWindow.AUTO);
        PidWindow restored = new PidWindow(PidWindow.AUTO);
        engine.acceptPids("self", 2000, restored.collect(2000, 42, 43, visible,
                pid -> pid == 53 ? new int[]{-13, 0} : new int[]{0, 0}, () -> PID_ORIGIN));
        Engine.Snapshot partial = engine.snapshot(2000);
        check(partial.pid.partial() && partial.pid.valid == 2 && partial.pid.interruption == null
                && partial.samples.get(113).value.state == Engine.State.UNAVAILABLE,
                "L09 partial clear does not imply a clear rule");
    }

    private void pidHistory() throws IOException {
        Engine engine = new Engine(book);
        PidWindow window = new PidWindow(PidWindow.AUTO);
        Map<Integer, Integer> visible = Collections.singletonMap(351234, 310052);
        Engine.Origin owner = new Engine.Origin(261201, 353901, "private-context", "private-cap");
        for (long t = 0; t <= 11000; t += 1000) {
            final int[] pair = t < 6000 ? new int[]{-3, 0} : t == 6000 ? new int[]{0, 0} : new int[]{-3, -1};
            PidWindow.Frame frame = window.collect(t, owner.pid, 261202, visible,
                    pid -> pid == owner.pid ? new int[]{0, 0} : pair, () -> owner);
            engine.acceptPids("self", t, frame);
            if (t == 6000) check("PID_AGREE".equals(engine.snapshot(t).pid.interruption), "L10 agreement interrupts");
        }
        engine.selectPid("self", 351235);
        engine.acceptPids("self", 12000, pidFrame(new PidWindow(351235), 12000, null, 0, -1));
        Engine.Snapshot stopped = engine.snapshot(12000);
        Engine.Finding event = stopped.findings.get(0);
        check(stopped.triggers == 2 && event.times == 2 && event.sample.process.exists == -1
                && event.sample.time == 11000 && event.earlierPid.sample.time == 4000
                && event.earlierPid.sample.process.exists == 0, "L10 distinct frozen episodes after recovery");
        PidWindow.Hit original = event.earlierPid.sample.process;
        check(original.automatic && original.pid == 351234 && original.uid == 310052 && original.owner == 261201
                && original.tid == 261202 && stopped.pid.target == 351235, "L12 history retains roles and source");
        String text = report(stopped);
        for (String secret : Arrays.asList("351234", "351235", "310052", "261201", "261202", "353901",
                "private-", "pidfd/kill=", "-3/-1", "visible=", "PID=")) {
            check(!text.contains(secret), "L12 report omits identities, indices and raw observations");
        }
    }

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
