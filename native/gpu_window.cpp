#include <jni.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

namespace {
// Qualcomm msm_kgsl.h UAPI。属性使用调用进程的指针宽度，时间戳记录在各 ABI 上均为 40 字节。
struct Property { unsigned int type; void* value; size_t size; };
struct Shadow { unsigned long token; size_t size; unsigned int flags; };
struct Timestamp { unsigned int context, type, value; };
struct Counters { volatile uint32_t sop; uint32_t pad; volatile uint32_t retired; uint32_t rest[7]; };
static_assert(sizeof(Counters) == 40 && offsetof(Counters, retired) == 8, "KGSL timestamp ABI");
constexpr unsigned kDeviceShadow = 2, kRetired = 2;
constexpr unsigned kTimestampFlags = 0x004 | 0x200;  // INITIALIZED | PER_CONTEXT_TIMESTAMPS
constexpr int kGetProperty = static_cast<int>(_IOWR(0x09, 0x02, Property));
constexpr int kReadTimestamp = static_cast<int>(_IOWR(0x09, 0x16, Timestamp));
constexpr unsigned kSlots = 100;  // 槽 0 是全局计数，判据只使用 1..99。
constexpr int kHeader = 3, kStride = 5, kWords = kHeader + (kSlots - 1) * kStride;
constexpr int64_t kWindowNs = 300'000'000, kMaxGapNs = 50'000'000, kQueryBudgetNs = 100'000'000;
constexpr long kPollNs = 1'000'000;
enum Failure { kUnsupported = -1, kDenied = -2, kIncompatible = -3, kUnknownOwner = -4, kGap = -5 };

class Fd final {
public:
    explicit Fd(int fd) : value(fd) {}
    Fd(const Fd&) = delete;
    Fd& operator=(const Fd&) = delete;
    ~Fd() { if (value >= 0) close(value); }
    const int value;
};

class Mapping final {
public:
    Mapping(int fd, const Shadow& shadow) : size(shadow.size),
        base(mmap64(nullptr, size, PROT_READ, MAP_SHARED, fd, static_cast<off64_t>(shadow.token))) {}
    Mapping(const Mapping&) = delete;
    Mapping& operator=(const Mapping&) = delete;
    ~Mapping() { if (base != MAP_FAILED) munmap(base, size); }
    const Counters* counters() const {
        return base == MAP_FAILED ? nullptr : static_cast<const Counters*>(base);
    }
private:
    const size_t size;
    void* const base;
};

int64_t nowNs() {
    timespec ts{};
    if (clock_gettime(CLOCK_BOOTTIME, &ts) != 0) return -1;
    return static_cast<int64_t>(ts.tv_sec) * 1'000'000'000 + ts.tv_nsec;
}

bool supported(const Shadow& shadow) {
    const long page = sysconf(_SC_PAGESIZE);
    return page > 0 && static_cast<off64_t>(shadow.token) > 0
        && shadow.token % page == 0 && shadow.size % page == 0
        && shadow.size >= kSlots * sizeof(Counters) && shadow.size <= 16 * 1024 * 1024
        && (shadow.flags & kTimestampFlags) == kTimestampFlags;
}

// KGSL 按打开文件实例而非 PID 判断归属，不能只查询采样器新开的句柄。
// 仅复制本进程同一字符设备的句柄；归属查询只取成功状态，不用它读取外部上下文。
bool queryOwn(int fd, dev_t device, bool* own, int64_t until) {
    Fd copy(fcntl(fd, F_DUPFD_CLOEXEC, 0));
    struct stat info{};
    if (copy.value < 0 || fstat(copy.value, &info) != 0 || !S_ISCHR(info.st_mode)
            || info.st_rdev != device) return false;
    for (unsigned i = 1; i < kSlots; ++i) {
        if (own[i]) continue;
        if (nowNs() > until) return false;
        Timestamp ts{i, kRetired, 0};
        if (ioctl(copy.value, kReadTimestamp, &ts) == 0) own[i] = true;
        else if (errno != EINVAL) return false;
    }
    return true;
}

// Android 可拒绝查询某些继承句柄的属性。仅用本进程的完整链接排除非设备，
// 不读取目标内容；设备节点、未知类型或截断的链接都不能证明与 GPU 无关。
bool unrelatedFd(DIR* dir, const char* name) {
    char target[PATH_MAX];
    const ssize_t length = readlinkat(dirfd(dir), name, target, sizeof(target));
    if (length <= 0 || static_cast<size_t>(length) >= sizeof(target)) return false;
    target[length] = '\0';
    return strncmp(target, "pipe:[", 6) == 0 || strncmp(target, "socket:[", 8) == 0
        || strncmp(target, "anon_inode:", 11) == 0
        || (target[0] == '/' && strncmp(target, "/dev/", 5) != 0);
}

bool collectOwn(DIR* dir, dev_t device, bool* own, int64_t until) {
    while (true) {
        errno = 0;
        const dirent* entry = readdir(dir);
        if (entry == nullptr) return errno == 0;
        if (entry->d_name[0] == '.') continue;
        char* end = nullptr;
        const long fd = strtol(entry->d_name, &end, 10);
        if (*end || fd < 0 || fd > INT_MAX) return false;
        struct stat info{};
        if (fstat(static_cast<int>(fd), &info) != 0) {
            if (errno == EBADF) continue;  // 枚举过程中正常关闭的短命句柄。
            if (errno == EACCES && unrelatedFd(dir, entry->d_name)) continue;
            return false;
        }
        if (S_ISCHR(info.st_mode) && info.st_rdev == device
                && !queryOwn(static_cast<int>(fd), device, own, until)) return false;
    }
}

bool markOwn(dev_t device, bool* own) {
    const int64_t begin = nowNs();
    if (begin < 0) return false;
    DIR* dir = opendir("/proc/self/fd");
    if (!dir) return false;
    const bool ok = collectOwn(dir, device, own, begin + kQueryBudgetNs);
    closedir(dir);
    const int64_t end = nowNs();
    return ok && end >= begin && end - begin <= kQueryBudgetNs;
}

// GpuWindows.decode 的帧格式：起止时间、最大间隔；随后每槽为首尾 SOP/Retired 和 SOP 变化次数。
void sample(const Counters* counters, jlong* data, bool first) {
    for (unsigned i = 1; i < kSlots; ++i) {
        jlong* row = data + kHeader + (i - 1) * kStride;
        const uint32_t sop = counters[i].sop, retired = counters[i].retired;
        if (first) {
            row[0] = sop;
            row[1] = retired;
        } else if (row[4] >= 0) {
            const uint32_t step = sop - static_cast<uint32_t>(row[2]);
            const uint32_t done = retired - static_cast<uint32_t>(row[3]);
            if (step > INT32_MAX || done > INT32_MAX) row[4] = -2;
            else if (step != 0) ++row[4];  // 一次轮询内跨多个提交，SOP 仍只变化一次。
        }
        row[2] = sop;
        row[3] = retired;
    }
}

int measure(const Counters* counters, dev_t device, jlong* data) {
    bool own[kSlots]{};
    if (!markOwn(device, own)) return kUnknownOwner;
    data[0] = data[1] = nowNs();
    if (data[0] <= 0) return kGap;
    sample(counters, data, true);
    const timespec pause{0, kPollNs};
    while (data[1] - data[0] < kWindowNs) {
        if (nanosleep(&pause, nullptr) != 0 && errno != EINTR) return kGap;
        const int64_t now = nowNs();
        const int64_t gap = now - data[1];
        if (gap <= 0 || gap > kMaxGapNs) return kGap;
        if (gap > data[2]) data[2] = gap;
        sample(counters, data, false);
        data[1] = now;
    }
    if (!markOwn(device, own)) return kUnknownOwner;
    for (unsigned i = 1; i < kSlots; ++i) {
        if (own[i]) data[kHeader + (i - 1) * kStride + 4] = -1;
    }
    return 0;
}

int readWindow(jlong* data) {
    Fd fd(open("/dev/kgsl-3d0", O_RDONLY | O_CLOEXEC | O_NOFOLLOW));
    if (fd.value < 0) return errno == ENOENT || errno == ENODEV ? kUnsupported : kDenied;
    struct stat info{};
    if (fstat(fd.value, &info) != 0 || !S_ISCHR(info.st_mode)) return kIncompatible;
    Shadow shadow{};
    Property prop{kDeviceShadow, &shadow, sizeof(shadow)};
    if (ioctl(fd.value, kGetProperty, &prop) != 0) {
        return errno == EPERM || errno == EACCES ? kDenied : kIncompatible;
    }
    if (!supported(shadow)) return kIncompatible;
    Mapping map(fd.value, shadow);
    const Counters* counters = map.counters();
    if (counters == nullptr) return errno == EPERM || errno == EACCES ? kDenied : kIncompatible;
    return measure(counters, info.st_rdev, data);
}
}  // namespace

extern "C" JNIEXPORT jlongArray JNICALL
Java_local_maple_monitor_NativeRead_graphicsWindow(JNIEnv* env, jclass) {
    jlong data[kWords]{};
    const int error = readWindow(data);
    if (error) data[0] = error;
    const jsize length = error ? 1 : kWords;
    jlongArray result = env->NewLongArray(length);
    if (result != nullptr) env->SetLongArrayRegion(result, 0, length, data);
    return result;
}
