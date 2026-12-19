package local.maple.monitor;

import java.io.BufferedReader;
import java.io.IOException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 只接受本进程专属的 Android cgroup v2 目录，不枚举共享组、其他 UID 或 PID。 */
final class SelfCgroup {
    private static final Pattern GROUP = Pattern.compile("0::(/(?:apps/)?uid_([0-9]{1,9})/pid_([1-9][0-9]{0,8}))");
    private final String path;
    private final int uid, pid;

    private SelfCgroup(Matcher row) {
        path = row.group(1);
        uid = Integer.parseInt(row.group(2));
        pid = Integer.parseInt(row.group(3));
    }

    static SelfCgroup parse(BufferedReader groups, int ownPid) throws IOException {
        SelfCgroup result = null;
        for (String line; (line = groups.readLine()) != null;) {
            if (!line.startsWith("0::")) continue;
            Matcher row = GROUP.matcher(line);
            if (result != null || !row.matches()) return null;
            result = new SelfCgroup(row);
            if (result.pid != ownPid) return null;
        }
        return result;
    }

    String memberFile() { return "/sys/fs/cgroup" + path + "/cgroup.procs"; }

    // 目录本身不足以证明成员关系。未找到本进程也可能是迁移或读取不完整。
    Engine.Reading verify(BufferedReader members, int effectiveUid) throws IOException {
        if (effectiveUid < 0) return Engine.Reading.missing("NO_STATUS");
        String expected = Integer.toString(pid);
        for (String line; (line = members.readLine()) != null;) {
            if (!expected.equals(line.trim())) continue;
            boolean mismatch = uid != effectiveUid;
            return Engine.Reading.of(mismatch, "member=true, uid_match=" + !mismatch,
                    uid + ":" + effectiveUid);
        }
        return Engine.Reading.missing("PARTIAL");
    }
}
