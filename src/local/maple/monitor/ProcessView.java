package local.maple.monitor;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 解析本进程的只读快照；证据保留计数和类别，不保留内存地址、完整路径或线程内容。 */
final class ProcessView {
    private static final Pattern HEADER = Pattern.compile("^[0-9a-fA-F]+-[0-9a-fA-F]+\\s+([r-][w-][x-][ps])\\s+\\S+\\s+\\S+\\s+\\d+\\s*(.*)$");
    private static final Pattern CORE = Pattern.compile("(?:HeapTaskDaemon|FinalizerDaemon|ReferenceQueueD|Signal Catcher|FinalizerWatchd)");
    private static final Pattern LIBRARY = Pattern.compile("(?:^|/)(?:lib(?:frida|gadget|substrate|xposed|lspd|zygisk|riru|dobby|shadowhook|bytehook|lsplant|sandhook|procinject|injector)[^/]*)\\.so$");
    private static final Pattern FRAMEWORK = Pattern.compile("(?:^|[.$/_-])(?:xposed|xposedbridge|edxposed|lsposed|lspd|zygisk|riru|lsplant|frida|xc_methodhook)(?:[.$/_-]|$)");
    private static final Pattern JIT = Pattern.compile("(?:/memfd:|memfd:|/dev/ashmem/)(?:jit-cache|jit-zygote-cache|dalvik-jit-code-cache|dalvik-jit-data-cache|jit-code-cache|jit-data-cache)");
    private static final Pattern MEMFD = Pattern.compile("memfd:([^\\s\\]]+)");
    private static final Pattern MEMFD_MARKER = Pattern.compile("gum|frida|zygisk|riru|xposed|lsposed|linjector");
    private static final long WATCHED_SIGNALS = (1L << (5 - 1)) | (1L << (11 - 1));
    private final Map<Integer, Integer> counts = new HashMap<>();
    private final Set<String> execFiles = new HashSet<>();
    private final Set<String> coreThreads = new HashSet<>();
    private int mapped, threads, dirtyLines, fdCount;
    private boolean code, art;

    static boolean framework(String name) {
        return FRAMEWORK.matcher(name.toLowerCase(Locale.ROOT)).find();
    }

    static boolean library(String name) {
        return LIBRARY.matcher(clean(name)).find();
    }

    static String clean(String name) {
        return name.toLowerCase(Locale.ROOT).replace(" (deleted)", "").trim();
    }

    private static boolean external(String path) {
        return path.startsWith("/sdcard/") || path.startsWith("/storage/") || path.startsWith("/data/local/tmp/");
    }

    private static boolean named(String path) {
        return framework(path) || path.contains("frida-agent") || path.contains("gadget-inject");
    }

    private void bump(int number, boolean hit) {
        if (hit) counts.put(number, counts.getOrDefault(number, 0) + 1);
    }

    void parseMaps(Reader input, boolean deep) throws IOException {
        BufferedReader reader = new BufferedReader(input);
        for (String line; (line = reader.readLine()) != null;) {
            if (deep && line.startsWith("Private_Dirty:")) {
                dirtyLines++;
                boolean dirty = !line.substring(14).trim().matches("0+\\s+kB");
                bump(30, code && dirty);
                bump(41, art && dirty);
            } else if (line.indexOf('-') > 0 && line.indexOf(' ') > line.indexOf('-')) {
                Matcher m = HEADER.matcher(line);
                if (!m.matches()) continue;
                mapped++;
                String path = clean(m.group(2));
                code = m.group(1).charAt(2) == 'x' && path.endsWith(".so");
                art = code && path.endsWith("/libart.so");
                if (!deep) mapping(m.group(1), path, line.endsWith(" (deleted)"));
            }
        }
        if (mapped == 0 || (deep && dirtyLines != mapped)) throw new IOException("incomplete map");
    }

    private void mapping(String perms, String path, boolean deleted) {
        boolean suspect = library(path);
        boolean module = path.endsWith("/libzygisk.so") || (path.startsWith("/data/adb/modules/") && path.contains("/zygisk/"));
        bump(8, suspect);
        bump(28, suspect);
        bump(29, module);
        bump(96, module);
        bump(64, path.contains("libshadowhook") || path.contains("libdobby"));
        bump(65, path.contains("shadowhook"));
        Matcher name = MEMFD.matcher(path);
        bump(53, name.find() && MEMFD_MARKER.matcher(name.group(1)).find());
        bump(68, path.endsWith("xposedbridge.jar"));
        bump(83, framework(path) || suspect);
        if (perms.charAt(2) != 'x') return;
        if (!path.isEmpty()) execFiles.add(path);
        boolean jit = JIT.matcher(path).matches();
        boolean memfd = path.startsWith("/memfd:") || path.startsWith("memfd:");
        bump(32, perms.charAt(1) == 'w' && !jit);
        bump(33, memfd && deleted && !jit);
        bump(34, path.contains("jit") && !jit && !path.endsWith(".so"));
        bump(35, path.startsWith("/dev/ashmem/") && !jit && !path.contains("dalvik") && !path.endsWith("/fontmap"));
        bump(36, deleted && !jit && !memfd && !path.startsWith("/dev/ashmem/") && path.startsWith("/"));
        bump(37, external(path) && path.endsWith(".so"));
        bump(38, path.isEmpty());
        bump(49, path.equals("/dev/zero"));
        bump(51, path.startsWith("[anon:") && named(path));
    }

    boolean hasLibrary(String base) {
        for (String path : execFiles) if (path.endsWith("/" + base)) return true;
        return false;
    }

    void descriptor(String name) {
        fdCount++;
        String path = clean(name);
        boolean suspicious = library(path) || named(path) || (external(path) && path.endsWith(".so"));
        boolean paired = execFiles.contains(path) && suspicious;
        bump(31, suspicious);
        bump(46, paired);
        bump(47, paired);
        bump(52, suspicious && name.endsWith(" (deleted)"));
    }

    void thread(String raw) {
        String name = raw.trim();
        if (name.isEmpty()) return;
        threads++;
        String lower = name.toLowerCase(Locale.ROOT);
        boolean suspicious = lower.contains("frida") || lower.equals("gum-js-loop");
        bump(1, suspicious);
        bump(10, lower.contains("zygisk") || lower.contains("magisk")
                || lower.contains("riru") || lower.contains("xposed"));
        bump(22, CORE.matcher(name).matches() && !coreThreads.add(name));
        bump(23, suspicious);
    }

    Engine.Reading result(int number, boolean partial) {
        int hit = counts.getOrDefault(number, 0);
        if (partial && hit == 0) return Engine.Reading.missing("PARTIAL");
        int total;
        switch (number) {
            case 1: case 10: case 22: case 23: total = threads; break;
            case 31: case 46: case 47: case 52: total = fdCount; break;
            default: total = mapped;
        }
        if (total == 0) return Engine.Reading.missing("EMPTY");
        return Engine.Reading.of(hit > 0, "matches=" + hit + "/" + total + (partial ? ", partial" : ""));
    }

    static Engine.Reading deletionMarker(String name, String target, boolean exists) {
        if (target == null) return Engine.Reading.missing("EMPTY");
        String suffix = " (deleted)";
        boolean deleted = target.endsWith(suffix);
        String path = deleted ? target.substring(0, target.length() - suffix.length()) : target;
        if (!path.endsWith("/" + name)) return Engine.Reading.missing("NO_TARGET");
        return Engine.Reading.of(exists || !deleted, "exists=" + exists + ", deleted=" + deleted);
    }

    /** 仅比较同一份本进程 maps 文件的元数据，不将其列出的外部路径当作文件篡改。 */
    static Engine.Reading mappingFile(boolean linkMatches, long pathSize, long fdSize, long linkSize) {
        if (pathSize < 0 || fdSize < 0 || linkSize < 0) return Engine.Reading.missing("FORMAT");
        boolean different = pathSize != fdSize || fdSize != linkSize;
        return Engine.Reading.of(!linkMatches || different || fdSize > 0,
                "link=" + linkMatches + ", bytes=" + pathSize + "/" + fdSize + "/" + linkSize);
    }

    private static Long mask(String value) {
        if (value == null || !value.matches("[0-9a-fA-F]{1,16}")) return null;
        return Long.parseUnsignedLong(value, 16);
    }

    /** 信号掩码的最低位是信号 1。捕获不等于屏蔽或忽略，缺项时仅保留明确的命中。 */
    static Engine.Reading signalMasks(String blocked, String ignored, String caught) {
        Long block = mask(blocked), ignore = mask(ignored), handlers = mask(caught);
        long flags = ((block == null ? 0L : block) | (ignore == null ? 0L : ignore)) & WATCHED_SIGNALS;
        boolean partial = block == null || ignore == null;
        if (partial && flags == 0) return Engine.Reading.missing("PARTIAL");
        return Engine.Reading.of(flags != 0, "blocked_or_ignored=" + Long.bitCount(flags)
                + ", caught=" + (handlers == null ? "?" : Long.bitCount(handlers & WATCHED_SIGNALS))
                + (partial ? ", partial" : ""));
    }

    static Engine.Reading tracer(String pid) {
        if (pid == null || !pid.matches("[0-9]{1,9}")) return Engine.Reading.missing("NO_STATUS");
        int tracer = Integer.parseInt(pid);
        return Engine.Reading.of(tracer != 0, "TracerPid=" + tracer, Integer.toString(tracer));
    }
}
