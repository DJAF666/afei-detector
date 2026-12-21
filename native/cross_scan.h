#ifndef MAPLE_CROSS_SCAN_H
#define MAPLE_CROSS_SCAN_H

#include "pid_scan.h"

namespace cross_scan {
constexpr unsigned kCapacity = 3, kSampleCount = 4, kControlMask = 127;
constexpr int64_t kMinStepMs = 75, kMaxStepMs = 10'000, kReportAgeMs = 2'500;
constexpr int kHeaderSize = 11, kRecordSize = 22;
constexpr int kAbsentPid = 0x0fffffff;
constexpr int64_t kNanosPerSecond = 1'000'000'000;

enum Status { Scanning = 0, Unsupported = 1, ControlFailed = 2, ReadError = 3 };

struct Readings {
    int before, exists, clock, after;
};

struct Sample {
    int64_t time;
    Readings readings;
};

struct Candidate {
    int pid;
    unsigned count;
    int64_t episode;
    Sample samples[kSampleCount];
};

struct Controls {
    int ownSchedule, ownExists, ownClock, threadSchedule;
    int absentSchedule, absentExists, absentClock;
};

// CROSS follows the readable kernel range; the older pidfd scanner has a separate smaller bound.
inline int parseLimit(const char* text, size_t length, bool& valid) {
    valid = false;
    if (text == nullptr || length == 0) return pid_scan::kDefaultLimit;
    size_t offset = 0;
    int value = 0;
    while (offset < length && text[offset] >= '0' && text[offset] <= '9') {
        const int digit = text[offset++] - '0';
        if (value > (pid_scan::kMaximumPid - digit) / 10) return pid_scan::kDefaultLimit;
        value = value * 10 + digit;
    }
    if (offset == 0 || value < 2) return pid_scan::kDefaultLimit;
    while (offset < length && pid_scan::trailingSpace(text[offset])) ++offset;
    if (offset != length) return pid_scan::kDefaultLimit;
    valid = true;
    return value;
}

inline unsigned controlMask(const Controls& value) {
    return (value.ownSchedule == 0 ? 1U : 0U) | (value.ownExists == 0 ? 2U : 0U)
            | (value.ownClock == 0 ? 4U : 0U) | (value.threadSchedule == 0 ? 8U : 0U)
            | (value.absentSchedule == 3 ? 16U : 0U) | (value.absentExists == 3 ? 32U : 0U)
            | (value.absentClock == 22 ? 64U : 0U);
}

inline bool unsupported(const Controls& value) {
    return value.ownSchedule == 38 || value.ownExists == 38 || value.ownClock == 38
            || value.threadSchedule == 38 || value.absentSchedule == 38
            || value.absentExists == 38 || value.absentClock == 38;
}

// libc wrappers return -1 and a separate positive errno; unexpected values are I/O errors.
inline int normalized(long returned, int savedErrno) {
    if (returned == 0) return 0;
    return returned == -1 && savedErrno > 0 && savedErrno <= 4095 ? savedErrno : 5;
}

inline bool validClock(int64_t seconds, int64_t nanos) {
    return seconds >= 0 && nanos >= 0 && nanos < kNanosPerSecond
            && seconds <= (INT64_MAX - nanos) / kNanosPerSecond;
}

inline bool validCpuClock(int64_t seconds, int64_t nanos) {
    return seconds >= 0 && nanos >= 0 && nanos < kNanosPerSecond
            && static_cast<uint64_t>(seconds) <= (UINT64_MAX - static_cast<uint64_t>(nanos))
                    / static_cast<uint64_t>(kNanosPerSecond);
}

// Linux process CPUCLOCK_SCHED; use widened arithmetic to avoid signed left-shift overflow.
inline int32_t processClock(int pid) {
    const uint32_t encoded = ((~static_cast<uint32_t>(pid)) << 3) | 2U;
    const int64_t signedValue = encoded <= INT32_MAX ? static_cast<int64_t>(encoded)
            : static_cast<int64_t>(encoded) - (static_cast<int64_t>(UINT32_MAX) + 1);
    return static_cast<int32_t>(signedValue);
}

inline bool matches(const Readings& value) {
    return value.before == 13 && value.exists == 3
            && (value.clock == 0 || value.clock == 22) && value.after == 13;
}

inline bool unsupported(const Readings& value) {
    return value.before == 38 || value.exists == 38 || value.clock == 38 || value.after == 38;
}

inline void clear(Candidate& candidate) {
    candidate.pid = 0;
    candidate.count = 0;
    candidate.episode = 0;
}

inline void setSample(Sample& sample, int64_t time, const Readings& readings) {
    sample.time = time;
    sample.readings.before = readings.before;
    sample.readings.exists = readings.exists;
    sample.readings.clock = readings.clock;
    sample.readings.after = readings.after;
}

inline bool begin(Candidate& candidate, int pid, int64_t time, const Readings& readings) {
    clear(candidate);
    if (pid <= 0 || pid > pid_scan::kMaximumPid || time <= 0 || !matches(readings)) return false;
    candidate.pid = pid;
    candidate.count = 1;
    candidate.episode = time;
    setSample(candidate.samples[0], time, readings);
    return true;
}

// Keep the episode identity while refreshing all four proof points. A missed interval starts over.
inline bool append(Candidate& candidate, int64_t time, const Readings& readings) {
    if (candidate.pid <= 0 || candidate.count == 0 || candidate.count > kSampleCount) return false;
    const int64_t previous = candidate.samples[candidate.count - 1].time;
    if (!matches(readings) || time <= 0 || time < previous) {
        clear(candidate);
        return false;
    }
    if (time - previous < kMinStepMs) return false;
    if (time - previous > kMaxStepMs) {
        begin(candidate, candidate.pid, time, readings);
        return false;
    }
    if (candidate.count == kSampleCount) {
        for (unsigned index = 1; index < kSampleCount; ++index) {
            setSample(candidate.samples[index - 1], candidate.samples[index].time,
                    candidate.samples[index].readings);
        }
    } else {
        ++candidate.count;
    }
    setSample(candidate.samples[candidate.count - 1], time, readings);
    return candidate.count == kSampleCount;
}

inline bool due(const Candidate& candidate, int64_t now) {
    if (candidate.pid <= 0 || candidate.count == 0 || candidate.count > kSampleCount) return false;
    const int64_t last = candidate.samples[candidate.count - 1].time;
    return now >= last && now - last >= kMinStepMs;
}

inline bool confirmed(const Candidate& candidate, int64_t now) {
    if (candidate.pid <= 0 || candidate.pid > pid_scan::kMaximumPid || candidate.count != kSampleCount
            || candidate.episode <= 0 || candidate.episode > candidate.samples[0].time) return false;
    int64_t previous = 0;
    for (unsigned index = 0; index < kSampleCount; ++index) {
        const Sample& sample = candidate.samples[index];
        if (sample.time <= 0 || sample.time > now || !matches(sample.readings)) return false;
        if (index > 0 && (sample.time - previous < kMinStepMs || sample.time - previous > kMaxStepMs)) return false;
        previous = sample.time;
    }
    return now - previous <= kMaxStepMs;
}

inline bool freshControl(int64_t testedAt, int64_t now) {
    return testedAt > 0 && now >= testedAt && now - testedAt <= kReportAgeMs;
}
}  // namespace cross_scan
#endif
