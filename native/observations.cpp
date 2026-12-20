#include <dlfcn.h>
#include <errno.h>
#include <jni.h>
#include <link.h>
#include <signal.h>
#include <unistd.h>
#include <pthread.h>
#include <stdint.h>
#include <string.h>
#include <time.h>
#include <sys/time.h>
#include "pid_scan.h"

namespace {
constexpr int kBatch = 128;
constexpr int kInvalid = -1;

int64_t nanos(clockid_t clock) {
    timespec ts{};
    if (clock_gettime(clock, &ts) != 0) return kInvalid;
    return static_cast<int64_t>(ts.tv_sec) * 1'000'000'000 + ts.tv_nsec;
}

struct Libraries {
    int mask = 0;
    int count = 0;
};

int collect(dl_phdr_info* info, size_t, void* user) {
    if (info->dlpi_name == nullptr || info->dlpi_name[0] == '\0') return 0;
    auto& libs = *static_cast<Libraries*>(user);
    const char* slash = strrchr(info->dlpi_name, '/');
    const char* name = slash ? slash + 1 : info->dlpi_name;
    ++libs.count;
    constexpr const char* core[] = {"libc.so", "libdl.so", "libm.so"};
    for (int i = 0; i < 3; ++i) {
        if (strcmp(name, core[i]) == 0) libs.mask |= 1 << i;
    }
    constexpr const char* monitored[] = {"libfrida", "libxposed", "libshadowhook", "libdobby", "libsubstrate", "liblsplant"};
    for (const char* prefix : monitored) {
        if (strncmp(name, prefix, strlen(prefix)) == 0) libs.mask |= 8;
    }
    return 0;
}
}  // namespace

// 只使用 Android 12 起公开的 libc 包装；缺符号或内核不支持时不尝试其他调用路径。
extern "C" JNIEXPORT jintArray JNICALL
Java_local_maple_monitor_NativeRead_pidStatus(JNIEnv* env, jclass, jint pid) {
    if (pid <= 0) return nullptr;
    const pid_scan::Probe value = pid_scan::probe(pid);
    if (!value.supported || !value.closed) return nullptr;
    const jint values[] = {value.opened, value.exists};
    jintArray result = env->NewIntArray(2);
    if (result != nullptr) env->SetIntArrayRegion(result, 0, 2, values);
    return result;
}

// 只返回当前进程的聚合信号，不导出指针、模块路径或其他应用的数据。
extern "C" JNIEXPORT jint JNICALL
Java_local_maple_monitor_NativeRead_libraries(JNIEnv*, jclass) {
    Libraries libs;
    if (dl_iterate_phdr(collect, &libs) != 0 || libs.count == 0) return kInvalid;
    return libs.mask;
}

extern "C" JNIEXPORT jlong JNICALL
Java_local_maple_monitor_NativeRead_monotonic(JNIEnv*, jclass, jboolean includeSleep) {
    return nanos(includeSleep ? CLOCK_BOOTTIME : CLOCK_MONOTONIC);
}

extern "C" JNIEXPORT jlong JNICALL
Java_local_maple_monitor_NativeRead_clockCost(JNIEnv*, jclass) {
    const int64_t before = nanos(CLOCK_MONOTONIC);
    if (before < 0) return kInvalid;
    int64_t after = before;
    for (int i = 0; i < kBatch; ++i) {
        after = nanos(CLOCK_MONOTONIC);
        if (after < before) return kInvalid;
    }
    return (after - before) / kBatch;
}

// 只测 pthread_create 返回前的时间；等待短任务退出的耗时不计入创建耗时。
extern "C" JNIEXPORT jlongArray JNICALL
Java_local_maple_monitor_NativeRead_threadCreationMicros(JNIEnv* env, jclass) {
    constexpr int64_t kNanosPerMicro = 1000;
    pthread_t thread{};
    const int64_t wall = nanos(CLOCK_REALTIME);
    const int64_t mono = nanos(CLOCK_MONOTONIC);
    if (wall < 0 || mono < 0) return nullptr;
    if (pthread_create(&thread, nullptr, [](void*) -> void* { return nullptr; }, nullptr) != 0) {
        return nullptr;
    }
    const int64_t endMono = nanos(CLOCK_MONOTONIC);
    const int64_t endWall = nanos(CLOCK_REALTIME);
    if (pthread_join(thread, nullptr) != 0 || endMono < mono || endWall < wall) return nullptr;
    const jlong micros[] = {(endWall - wall) / kNanosPerMicro, (endMono - mono) / kNanosPerMicro};
    jlongArray result = env->NewLongArray(2);
    if (result != nullptr) env->SetLongArrayRegion(result, 0, 2, micros);
    return result;
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_local_maple_monitor_NativeRead_wallSources(JNIEnv* env, jclass) {
    const int64_t raw = nanos(CLOCK_MONOTONIC_RAW);
    const int64_t realtime = nanos(CLOCK_REALTIME);
    timeval wall{};
    if (raw < 0 || realtime < 0 || gettimeofday(&wall, nullptr) != 0) return nullptr;
    const time_t seconds = time(nullptr);
    if (seconds == static_cast<time_t>(-1)) return nullptr;
    const int64_t micros = static_cast<int64_t>(wall.tv_sec) * 1'000'000 + wall.tv_usec;
    const jlong values[] = {raw, realtime, micros, static_cast<jlong>(seconds)};
    constexpr jsize count = sizeof(values) / sizeof(values[0]);
    jlongArray result = env->NewLongArray(count);
    if (result != nullptr) env->SetLongArrayRegion(result, 0, count, values);
    return result;
}
