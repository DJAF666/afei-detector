#include "pid_scan.h"

#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <limits.h>
#include <new>
#include <pthread.h>
#include <signal.h>
#include <stdlib.h>
#include <time.h>
#include <unistd.h>

namespace pid_scan {
namespace {
using OpenPid = int (*)(pid_t, unsigned int);
constexpr int64_t kNanosPerSecond = 1'000'000'000, kNanosPerMilli = 1'000'000;
constexpr int64_t kControlIntervalMs = 1'000;

class Fd final {
public:
    explicit Fd(int value) : value_(value) {}
    Fd(const Fd&) = delete;
    Fd& operator=(const Fd&) = delete;
    ~Fd() { if (value_ >= 0) close(value_); }
    bool finish() {
        if (value_ < 0) return true;
        const int value = value_;
        value_ = -1;
        return close(value) == 0;
    }
private:
    int value_;
};

Probe query(OpenPid openPid, int pid) {
    if (openPid == nullptr || pid <= 0) return {0, 0, false, true};
    const int descriptor = openPid(pid, 0);
    const int opened = descriptor < 0 ? -errno : 0;
    Fd owned(descriptor);
    const int exists = kill(pid, 0) == 0 ? 0 : -errno;
    return {opened, exists, true, owned.finish()};
}

struct Worker {
    pthread_mutex_t mutex;
    pthread_cond_t wake;
    pthread_t thread;
    bool stopped, started;
    int owner, tid;
    OpenPid backend;
    ScanState scan;
    int64_t lastTimeNs, lastControlMs;
};

class Lock final {
public:
    explicit Lock(Worker& worker) : mutex_(worker.mutex) { pthread_mutex_lock(&mutex_); }
    Lock(const Lock&) = delete;
    Lock& operator=(const Lock&) = delete;
    ~Lock() { pthread_mutex_unlock(&mutex_); }
private:
    pthread_mutex_t& mutex_;
};

int64_t nowNs() {
    timespec time{};
    if (clock_gettime(CLOCK_BOOTTIME, &time) != 0 || time.tv_sec < 0
            || time.tv_nsec < 0 || time.tv_nsec >= kNanosPerSecond) return -1;
    if (time.tv_sec > (INT64_MAX - time.tv_nsec) / kNanosPerSecond) return -1;
    return static_cast<int64_t>(time.tv_sec) * kNanosPerSecond + time.tv_nsec;
}

void fail(Worker& worker, Status status) {
    Lock lock(worker);
    worker.scan.status = status;
    worker.scan.candidate = 0;
}

bool validTime(Worker& worker, int64_t timeNs) {
    if (timeNs < kNanosPerMilli || timeNs < worker.lastTimeNs) {
        fail(worker, ReadError);
        return false;
    }
    worker.lastTimeNs = timeNs;
    return true;
}

int loadLimit(bool& closed) {
    const int descriptor = open("/proc/sys/kernel/pid_max", O_RDONLY | O_CLOEXEC);
    if (descriptor < 0) return kDefaultLimit;
    Fd file(descriptor);
    char text[32];
    const ssize_t count = read(descriptor, text, sizeof(text));
    closed = file.finish();
    if (count <= 0 || static_cast<size_t>(count) == sizeof(text)) return kDefaultLimit;
    bool valid = false;
    return parseLimit(text, static_cast<size_t>(count), valid);
}

bool controls(Worker& worker, int64_t nowMs) {
    if (worker.lastControlMs >= 0 && nowMs - worker.lastControlMs < kControlIntervalMs) return true;
    const Probe own = query(worker.backend, worker.owner);
    const Probe absent = query(worker.backend, INT_MAX);
    if (!own.supported || !absent.supported || own.opened == -ENOSYS || absent.opened == -ENOSYS) {
        fail(worker, Unsupported);
        return false;
    }
    if (controlMask(own, absent) != 15) {
        fail(worker, ControlFailed);
        return false;
    }
    worker.lastControlMs = nowMs;
    return true;
}

bool scanOne(Worker& worker, int pid) {
    if (!eligible(pid, worker.owner, worker.tid)) return false;
    const Probe value = query(worker.backend, pid);
    if (!value.closed) {
        fail(worker, ControlFailed);
        return true;
    }
    if (!value.supported || value.opened == -ENOSYS) {
        fail(worker, Unsupported);
        return true;
    }
    if (!conflict(value)) return false;
    Lock lock(worker);
    if (!worker.stopped) hold(worker.scan, pid);
    return true;
}

bool scanBatch(Worker& worker, int64_t beganNs) {
    for (unsigned attempts = 1; attempts <= kBatchSize; ++attempts) {
        int pid;
        {
            Lock lock(worker);
            if (worker.stopped) return false;
            if (!ready(worker.scan, beganNs / kNanosPerMilli)) return true;
            pid = nextPid(worker.scan);
        }
        if (scanOne(worker, pid)) return true;
        if (attempts % 8 != 0) continue;
        const int64_t current = nowNs();
        if (!validTime(worker, current)) return false;
        if (budgetExhausted(attempts, current - beganNs)) return true;
    }
    return true;
}

bool pause(Worker& worker) {
    Lock lock(worker);
    if (worker.stopped || worker.scan.status >= Unsupported) return false;
    timespec until{};
    if (clock_gettime(CLOCK_MONOTONIC, &until) != 0) {
        worker.scan.status = ReadError;
        worker.scan.candidate = 0;
        return false;
    }
    // Continuous discovery yields between bounded batches instead of sleeping for whole rounds.
    until.tv_nsec += worker.scan.status == Scanning ? kBatchPauseNs : kNanosPerSecond;
    until.tv_sec += until.tv_nsec / kNanosPerSecond;
    until.tv_nsec %= kNanosPerSecond;
    const int result = pthread_cond_timedwait(&worker.wake, &worker.mutex, &until);
    if (result != 0 && result != ETIMEDOUT) {
        worker.scan.status = ReadError;
        worker.scan.candidate = 0;
        return false;
    }
    return !worker.stopped;
}

void* run(void* argument) {
    auto& worker = *static_cast<Worker*>(argument);
    worker.tid = gettid();
    while (true) {
        const int64_t current = nowNs();
        if (!validTime(worker, current) || !controls(worker, current / kNanosPerMilli)) break;
        if (!scanBatch(worker, current) || !pause(worker)) break;
    }
    return nullptr;
}

bool initCondition(Worker& worker) {
    pthread_condattr_t attributes;
    if (pthread_condattr_init(&attributes) != 0) return false;
    const int configured = pthread_condattr_setclock(&attributes, CLOCK_MONOTONIC);
    const int initialized = configured == 0 ? pthread_cond_init(&worker.wake, &attributes) : configured;
    pthread_condattr_destroy(&attributes);
    return initialized == 0;
}

Worker* create() {
    void* memory = calloc(1, sizeof(Worker));
    if (memory == nullptr) return nullptr;
    auto* worker = ::new (memory) Worker{};
    worker->scan = initialState();
    worker->owner = getpid();
    worker->lastControlMs = -1;
    worker->backend = reinterpret_cast<OpenPid>(dlsym(RTLD_DEFAULT, "pidfd_open"));
    if (pthread_mutex_init(&worker->mutex, nullptr) != 0) {
        free(memory);
        return nullptr;
    }
    if (!initCondition(*worker)) {
        pthread_mutex_destroy(&worker->mutex);
        free(memory);
        return nullptr;
    }
    bool closed = true;
    worker->scan.limit = loadLimit(closed);
    if (!closed) worker->scan.status = ReadError;
    else if (worker->backend == nullptr) worker->scan.status = Unsupported;
    return worker;
}

void destroy(Worker* worker) {
    if (worker == nullptr) return;
    {
        Lock lock(*worker);
        worker->stopped = true;
        pthread_cond_signal(&worker->wake);
    }
    // A failed join does not prove termination: retain the stopped state rather than risk UAF.
    if (worker->started && pthread_join(worker->thread, nullptr) != 0) {
        fail(*worker, ReadError);
        return;
    }
    pthread_cond_destroy(&worker->wake);
    pthread_mutex_destroy(&worker->mutex);
    worker->~Worker();
    free(worker);
}

Worker* from(jlong handle) {
    return reinterpret_cast<Worker*>(static_cast<uintptr_t>(handle));
}
}  // namespace

Probe probe(int pid) {
    const auto backend = reinterpret_cast<OpenPid>(dlsym(RTLD_DEFAULT, "pidfd_open"));
    return query(backend, pid);
}
}  // namespace pid_scan

extern "C" JNIEXPORT jlong JNICALL
Java_local_maple_monitor_NativeRead_pidScanStart(JNIEnv*, jclass) {
    auto* worker = pid_scan::create();
    if (worker == nullptr) return 0;
    if (worker->scan.status < pid_scan::Unsupported) {
        if (pthread_create(&worker->thread, nullptr, pid_scan::run, worker) != 0) {
            pid_scan::destroy(worker);
            return 0;
        }
        worker->started = true;
    }
    return static_cast<jlong>(reinterpret_cast<uintptr_t>(worker));
}

// Java serializes snapshot/release/stop for each handle and never reuses a stopped handle.
extern "C" JNIEXPORT jlongArray JNICALL
Java_local_maple_monitor_NativeRead_pidScanSnapshot(JNIEnv* env, jclass, jlong handle) {
    auto* worker = pid_scan::from(handle);
    if (worker == nullptr) return nullptr;
    const int64_t now = pid_scan::nowNs();
    jlong values[8];
    {
        pid_scan::Lock lock(*worker);
        if (now < 0) {
            worker->scan.status = pid_scan::ReadError;
            worker->scan.candidate = 0;
        }
        auto& scan = worker->scan;
        const int64_t visited = scan.visited > INT64_MAX ? INT64_MAX : static_cast<int64_t>(scan.visited);
        values[0] = 1;
        values[1] = scan.status;
        values[2] = scan.limit;
        values[3] = scan.cursor;
        values[4] = scan.rounds;
        values[5] = visited;
        values[6] = 0;  // Retain the version-1 cooldown field without emitting a discovery gap.
        values[7] = scan.candidate;
    }
    jlongArray result = env->NewLongArray(8);
    if (result != nullptr) env->SetLongArrayRegion(result, 0, 8, values);
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_local_maple_monitor_NativeRead_pidScanRelease(JNIEnv*, jclass, jlong handle, jint pid) {
    auto* worker = pid_scan::from(handle);
    if (worker == nullptr) return;
    pid_scan::Lock lock(*worker);
    if (pid_scan::release(worker->scan, pid)) pthread_cond_signal(&worker->wake);
}

extern "C" JNIEXPORT void JNICALL
Java_local_maple_monitor_NativeRead_pidScanStop(JNIEnv*, jclass, jlong handle) {
    pid_scan::destroy(pid_scan::from(handle));
}
