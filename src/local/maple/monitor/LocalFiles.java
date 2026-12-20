package local.maple.monitor;

import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** 每轮惰性复用本进程快照。读失败时保留“受限”，不把空内容判成阴性。 */
final class LocalFiles {
    private static final String SELF = "/proc/self/";
    private final Map<String, String> status = new HashMap<>();
    private final ProcessView view = new ProcessView();
    private final ProcessView deep = new ProcessView();
    private boolean statusLoaded, mapsLoaded, deepLoaded, threadsLoaded, fdsLoaded;
    private boolean partialThreads, partialFds, partialSockets;
    private int tcp, unix;
    private String securityContext;

    private static BufferedReader reader(File path) throws IOException {
        return new BufferedReader(new InputStreamReader(new FileInputStream(path), StandardCharsets.UTF_8));
    }

    private static String first(File path) throws IOException {
        try (BufferedReader in = reader(path)) {
            String line = in.readLine();
            if (line == null) throw new IOException("No data");
            return line.trim();
        }
    }

    private void loadStatus() throws IOException {
        if (!statusLoaded) {
            try (BufferedReader in = reader(new File(SELF + "status"))) {
                for (String line; (line = in.readLine()) != null;) {
                    int colon = line.indexOf(':');
                    if (colon > 0) status.put(line.substring(0, colon), line.substring(colon + 1).trim());
                }
                statusLoaded = true;
            }
        }
    }

    String status(String name) throws IOException {
        loadStatus();
        String value = status.get(name);
        if (value == null || value.isEmpty()) throw new IOException("Missing status field");
        return value;
    }

    Engine.Reading signalMasks() throws IOException {
        loadStatus();
        return ProcessView.signalMasks(status.get("SigBlk"), status.get("SigIgn"), status.get("SigCgt"));
    }

    private String securityContext() throws IOException {
        if (securityContext == null) securityContext = first(new File(SELF + "attr/current"));
        return securityContext;
    }

    Engine.Origin origin() {
        String context = null, caps = null;
        try {
            String raw = securityContext();
            if (!raw.isEmpty()) context = raw;
        } catch (IOException | SecurityException unavailable) {
            // SELinux 标签不可读不妨碍展示同帧的能力位。
        }
        try {
            String raw = status("CapEff");
            if (raw.matches("[0-9a-fA-F]{1,16}")) caps = raw;
        } catch (IOException | SecurityException unavailable) {
            // 读不到时保留缺失状态，不推断为零权限。
        }
        return new Engine.Origin(Process.myPid(), Process.myUid(), context, caps);
    }

    Engine.Reading domain() throws IOException {
        String[] uids = status("Uid").split("\\s+");
        String[] gids = status("Gid").split("\\s+");
        String[] context = securityContext().split(":");
        if (uids.length < 4 || gids.length < 4 || context.length < 3) return Engine.Reading.missing("NO_STATUS");
        int uid = Process.myUid();
        boolean mismatch = uid % 100000 < 10000 || !context[2].matches("untrusted_app(?:_[0-9]+)?");
        for (String v : uids) mismatch |= Integer.parseInt(v) != uid;
        for (String v : gids) mismatch |= Integer.parseInt(v) != uid;
        boolean caps = !status("CapEff").matches("0+");
        return Engine.Reading.of(mismatch || caps, "uid=" + uid + ", domain=" + context[2] + ", capabilities=" + caps);
    }

    ProcessView mappings() throws IOException {
        if (!mapsLoaded) {
            try (BufferedReader in = reader(new File(SELF + "maps"))) {
                view.parseMaps(in, false);
                mapsLoaded = true;
            }
        }
        return view;
    }

    Engine.Reading dirty(int number) throws IOException {
        if (!deepLoaded) {
            try (BufferedReader in = reader(new File(SELF + "smaps"))) {
                deep.parseMaps(in, true);
                deepLoaded = true;
            }
        }
        return deep.result(number, false);
    }

    private static File[] list(String name) throws IOException {
        File[] files = new File(SELF + name).listFiles();
        if (files == null || files.length == 0) throw new IOException("No entries");
        return files;
    }

    Engine.Reading threads(int number) throws IOException {
        if (!threadsLoaded) {
            for (File dir : list("task")) {
                try {
                    view.thread(first(new File(dir, "comm")));
                } catch (IOException | SecurityException ex) {
                    if (dir.exists()) partialThreads = true;
                }
            }
            threadsLoaded = true;
        }
        return view.result(number, partialThreads);
    }

    private void handles() throws IOException {
        if (fdsLoaded) return;
        for (File fd : list("fd")) {
            try {
                String path = Os.readlink(fd.getAbsolutePath());
                view.descriptor(path);
                if (!path.startsWith("socket:[") || !NativeRead.READY) continue;
                int kind = socketKind(Integer.parseInt(fd.getName()));
                if (kind == 1) tcp++;
                if (kind == 2) unix++;
                if (kind < 0) partialSockets = true;
            } catch (ErrnoException ex) {
                // listFiles 的目录句柄及短命的描述符可能在读取前已正常关闭。
                if (ex.errno != OsConstants.ENOENT) partialFds = true;
            }
        }
        fdsLoaded = true;
    }

    Engine.Reading descriptor(int number) throws IOException {
        if (number == 98 || number == 99) {
            if (!NativeRead.READY) return Engine.Reading.missing("NO_NATIVE");
            handles();
            if (partialFds || partialSockets) return Engine.Reading.missing("PARTIAL");
            return Engine.Reading.of(false, number == 98 ? "TCP=" + tcp : "UNIX=" + unix);
        }
        if (number == 46 || number == 47) mappings();
        handles();
        return view.result(number, partialFds);
    }

    static Engine.Reading mappingFile() throws IOException {
        File maps = new File(SELF + "maps");
        try (ParcelFileDescriptor fd = ParcelFileDescriptor.open(maps, ParcelFileDescriptor.MODE_READ_ONLY)) {
            String link = SELF + "fd/" + fd.getFd();
            String target = Os.readlink(link);
            boolean same = target.equals(maps.getPath()) || target.equals("/proc/" + Process.myPid() + "/maps");
            // 不沿 readlink 的文本重新打开文件，始终使用自己的已持有句柄。
            return ProcessView.mappingFile(same, Os.stat(maps.getPath()).st_size,
                    Os.fstat(fd.getFileDescriptor()).st_size, Os.stat(link).st_size);
        } catch (ErrnoException ex) {
            return Engine.Reading.missing("ACCESS");
        }
    }

    /** 只观察本轮独占的空缓存文件。句柄保持打开，避免关闭后复用相同的编号。 */
    static Engine.Reading deletionMarker(File cache) throws IOException {
        if (cache == null) return Engine.Reading.missing("ACCESS");
        File file = File.createTempFile("maple-fd-", ".tmp", cache);
        boolean unlinked = false;
        try (ParcelFileDescriptor fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)) {
            Files.delete(file.toPath());
            unlinked = true;
            String target = Os.readlink(SELF + "fd/" + fd.getFd());
            return ProcessView.deletionMarker(file.getName(), target, file.exists());
        } catch (ErrnoException ex) {
            return Engine.Reading.missing("ACCESS");
        } finally {
            if (!unlinked) Files.deleteIfExists(file.toPath());
        }
    }

    static Engine.Reading verifyPackage(String apk) throws IOException {
        try (ZipFile zip = new ZipFile(apk)) {
            int checked = 0;
            byte[] buf = new byte[16384];
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (!entry.getName().matches("classes[0-9]*\\.dex|lib/[^/]+/libobservations\\.so")) continue;
                CRC32 crc = new CRC32();
                try (InputStream in = zip.getInputStream(entry)) {
                    for (int n; (n = in.read(buf)) > 0;) crc.update(buf, 0, n);
                }
                if (crc.getValue() != entry.getCrc()) return Engine.Reading.of(true, "CRC32: " + entry.getName());
                checked++;
            }
            if (checked == 0) return Engine.Reading.missing("EMPTY");
            return Engine.Reading.of(false, "CRC32 entries=" + checked);
        }
    }

    Engine.Reading cgroup() throws IOException {
        SelfCgroup group;
        try (BufferedReader in = reader(new File(SELF + "cgroup"))) {
            group = SelfCgroup.parse(in, Process.myPid());
        }
        if (group == null) return Engine.Reading.missing("UNSUPPORTED");
        try (BufferedReader members = reader(new File(group.memberFile()))) {
            return group.verify(members, Os.geteuid());
        }
    }

    private static native int socketKind(int fd);
}
