package local.maple.monitor;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** 验证解释来自实际 Engine 快照，不用固定现场次数代替统计。 */
final class DetectionAttributionTest {
    private final RuleBook book;
    private int assertions;

    private DetectionAttributionTest(RuleBook book) { this.book = book; }

    static int run(RuleBook book) throws IOException {
        DetectionAttributionTest suite = new DetectionAttributionTest(book);
        suite.empty();
        suite.graphics();
        suite.jit();
        suite.pidHistory();
        suite.integration();
        return suite.assertions;
    }

    private void check(boolean passed, String label) {
        if (!passed) throw new AssertionError("attribution: " + label);
        assertions++;
    }

    private String point(int number, Engine.Snapshot snapshot, long now) {
        return DetectionAttribution.point(book.rules.get(number), snapshot, now);
    }

    private static void feed(Engine engine, long time, int number, Engine.Reading reading) {
        engine.accept(time, Collections.singletonMap(number, reading), 0);
    }

    private void empty() {
        Engine.Snapshot snapshot = new Engine(book).snapshot(0);
        String report = DetectionAttribution.report(book, snapshot, 0);
        for (int number : new int[]{106, 111, 113, 34}) {
            check(DetectionAttribution.supports(number), "supported point " + number);
            String row = point(number, snapshot, 0);
            check(row.startsWith("第 " + number + " 项") && row.contains(book.rules.get(number).title), "point title " + number);
            check(row.contains("历史记录：0 条") && row.contains("NOT_SAMPLED"), "empty not a clean result " + number);
            check(!row.contains("\n#"), "interpretation does not shadow print section " + number);
        }
        check(!DetectionAttribution.supports(3) && DetectionAttribution.boundary(3).isEmpty(), "other points unchanged");
        check(DetectionAttribution.point(null, snapshot, 0).isEmpty(), "missing rule omitted");
        check(report.contains("仅限第 106、111、113、34 项") && report.contains("本进程 JIT 0 条"), "summary scoped to four points");
        check(report.contains("没有建立信号与当前辅助之间的身份对应关系"), "no identity attribution");
        check(report.contains("零条记录也不证明未采样项或受限项正常"), "empty observation is unknown");
    }

    private Engine graphicsEngine() {
        Engine engine = new Engine(book);
        List<GpuWindows.Hit> hits = Arrays.asList(new GpuWindows.Hit(106, 1, 300_000_000L, 80, 80, 80),
                new GpuWindows.Hit(106, 2, 300_000_000L, 90, 90, 90),
                new GpuWindows.Hit(111, 3, 300_000_000L, 70, 20, 70));
        for (int i = 1; i <= 3; i++) graphics(engine, 100L * i, hits);
        graphics(engine, 400, Collections.singletonList(hits.get(2)));
        return engine;
    }

    private static void graphics(Engine engine, long time, List<GpuWindows.Hit> hits) {
        Engine.Reading clear = Engine.Reading.of(false, "private-graphics-reading");
        engine.acceptGraphics("private-graphics-subject", time, new GpuWindows.Frame(hits, clear, clear, 0));
    }

    private void graphics() {
        Engine engine = graphicsEngine();
        Engine.Snapshot snapshot = engine.snapshot(400);
        String sf = point(106, snapshot, 400), gpu = point(111, snapshot, 400);
        check(sf.contains("历史记录：2 条（RED 2 条，YELLOW 0 条）；累计触发：6 次"), "SF records and window total");
        check(sf.contains("CLEAR · 该次采样未触发") && sf.contains("不会抹去历史"), "clear keeps history");
        check(gpu.contains("历史记录：1 条（RED 0 条，YELLOW 1 条）；累计触发：4 次"), "GPU grade and total");
        check(gpu.contains("OBSERVED") && gpu.contains("streak=3；规则次数要求=3"), "GPU counter comes from window threshold");
        check(gpu.contains("不是整轮连续采样次数或历史告警次数"), "GPU streak not total observations");
        check(sf.contains("不能据此认定当前辅助寄生在 SF 中"), "SF name does not assert attribution");
        check(gpu.contains("未确认属于当前辅助"), "GPU boundary explicit");
        check(DetectionAttribution.report(book, snapshot, 400).contains("渲染类 3 条，累计 10 次命中特征窗口"), "rendering sums independent points");
        check(point(111, snapshot, 1900).contains("OBSERVED ·"), "fresh boundary included");
        check(point(111, snapshot, 1901).contains("EXPIRED") && point(111, snapshot, 1901).contains("原状态 OBSERVED"), "stale not current evidence");
        String frozen = DetectionAttribution.report(book, snapshot, 400);
        engine.interrupt();
        check(frozen.equals(DetectionAttribution.report(book, snapshot, 400)), "interpretation snapshot frozen");
        String interrupted = point(106, engine.snapshot(500), 500);
        check(interrupted.contains("NOT_SAMPLED") && interrupted.contains("累计触发：6 次"), "missing latest does not remove history");
    }

    private Engine jitEngine() {
        Engine engine = new Engine(book);
        Engine.Reading observed = Engine.Reading.of(true, "private-jit-reading", "private-jit-key")
                .withOrigin(new Engine.Origin(551111, 662222, "private-jit-context", "private-jit-cap"));
        for (int i = 1; i <= 11; i++) feed(engine, i * 100L, 34, observed);
        return engine;
    }

    private void jit() {
        Engine engine = jitEngine();
        String text = point(34, engine.snapshot(1100), 1100);
        check(text.contains("历史记录：0 条") && text.contains("OBSERVED"), "JIT can be observed without a finding");
        check(text.contains("连续观察样本数（streak=11；规则次数要求=4"), "JIT streak not alarm count");
        check(text.contains("本进程（阿飞检测）") && text.contains("不是辅助或游戏进程的直接证据"), "JIT scope is collector only");
        check(!text.contains("private-") && !text.contains("551111") && !text.contains("662222"), "JIT raw data and origin excluded");
        feed(engine, 1200, 31, Engine.Reading.of(true, "private-peer"));
        feed(engine, 1300, 31, Engine.Reading.of(true, "private-peer"));
        String confirmed = point(34, engine.snapshot(1300), 1300);
        check(confirmed.contains("历史记录：1 条（RED 0 条，YELLOW 1 条）；累计触发：1 次"), "JIT can form a finding with corroboration");
        check(DetectionAttribution.report(book, engine.snapshot(1300), 1300).contains("本进程 JIT 1 条，累计 1 次历史触发"), "summary includes actual JIT history");
        feed(engine, 1400, 34, Engine.Reading.waiting("private-waiting-reason"));
        check(point(34, engine.snapshot(1400), 1400).contains("WAITING") && point(34, engine.snapshot(1400), 1400).contains("不能判定正常或异常"), "waiting is not normal");
    }

    private Engine pidEngine() {
        Engine engine = new Engine(book);
        PidWindow window = new PidWindow(PidWindow.AUTO);
        Engine.Origin origin = new Engine.Origin(551111, 662222, "private-pid-context", "private-pid-cap");
        for (long time = 0; time <= 11000; time += 1000) {
            final int[] pair = time < 6000 ? new int[]{-3, 0} : time == 6000 ? new int[]{0, 0} : new int[]{-3, -1};
            PidWindow.Frame frame = window.collect(time, origin.pid, 551112,
                    Collections.singletonMap(773333, 884444),
                    pid -> pid == origin.pid ? new int[]{0, 0} : pair, () -> origin);
            engine.acceptPids("private-pid-subject", time, frame);
        }
        engine.acceptPids("private-pid-subject", 12000, window.unavailable(12000, "private-unavailable-reason"));
        return engine;
    }

    private void pidHistory() {
        Engine.Snapshot snapshot = pidEngine().snapshot(12000);
        check(snapshot.findings.size() == 1 && snapshot.findings.get(0).earlierPid != null, "actual PID episode chain exists");
        String text = point(113, snapshot, 12000);
        check(text.contains("历史记录：1 条（RED 1 条，YELLOW 0 条）；累计触发：2 次"), "PID top-level total does not double count history chain");
        check(text.contains("持续同一段不按每次复核重复累计"), "PID confirmations not per-read count");
        check(text.contains("UNAVAILABLE") && text.contains("不能解释为恢复正常"), "unavailable after historical alert not recovery");
        check(text.contains("仍需核实成因和身份") && text.contains("不能单凭此项确认所属程序"), "confirmed contradiction not confirmed identity");
        check(text.contains("该样本 PID 窗口复核命中数（streak=0"), "PID unavailable counter reset represented");
        for (String secret : Arrays.asList("551111", "551112", "662222", "773333", "884444", "private-", "PID=", "pidfd/kill=")) {
            check(!text.contains(secret), "PID dynamic identity omitted " + secret);
        }
    }

    private String sessionReport(Engine.Snapshot snapshot) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        SessionReport.write(output, book, snapshot, "阿飞检测 · 本轮报告");
        return new String(output.toByteArray(), StandardCharsets.UTF_8);
    }

    private void integration() throws IOException {
        Engine.Snapshot snapshot = pidEngine().snapshot(12000);
        String report = sessionReport(snapshot);
        check(report.contains("\n[interpretation]\n") && report.contains("\n[findings]\n")
                && report.contains("\n[samples]\n"), "extended report preserves machine-readable sections");
        check(report.contains("state=STOPPED") && report.contains("截至停止时的留存状态"), "stopped report not live");
        for (String secret : Arrays.asList("551111", "551112", "662222", "773333", "884444", "private-", "PID=", "pidfd/kill=")) {
            check(!report.contains(secret), "redacted report does not leak " + secret);
        }
        String printed = DetectionPrint.render(book, snapshot, 12000, "已停止", rule -> "可见原因", finding -> "可见历史");
        check(printed.contains("[检测归属说明]") && printed.contains("第 113 项"), "print includes attribution section");
        for (int number : new int[]{106, 111, 113, 34}) {
            check(printed.split("\n#" + number + " ", -1).length == 2, "original point delimiter remains unique " + number);
        }
        check(printed.indexOf("第 113 项") < printed.indexOf("\n#113 "), "summary distinct from raw point list");
        check(!report.contains("5088") && !report.contains("2426") && !report.contains("1514"), "no hardcoded user report counts");
    }
}
