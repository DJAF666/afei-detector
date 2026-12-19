package local.maple.monitor;

/** 全部调用只读本应用的公开运行时信息；加载失败不阻止其他来源采样。 */
final class NativeRead {
    static final boolean READY = load();
    private NativeRead() {}

    private static boolean load() {
        try {
            System.loadLibrary("observations");
            return true;
        } catch (UnsatisfiedLinkError | SecurityException failure) {
            return false;
        }
    }

    static native int libraries();
    static native long monotonic(boolean includeSleep);
    static native long clockCost();

    /** 原始单调时间和日历时间（纳秒）、gettimeofday（微秒）、time（秒）。 */
    static native long[] wallSources();

    /** 依次为日历时钟、单调时钟测量的创建耗时（微秒），任一失败返回 null。 */
    static native long[] threadCreationMicros();
}
