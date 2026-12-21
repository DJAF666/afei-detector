#pragma once

#include <stddef.h>

namespace gpu_own {

template <size_t N>
constexpr bool startsWith(const char* target, size_t length, const char (&prefix)[N]) {
    if (length < N - 1) return false;
    for (size_t i = 0; i < N - 1; ++i) {
        if (target[i] != prefix[i]) return false;
    }
    return true;
}

// Only used after fstat returns EACCES; incomplete or unknown links remain untrusted.
constexpr bool unrelatedLink(const char* target, ptrdiff_t length, size_t capacity) {
    if (target == nullptr || length <= 0 || static_cast<size_t>(length) >= capacity) return false;
    const size_t size = static_cast<size_t>(length);
    for (size_t i = 0; i < size; ++i) {
        if (target[i] == '\0') return false;
    }
    constexpr char persistentLogDevice[] = "/dev/pmsg0";
    if (size == sizeof(persistentLogDevice) - 1 && startsWith(target, size, persistentLogDevice)) return true;
    return startsWith(target, size, "pipe:[") || startsWith(target, size, "socket:[")
        || startsWith(target, size, "anon_inode:")
        || (target[0] == '/' && !startsWith(target, size, "/dev/"));
}

}  // namespace gpu_own
