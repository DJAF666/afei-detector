package local.maple.monitor;

import java.util.Arrays;

/** 只接受已经排除自身槽位、完成规范化的离线帧。缺原生计数器时不接入实时页。 */
final class GpuWindows {
    static final int SF = 106;
    static final int GPU = 111;
    private static final int WINDOW = 10;
    private final Slot[] slots = new Slot[100];

    void reset() {
        Arrays.fill(slots, null);
    }

    /** 同一帧可含多个槽位；某个槽位缺样或计数器断续时只重置它自己的历史。 */
    int accept(int slot, double retired, double sop, boolean continuous) {
        if (slot < 1 || slot >= slots.length) return 0;
        if (!continuous || !Double.isFinite(retired)) slots[slot] = null;
        if (!Double.isFinite(retired)) return 0;
        if (slots[slot] == null) slots[slot] = new Slot();
        return slots[slot].accept(retired, sop);
    }

    private static final class Slot {
        private final double[] samples = new double[WINDOW];
        private int used, next, streak, sfGroups, medianHits;

        int accept(double retired, double sop) {
            boolean similar = retired >= 20 && retired <= 170 && sop >= 20 && sop <= 170
                    && Math.abs(retired - sop) <= 2;
            streak = similar ? streak + 1 : 0;
            int result = 0;
            if (streak == 3) {
                streak = 0;
                sfGroups = Math.min(2, sfGroups + 1);
                if (sfGroups == 2) result = SF;
            }
            samples[next] = retired;
            next = (next + 1) % WINDOW;
            used = Math.min(WINDOW, used + 1);
            if (used < WINDOW || similar) return result;
            double[] ordered = samples.clone();
            Arrays.sort(ordered);
            double median = (ordered[4] + ordered[5]) / 2;
            if (median < 80 || median > 160) return result;
            medianHits = Math.min(3, medianHits + 1);
            return medianHits == 3 ? GPU : result;
        }
    }
}
