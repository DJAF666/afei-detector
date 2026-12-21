package local.maple.monitor;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** 应用与离线回归使用同一份规则表；声明项不得充当成功采样。 */
final class RuleBook {
    static final int WATCH = 1;
    static final int ALERT = 2;
    final Map<Integer, Rule> rules = new LinkedHashMap<>();
    final Map<String, String> partners = new LinkedHashMap<>();
    final Map<String, Long> periods = new LinkedHashMap<>();
    int checks;
    int inventories;
    int windows;

    static final class Rule {
        final int number, rounds, grade;
        // 声明周期参与连续性判定，采集器周期才决定调度；两者并不总是相同。
        final long period, collectorPeriod;
        final String id, title, source, family, mode, scope;
        final boolean paired;

        Rule(String[] cells) {
            number = Integer.parseInt(cells[0]);
            id = cells[1];
            title = cells[2];
            source = cells[3];
            period = Long.parseLong(cells[4]);
            family = cells[5];
            rounds = Integer.parseInt(cells[6]);
            grade = "RED".equals(cells[7]) ? ALERT : WATCH;
            paired = "1".equals(cells[8]);
            mode = cells[9];
            scope = cells[10];
            collectorPeriod = Long.parseLong(cells[12]);
        }

        boolean enabled() {
            return mode.equals("probe") || mode.equals("local") || mode.equals("inventory");
        }

        boolean graphics() { return number == GpuWindows.SF || number == GpuWindows.GPU; }

        // 同一窗口可能有多个对象，不能按单一读数累计或跨对象佐证。
        boolean multiTarget() { return graphics() || number == ProcessStatusReport.PIDFD || number == CrossScan.RULE; }

        long gap(long sourceSlack) {
            // cgroup 成员复核使用独立采样间隔，不能沿用通用矩阵的宽限时间。
            if (number == 14) return 2_500L;
            return Math.max(2 * period + 500, Math.max(0, Math.min(sourceSlack, 30_000)));
        }
    }

    RuleBook(InputStream matrix, InputStream groups) throws IOException {
        try (BufferedReader input = reader(groups); BufferedReader rows = reader(matrix)) {
            input.readLine();
            for (String line; (line = input.readLine()) != null;) {
                String[] f = line.split("\t", -1);
                if (f.length != 3 || partners.put(f[0], f[2]) != null) throw new IOException("Invalid family");
            }
            rows.readLine();
            for (String line; (line = rows.readLine()) != null;) {
                String[] f = line.split("\t", -1);
                if (f.length != 13) throw new IOException("Invalid rule row");
                add(new Rule(f));
            }
        } catch (NumberFormatException ex) {
            throw new IOException("Invalid rule number", ex);
        }
        if (rules.size() != 115 || partners.size() != 16) throw new IOException("Incomplete rule book");
    }

    private void add(Rule r) throws IOException {
        if (!partners.containsKey(r.family) || r.period <= 0 || r.collectorPeriod <= 0
                || r.rounds <= 0 || r.number != rules.size() + 1) {
            throw new IOException("Inconsistent rule " + r.number);
        }
        rules.put(r.number, r);
        if (!r.enabled()) {
            if (r.mode.equals("window")) windows++;
            else if (!r.mode.equals("catalog")) throw new IOException("Unknown rule mode " + r.number);
            return;
        }
        Long prior = periods.put(r.source, r.collectorPeriod);
        if (prior != null && prior != r.collectorPeriod) throw new IOException("Inconsistent source period");
        if (r.mode.equals("inventory")) inventories++;
        else checks++;
    }

    private static BufferedReader reader(InputStream stream) {
        return new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
    }
}
