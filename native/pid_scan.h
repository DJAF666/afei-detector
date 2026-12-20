#ifndef MAPLE_PID_SCAN_H
#define MAPLE_PID_SCAN_H

#include <stddef.h>
#include <stdint.h>

namespace pid_scan {
constexpr int kDefaultLimit = 65'536, kMaximumLimit = 262'144, kMaximumPid = 4'194'304;
constexpr unsigned kBatchSize = 64;
constexpr int64_t kBatchBudgetNs = 299'001, kCooldownMs = 300'000;

enum Status { Scanning = 0, Holding = 1, Cooling = 2, Unsupported = 3, ControlFailed = 4, ReadError = 5 };

struct Probe {
    int opened, exists;
    bool supported, closed;
};

struct ScanState {
    int limit, cursor, rounds, candidate;
    uint64_t visited;
    int64_t cooldownUntilMs;
    Status status;
};

inline int boundedLimit(int value) {
    if (value < kDefaultLimit) return kDefaultLimit;
    return value > kMaximumLimit ? kMaximumLimit : value;
}

inline ScanState initialState(int limit = kDefaultLimit) {
    return {boundedLimit(limit), 1, 0, 0, 0, 0, Scanning};
}

inline bool trailingSpace(char value) {
    return value == ' ' || value == '\t' || value == '\r' || value == '\n';
}

inline int parseLimit(const char* text, size_t length, bool& valid) {
    valid = false;
    if (text == nullptr || length == 0) return kDefaultLimit;
    size_t offset = 0;
    int value = 0;
    while (offset < length && text[offset] >= '0' && text[offset] <= '9') {
        const int digit = text[offset++] - '0';
        if (value > (kMaximumPid - digit) / 10) return kDefaultLimit;
        value = value * 10 + digit;
    }
    if (offset == 0 || value < 2) return kDefaultLimit;
    while (offset < length && trailingSpace(text[offset])) ++offset;
    if (offset != length) return kDefaultLimit;
    valid = true;
    return boundedLimit(value);
}

inline bool ready(ScanState& state, int64_t nowMs) {
    if (state.status >= Unsupported) return false;
    if (nowMs < 0 || nowMs > INT64_MAX - kCooldownMs) {
        state.status = ReadError;
        return false;
    }
    if (state.candidate > 0) {
        state.status = Holding;
        return false;
    }
    if (state.rounds >= 3) {
        if (state.cooldownUntilMs == 0) state.cooldownUntilMs = nowMs + kCooldownMs;
        if (nowMs < state.cooldownUntilMs) {
            state.status = Cooling;
            return false;
        }
        state.rounds = 0;
        state.cooldownUntilMs = 0;
    }
    state.status = Scanning;
    return true;
}

inline int nextPid(ScanState& state) {
    const int pid = state.cursor;
    state.cursor = pid >= state.limit ? 1 : pid + 1;
    if (pid >= state.limit) ++state.rounds;
    if (state.visited != UINT64_MAX) ++state.visited;
    return pid;
}

inline bool eligible(int pid, int owner, int tid) {
    return pid > 0 && pid <= kMaximumPid && pid != owner && pid != tid;
}

inline bool conflict(const Probe& value) {
    return value.supported && value.closed && value.opened == -3
            && (value.exists == 0 || value.exists == -1);
}

inline unsigned controlMask(const Probe& own, const Probe& absent) {
    if (!own.supported || !absent.supported || !own.closed || !absent.closed) return 0;
    return (own.opened == 0 ? 1U : 0U) | (own.exists == 0 ? 2U : 0U)
            | (absent.opened == -3 ? 4U : 0U) | (absent.exists == -3 ? 8U : 0U);
}

inline bool budgetExhausted(unsigned attempts, int64_t elapsedNs) {
    if (elapsedNs < 0 || attempts >= kBatchSize) return true;
    return attempts > 0 && attempts % 8 == 0 && elapsedNs >= kBatchBudgetNs;
}

inline void hold(ScanState& state, int pid) {
    if (state.status != Scanning || state.candidate != 0 || pid <= 0 || pid > state.limit) return;
    state.candidate = pid;
    state.status = Holding;
}

inline bool release(ScanState& state, int pid) {
    if (pid <= 0 || state.candidate != pid) return false;
    state.candidate = 0;
    if (state.status == Holding) state.status = Scanning;
    return true;
}

inline int64_t cooldownRemaining(const ScanState& state, int64_t nowMs) {
    return state.status == Cooling && nowMs >= 0 && state.cooldownUntilMs > nowMs
            ? state.cooldownUntilMs - nowMs : 0;
}

// Positive PID only. Successful pidfd descriptors are closed before returning.
Probe probe(int pid);
}  // namespace pid_scan
#endif
