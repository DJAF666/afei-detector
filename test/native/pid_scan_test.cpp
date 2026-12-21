#include "../../native/pid_scan.h"

namespace {
struct Checks {
    int count = 0;
    int firstFailure = 0;

    void expect(bool passed, int code) {
        ++count;
        if (!passed && firstFailure == 0) firstFailure = code;
    }
};

void parseLimits(Checks& checks) {
    struct Case { const char* text; size_t length; int expected; bool valid; };
    const Case cases[] = {
        {nullptr, 0, 65536, false}, {"", 0, 65536, false}, {"0", 1, 65536, false},
        {"1", 1, 65536, false}, {"2", 1, 65536, true}, {"65535", 5, 65536, true},
        {"65536", 5, 65536, true}, {"65537", 5, 65537, true},
        {"262144", 6, 262144, true}, {"262145", 6, 262144, true},
        {"4194304", 7, 262144, true}, {"4194305", 7, 65536, false},
        {"65536\r\n \t", 9, 65536, true}, {"065536", 6, 65536, true},
        {" 65536", 6, 65536, false}, {"+65536", 6, 65536, false},
        {"-1", 2, 65536, false}, {"65536x", 6, 65536, false},
        {"65 536", 6, 65536, false}, {"65536\0x", 7, 65536, false},
        {"99999999999999999999", 20, 65536, false}
    };
    int index = 0;
    for (const Case& item : cases) {
        bool valid = !item.valid;
        const int limit = pid_scan::parseLimit(item.text, item.length, valid);
        checks.expect(limit == item.expected && valid == item.valid, 100 + index++);
    }
}

void cursorAndRange(Checks& checks) {
    pid_scan::ScanState scan = pid_scan::initialState();
    checks.expect(scan.limit == 65536 && scan.cursor == 1 && scan.rounds == 0
            && scan.visited == 0 && scan.candidate == 0 && scan.status == pid_scan::Scanning, 201);
    checks.expect(pid_scan::initialState(1).limit == 65536
            && pid_scan::initialState(4194304).limit == 262144, 202);
    checks.expect(pid_scan::nextPid(scan) == 1 && scan.cursor == 2 && scan.visited == 1, 203);
    scan.cursor = scan.limit;
    checks.expect(pid_scan::nextPid(scan) == 65536 && scan.cursor == 1
            && scan.rounds == 1 && scan.visited == 2, 204);
    scan.visited = UINT64_MAX;
    pid_scan::nextPid(scan);
    checks.expect(scan.visited == UINT64_MAX && scan.cursor == 2, 205);
    checks.expect(!pid_scan::eligible(42, 42, 43) && !pid_scan::eligible(43, 42, 43), 206);
    checks.expect(!pid_scan::eligible(0, 42, 43) && !pid_scan::eligible(-1, 42, 43), 207);
    checks.expect(pid_scan::eligible(1, 42, 43) && pid_scan::eligible(4194304, 42, 43)
            && !pid_scan::eligible(4194305, 42, 43), 208);
}

void batchBudget(Checks& checks) {
    checks.expect(!pid_scan::budgetExhausted(0, 0), 301);
    checks.expect(!pid_scan::budgetExhausted(7, 299001), 302);
    checks.expect(!pid_scan::budgetExhausted(8, 299000), 303);
    checks.expect(pid_scan::budgetExhausted(8, 299001), 304);
    checks.expect(pid_scan::budgetExhausted(16, 299001), 305);
    checks.expect(!pid_scan::budgetExhausted(63, 0), 306);
    checks.expect(pid_scan::budgetExhausted(64, 0), 307);
    checks.expect(pid_scan::budgetExhausted(65, 0), 308);
    checks.expect(pid_scan::budgetExhausted(0, -1), 309);
    checks.expect(pid_scan::budgetExhausted(7, -1), 310);
    checks.expect(pid_scan::kBatchSize == 64 && pid_scan::kBatchBudgetNs == 299001, 311);
    checks.expect(pid_scan::kBatchPauseNs == 10000000
            && pid_scan::kBatchPauseNs > pid_scan::kBatchBudgetNs, 312);
}

void controlsAndConflict(Checks& checks) {
    const pid_scan::Probe own{0, 0, true, true}, absent{-3, -3, true, true};
    checks.expect(pid_scan::controlMask(own, absent) == 15, 401);
    checks.expect(pid_scan::controlMask({-3, 0, true, true}, absent) == 14, 402);
    checks.expect(pid_scan::controlMask({0, -1, true, true}, absent) == 13, 403);
    checks.expect(pid_scan::controlMask(own, {0, -3, true, true}) == 11, 404);
    checks.expect(pid_scan::controlMask(own, {-3, -1, true, true}) == 7, 405);
    checks.expect(pid_scan::controlMask({0, 0, false, true}, absent) == 0, 406);
    checks.expect(pid_scan::controlMask(own, {-3, -3, false, true}) == 0, 407);
    checks.expect(pid_scan::controlMask({0, 0, true, false}, absent) == 0, 408);
    checks.expect(pid_scan::controlMask(own, {-3, -3, true, false}) == 0, 409);
    checks.expect(pid_scan::conflict({-3, 0, true, true}), 410);
    checks.expect(pid_scan::conflict({-3, -1, true, true}), 411);
    checks.expect(!pid_scan::conflict({0, -1, true, true}), 412);
    checks.expect(!pid_scan::conflict({-3, -3, true, true}), 413);
    checks.expect(!pid_scan::conflict({-1, -1, true, true}), 414);
    checks.expect(!pid_scan::conflict({-3, -13, true, true}), 415);
    checks.expect(!pid_scan::conflict({-3, -1, false, true}), 416);
    checks.expect(!pid_scan::conflict({-3, -1, true, false}), 417);
}

void candidateLifetime(Checks& checks) {
    pid_scan::ScanState scan = pid_scan::initialState();
    for (int i = 0; i < 51; ++i) pid_scan::nextPid(scan);
    pid_scan::hold(scan, 0);
    pid_scan::hold(scan, 65537);
    checks.expect(scan.candidate == 0 && scan.status == pid_scan::Scanning, 501);
    pid_scan::hold(scan, 51);
    checks.expect(scan.candidate == 51 && scan.status == pid_scan::Holding, 502);
    pid_scan::hold(scan, 52);
    checks.expect(scan.candidate == 51, 503);
    checks.expect(!pid_scan::ready(scan, 1000) && !pid_scan::ready(scan, 301000)
            && scan.cursor == 52 && scan.visited == 51, 504);
    checks.expect(!pid_scan::release(scan, 52) && !pid_scan::release(scan, 0)
            && scan.candidate == 51, 505);
    checks.expect(pid_scan::release(scan, 51) && scan.candidate == 0
            && scan.status == pid_scan::Scanning && scan.cursor == 52 && scan.visited == 51, 506);
    checks.expect(!pid_scan::release(scan, 51) && pid_scan::ready(scan, 301001), 507);
    checks.expect(pid_scan::nextPid(scan) == 52 && scan.visited == 52, 508);
}

bool advance(pid_scan::ScanState& scan, int count, int64_t nowMs) {
    for (int i = 0; i < count; ++i) {
        if (!pid_scan::ready(scan, nowMs)) return false;
        pid_scan::nextPid(scan);
    }
    return true;
}

void continuousRounds(Checks& checks) {
    pid_scan::ScanState scan = pid_scan::initialState();
    checks.expect(advance(scan, scan.limit * 3, 1000), 601);
    checks.expect(scan.rounds == 3 && scan.cursor == 1 && scan.visited == 196608, 602);
    checks.expect(pid_scan::ready(scan, 1000) && scan.status == pid_scan::Scanning, 603);
    checks.expect(advance(scan, scan.limit, 1000)
            && scan.rounds == 4 && scan.cursor == 1 && scan.visited == 262144, 604);
    checks.expect(advance(scan, scan.limit * 4, 1001)
            && scan.rounds == 8 && scan.cursor == 1 && scan.visited == 524288, 605);
    scan.status = pid_scan::Cooling;
    checks.expect(pid_scan::ready(scan, 1002) && scan.status == pid_scan::Scanning, 606);
}

void lateCandidate(Checks& checks) {
    pid_scan::ScanState scan = pid_scan::initialState();
    checks.expect(advance(scan, scan.limit * 3, 1000), 611);
    // The target begins producing a conflict only after the original three-round boundary.
    for (int i = 0; i < 64 && pid_scan::ready(scan, 1001); ++i) {
        const int pid = pid_scan::nextPid(scan);
        if (pid == 51 && pid_scan::conflict({-3, -1, true, true})) pid_scan::hold(scan, pid);
    }
    checks.expect(scan.status == pid_scan::Holding && scan.candidate == 51
            && scan.rounds == 3 && scan.cursor == 52 && scan.visited == 196659, 612);
    checks.expect(!pid_scan::ready(scan, 301001) && scan.visited == 196659, 613);
    checks.expect(pid_scan::release(scan, 51) && pid_scan::ready(scan, 301001), 614);
    checks.expect(pid_scan::nextPid(scan) == 52 && scan.visited == 196660, 615);
}

void failureBoundaries(Checks& checks) {
    for (int status = pid_scan::Unsupported; status <= pid_scan::ReadError; ++status) {
        pid_scan::ScanState scan = pid_scan::initialState();
        pid_scan::hold(scan, 51);
        scan.status = static_cast<pid_scan::Status>(status);
        checks.expect(!pid_scan::ready(scan, 1000) && scan.status == status, 700 + status);
        checks.expect(pid_scan::release(scan, 51) && scan.status == status
                && !pid_scan::ready(scan, 2000), 710 + status);
        pid_scan::hold(scan, 52);
        checks.expect(scan.candidate == 0 && scan.status == status, 720 + status);
    }
    pid_scan::ScanState negative = pid_scan::initialState();
    checks.expect(!pid_scan::ready(negative, -1) && negative.status == pid_scan::ReadError, 731);
    pid_scan::ScanState maximumTime = pid_scan::initialState();
    checks.expect(pid_scan::ready(maximumTime, INT64_MAX)
            && maximumTime.status == pid_scan::Scanning, 732);
}

void counterBoundaries(Checks& checks) {
    pid_scan::ScanState scan = pid_scan::initialState();
    scan.cursor = scan.limit;
    scan.rounds = INT_MAX - 1;
    scan.visited = UINT64_MAX - 1;
    checks.expect(pid_scan::ready(scan, INT64_MAX) && pid_scan::nextPid(scan) == scan.limit
            && scan.rounds == INT_MAX && scan.visited == UINT64_MAX && scan.cursor == 1, 741);
    scan.cursor = scan.limit;
    checks.expect(pid_scan::ready(scan, INT64_MAX) && pid_scan::nextPid(scan) == scan.limit
            && scan.rounds == INT_MAX && scan.visited == UINT64_MAX && scan.cursor == 1, 742);
    pid_scan::hold(scan, scan.limit);
    checks.expect(!pid_scan::ready(scan, INT64_MAX) && scan.candidate == scan.limit, 743);
    checks.expect(pid_scan::release(scan, scan.limit) && pid_scan::ready(scan, INT64_MAX)
            && pid_scan::nextPid(scan) == 1 && scan.cursor == 2 && scan.rounds == INT_MAX, 744);
}
}  // namespace

// No CRT or Android calls: this executable tests the production header's pure state transitions.
extern "C" int pid_test_start() {
    Checks checks;
    parseLimits(checks);
    cursorAndRange(checks);
    batchBudget(checks);
    controlsAndConflict(checks);
    candidateLifetime(checks);
    continuousRounds(checks);
    lateCandidate(checks);
    failureBoundaries(checks);
    counterBoundaries(checks);
    if (checks.firstFailure != 0) return checks.firstFailure;
#if defined(MAPLE_PID_TEST_COUNT)
    return checks.count;
#else
    return 0;
#endif
}
