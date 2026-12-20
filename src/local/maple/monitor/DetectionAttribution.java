package local.maple.monitor;

/** 只解释冻结状态与证据范围，不读取或导出原始读数和动态身份字段。 */
final class DetectionAttribution {
    private static final int JIT = 34;

    private DetectionAttribution() {}

    static boolean supports(int number) {
        return number == GpuWindows.SF || number == GpuWindows.GPU
                || number == ProcessStatusReport.PIDFD || number == JIT;
    }

    static String boundary(int number) {
        switch (number) {
            case GpuWindows.SF:
                return "排除自身后比较同一 KGSL 槽的完成速率和 SOP 变化速率，仅反映渲染特征，不确认槽位所属进程。"
                        + "可能与绘制活动相关，但不能据此认定当前辅助寄生在 SF 中，也不能确定其 PID、包名、SO 或代码位置。";
            case GpuWindows.GPU:
                return "排除自身后核对同一 KGSL 槽的完成速率特征，并排除本窗口 SF 特征。"
                        + "这不是辅助 PID、包名或模块的身份对应；可能与绘制活动相关，但未确认属于当前辅助。";
            case ProcessStatusReport.PIDFD:
                return "历史确认仅表示 PID 存在性接口矛盾达到检测规则，仍需核实成因和身份。"
                        + "即使详情中含被测 PID，也只标识接口复核对象，不能单凭此项确认所属程序或断言辅助隐藏了进程。";
            case JIT:
                return "范围仅为执行检测的本进程（阿飞检测）的非标准命名可执行 JIT 段。"
                        + "它不是辅助或游戏进程的直接证据；是否形成历史记录取决于确认规则及佐证，不能把观察计数当作辅助泄露次数。";
            default: return "";
        }
    }

    static String report(RuleBook book, Engine.Snapshot snapshot, long now) {
        StringBuilder out = new StringBuilder("检测归属说明（仅限第 106、111、113、34 项）\n");
        Totals rendering = totals(snapshot, GpuWindows.SF, GpuWindows.GPU);
        Totals processes = totals(snapshot, ProcessStatusReport.PIDFD);
        Totals jit = totals(snapshot, JIT);
        out.append("这四项的历史汇总：渲染类 ").append(rendering.records).append(" 条，累计 ")
                .append(rendering.times).append(" 次命中特征窗口；PID 接口矛盾 ").append(processes.records)
                .append(" 条，累计 ").append(processes.times).append(" 次矛盾段确认；本进程 JIT ")
                .append(jit.records).append(" 条，累计 ").append(jit.times).append(" 次历史触发。\n")
                .append("记录条数、窗口触发次数和复核次数均不等于辅助实例数；零条记录也不证明未采样项或受限项正常。\n")
                .append("准确结论：这些检测点没有建立信号与当前辅助之间的身份对应关系，")
                .append("不能据此确认辅助的具体进程、包名、SO 或代码位置。当前状态与历史记录分别如下。\n");
        for (int number : new int[]{GpuWindows.SF, GpuWindows.GPU, ProcessStatusReport.PIDFD, JIT}) {
            out.append('\n').append(point(book.rules.get(number), snapshot, now));
        }
        return out.toString();
    }

    static String point(RuleBook.Rule rule, Engine.Snapshot snapshot, long now) {
        if (rule == null || !supports(rule.number)) return "";
        Totals history = totals(snapshot, rule.number);
        StringBuilder out = new StringBuilder("第 ").append(rule.number).append(" 项 · ").append(rule.title).append('\n');
        out.append("历史记录：").append(history.records).append(" 条（RED ").append(history.red)
                .append(" 条，YELLOW ").append(history.yellow).append(" 条）；累计触发：")
                .append(history.times).append(" 次。\n");
        out.append(historyMeaning(rule.number)).append('\n');
        if (history.records == 0) out.append("本点没有独立历史记录；不等于未观察到信号或已确认正常。\n");
        Engine.Sample sample = snapshot.samples.get(rule.number);
        out.append("最新留存采样：").append(state(sample, now)).append('\n');
        if (sample != null) {
            out.append("采样时刻：本轮 +").append(sample.time).append(" ms；快照观察时刻：+").append(now).append(" ms。\n");
            out.append(counter(rule.number, sample.count, rule.rounds)).append('\n');
        }
        out.append("检测范围：").append(rule.scope).append('\n');
        out.append("归属限制：").append(boundary(rule.number)).append('\n');
        return out.toString();
    }

    private static String historyMeaning(int number) {
        if (number == GpuWindows.SF || number == GpuWindows.GPU) {
            return "累计触发按已记录的命中特征窗口计数，不是独立目标或进程数量；最后未命中不会抹去历史。";
        }
        if (number == ProcessStatusReport.PIDFD) {
            return "累计触发按矛盾段达到确认条件的次数计数，持续同一段不按每次复核重复累计；历史确认不等于身份确认。";
        }
        return "累计触发仅指已形成的历史记录触发次数；当前连续观察计数单列，不是告警次数。";
    }

    private static String counter(int number, int count, int required) {
        String label = number == GpuWindows.SF || number == GpuWindows.GPU
                ? "窗口确认计数" : number == ProcessStatusReport.PIDFD ? "该样本 PID 窗口复核命中数" : "连续观察样本数";
        String explanation = number == GpuWindows.SF || number == GpuWindows.GPU
                ? "命中窗口按规则门槛记录，不是整轮连续采样次数或历史告警次数"
                : "不是历史告警次数；达到次数门槛也不能单独证明身份或全部确认条件已满足";
        return label + "（streak=" + count + "；规则次数要求=" + required + "）：" + explanation + "。";
    }

    private static String state(Engine.Sample sample, long now) {
        if (sample == null) return "NOT_SAMPLED · 尚未采样，无法判定当前状态；历史记录仍单独保留。";
        if (!sample.fresh(now)) return "EXPIRED · 留存读数已过期或不在当前时间范围（原状态 "
                + sample.value.state.name() + "），不能代表当前状态或解释为恢复正常。";
        switch (sample.value.state) {
            case CLEAR: return "CLEAR · 该次采样未触发，不代表历史不存在，也不证明整台设备正常。";
            case OBSERVED: return "OBSERVED · 该次采样存在观察信号；是否形成独立历史记录见上方统计，不直接表示辅助身份已确认。";
            case UNAVAILABLE: return "UNAVAILABLE · 该次采样受限或不可用，不能解释为恢复正常。";
            case WAITING: return "WAITING · 正在等待有效样本或完整窗口，不能判定正常或异常。";
            default: throw new AssertionError(sample.value.state);
        }
    }

    private static Totals totals(Engine.Snapshot snapshot, int... numbers) {
        Totals result = new Totals();
        // 顶层 times 已包含 PID 历史段，不能再遍历 earlierPid 重复求和。
        for (Engine.Finding finding : snapshot.findings) {
            for (int number : numbers) {
                if (finding.sample.rule.number != number) continue;
                result.add(finding);
                break;
            }
        }
        return result;
    }

    private static final class Totals {
        int records, red, yellow;
        long times;

        void add(Engine.Finding finding) {
            records++;
            if (finding.grade == RuleBook.ALERT) red++;
            else yellow++;
            times = Long.MAX_VALUE - times < finding.times ? Long.MAX_VALUE : times + finding.times;
        }
    }
}
