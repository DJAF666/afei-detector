package local.maple.monitor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 每轮前台会话按主体隔离读数。时间使用前台累计毫秒，不使用可回拨的墙钟。 */
final class Engine {
    static final int UNKNOWN = 0, VALID = 1, EVENT = 2;
    static final int SECONDS = 30;
    static final long WARMUP_MS = 5000;
    static final long FRESH_MS = 3000;

    enum State { WAITING, UNAVAILABLE, CLEAR, OBSERVED }

    static final class Reading {
        final State state;
        final String detail;
        private final String discriminator;
        private Reading(State state, String detail, String discriminator) {
            this.state = state;
            this.detail = detail;
            this.discriminator = discriminator;
        }
        static Reading of(boolean hit, String detail) { return of(hit, detail, ""); }
        // 仅稳定的对象标识可作区分值；读数中的数量、耗时等浮动信息不能用作键。
        static Reading of(boolean hit, String detail, String discriminator) {
            if (detail == null || detail.trim().isEmpty()) return missing("NO_EVIDENCE");
            return new Reading(hit ? State.OBSERVED : State.CLEAR, detail, hit ? discriminator : "");
        }
        static Reading missing(String reason) { return new Reading(State.UNAVAILABLE, reason, ""); }
        static Reading waiting(String reason) { return new Reading(State.WAITING, reason, ""); }
        boolean valid() { return state == State.CLEAR || state == State.OBSERVED; }
    }

    /** 进程重启后即使 PID 被复用，也不能继承旧进程的有效样本。 */
    static String identity(int pid, int uid, long startedAt) {
        if (pid <= 0 || uid < 0 || startedAt < 0) throw new IllegalArgumentException("Invalid subject");
        return pid + ":" + uid + ":" + startedAt;
    }

    private static final class Track {
        final Map<Integer, Sample> latest = new LinkedHashMap<>();
        final Map<Integer, Long> reported = new HashMap<>();
    }

    static final class Sample {
        final RuleBook.Rule rule;
        final Reading value;
        final int count;
        final long time, gap;
        Sample(RuleBook.Rule rule, Reading value, int count, long time, long gap) {
            this.rule = rule;
            this.value = value;
            this.count = count;
            this.time = time;
            this.gap = gap;
        }
        boolean fresh(long now) { return now >= time && now - time <= gap; }
    }

    static final class Finding {
        final String key;
        final Sample sample;
        final long first, last, times;
        final int grade;
        final List<Integer> partners;
        final List<Sample> corroboration;
        Finding(String key, Finding prior, Sample next, List<Sample> peers) {
            this.key = key;
            this.first = prior == null ? next.time : prior.first;
            this.last = prior == null ? next.time : Math.max(prior.last, next.time);
            this.grade = prior == null ? next.rule.grade : Math.max(prior.grade, next.rule.grade);
            this.times = prior == null ? 1 : prior.times + (next.time > prior.last && prior.times < Long.MAX_VALUE ? 1 : 0);
            boolean keepStronger = prior != null && prior.grade > next.rule.grade;
            this.sample = keepStronger ? prior.sample : next;
            this.corroboration = keepStronger ? prior.corroboration : peers;
            List<Integer> ids = new ArrayList<>(corroboration.size());
            for (Sample peer : corroboration) ids.add(peer.rule.number);
            this.partners = Collections.unmodifiableList(ids);
        }
    }

    static final class Snapshot {
        final long time, triggers, lastValid;
        final int[] seconds;
        final int valid;
        final Map<Integer, Sample> samples;
        final List<Finding> findings;
        Snapshot(Engine engine, long now) {
            time = now;
            lastValid = engine.lastValid;
            samples = engine.latestByRule();
            List<Finding> ordered = new ArrayList<>(engine.log.values());
            ordered.sort((a, b) -> Integer.compare(b.grade, a.grade));
            findings = Collections.unmodifiableList(ordered);
            long total = 0;
            for (Finding f : findings) total += f.times;
            triggers = total;
            seconds = engine.strip(now);
            int active = 0;
            for (Sample s : samples.values()) {
                if (s.value.valid() && s.fresh(now) && !s.rule.mode.equals("inventory")) active++;
            }
            valid = active;
        }
        boolean fresh(long now) {
            return lastValid >= 0 && now >= lastValid && now - lastValid <= FRESH_MS && valid > 0;
        }
    }

    private final RuleBook book;
    private final Map<String, Track> tracks = new LinkedHashMap<>();
    private final Map<String, Finding> log = new LinkedHashMap<>();
    private final long[] stamps = new long[SECONDS];
    private final int[] history = new int[SECONDS];
    private long lastValid = -1;

    Engine(RuleBook book) {
        this.book = book;
        java.util.Arrays.fill(stamps, -1L);
    }

    /** 会话切换时同步清空证据、去重记录和采样带，避免旧结果出现在下一轮。 */
    void reset() {
        interrupt();
        log.clear();
        java.util.Arrays.fill(stamps, -1L);
        java.util.Arrays.fill(history, UNKNOWN);
    }

    void interrupt() {
        tracks.clear();
        lastValid = -1;
    }

    // 覆盖率按规则而非主体数统计，界面展示每项最后收到的读数，绝不用于跨主体判定。
    private Map<Integer, Sample> latestByRule() {
        Map<Integer, Sample> result = new LinkedHashMap<>();
        for (Track track : tracks.values()) {
            for (Sample sample : track.latest.values()) {
                Sample prior = result.get(sample.rule.number);
                if (prior == null || sample.time >= prior.time) result.put(sample.rule.number, sample);
            }
        }
        return Collections.unmodifiableMap(result);
    }

    void accept(long now, Map<Integer, Reading> frame, long sourceSlack) {
        accept("self", now, frame, sourceSlack);
    }

    /** frame 仅含该主体本轮到期项目。未到期不清零，不可用和未命中均中断连续计数。 */
    void accept(String subject, long now, Map<Integer, Reading> frame, long sourceSlack) {
        if (now < 0 || subject == null || subject.isEmpty()) throw new IllegalArgumentException("Invalid observation");
        Track track = tracks.computeIfAbsent(subject, ignored -> new Track());
        boolean accepted = false;
        for (Map.Entry<Integer, Reading> entry : frame.entrySet()) {
            RuleBook.Rule rule = book.rules.get(entry.getKey());
            if (rule == null || !rule.enabled()) throw new IllegalArgumentException("Unbound rule " + entry.getKey());
            Sample old = track.latest.get(rule.number);
            if (old != null && now <= old.time) continue;
            Reading value = entry.getValue();
            int count = 0;
            if (value.state == State.OBSERVED && !rule.mode.equals("inventory")) {
                boolean same = old != null && old.fresh(now) && old.value.discriminator.equals(value.discriminator);
                count = same ? Math.min(1_000_000, old.count + 1) : 1;
            }
            track.latest.put(rule.number, new Sample(rule, value, count, now, rule.gap(sourceSlack)));
            if (value.valid() && !rule.mode.equals("inventory")) accepted = true;
        }
        if (!accepted) return;
        lastValid = Math.max(lastValid, now);
        int mark = VALID;
        for (Sample s : track.latest.values()) {
            if (s.count < s.rule.rounds || !s.fresh(now)) continue;
            Long seen = track.reported.get(s.rule.number);
            if (seen != null && seen == s.time) continue;
            List<Sample> peers = partnersFor(track, s, now);
            if (s.rule.paired && peers.isEmpty()) continue;
            track.reported.put(s.rule.number, s.time);
            if (record(subject, s, peers)) mark = EVENT;
        }
        remember(now, mark);
    }

    // 仅冻结本次确认时的佐证；后续失效或新增的读数不能改写已发给页面的快照。
    private List<Sample> partnersFor(Track track, Sample sample, long now) {
        if (!sample.rule.paired) return Collections.emptyList();
        String allowed = book.partners.get(sample.rule.family);
        List<Sample> matches = new ArrayList<>();
        for (Sample other : track.latest.values()) {
            if (other != sample && other.count >= 2 && other.fresh(now) && allowed.contains(other.rule.family)) {
                matches.add(other);
            }
        }
        return Collections.unmodifiableList(matches);
    }

    // 多条规则可使用同一个系统读数；同一时间的同源证据只累计一次。
    private static String key(Sample s) {
        switch (s.rule.number) {
            case 3: case 11: case 19: case 21: return "tracer";
            case 1: case 23: return "thread";
            case 29: case 96: return "module";
            case 72: case 82: return "handler";
            case 73: case 84: return "stacks";
            default: return s.rule.id;
        }
    }

    private boolean record(String subject, Sample s, List<Sample> partners) {
        String k = subject + '/' + key(s) + '/' + s.value.discriminator;
        Finding prior = log.get(k);
        if (prior != null && s.time <= prior.last && s.rule.grade <= prior.grade) return false;
        log.put(k, new Finding(k, prior, s, partners));
        return true;
    }

    private void remember(long time, int value) {
        long second = time / 1000;
        int i = (int) (second % SECONDS);
        if (second < stamps[i]) return;
        history[i] = stamps[i] == second ? Math.max(history[i], value) : value;
        stamps[i] = second;
    }

    private int[] strip(long time) {
        int[] values = new int[SECONDS];
        for (int i = 0; i < SECONDS; i++) {
            long s = time / 1000 - SECONDS + i + 1;
            if (s >= 0 && stamps[(int) (s % SECONDS)] == s) values[i] = history[(int) (s % SECONDS)];
        }
        return values;
    }

    Snapshot snapshot(long time) { return new Snapshot(this, time); }
}
