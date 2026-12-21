#include "../../native/gpu_fd_link.h"
#include "../../native/gpu_sample.h"

namespace {

template <size_t N>
constexpr bool deniedLink(const char (&target)[N]) {
    return gpu_own::unrelatedLink(target, static_cast<ptrdiff_t>(N - 1), N);
}

int exactDevice() {
    if (!deniedLink("/dev/pmsg0")) return 1;
    if (deniedLink("/dev/kgsl-3d0")) return 2;
    if (deniedLink("/dev/kgsl-3d0 (deleted)")) return 3;
    if (deniedLink("/dev/unknown")) return 4;
    if (deniedLink("/dev/pmsg00")) return 5;
    if (deniedLink("/dev/pmsg0 (deleted)")) return 6;
    if (deniedLink("/dev/pmsg0/child")) return 7;
    if (deniedLink("/dev/../dev/pmsg0")) return 8;
    if (deniedLink("/dev/PMSG0")) return 9;
    return 0;
}

int existingExclusions() {
    if (!deniedLink("/sys/kernel/tracing/trace_marker")) return 10;
    if (!deniedLink("/data/app/base.apk")) return 11;
    if (!deniedLink("pipe:[123]")) return 12;
    if (!deniedLink("socket:[456]")) return 13;
    if (!deniedLink("anon_inode:[eventfd]")) return 14;
    if (deniedLink("unknown:[123]")) return 15;
    if (deniedLink("dev/pmsg0")) return 16;
    return 0;
}

int incompleteLinks() {
    constexpr char target[] = "/dev/pmsg0";
    constexpr ptrdiff_t length = sizeof(target) - 1;
    if (gpu_own::unrelatedLink(nullptr, length, sizeof(target))) return 17;
    if (gpu_own::unrelatedLink(target, -1, sizeof(target))) return 18;
    if (gpu_own::unrelatedLink(target, 0, sizeof(target))) return 19;
    if (gpu_own::unrelatedLink(target, length, static_cast<size_t>(length))) return 20;
    if (gpu_own::unrelatedLink(target, length, 0)) return 21;
    if (gpu_own::unrelatedLink(target, length + 1, sizeof(target))) return 22;
    if (deniedLink("/dev/pmsg0\0unexpected")) return 23;
    if (deniedLink("/sys/trace\0unexpected")) return 24;
    if (deniedLink("")) return 25;
    if (deniedLink("/dev/")) return 26;
    constexpr char raw[] = {'/', 'd', 'e', 'v', '/', 'p', 'm', 's', 'g', '0', '?'};
    if (!gpu_own::unrelatedLink(raw, sizeof(raw) - 1, sizeof(raw))) return 27;
    return 0;
}

int timestampWindow() {
    using namespace gpu_sample;
    if (limit(320) != 1 || limit(360) != 2 || limit(4096) != 95 || limit(16384) != 100) return 28;
    if (!forward(1, 1 + kMaxDelta) || forward(0, kMaxDelta + 1) || forward(UINT32_MAX, 0)) return 29;
    int64_t row[5]{};
    update(row, 0, 0, true);
    update(row, 0, 0, false);
    finish(row, false);
    if (row[4] != kZero) return 30;
    update(row, 0, 0, true);
    update(row, 4, 3, false);
    update(row, 5, 4, false);
    if (row[4] != kInvalid) return 31;
    update(row, 1, 1, true);
    update(row, 10, 5, false);
    update(row, 10, 6, false);
    if (row[4] != 1) return 32;
    update(row, 11, 5, false);
    if (row[4] != kInvalid) return 33;
    update(row, 1, 1, true);
    update(row, 1 + kMaxDelta, 2, false);
    if (row[4] != 1) return 34;
    update(row, 2 + kMaxDelta, 3, false);
    if (row[4] != kInvalid) return 35;
    finish(row, true);
    return row[4] == -1 ? 0 : 36;
}

}  // namespace

extern "C" int gpu_own_test_start() {
    const int device = exactDevice();
    if (device != 0) return device;
    const int existing = existingExclusions();
    if (existing != 0) return existing;
    const int incomplete = incompleteLinks();
    return incomplete != 0 ? incomplete : timestampWindow();
}
