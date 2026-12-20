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

void cooldownBoundaries(Checks& checks) {
    pid_scan::ScanState scan = pid_scan::initialState();
    scan.rounds = 2;
    checks.expect(pid_scan::ready(scan, 1000), 601);
    scan.cursor = scan.limit;
    pid_scan::nextPid(scan);
    checks.expect(scan.rounds == 3 && !pid_scan::ready(scan, 1000)
            && scan.status == pid_scan::Cooling && scan.cooldownUntilMs == 301000, 602);
    checks.expect(pid_scan::cooldownRemaining(scan, 1000) == 300000, 603);
    checks.expect(!pid_scan::ready(scan, 300999) && pid_scan::cooldownRemaining(scan, 300999) == 1, 604);
    checks.expect(pid_scan::ready(scan, 301000) && scan.rounds == 0
            && scan.cooldownUntilMs == 0 && scan.cursor == 1, 605);
    checks.expect(pid_scan::cooldownRemaining(scan, 301000) == 0, 606);
    scan.rounds = 3;
    pid_scan::hold(scan, 51);
    checks.expect(!pid_scan::ready(scan, 500000) && scan.status == pid_scan::Holding
            && scan.cooldownUntilMs == 0, 607);
    pid_scan::release(scan, 51);
    checks.expect(!pid_scan::ready(scan, 500001) && scan.status == pid_scan::Cooling
            && scan.cooldownUntilMs == 800001, 608);
    checks.expect(pid_scan::cooldownRemaining(scan, -1) == 0, 609);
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
    pid_scan::ScanState overflow = pid_scan::initialState();
    checks.expect(!pid_scan::ready(overflow, INT64_MAX) && overflow.status == pid_scan::ReadError, 732);
    pid_scan::ScanState boundary = pid_scan::initialState();
    boundary.rounds = 3;
    checks.expect(!pid_scan::ready(boundary, INT64_MAX - pid_scan::kCooldownMs)
            && boundary.status == pid_scan::Cooling && boundary.cooldownUntilMs == INT64_MAX, 733);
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
    cooldownBoundaries(checks);
    failureBoundaries(checks);
    if (checks.firstFailure != 0) return checks.firstFailure;
#if defined(MAPLE_PID_TEST_COUNT)
    return checks.count;
#else
    return 0;
#endif
}
