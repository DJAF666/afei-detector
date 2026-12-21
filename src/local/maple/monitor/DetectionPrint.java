package local.maple.monitor;

import java.util.function.Function;

/** 点击时冻结的详细打印；不改变停止后脱敏报告的格式和导出边界。 */
final class DetectionPrint {
    private DetectionPrint() {}

    /** 回调必须只读取传入快照；返回值由调用方按 UTF-8 写入并处理关闭失败。 */
    static String render(RuleBook book, Engine.Snapshot snapshot, long now, String phase,
            Function<RuleBook.Rule, String> reasons, Function<Engine.Finding, String> findings) {
        StringBuilder out = new StringBuilder("阿飞检测 · 检测打印\n");
        out.append("本文件含检测原因和详情，不是“保存本轮报告”的脱敏摘要。\n")
                .append("这是点击打印时的冻结快照，后续采样不会改写本文件。\n")
                .append("运行状态：").append(phase).append('\n')
                .append("本轮经过：").append(now).append(" ms\n")
                .append("检测点总数：").append(book.rules.size()).append('\n')
                .append("已确认记录：").append(snapshot.findings.size()).append('\n')
                .append("历史记录不表示当前仍命中；未触发也不表示未接入或受限项正常。\n\n")
                .append("[检测归属说明]\n")
                .append(DetectionAttribution.report(book, snapshot, now))
                .append("\n[检测点与当前结果]\n");
        for (RuleBook.Rule rule : book.rules.values()) writePoint(out, rule, snapshot, now, reasons);
        writeFindings(out, snapshot, findings);
        return out.toString();
    }

    private static void writePoint(StringBuilder out, RuleBook.Rule rule, Engine.Snapshot snapshot,
            long now, Function<RuleBook.Rule, String> reasons) {
        Engine.Sample sample = snapshot.samples.get(rule.number);
        out.append('\n').append('#').append(rule.number).append(' ').append(rule.title).append('\n');
        out.append("结果：").append(status(rule, sample, snapshot, now)).append('\n');
        out.append("范围（非本次原因）：").append(rule.scope).append('\n');
        if (sample != null) out.append("采样时刻：本轮 +").append(sample.time).append(" ms\n");
        out.append("原因与依据：\n");
        if (!rule.enabled()) {
            detail(out, rule.mode.equals("window") ? "仅有离线窗口规则，未接入本轮实时采集。"
                    : "仅登记检测点，尚未接入本地采集；本轮没有检测结论。");
        } else if (sample == null) {
            detail(out, "本轮尚无该检测点的样本，不能判定正常或异常。");
        } else {
            if (!sample.fresh(now)) detail(out, "读数已过期；以下仅为上次读数说明，不能代表当前结果。");
            detail(out, reasons.apply(rule));
        }
    }

    private static String status(RuleBook.Rule rule, Engine.Sample sample, Engine.Snapshot snapshot, long now) {
        if (!rule.enabled()) return rule.mode.equals("window") ? "未接入实时检测（离线窗口）" : "未接入（目录项）";
        if (sample == null) return "尚未采样";
        if (!sample.fresh(now)) return "读数已过期";
        if (sample.value.valid() && rule.mode.equals("inventory")) return "环境信息（不作异常判定）";
        switch (sample.value.state) {
            case WAITING: return "等待有效样本";
            case UNAVAILABLE: return "读取受限或不可用";
            case CLEAR: return "当前未触发（仅限已采样范围）";
            case OBSERVED: return confirmed(snapshot, sample) ? "已确认信号（详见历史记录）"
                    : "观察到信号（确认情况以历史记录为准）";
            default: throw new AssertionError(sample.value.state);
        }
    }

    private static boolean confirmed(Engine.Snapshot snapshot, Engine.Sample sample) {
        if (sample.process != null) return sample.process.confirmed;
        if (sample.cross != null) return true;
        // 同源记录可能保留另一检测点的较强证据；找不到同一对象不能证明尚未确认。
        for (Engine.Finding finding : snapshot.findings) {
            if (finding.sample == sample) return true;
        }
        return false;
    }

    private static void writeFindings(StringBuilder out, Engine.Snapshot snapshot,
            Function<Engine.Finding, String> findings) {
        out.append("\n[本轮已确认历史记录]\n");
        if (snapshot.findings.isEmpty()) {
            out.append("本轮暂无已确认记录；这不等于所有检测点正常。\n");
            return;
        }
        int index = 0;
        for (Engine.Finding finding : snapshot.findings) {
            out.append('\n').append("记录 ").append(++index).append(" · #")
                    .append(finding.sample.rule.number).append(' ').append(finding.sample.rule.title).append('\n');
            out.append("首次：+").append(finding.first).append(" ms；最近：+").append(finding.last)
                    .append(" ms；次数：").append(finding.times).append('\n');
            detail(out, findings.apply(finding));
        }
    }

    private static void detail(StringBuilder out, String text) {
        if (text == null || text.trim().isEmpty()) text = "缺少原因文本；不能据此判定正常。";
        // 多行读数始终缩进，避免读数中的换行被误认成另一个检测点或报告分区。
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        out.append("  ").append(normalized.replace("\n", "\n  ")).append('\n');
    }
}
