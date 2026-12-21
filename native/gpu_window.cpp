#include <jni.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <new>
#include <stdint.h>
#include <stdlib.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#include "gpu_fd_link.h"
#include "gpu_sample.h"

namespace {
// Qualcomm msm_kgsl.h UAPI。属性使用调用进程的指针宽度，时间戳记录在各 ABI 上均为 40 字节。
struct Property { unsigned int type; void* value; size_t size; };
struct Shadow { unsigned long token; size_t size; unsigned int flags; };
struct Timestamp { unsigned int context, type, value; };
struct Counters { volatile uint32_t sop; uint32_t pad; volatile uint32_t retired; uint32_t rest[7]; };
static_assert(sizeof(Counters) == 40 && offsetof(Counters, retired) == 8, "KGSL timestamp ABI");
constexpr unsigned kDeviceShadow = 2, kRetired = 2;
constexpr int kGetProperty = static_cast<int>(_IOWR(0x09, 0x02, Property));
static_assert(sizeof(Property) == 3 * sizeof(void*) && sizeof(Shadow) == sizeof(Property)
        && offsetof(Property, value) == sizeof(void*) && offsetof(Shadow, flags) == 2 * sizeof(void*),
        "KGSL property layout");
static_assert(static_cast<unsigned>(kGetProperty) == (sizeof(void*) == 8 ? 0xc0180902u : 0xc00c0902u),
        "KGSL GETPROPERTY UAPI");
constexpr int kReadTimestamp = static_cast<int>(_IOWR(0x09, 0x16, Timestamp));
using gpu_sample::kSlots;
enum WindowField { kStartNs, kEndNs, kPollGapNs, kSequence, kOwnStartMs, kOwnEndMs, kLastSlot, kHeader };
constexpr int kStride = 5, kWords = kHeader + (kSlots - 1) * kStride;
constexpr int64_t kNsPerMs = 1'000'000;
constexpr int64_t kWindowNs = 300'000'000, kMaxGapNs = 50'000'000, kQueryBudgetNs = 100'000'000;
constexpr long kPollNs = 1'000'000;
enum Failure { kUnsupported = -1, kDenied = -2, kIncompatible = -3, kUnknownOwner = -4, kGap = -5,
               kPropertyFailure = -6, kMapDenied = -7 };

class Fd final {
public:
    explicit Fd(int fd) : value(fd) {}
    Fd(const Fd&) = delete;
    Fd& operator=(const Fd&) = delete;
    ~Fd() { if (value >= 0) close(value); }
    int release() { int fd = value; value = -1; return fd; }
    int value;
};

class Probe final {
public:
    Probe() = default;
    Probe(const Probe&) = delete;
    Probe& operator=(const Probe&) = delete;
    ~Probe() { if (base != MAP_FAILED) munmap(base, size); }
    int connect(jlong* frame);
    const Counters* counters() const { return static_cast<const Counters*>(base); }
    unsigned limit = 0;
    int64_t sequence = 0;
    dev_t device{};
private:
    Fd fd{-1};
    size_t size = 0;
    void* base = MAP_FAILED;
};

int64_t nowNs() {
    timespec ts{};
    if (clock_gettime(CLOCK_BOOTTIME, &ts) != 0) return -1;
    return static_cast<int64_t>(ts.tv_sec) * 1'000'000'000 + ts.tv_nsec;
}

int Probe::connect(jlong* frame) {
    if (base != MAP_FAILED) return 0;
    // 与驱动的普通图形客户端一致，时间戳映射始终只读。
    Fd opened(open("/dev/kgsl-3d0", O_RDWR | O_CLOEXEC | O_NOFOLLOW));
    if (opened.value < 0) return errno == ENOENT || errno == ENODEV ? kUnsupported : kDenied;
    struct stat info{};
    if (fstat(opened.value, &info) != 0 || !S_ISCHR(info.st_mode)) return kIncompatible;
    Shadow shadow{};
    Property prop{kDeviceShadow, &shadow, sizeof(shadow)};
    const int result = ioctl(opened.value, kGetProperty, &prop);
    if (result != 0) {
        // 只在 -1 时 errno 有意义；在关闭临时 FD 之前保存，避免误报旧错误。
        const int failure = result == -1 ? errno : 0;
        frame[1] = result;
        frame[2] = failure;
        return kPropertyFailure;
    }
    const auto offset = static_cast<off64_t>(shadow.token);
    limit = gpu_sample::limit(shadow.size);
    if (offset < 0 || limit <= 1 || shadow.size > 16 * 1024 * 1024) return kIncompatible;
    size = shadow.size;
    base = mmap64(nullptr, size, PROT_READ, MAP_SHARED, opened.value, offset);
    if (base == MAP_FAILED) return errno == EPERM || errno == EACCES ? kMapDenied : kIncompatible;
    device = info.st_rdev;
    fd.value = opened.release();
    return 0;
}

bool identify(int fd, unsigned slot, bool& own, int64_t until) {
    for (unsigned attempt = 0; attempt < 3; ++attempt) {
        const int64_t now = nowNs();
        if (now < 0 || now > until) return false;
        Timestamp ts{slot, kRetired, 0};
        if (ioctl(fd, kReadTimestamp, &ts) == 0) {
            own = true;
            return true;
        }
        if (errno != EINTR) return errno == EINVAL;
    }
    return false;
}

// KGSL 按打开文件实例而非 PID 判断归属，不能只查询采样器新开的句柄。
// 仅复制本进程同一字符设备的句柄；归属查询只取成功状态，不用它读取外部上下文。
bool queryOwn(int fd, const Probe& probe, bool* own, int64_t until) {
    Fd copy(fcntl(fd, F_DUPFD_CLOEXEC, 0));
    struct stat info{};
    if (copy.value < 0 || fstat(copy.value, &info) != 0 || !S_ISCHR(info.st_mode)
            || info.st_rdev != probe.device) return false;
    for (unsigned i = 1; i < probe.limit; ++i) {
        if (!own[i] && !identify(copy.value, i, own[i], until)) return false;
    }
    return true;
}

// Android 可拒绝查询继承的 pmsg 日志句柄。仅排除其精确路径及已知非设备，
// 不读取目标内容；其余设备节点、未知类型或截断链接仍不能证明与 GPU 无关。
bool unrelatedFd(DIR* dir, const char* name) {
    char target[PATH_MAX];
    const ssize_t length = readlinkat(dirfd(dir), name, target, sizeof(target));
    return gpu_own::unrelatedLink(target, length, sizeof(target));
}

bool collectOwn(DIR* dir, const Probe& probe, bool* own, int64_t until) {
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
        if (S_ISCHR(info.st_mode) && info.st_rdev == probe.device
                && !queryOwn(static_cast<int>(fd), probe, own, until)) return false;
    }
}

bool markOwn(const Probe& probe, bool* own, jlong& boundaryMs, bool first) {
    const int64_t begin = nowNs();
    if (begin < 0) return false;
    DIR* dir = opendir("/proc/self/fd");
    if (!dir) return false;
    const bool ok = collectOwn(dir, probe, own, begin + kQueryBudgetNs);
    closedir(dir);
    const int64_t end = nowNs();
    boundaryMs = (first ? begin : end) / kNsPerMs;
    return ok && end >= begin && end - begin <= kQueryBudgetNs;
}

// 行号即槽号；行尾负值区分自身、失效和零活动，不重复编码槽。
void sample(const Probe& probe, jlong* data, bool first) {
    const Counters* counters = probe.counters();
    for (unsigned i = 1; i < probe.limit; ++i) {
        const uint32_t sop = counters[i].sop;
        const uint32_t retired = counters[i].retired;
        gpu_sample::update(data + kHeader + (i - 1) * kStride, sop, retired, first);
    }
}

int measure(Probe& probe, jlong* data) {
    const int error = probe.connect(data);
    if (error) return error;
    bool own[kSlots]{};
    if (!markOwn(probe, own, data[kOwnStartMs], true)) return kUnknownOwner;
    data[kStartNs] = data[kEndNs] = nowNs();
    if (data[kStartNs] <= 0) return kGap;
    sample(probe, data, true);
    while (data[kEndNs] - data[kStartNs] < kWindowNs) {
        const int64_t left = kWindowNs - (data[kEndNs] - data[kStartNs]);
        const timespec pause{0, left < kPollNs ? static_cast<long>(left) : kPollNs};
        if (nanosleep(&pause, nullptr) != 0 && errno != EINTR) return kGap;
        const int64_t now = nowNs();
        const int64_t gap = now - data[kEndNs];
        if (gap <= 0 || gap > kMaxGapNs) return kGap;
        if (gap > data[kPollGapNs]) data[kPollGapNs] = gap;
        sample(probe, data, false);
        data[kEndNs] = now;
    }
    if (!markOwn(probe, own, data[kOwnEndMs], false)) return kUnknownOwner;
    if (probe.sequence == INT64_MAX) return kGap;
    data[kSequence] = ++probe.sequence;
    data[kLastSlot] = probe.limit - 1;
    for (unsigned i = 1; i < probe.limit; ++i) {
        gpu_sample::finish(data + kHeader + (i - 1) * kStride, own[i]);
    }
    return 0;
}
}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_local_maple_monitor_NativeRead_graphicsStart(JNIEnv*, jclass) {
    void* storage = malloc(sizeof(Probe));
    if (!storage) return 0;
    return reinterpret_cast<jlong>(::new (storage) Probe{});
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_local_maple_monitor_NativeRead_graphicsWindow(JNIEnv* env, jclass, jlong handle) {
    auto* probe = reinterpret_cast<Probe*>(handle);
    jlong data[kWords]{};
    const int error = probe ? measure(*probe, data) : kIncompatible;
    if (error) data[0] = error;
    // 属性失败：[阶段, ioctl 返回值, errno]；其余失败仍为单元素。
    const jsize length = error == kPropertyFailure ? 3 : (error ? 1 : kWords);
    jlongArray result = env->NewLongArray(length);
    if (result != nullptr) env->SetLongArrayRegion(result, 0, length, data);
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_local_maple_monitor_NativeRead_graphicsStop(JNIEnv*, jclass, jlong handle) {
    auto* probe = reinterpret_cast<Probe*>(handle);
    if (!probe) return;
    probe->~Probe();
    free(probe);
}
