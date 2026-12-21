package local.maple.monitor;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** 每轮一个实例，按匿名驱动槽隔离历史。计数表示渲染特征，不推断槽位所属进程。 */
final class GpuWindows {
    static final int SF = 106;
    static final int GPU = 111;
    private static final int WINDOW = 10, LIMIT = 100, HEADER = 7, STRIDE = 5;
    private static final int SEQUENCE = 3, OWN_START_MS = 4, OWN_END_MS = 5, LAST_SLOT = 6;
    private static final long NS_PER_MS = 1_000_000L;
    private static final long MIN_NS = 300_000_000L, MAX_NS = 1_000_000_000L;
    private static final long MAX_POLL_NS = 50_000_000L, MAX_PAUSE_NS = 100_000_000L;
    private final Slot[] slots = new Slot[LIMIT];
    private final boolean[] own = new boolean[LIMIT];
    private long lastEnd, lastSequence;
    // 丢弃重放时不覆盖上一条状态，也不能用 null（调度器会停止后续取窗）。
    static final Frame SKIPPED = new Frame(Collections.emptyList(), Engine.Reading.waiting("GPU_GAP"),
            Engine.Reading.waiting("GPU_GAP"), 100);

    static final class Hit {
        final int number, slot;
        final long spanMs;
        final String detail;

        Hit(int number, int slot, long spanNs, double retired, double sop, double median) {
            this.number = number;
            this.slot = slot;
            spanMs = spanNs / 1_000_000L;
            String rates = String.format(Locale.ROOT, "slot=%d, retired/s=%.2f, SOP changes/s=%.2f", slot, retired, sop);
            detail = number == SF ? rates : rates + String.format(Locale.ROOT, ", median(10)=%.2f", median);
        }
    }

    static final class Frame {
        final List<Hit> hits;
        final Engine.Reading sf, gpu;
        final long delayMs;

        Frame(List<Hit> hits, Engine.Reading sf, Engine.Reading gpu, long delayMs) {
            this.hits = Collections.unmodifiableList(hits);
            this.sf = sf;
            this.gpu = gpu;
            this.delayMs = delayMs;
        }
    }

    void reset() {
        Arrays.fill(own, false);
        lastSequence = 0;
        lastEnd = 0;
        breakHistory();
    }

    private void breakHistory() {
        Arrays.fill(slots, null);
    }

    Frame unavailable(String code) {
        breakHistory();
        Engine.Reading missing = Engine.Reading.missing(code);
        return new Frame(Collections.emptyList(), missing, missing, code.equals("GPU_GAP") ? 100 : 3000);
    }

    private static String reason(long error) {
        if (error == -1) return "GPU_UNSUPPORTED";
        if (error == -2) return "GPU_OPEN";
        if (error == -6) return "GPU_PROPERTY";
        if (error == -7) return "GPU_MAP";
        if (error == -4) return "GPU_SELF";
        if (error == -5) return "GPU_GAP";
        return "GPU_FORMAT";
    }

    private static String propertyFailure(long result, long error) {
        if (result == 0 || result < Integer.MIN_VALUE || result > Integer.MAX_VALUE
                || error < 0 || error > Integer.MAX_VALUE || (result != -1 && error != 0)) return "GPU_FORMAT";
        if (error == 1) return "GPU_PROPERTY_EPERM";
        if (error == 13) return "GPU_PROPERTY_EACCES";
        return "GPU_PROPERTY:rc=" + result + ",errno=" + error;
    }

    // 帧布局与 gpu_window.cpp 一致。窗口实际时长决定速率，不使用屏幕刷新率或调度周期。
    Frame decode(long[] data) {
        return decode(data, data != null && data.length >= 2 ? data[1] : 0);
    }

    Frame decode(long[] data, long nowNs) {
        if (data == null) return unavailable("GPU_FORMAT");
        if (data.length == 1) return unavailable(reason(data[0]));
        if (data.length == 3 && data[0] == -6) return unavailable(propertyFailure(data[1], data[2]));
        if (data.length != HEADER + (LIMIT - 1) * STRIDE) return unavailable("GPU_FORMAT");
        long sequence = data[SEQUENCE];
        if (sequence <= 0) return unavailable("GPU_FORMAT");
        if (sequence <= lastSequence) return SKIPPED;
        if (data[0] > 0 && data[0] < lastEnd) return SKIPPED;
        long duration = data[1] - data[0];
        if (data[0] <= 0 || data[1] <= data[0] || nowNs < data[1]
                || nowNs - data[1] > 1_500_000_000L || duration < MIN_NS || duration > MAX_NS
                || data[2] < 0 || data[2] > MAX_POLL_NS) return unavailable("GPU_GAP");
        if (data[OWN_START_MS] < 1 || data[OWN_START_MS] > data[0] / NS_PER_MS
                || data[OWN_END_MS] < data[1] / NS_PER_MS || data[OWN_END_MS] > nowNs / NS_PER_MS)
            return unavailable("GPU_SELF");
        if (!validRange(data)) return unavailable("GPU_FORMAT");
        if ((lastSequence != 0 && sequence - lastSequence != 1) || data[0] - lastEnd > MAX_PAUSE_NS)
            breakHistory();
        lastSequence = sequence;
        lastEnd = data[1];
        return decodeSlots(data, duration);
    }

    private static boolean validRange(long[] data) {
        long lastSlot = data[LAST_SLOT];
        if (lastSlot < 1 || lastSlot >= LIMIT) return false;
        for (int i = HEADER + (int) lastSlot * STRIDE; i < data.length; i++) {
            if (data[i] != 0) return false;
        }
        return true;
    }

    private Frame decodeSlots(long[] data, long duration) {
        List<Hit> hits = new ArrayList<>();
        int count = 0, depth = 0;
        boolean partial = false;
        for (int id = 1; id < LIMIT; id++) {
            int p = HEADER + (id - 1) * STRIDE;
            if (data[p + 4] == -1) own[id] = true;
            if (own[id] || (data[p] | data[p + 1] | data[p + 2] | data[p + 3] | data[p + 4]) == 0) {
                slots[id] = null;
                continue;
            }
            if (!consume(data, p, id, hits)) {
                slots[id] = null;
                partial = true;
                continue;
            }
            count++;
            depth = Math.max(depth, slots[id].depth);
        }
        String info = "slots=" + count + ", windowMs=" + duration / 1_000_000L;
        return new Frame(hits, status(partial, depth, 6, info), status(partial, depth, WINDOW + 2, info), 0);
    }

    private static Engine.Reading status(boolean partial, int depth, int required, String info) {
        if (partial) return Engine.Reading.missing("PARTIAL");
        if (depth == 0) return Engine.Reading.waiting("GPU_IDLE");
        if (depth < required) return Engine.Reading.waiting("GPU_WARMUP:" + depth + "/" + required);
        return Engine.Reading.of(false, info);
    }

    private boolean consume(long[] data, int p, int id, List<Hit> hits) {
        long startSop = data[p], startDone = data[p + 1], endSop = data[p + 2], endDone = data[p + 3];
        long changes = data[p + 4];
        // -3 是全窗实际观测为零；未填充的全零行表示缺样，已在 decode 排除。
        if (changes == -3 && (startSop | startDone | endSop | endDone) == 0) changes = 0;
        long completed = delta(startDone, endDone);
        if (changes < 0 || changes > delta(startSop, endSop) || completed < 0) return false;
        Slot s = slots[id];
        if (s == null || delta(s.endSop, startSop) < 0 || delta(s.endDone, startDone) < 0) {
            s = new Slot();
            slots[id] = s;
        }
        s.endSop = endSop;
        s.endDone = endDone;
        double seconds = (data[1] - data[0]) / 1e9;
        double retired = completed / seconds, sop = changes / seconds;
        int result = s.accept(retired, sop, data[0]);
        if (result != 0) hits.add(new Hit(result, id, data[1] - s.confirmStart, retired, sop, s.median));
        return true;
    }

    // 仅允许接近 uint32 上限的回绕，普通回退按槽位重建处理。
    private static long delta(long before, long after) {
        if ((before | after) >>> 32 != 0) return -1;
        if (after < before && (before < 0xf0000000L || after >= 0x10000000L)) return -1;
        long diff = (after - before) & 0xffffffffL;
        return diff > Integer.MAX_VALUE ? -1 : diff;
    }

    /** 同一帧可含多个槽位；某个槽位缺样或计数器断续时只重置它自己的历史。 */
    int accept(int slot, double retired, double sop, boolean continuous) {
        if (slot < 1 || slot >= slots.length) return 0;
        if (!continuous || !Double.isFinite(retired)) slots[slot] = null;
        if (!Double.isFinite(retired)) return 0;
        if (slots[slot] == null) slots[slot] = new Slot();
        return slots[slot].accept(retired, sop, 0);
    }

    private static final class Slot {
        private final double[] samples = new double[WINDOW];
        private int depth, next, streak, sfGroups, medianHits;
        private long endSop, endDone, groupStart, previousGroup, confirmStart, lastHit, olderHit;
        private double median;

        int accept(double retired, double sop, long start) {
            boolean similar = retired >= 20 && retired <= 170 && sop >= 20 && sop <= 170
                    && Math.abs(retired - sop) <= 2.0;
            if (similar && streak == 0) groupStart = start;
            streak = similar ? streak + 1 : 0;
            int result = 0;
            if (streak == 3) {
                streak = 0;
                sfGroups = Math.min(2, sfGroups + 1);
                if (sfGroups == 2) {
                    confirmStart = previousGroup;
                    result = SF;
                }
                previousGroup = groupStart;
            }
            samples[next] = retired;
            next = (next + 1) % WINDOW;
            depth = Math.min(WINDOW + 2, depth + 1);
            if (depth < WINDOW || similar) return result;
            double[] ordered = samples.clone();
            Arrays.sort(ordered);
            median = (ordered[4] + ordered[5]) / 2;
            if (median < 80 || median > 160) return result;
            confirmStart = olderHit;
            olderHit = lastHit;
            lastHit = start;
            medianHits = Math.min(3, medianHits + 1);
            return medianHits == 3 ? GPU : result;
        }
    }
}
