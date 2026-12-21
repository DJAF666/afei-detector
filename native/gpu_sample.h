#pragma once

#include <stddef.h>
#include <stdint.h>

namespace gpu_sample {
constexpr unsigned kSlots = 100;  // 全局槽 0 不参与，两条规则只消费 1..99。
constexpr unsigned kReserved = 7;
constexpr uint32_t kMaxDelta = 1u << 24;
constexpr int kInvalid = -2, kZero = -3;

constexpr unsigned limit(size_t bytes) {
    const size_t count = bytes / 40;
    return count <= kReserved ? 0 : count - kReserved < kSlots
        ? static_cast<unsigned>(count - kReserved) : kSlots;
}

constexpr bool forward(uint32_t before, uint32_t after) {
    return after >= before && after - before <= kMaxDelta;
}

// row: 初始 SOP/retired、最近 SOP/retired、SOP 变化次数或负状态码。
template<class Word>
void update(Word* row, uint32_t sop, uint32_t done, bool first) {
    if (first) {
        row[0] = sop;
        row[1] = done;
        row[4] = 0;
    } else if (row[4] >= 0) {
        const auto prevSop = static_cast<uint32_t>(row[2]);
        const auto prevDone = static_cast<uint32_t>(row[3]);
        const bool switched = ((prevSop | prevDone) == 0) != ((sop | done) == 0);
        if (switched || !forward(prevSop, sop) || !forward(prevDone, done)
                || !forward(static_cast<uint32_t>(row[0]), sop)
                || !forward(static_cast<uint32_t>(row[1]), done)) row[4] = kInvalid;
        else if (sop != prevSop) ++row[4];
    }
    row[2] = sop;
    row[3] = done;
}

template<class Word>
void finish(Word* row, bool own) {
    if (own) row[4] = -1;
    else if ((row[0] | row[1] | row[2] | row[3] | row[4]) == 0) row[4] = kZero;
}
}  // namespace gpu_sample
