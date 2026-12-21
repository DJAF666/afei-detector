package local.maple.monitor;

/** 本地只读采样；原生库加载失败不阻止其他来源采样。 */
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

    /** 每轮独占一个采样器；窗口读取结束后才能释放。 */
    static native long graphicsStart();
    static native long[] graphicsWindow(long handle);
    static native void graphicsStop(long handle);

    /** 正 PID 的 pidfd_open 与 kill(pid, 0) 状态：成功为 0，失败为负 errno，缺接口为 null。 */
    static native int[] pidStatus(int pid);
    /** 独占的自动发现句柄；创建失败返回 0。仅由 PidScanner 管理其生命周期。 */
    static native long pidScanStart();
    /** [版本, 状态, 上限, 下一号码, 完成轮数, 累计探测数, 冷却剩余毫秒, 候选号码]。 */
    static native long[] pidScanSnapshot(long handle);
    /** 复核已不再矛盾时释放同号候选；不修改其它号码或目标进程。 */
    static native void pidScanRelease(long handle, int candidate);
    /** 停止 worker、等待退出并释放句柄；调用后不得再次传入该句柄。 */
    static native void pidScanStop(long handle);
    /** 独立的跨调用有界发现器；仅执行只读查询，由 CrossScanner 管理生命周期。 */
    static native long crossScanStart();
    /** 版本 1 的控制结果、扫描进度及最多三个四次复核窗口，时间为开机毫秒。 */
    static native long[] crossScanSnapshot(long handle);
    static native void crossScanStop(long handle);
    static native int libraries();
    static native long monotonic(boolean includeSleep);
    static native long clockCost();

    /** 原始单调时间和日历时间（纳秒）、gettimeofday（微秒）、time（秒）。 */
    static native long[] wallSources();

    /** 依次为日历时钟、单调时钟测量的创建耗时（微秒），任一失败返回 null。 */
    static native long[] threadCreationMicros();
}
