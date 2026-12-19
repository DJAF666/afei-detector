package local.maple.monitor;

import java.util.Arrays;

/** 独立自检的噪声基线，不套用原版未知的设备阈值。 */
final class Timing {
    private static final long THREAD_LIMIT_US = 5_000_000L;
    private final long[] reference = new long[5];
    private final long floorNs;
    private int size;

    Timing(long floorNs) { this.floorNs = floorNs; }

    static Engine.Reading threadCreation(long[] micros) {
        if (micros == null || micros.length != 2 || micros[0] < 0 || micros[1] < 0) {
            return Engine.Reading.missing("NO_CLOCK");
        }
        return Engine.Reading.of(micros[0] > THREAD_LIMIT_US && micros[1] > THREAD_LIMIT_US,
                "wall_us=" + micros[0] + ", monotonic_us=" + micros[1]);
    }

    Engine.Reading latency(long nanos) {
        if (nanos < 0) return Engine.Reading.missing("NO_CLOCK");
        if (size < reference.length) {
            reference[size++] = nanos;
            return Engine.Reading.waiting("BASELINE:" + size);
        }
        long[] copy = reference.clone();
        Arrays.sort(copy);
        long median = copy[copy.length / 2];
        boolean hit = nanos > floorNs && nanos / 8 > median;
        return Engine.Reading.of(hit, "ns=" + nanos + ", median=" + median);
    }
}
