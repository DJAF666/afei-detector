#include "cross_scan.h"

#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <linux/sched/types.h>
#include <new>
#include <poll.h>
#include <pthread.h>
#include <signal.h>
#include <stdlib.h>
#include <sys/syscall.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

namespace cross_scan {
namespace {
constexpr int64_t kNanosPerMilli = 1'000'000, kControlIntervalMs = 1'000;
constexpr int kProbeTimeoutMs = 150, kReapTimeoutMs = 100, kBlockedExit = 125, kProbeErrorExit = 126;
static_assert(sizeof(sched_attr) == 56, "CROSS scheduler ABI must match the 56-byte request");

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

struct Worker {
    pthread_mutex_t mutex;
    pthread_cond_t wake;
    pthread_t thread;
    bool stopped, started, initialized, reaping, selfOwned;
    int owner, tid;
    pid_t capabilityChild;
    Status status;
    unsigned mask;
    pid_scan::ScanState range;
    Candidate candidates[kCapacity];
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

int scheduleStatus(int pid) {
    sched_attr attributes{};
    const long returned = syscall(__NR_sched_getattr, pid, &attributes, sizeof(attributes), 0U);
    const int savedErrno = errno;
    return normalized(returned, savedErrno);
}

int existenceStatus(int pid) {
    const int returned = kill(pid, 0);
    const int savedErrno = errno;
    return normalized(returned, savedErrno);
}

int cpuClockStatus(int pid) {
    timespec time{};
    const int returned = clock_gettime(static_cast<clockid_t>(processClock(pid)), &time);
    const int savedErrno = errno;
    const int status = normalized(returned, savedErrno);
    if (status != 0) return status;
    return validCpuClock(time.tv_sec, time.tv_nsec) ? 0 : EIO;
}

Controls readControls(int owner, int tid) {
    return {scheduleStatus(owner), existenceStatus(owner), cpuClockStatus(owner),
            scheduleStatus(tid), scheduleStatus(kAbsentPid), existenceStatus(kAbsentPid),
            cpuClockStatus(kAbsentPid)};
}

void blockedSyscall(int) { _exit(kBlockedExit); }

[[noreturn]] void childProbe(int reader, int writer) {
    close(reader);
    struct sigaction action{};
    action.sa_handler = blockedSyscall;
    if (sigemptyset(&action.sa_mask) != 0 || sigaction(SIGSYS, &action, nullptr) != 0) _exit(kProbeErrorExit);
    const uint32_t mask = controlMask(readControls(getpid(), gettid()));
    const ssize_t written = write(writer, &mask, sizeof(mask));
    _exit(written == static_cast<ssize_t>(sizeof(mask)) ? 0 : kProbeErrorExit);
}

int64_t monotonicNs() {
    timespec current{};
    if (clock_gettime(CLOCK_MONOTONIC, &current) != 0 || !validClock(current.tv_sec, current.tv_nsec)) return -1;
    return static_cast<int64_t>(current.tv_sec) * kNanosPerSecond + current.tv_nsec;
}

int remainingMs(int64_t start, int budgetMs) {
    const int64_t current = monotonicNs();
    if (start < 0 || current < start) return 0;
    const int64_t elapsed = (current - start) / kNanosPerMilli;
    return elapsed >= budgetMs ? 0 : budgetMs - static_cast<int>(elapsed);
}

int pollProbe(int descriptor, int64_t start) {
    pollfd input{descriptor, POLLIN | POLLHUP, 0};
    for (int remaining; (remaining = remainingMs(start, kProbeTimeoutMs)) > 0;) {
        const int result = poll(&input, 1, remaining);
        if (result >= 0 || errno != EINTR) return result;
    }
    return 0;
}

enum ChildState { ChildReaped, ChildRunning, ChildLost };

ChildState waitChild(pid_t child, int64_t began, int budget, int& status) {
    do {
        const pid_t reaped = waitpid(child, &status, WNOHANG);
        if (reaped == child) return ChildReaped;
        if (reaped < 0 && errno != EINTR) return ChildLost;
        const timespec pause{0, 1'000'000};
        nanosleep(&pause, nullptr);
    } while (remainingMs(began, budget) > 0);
    return ChildRunning;
}

ChildState finishChild(Worker& worker, pid_t child, int64_t began, int& status) {
    ChildState state = waitChild(child, began, kProbeTimeoutMs, status);
    if (state != ChildRunning) return state;
    kill(child, SIGKILL);  // Only our un-reaped capability child, never a scan target.
    state = waitChild(child, monotonicNs(), kReapTimeoutMs, status);
    if (state == ChildRunning) {
        Lock lock(worker);
        worker.capabilityChild = child;
        worker.reaping = true;
    }
    return state;
}

Status guardedControls(Worker& worker) {
    int descriptors[2];
    if (pipe2(descriptors, O_CLOEXEC | O_NONBLOCK) != 0) return ReadError;
    Fd reader(descriptors[0]), writer(descriptors[1]);
    const pid_t child = fork();
    if (child < 0) return ReadError;
    if (child == 0) childProbe(descriptors[0], descriptors[1]);
    const bool closed = writer.finish();
    const int64_t began = monotonicNs();
    const int polled = closed ? pollProbe(descriptors[0], began) : -1;
    uint32_t mask = 0;
    const ssize_t count = polled > 0 ? read(descriptors[0], &mask, sizeof(mask)) : -1;
    int status = 0;
    const ChildState state = finishChild(worker, child, began, status);
    if (!reader.finish() || state == ChildLost) return ReadError;
    if (state == ChildRunning) return Unsupported;
    if (polled <= 0 || !WIFEXITED(status) || WEXITSTATUS(status) == kBlockedExit) return Unsupported;
    if (WEXITSTATUS(status) != 0 || count != static_cast<ssize_t>(sizeof(mask))) return ReadError;
    return mask == kControlMask ? Scanning : ControlFailed;
}

Readings query(int pid, bool discovery) {
    const int before = scheduleStatus(pid);
    if (discovery && before != EACCES) return {before, -1, -1, -1};
    const int exists = existenceStatus(pid);
    const int clock = cpuClockStatus(pid);
    const int after = scheduleStatus(pid);
    return {before, exists, clock, after};
}

int64_t nowNs() {
    timespec time{};
    if (clock_gettime(CLOCK_BOOTTIME, &time) != 0 || !validClock(time.tv_sec, time.tv_nsec)) return -1;
    return static_cast<int64_t>(time.tv_sec) * kNanosPerSecond + time.tv_nsec;
}

void fail(Worker& worker, Status status) {
    Lock lock(worker);
    worker.status = status;
    worker.mask = 0;
    for (Candidate& candidate : worker.candidates) clear(candidate);
}

bool validTime(Worker& worker, int64_t value) {
    if (value < kNanosPerMilli || value < worker.lastTimeNs) {
        fail(worker, ReadError);
        return false;
    }
    worker.lastTimeNs = value;
    return true;
}

int loadLimit(bool& closed) {
    const int descriptor = open("/proc/sys/kernel/pid_max", O_RDONLY | O_CLOEXEC);
    if (descriptor < 0) return pid_scan::kDefaultLimit;
    Fd file(descriptor);
    char text[32];
    const ssize_t count = read(descriptor, text, sizeof(text));
    closed = file.finish();
    if (count <= 0 || static_cast<size_t>(count) == sizeof(text)) return pid_scan::kDefaultLimit;
    bool valid = false;
    return parseLimit(text, static_cast<size_t>(count), valid);
}

bool needsReview(Worker& worker, int64_t now) {
    Lock lock(worker);
    for (const Candidate& candidate : worker.candidates) {
        if (due(candidate, now)) return true;
    }
    return false;
}

bool controls(Worker& worker, int64_t now, bool force) {
    if (!force && freshControl(worker.lastControlMs, now)
            && now - worker.lastControlMs < kControlIntervalMs) return true;
    const Controls value = readControls(worker.owner, worker.tid);
    const unsigned mask = controlMask(value);
    if (mask != kControlMask) {
        fail(worker, unsupported(value) ? Unsupported : ControlFailed);
        return false;
    }
    Lock lock(worker);
    worker.mask = mask;
    worker.lastControlMs = now;
    return !worker.stopped && worker.status == Scanning;
}

bool review(Worker& worker, int64_t now) {
    for (unsigned index = 0; index < kCapacity; ++index) {
        int pid;
        {
            Lock lock(worker);
            if (worker.stopped || worker.status != Scanning) return false;
            if (!due(worker.candidates[index], now)) continue;
            pid = worker.candidates[index].pid;
        }
        const Readings value = query(pid, false);
        if (unsupported(value)) {
            fail(worker, Unsupported);
            return false;
        }
        const int64_t after = nowNs();
        if (!validTime(worker, after)) return false;
        Lock lock(worker);
        append(worker.candidates[index], after / kNanosPerMilli, value);
    }
    return true;
}

bool slotAvailable(const Worker& worker) {
    for (const Candidate& candidate : worker.candidates) if (candidate.pid == 0) return true;
    return false;
}

bool tracked(const Worker& worker, int pid) {
    for (const Candidate& candidate : worker.candidates) if (candidate.pid == pid) return true;
    return false;
}

bool scanOne(Worker& worker, int pid) {
    if (!pid_scan::eligible(pid, worker.owner, worker.tid)) return true;
    {
        Lock lock(worker);
        if (tracked(worker, pid)) return true;
    }
    const Readings value = query(pid, true);
    if (unsupported(value)) {
        fail(worker, Unsupported);
        return false;
    }
    if (!matches(value)) return true;
    const int64_t after = nowNs();
    if (!validTime(worker, after)) return false;
    Lock lock(worker);
    if (worker.stopped || worker.status != Scanning) return false;
    for (Candidate& candidate : worker.candidates) {
        if (candidate.pid == 0) {
            begin(candidate, pid, after / kNanosPerMilli, value);
            break;
        }
    }
    return true;
}

bool scanBatch(Worker& worker, int64_t beganNs) {
    for (unsigned attempts = 1; attempts <= pid_scan::kBatchSize; ++attempts) {
        int pid;
        {
            Lock lock(worker);
            if (worker.stopped || worker.status != Scanning) return false;
            if (!slotAvailable(worker)) return true;
            pid = pid_scan::nextPid(worker.range);
        }
        if (!scanOne(worker, pid)) return false;
        if (attempts % 8 != 0) continue;
        const int64_t current = nowNs();
        if (!validTime(worker, current)) return false;
        if (pid_scan::budgetExhausted(attempts, current - beganNs)) break;
    }
    return true;
}

bool pause(Worker& worker) {
    Lock lock(worker);
    if (worker.stopped || worker.status != Scanning) return false;
    timespec until{};
    if (clock_gettime(CLOCK_MONOTONIC, &until) != 0) {
        worker.status = ReadError;
        worker.mask = 0;
        return false;
    }
    until.tv_nsec += pid_scan::kBatchPauseNs;
    until.tv_sec += until.tv_nsec / kNanosPerSecond;
    until.tv_nsec %= kNanosPerSecond;
    const int result = pthread_cond_timedwait(&worker.wake, &worker.mutex, &until);
    if (result != 0 && result != ETIMEDOUT) {
        worker.status = ReadError;
        worker.mask = 0;
        return false;
    }
    return !worker.stopped;
}

void releaseWorker(Worker* worker) {
    pthread_cond_destroy(&worker->wake);
    pthread_mutex_destroy(&worker->mutex);
    worker->~Worker();
    free(worker);
}

void reapCapabilityChild(Worker& worker) {
    int status = 0;
    pid_t reaped;
    do { reaped = waitpid(worker.capabilityChild, &status, 0); } while (reaped < 0 && errno == EINTR);
    bool release;
    {
        Lock lock(worker);
        worker.capabilityChild = 0;
        worker.reaping = false;
        release = worker.selfOwned;
    }
    if (release) releaseWorker(&worker);
}

void* run(void* argument) {
    auto& worker = *static_cast<Worker*>(argument);
    {
        Lock lock(worker);
        worker.tid = gettid();
    }
    const Status permitted = guardedControls(worker);
    if (permitted != Scanning) fail(worker, permitted);
    int64_t current = nowNs();
    bool ready = permitted == Scanning && validTime(worker, current)
            && controls(worker, current / kNanosPerMilli, true);
    {
        Lock lock(worker);
        worker.initialized = true;
        pthread_cond_signal(&worker.wake);
    }
    if (worker.reaping) {
        reapCapabilityChild(worker);
        return nullptr;
    }
    while (ready) {
        const int64_t time = current / kNanosPerMilli;
        if (!controls(worker, time, needsReview(worker, time)) || !review(worker, time)) break;
        if (!scanBatch(worker, current) || !pause(worker)) break;
        current = nowNs();
        ready = validTime(worker, current);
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
    worker->range = pid_scan::initialState();
    worker->owner = getpid();
    worker->lastControlMs = -1;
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
    worker->range.limit = loadLimit(closed);
    if (!closed) worker->status = ReadError;
    return worker;
}

void destroy(Worker* worker) {
    if (worker == nullptr) return;
    {
        Lock lock(*worker);
        worker->stopped = true;
        pthread_cond_signal(&worker->wake);
        if (worker->reaping) {
            // The bounded probe already reported failure. Its worker alone owns eventual child reaping.
            if (pthread_detach(worker->thread) == 0) worker->selfOwned = true;
            return;
        }
    }
    // A failed join does not prove termination; never free memory still reachable by the worker.
    if (worker->started && pthread_join(worker->thread, nullptr) != 0) return;
    releaseWorker(worker);
}

bool start(Worker& worker) {
    if (pthread_create(&worker.thread, nullptr, run, &worker) != 0) return false;
    worker.started = true;
    Lock lock(worker);
    while (!worker.initialized) {
        if (pthread_cond_wait(&worker.wake, &worker.mutex) != 0) return false;
    }
    return true;
}

Worker* from(jlong handle) {
    return reinterpret_cast<Worker*>(static_cast<uintptr_t>(handle));
}

void writeCandidate(jlong* out, const Candidate& candidate) {
    out[0] = candidate.pid;
    out[1] = candidate.episode;
    for (unsigned index = 0; index < kSampleCount; ++index) {
        const Sample& sample = candidate.samples[index];
        const unsigned offset = 2 + index * 5;
        out[offset] = sample.time;
        out[offset + 1] = sample.readings.before;
        out[offset + 2] = sample.readings.exists;
        out[offset + 3] = sample.readings.clock;
        out[offset + 4] = sample.readings.after;
    }
}

int snapshot(Worker& worker, jlong* out) {
    Lock lock(worker);
    const int64_t now = nowNs() / kNanosPerMilli;
    Status status = worker.status;
    if (now <= 0) status = ReadError;
    else if (status == Scanning && !freshControl(worker.lastControlMs, now)) status = ControlFailed;
    const auto& range = worker.range;
    out[0] = 1;
    out[1] = status;
    out[2] = worker.owner;
    out[3] = worker.tid;
    out[4] = range.limit;
    out[5] = range.cursor;
    out[6] = range.rounds;
    out[7] = range.visited > INT64_MAX ? INT64_MAX : static_cast<jlong>(range.visited);
    out[8] = status == Scanning ? worker.mask : 0;
    out[9] = now;
    int count = 0;
    for (const Candidate& candidate : worker.candidates) {
        if (status != Scanning || !confirmed(candidate, now)) continue;
        writeCandidate(out + kHeaderSize + count * kRecordSize, candidate);
        ++count;
    }
    out[10] = count;
    return kHeaderSize + count * kRecordSize;
}
}  // namespace
}  // namespace cross_scan

extern "C" JNIEXPORT jlong JNICALL
Java_local_maple_monitor_NativeRead_crossScanStart(JNIEnv*, jclass) {
    auto* worker = cross_scan::create();
    if (worker == nullptr) return 0;
    if (!cross_scan::start(*worker)) {
        cross_scan::destroy(worker);
        return 0;
    }
    return static_cast<jlong>(reinterpret_cast<uintptr_t>(worker));
}

// CrossScanner serializes snapshot/stop and discards a stopped handle before another JNI call.
extern "C" JNIEXPORT jlongArray JNICALL
Java_local_maple_monitor_NativeRead_crossScanSnapshot(JNIEnv* env, jclass, jlong handle) {
    auto* worker = cross_scan::from(handle);
    if (worker == nullptr) return nullptr;
    jlong values[cross_scan::kHeaderSize + cross_scan::kCapacity * cross_scan::kRecordSize];
    const int size = cross_scan::snapshot(*worker, values);
    jlongArray result = env->NewLongArray(size);
    if (result != nullptr) env->SetLongArrayRegion(result, 0, size, values);
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_local_maple_monitor_NativeRead_crossScanStop(JNIEnv*, jclass, jlong handle) {
    cross_scan::destroy(cross_scan::from(handle));
}
