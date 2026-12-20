package local.maple.monitor;

import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;

/** 共享格式器的确定性回归，不把格式测试当作 Android 下载目录实测。 */
final class DetectionPrintTest {
    private final RuleBook book;
    private int assertions;

    private DetectionPrintTest(RuleBook book) { this.book = book; }

    static int run(RuleBook book) throws IOException {
        DetectionPrintTest suite = new DetectionPrintTest(book);
        suite.catalog();
        suite.states();
        suite.history();
        suite.sameSourceGrades();
        suite.textAndFreeze();
        return suite.assertions;
    }

    private void check(boolean passed, String name) {
        if (!passed) throw new AssertionError("detection print: " + name);
        assertions++;
    }

    private String render(Engine.Snapshot snapshot, long now) {
        return DetectionPrint.render(book, snapshot, now, "检测中", rule -> {
            Engine.Sample sample = snapshot.samples.get(rule.number);
            return sample == null ? "" : sample.value.detail;
        }, finding -> "已确认依据：" + finding.sample.value.detail);
    }

    private static void feed(Engine engine, long now, int number, Engine.Reading reading) {
        engine.accept(now, Collections.singletonMap(number, reading), 0);
    }

    private static String point(String text, int number) {
        int start = text.indexOf("\n#" + number + " ");
        if (start < 0) throw new AssertionError("missing print point " + number);
        int end = text.indexOf("\n#", start + 1);
        if (end < 0) end = text.indexOf("\n[本轮已确认历史记录]", start);
        return text.substring(start, end);
    }

    private void catalog() {
        String text = render(new Engine(book).snapshot(0), 0);
        check(text.startsWith("阿飞检测 · 检测打印\n"), "Chinese product title");
        check(text.contains("不是“保存本轮报告”的脱敏摘要"), "detailed boundary explicit");
        check(text.contains("检测点总数：115"), "complete catalog count");
        for (RuleBook.Rule rule : book.rules.values()) {
            String row = point(text, rule.number);
            check(row.contains(rule.title) && row.contains("范围（非本次原因）：" + rule.scope), "point " + rule.number);
        }
        check(point(text, 2).contains("未接入（目录项）") && point(text, 2).contains("本轮没有检测结论"), "catalog not clear");
        check(point(text, 15).contains("未接入实时检测（离线窗口）"), "offline not clear");
        check(point(text, 3).contains("尚未采样") && point(text, 3).contains("不能判定正常或异常"), "unsampled not clear");
        check(text.contains("本轮暂无已确认记录；这不等于所有检测点正常"), "zero records not universal clear");
    }

    private void states() {
        Engine engine = new Engine(book);
        feed(engine, 100, 3, Engine.Reading.waiting("BASELINE:尚缺窗口"));
        check(point(render(engine.snapshot(100), 100), 3).contains("等待有效样本"), "waiting distinct");
        feed(engine, 200, 3, Engine.Reading.missing("ACCESS:权限受限"));
        String unavailable = point(render(engine.snapshot(200), 200), 3);
        check(unavailable.contains("读取受限或不可用") && unavailable.contains("ACCESS:权限受限"), "unavailable reason preserved");
        feed(engine, 300, 3, Engine.Reading.of(false, "当前读数=0"));
        check(point(render(engine.snapshot(300), 300), 3).contains("当前未触发（仅限已采样范围）"), "clear scoped");
        check(point(render(engine.snapshot(300), 2800), 3).contains("当前未触发"), "fresh boundary inclusive");
        String stale = point(render(engine.snapshot(300), 2801), 3);
        check(stale.contains("读数已过期") && stale.contains("当前读数=0") && stale.contains("不能代表当前结果"), "stale preserves prior reason");
        feed(engine, 400, 3, Engine.Reading.of(true, "第一次信号"));
        check(point(render(engine.snapshot(400), 400), 3).contains("观察到信号（确认情况以历史记录为准）"), "signal does not invent confirmation");
        RuleBook.Rule inventory = book.rules.values().stream().filter(rule -> rule.mode.equals("inventory")).findFirst().get();
        feed(engine, 500, inventory.number, Engine.Reading.of(true, "环境值"));
        check(point(render(engine.snapshot(500), 500), inventory.number).contains("环境信息（不作异常判定）"), "inventory not finding");
    }

    private void history() {
        Engine engine = new Engine(book);
        feed(engine, 100, 3, Engine.Reading.of(true, "已确认读数", "private-object-marker"));
        feed(engine, 200, 3, Engine.Reading.of(true, "已确认读数", "private-object-marker"));
        String confirmed = render(engine.snapshot(200), 200);
        check(point(confirmed, 3).contains("已确认信号（详见历史记录）"), "confirmed sample not pending");
        check(confirmed.contains("已确认记录：1") && confirmed.contains("记录 1 · #3"), "finding output");
        check(!confirmed.contains("private-object-marker") && !confirmed.contains("self/tracer"), "internal keys excluded");
        feed(engine, 300, 3, Engine.Reading.of(false, "当前已恢复"));
        String recovered = render(engine.snapshot(300), 300);
        check(point(recovered, 3).contains("当前未触发"), "current clear after finding");
        check(recovered.contains("[本轮已确认历史记录]\n\n记录 1") && recovered.contains("已确认依据：已确认读数"), "history retains evidence");
        check(recovered.contains("历史记录不表示当前仍命中"), "history boundary explicit");
    }

    private void textAndFreeze() {
        Engine engine = new Engine(book);
        String original = "中文原因\r\n#999 不是检测点\r[分区]\t值=\"甲&乙\"";
        feed(engine, 100, 3, Engine.Reading.of(false, original));
        Engine.Snapshot frozen = engine.snapshot(100);
        String before = render(frozen, 100);
        check(before.contains("  中文原因\n  #999 不是检测点\n  [分区]\t值=\"甲&乙\""), "multiline details indented");
        check(!before.contains("\r"), "stable LF newlines");
        check(before.equals(new String(before.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8)), "UTF8 roundtrip");
        feed(engine, 200, 3, Engine.Reading.of(true, "后续样本"));
        check(before.equals(render(frozen, 100)), "frozen snapshot unchanged by newer samples");
        String absent = DetectionPrint.render(book, frozen, 100, "已停止", rule -> null, finding -> null);
        check(absent.contains("运行状态：已停止") && point(absent, 3).contains("缺少原因文本"), "phase and missing reason honest");
        String blank = DetectionPrint.render(book, frozen, 100, "检测中", rule -> "  ", finding -> "");
        check(point(blank, 3).contains("缺少原因文本；不能据此判定正常"), "blank not silently normal");
    }

    private void sameSourceGrades() throws IOException {
        RuleBook fixture = new RuleBook(new FileInputStream("assets/rules.tsv"), new FileInputStream("assets/families.tsv"));
        RuleBook.Rule weak = fixture.rules.get(96);
        // 当前矩阵的同源项同等级；只在独立测试副本降低等级，覆盖真实 Engine 的保留强证据分支。
        fixture.rules.put(96, new RuleBook.Rule(new String[]{Integer.toString(weak.number), weak.id, weak.title,
                weak.source, Long.toString(weak.period), weak.family, Integer.toString(weak.rounds), "YELLOW",
                weak.paired ? "1" : "0", weak.mode, weak.scope, "", Long.toString(weak.collectorPeriod)}));
        Engine engine = new Engine(fixture);
        feed(engine, 100, 29, Engine.Reading.of(true, "较强历史证据"));
        feed(engine, 200, 96, Engine.Reading.of(true, "后续同源信号"));
        Engine.Snapshot snapshot = engine.snapshot(200);
        check(snapshot.findings.size() == 1 && snapshot.findings.get(0).times == 2, "same source truly merged by engine");
        Engine.Finding finding = snapshot.findings.get(0);
        check(finding.grade == RuleBook.ALERT && finding.sample.rule.number == 29
                && snapshot.samples.get(96).count >= weak.rounds, "weaker confirmed signal keeps stronger sample");
        String text = render(snapshot, 200);
        String current = point(text, 96);
        check(current.contains("确认情况以历史记录为准") && !current.contains("尚未确认"), "merged sample not falsely pending");
        check(text.contains("已确认依据：较强历史证据") && current.contains("后续同源信号"), "both retained evidence and latest reason printed");
    }
}
