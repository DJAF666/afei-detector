package local.maple.monitor;

import java.util.Objects;

/** 每个采样器独占一个 native 发现器。窗口身份与关闭标志阻止迟到采样重新启动旧轮。 */
final class PidScanner implements AutoCloseable {
    interface Backend {
        long start();
        long[] snapshot(long handle);
        void release(long handle, int candidate);
        void stop(long handle);
    }

    private final Backend backend;
    private PidWindow selected;
    private long handle;
    private boolean closed;

    PidScanner(Backend backend) { this.backend = Objects.requireNonNull(backend); }

    synchronized void select(PidWindow window) {
        if (closed || selected == window) return;
        stopHandle();
        selected = window;
    }

    synchronized boolean accepts(PidWindow window) {
        return !closed && window != null && selected == window;
    }

    synchronized PidScan read(PidWindow window) {
        if (!accepts(window) || window.target != PidWindow.AUTO) return null;
        if (handle == 0) handle = backend.start();
        return PidScan.decode(handle == 0 ? null : backend.snapshot(handle));
    }

    synchronized void release(PidWindow window, int candidate) {
        if (accepts(window) && handle != 0 && candidate > 0) backend.release(handle, candidate);
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        selected = null;
        stopHandle();
    }

    private void stopHandle() {
        long previous = handle;
        handle = 0;
        if (previous != 0) backend.stop(previous);
    }
}
