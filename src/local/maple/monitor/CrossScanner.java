package local.maple.monitor;

import java.util.Objects;

/** 每轮检测独占一个发现器；停止后迟到读取不能重建旧句柄。 */
final class CrossScanner implements AutoCloseable {
    interface Backend {
        long start();
        long[] snapshot(long handle);
        void stop(long handle);
    }

    private final Backend backend;
    private long handle;
    private boolean closed;

    CrossScanner(Backend backend) { this.backend = Objects.requireNonNull(backend); }

    synchronized long[] read() {
        if (closed) return null;
        if (handle == 0) handle = backend.start();
        return handle == 0 ? null : backend.snapshot(handle);
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        long previous = handle;
        handle = 0;
        if (previous != 0) backend.stop(previous);
    }
}
