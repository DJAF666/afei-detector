#include "../../native/cross_scan.h"

namespace {
struct Checks {
    int count = 0, firstFailure = 0;
    void expect(bool passed, int code) {
        ++count;
        if (!passed && firstFailure == 0) firstFailure = code;
    }
};

const cross_scan::Readings kMatch{13, 3, 22, 13};

void returnValues(Checks& checks) {
    checks.expect(cross_scan::matches(kMatch), 101);
    checks.expect(cross_scan::matches({13, 3, 0, 13}), 102);
    checks.expect(!cross_scan::matches({0, 3, 22, 13}), 103);
    checks.expect(!cross_scan::matches({13, 0, 22, 13}), 104);
    checks.expect(!cross_scan::matches({13, 3, 3, 13}), 105);
    checks.expect(!cross_scan::matches({13, 3, 22, 0}), 106);
    checks.expect(!cross_scan::matches({-13, -3, -22, -13}), 107);
    checks.expect(cross_scan::unsupported(cross_scan::Readings{38, -1, -1, -1}), 108);
    checks.expect(!cross_scan::unsupported(kMatch), 109);
    checks.expect(cross_scan::normalized(0, 13) == 0, 110);
    checks.expect(cross_scan::normalized(-1, 13) == 13, 111);
    checks.expect(cross_scan::normalized(-1, 4095) == 4095, 112);
    checks.expect(cross_scan::normalized(-1, 4096) == 5, 113);
    checks.expect(cross_scan::normalized(-1, 0) == 5, 114);
    checks.expect(cross_scan::normalized(1, 13) == 5, 115);
    checks.expect(cross_scan::normalized(-13, 13) == 5, 116);
}

void controlValues(Checks& checks) {
    const cross_scan::Controls good{0, 0, 0, 0, 3, 3, 22};
    checks.expect(cross_scan::controlMask(good) == 127, 201);
    checks.expect(cross_scan::controlMask({13, 0, 0, 0, 3, 3, 22}) == 126, 202);
    checks.expect(cross_scan::controlMask({0, 1, 0, 0, 3, 3, 22}) == 125, 203);
    checks.expect(cross_scan::controlMask({0, 0, 22, 0, 3, 3, 22}) == 123, 204);
    checks.expect(cross_scan::controlMask({0, 0, 0, 13, 3, 3, 22}) == 119, 205);
    checks.expect(cross_scan::controlMask({0, 0, 0, 0, 13, 3, 22}) == 111, 206);
    checks.expect(cross_scan::controlMask({0, 0, 0, 0, 3, 1, 22}) == 95, 207);
    checks.expect(cross_scan::controlMask({0, 0, 0, 0, 3, 3, 0}) == 63, 208);
    checks.expect(cross_scan::unsupported({0, 0, 0, 38, 3, 3, 22}), 209);
    checks.expect(!cross_scan::unsupported(good), 210);
    checks.expect(cross_scan::freshControl(1000, 3500), 211);
    checks.expect(!cross_scan::freshControl(1000, 3501), 212);
    checks.expect(!cross_scan::freshControl(1000, 999), 213);
    checks.expect(!cross_scan::freshControl(0, 1000), 214);
}

void clocks(Checks& checks) {
    checks.expect(cross_scan::processClock(1) == -14, 301);
    checks.expect(cross_scan::processClock(14312) == -114502, 302);
    checks.expect(cross_scan::kAbsentPid == 268435455, 303);
    checks.expect(cross_scan::processClock(cross_scan::kAbsentPid) == -2147483646, 304);
    checks.expect(cross_scan::validClock(0, 0), 305);
    checks.expect(!cross_scan::validClock(-1, 0), 306);
    checks.expect(!cross_scan::validClock(0, -1), 307);
    checks.expect(!cross_scan::validClock(0, 1000000000), 308);
    checks.expect(cross_scan::validClock(9223372036LL, 854775807), 309);
    checks.expect(!cross_scan::validClock(9223372036LL, 854775808), 310);
    checks.expect(cross_scan::validCpuClock(9223372036LL, 854775808), 311);
    checks.expect(cross_scan::validCpuClock(18446744073LL, 709551615), 312);
    checks.expect(!cross_scan::validCpuClock(18446744073LL, 709551616), 313);
    checks.expect(!cross_scan::validCpuClock(-1, 0), 314);
    checks.expect(!cross_scan::validCpuClock(0, 1000000000), 315);
}

void initialAndRolling(Checks& checks) {
    cross_scan::Candidate candidate;
    checks.expect(cross_scan::begin(candidate, 51, 1000, kMatch), 401);
    checks.expect(candidate.pid == 51 && candidate.count == 1 && candidate.episode == 1000, 402);
    checks.expect(!cross_scan::confirmed(candidate, 1000), 403);
    checks.expect(!cross_scan::due(candidate, 1074) && cross_scan::due(candidate, 1075), 404);
    checks.expect(!cross_scan::append(candidate, 1074, kMatch) && candidate.count == 1, 405);
    checks.expect(!cross_scan::append(candidate, 1075, kMatch) && candidate.count == 2, 406);
    checks.expect(!cross_scan::append(candidate, 1150, {13, 3, 0, 13}) && candidate.count == 3, 407);
    checks.expect(cross_scan::append(candidate, 1225, kMatch) && candidate.count == 4, 408);
    checks.expect(cross_scan::confirmed(candidate, 1225) && candidate.episode == 1000, 409);
    checks.expect(cross_scan::append(candidate, 1300, kMatch) && candidate.count == 4, 410);
    checks.expect(candidate.samples[0].time == 1075 && candidate.samples[3].time == 1300
            && candidate.episode == 1000 && cross_scan::confirmed(candidate, 1300), 411);
    checks.expect(cross_scan::confirmed(candidate, 11300) && !cross_scan::confirmed(candidate, 11301), 412);
    checks.expect(!cross_scan::confirmed(candidate, 1299), 413);
    checks.expect(!cross_scan::append(candidate, 1300, kMatch) && candidate.count == 4, 414);
}

void interruptedWindows(Checks& checks) {
    cross_scan::Candidate candidate;
    cross_scan::begin(candidate, 51, 1000, kMatch);
    cross_scan::append(candidate, 1075, kMatch);
    checks.expect(!cross_scan::append(candidate, 11076, kMatch) && candidate.count == 1
            && candidate.episode == 11076 && candidate.samples[0].time == 11076, 501);
    checks.expect(!cross_scan::append(candidate, 11151, {13, 3, 3, 13}) && candidate.pid == 0, 502);
    checks.expect(!cross_scan::append(candidate, 11226, kMatch), 503);
    cross_scan::begin(candidate, 51, 1000, kMatch);
    checks.expect(!cross_scan::append(candidate, 999, kMatch) && candidate.pid == 0, 504);
    cross_scan::begin(candidate, 51, 1000, kMatch);
    checks.expect(!cross_scan::append(candidate, 11000, kMatch) && candidate.count == 2, 505);
    checks.expect(!cross_scan::append(candidate, 21000, kMatch) && candidate.count == 3, 506);
    checks.expect(cross_scan::append(candidate, 31000, kMatch)
            && cross_scan::confirmed(candidate, 41000), 507);
    candidate.episode = 1001;
    checks.expect(!cross_scan::confirmed(candidate, 31000), 508);
    candidate.episode = 1000;
    candidate.samples[1].time = 1074;
    checks.expect(!cross_scan::confirmed(candidate, 31000), 509);
}

void invalidCandidates(Checks& checks) {
    cross_scan::Candidate candidate;
    checks.expect(!cross_scan::begin(candidate, 0, 1000, kMatch) && candidate.pid == 0, 601);
    checks.expect(!cross_scan::begin(candidate, 4194305, 1000, kMatch), 602);
    checks.expect(!cross_scan::begin(candidate, 51, 0, kMatch), 603);
    checks.expect(!cross_scan::begin(candidate, 51, 1000, {0, 0, 0, 0}), 604);
    checks.expect(cross_scan::begin(candidate, 4194304, INT64_MAX - 225, kMatch), 605);
    cross_scan::append(candidate, INT64_MAX - 150, kMatch);
    cross_scan::append(candidate, INT64_MAX - 75, kMatch);
    checks.expect(cross_scan::append(candidate, INT64_MAX, kMatch)
            && cross_scan::confirmed(candidate, INT64_MAX), 606);
    candidate.count = 5;
    checks.expect(!cross_scan::due(candidate, INT64_MAX)
            && !cross_scan::append(candidate, INT64_MAX, kMatch)
            && !cross_scan::confirmed(candidate, INT64_MAX), 607);
    checks.expect(cross_scan::kCapacity == 3 && cross_scan::kSampleCount == 4
            && cross_scan::kHeaderSize == 11 && cross_scan::kRecordSize == 22, 608);
}

void limits(Checks& checks) {
    struct Case { const char* text; size_t length; int expected; bool valid; };
    const Case cases[] = {
        {nullptr, 0, 65536, false}, {"", 0, 65536, false}, {"0", 1, 65536, false},
        {"1", 1, 65536, false}, {"2", 1, 2, true}, {"32768", 5, 32768, true},
        {"262144", 6, 262144, true}, {"262145", 6, 262145, true},
        {"4194304", 7, 4194304, true}, {"4194305", 7, 65536, false},
        {"4194304\r\n", 9, 4194304, true}, {"+32768", 6, 65536, false},
        {"32768x", 6, 65536, false}, {"99999999999999", 14, 65536, false}
    };
    int index = 0;
    for (const Case& item : cases) {
        bool valid = !item.valid;
        checks.expect(cross_scan::parseLimit(item.text, item.length, valid) == item.expected
                && valid == item.valid, 701 + index++);
    }
}
}  // namespace

// Deterministic production-helper tests only; these do not claim to exercise Android syscalls.
extern "C" int cross_test_start() {
    Checks checks;
    returnValues(checks);
    controlValues(checks);
    clocks(checks);
    initialAndRolling(checks);
    interruptedWindows(checks);
    invalidCandidates(checks);
    limits(checks);
    if (checks.firstFailure != 0) return checks.firstFailure;
#if defined(MAPLE_CROSS_TEST_COUNT)
    return checks.count;
#else
    return 0;
#endif
}
