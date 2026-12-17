#pragma once

#include <merkle/sha256.hpp>

#include <array>
#include <cstdint>
#include <vector>

namespace merkle {

// Returns the root in SHA-256 wire order, not the native order of Digest::words.
std::array<std::uint8_t, 32> compute_root(sycl::queue& queue,
                                         const std::vector<TransferBytes>& transfers);

} // namespace merkle
