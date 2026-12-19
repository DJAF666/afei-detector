package local.maple.monitor;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** 一次绘制共享同一份前台时钟与引擎快照，避免来源统计和判定跨轮次。 */
final class MonitorState {
    final Session.Mode mode;
    final Engine.Snapshot snapshot;
    final long now;
    final int sources, valid, limited;
    final boolean observed, fresh;

    static MonitorState capture(Session session) {
        Session.Mode mode;
        Engine.Snapshot snapshot;
        long now;
        synchronized (session) {
            mode = session.mode();
            snapshot = session.snapshot();
            now = session.age();
        }
        return new MonitorState(mode, snapshot, now);
    }

    private MonitorState(Session.Mode mode, Engine.Snapshot snapshot, long now) {
        this.mode = mode;
        this.snapshot = snapshot;
        this.now = now;
        Set<String> readable = new HashSet<>();
        int checks = 0, blocked = 0;
        boolean signal = false;
        for (Engine.Sample sample : snapshot.samples.values()) {
            if (!sample.fresh(now)) continue;
            Engine.Reading value = sample.value;
            if (value.valid()) readable.add(sample.rule.source);
            if (sample.rule.mode.equals("inventory")) continue;
            if (value.valid()) checks++;
            if (value.state == Engine.State.UNAVAILABLE) blocked++;
            if (value.state == Engine.State.OBSERVED) signal = true;
        }
        sources = readable.size();
        valid = checks;
        limited = blocked;
        observed = signal;
        fresh = snapshot.fresh(now) && checks > 0;
    }

    boolean warmingUp() {
        return mode == Session.Mode.ACTIVE && (now < Engine.WARMUP_MS || snapshot.samples.isEmpty()
                && now - snapshot.time < Engine.WARMUP_MS);
    }

    static String clock(long millis) {
        long seconds = millis / 1000;
        return String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
    }
}
