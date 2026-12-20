package local.maple.monitor;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;

/** 只导出冻结的规则状态和确认信息，不复制携带进程标识、文件名等内容的键或原始读数。 */
final class SessionReport {
    private SessionReport() {}

    /** 按 UTF-8 写入停止时的快照。调用方负责关闭目标并处理关闭时的写入错误。 */
    static void write(OutputStream target, RuleBook book, Engine.Snapshot snapshot, String intro) throws IOException {
        Writer out = new BufferedWriter(new OutputStreamWriter(target, StandardCharsets.UTF_8));
        out.write(intro + "\nformat=local.maple.monitor/1\nstate=STOPPED\n");
        out.write("elapsedMs=" + snapshot.time + "\nfresh=" + snapshot.fresh(snapshot.time) + "\n");
        out.write("valid=" + snapshot.valid + "/" + book.checks + "\ninventory=" + book.inventories
                + "\noffline=" + book.windows + "\ncatalog="
                + (book.rules.size() - book.checks - book.inventories - book.windows) + "\n");
        boolean measured = snapshot.lastValid >= 0 || !snapshot.findings.isEmpty();
        out.write("findings=" + (measured ? snapshot.findings.size() : "UNKNOWN")
                + "\ntriggers=" + (measured ? snapshot.triggers : "UNKNOWN") + "\n");
        out.write("\n[interpretation]\n" + DetectionAttribution.report(book, snapshot, snapshot.time));
        out.write("\n报告已停止；以下是截至停止时的留存状态，不代表导出后的实时状态。"
                + "本报告省略原始读数和动态身份标识，不能据此确认辅助的具体进程、SO 或代码位置。\n");
        out.write("\n[findings]\nnumber\tlevel\tfirstMs\tlastMs\ttimes\tevidenceMs\tpeers(number:ms:count)\ttitle\n");
        for (Engine.Finding finding : snapshot.findings) writeFinding(out, finding);
        out.write("\n[samples]\nnumber\tid\tsource\tmode\tstate\tsampleMs\tstreak\tscope\n");
        for (RuleBook.Rule rule : book.rules.values()) {
            if (rule.enabled()) writeSample(out, rule, snapshot);
        }
        out.flush();
    }

    private static void writeFinding(Writer out, Engine.Finding finding) throws IOException {
        Engine.Sample fact = finding.sample;
        String level = finding.grade == RuleBook.ALERT ? "RED" : "YELLOW";
        StringBuilder peers = new StringBuilder();
        for (Engine.Sample peer : finding.corroboration) {
            if (peers.length() > 0) peers.append(',');
            peers.append(peer.rule.number).append(':').append(peer.time).append(':').append(peer.count);
        }
        out.write(fact.rule.number + "\t" + level + "\t" + finding.first + "\t" + finding.last + "\t"
                + finding.times + "\t" + fact.time + "\t" + peers + "\t" + fact.rule.title + "\n");
    }

    private static void writeSample(Writer out, RuleBook.Rule rule, Engine.Snapshot snapshot) throws IOException {
        Engine.Sample sample = snapshot.samples.get(rule.number);
        String state;
        if (sample == null) state = "NOT_SAMPLED";
        else if (!sample.fresh(snapshot.time)) state = "EXPIRED";
        else if (sample.value.valid() && rule.mode.equals("inventory")) state = "INVENTORY";
        else state = sample.value.state.name();
        String count = sample != null && state.equals("OBSERVED") ? Integer.toString(sample.count) : "";
        out.write(rule.number + "\t" + rule.id + "\t" + rule.source + "\t" + rule.mode + "\t" + state
                + "\t" + (sample == null ? "" : sample.time) + "\t" + count + "\t" + rule.scope + "\n");
    }
}
