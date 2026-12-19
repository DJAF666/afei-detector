package local.maple.monitor;

/** 只保存事件总数和异常计数；不记录坐标、按键或输入内容。 */
final class InputWindow {
    private static final java.util.regex.Pattern DEVICE_MARKERS = java.util.regex.Pattern.compile(
            "(?i)(goldfish|qemu|vbox|virtio|android open source)");

    static boolean nameMatches(String name) {
        return name != null && DEVICE_MARKERS.matcher(name).find();
    }

    private int total, unusual;
    private long previous = -1;

    synchronized void observe(long uptime, long time, boolean validSource, boolean obscured) {
        if (time < 0 || time > uptime || uptime - time > 1000) return;
        if (time <= previous) return;
        previous = time;
        total++;
        if (!validSource || obscured) unusual++;
    }

    synchronized Engine.Reading drain() {
        if (total == 0) return Engine.Reading.waiting("TOUCH");
        Engine.Reading result = Engine.Reading.of(unusual > 0, "touch=" + total + ", flags=" + unusual);
        total = 0;
        unusual = 0;
        return result;
    }
}
