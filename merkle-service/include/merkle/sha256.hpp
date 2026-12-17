#pragma once

#include <sycl/sycl.hpp>

#include <array>
#include <cstddef>
#include <cstdint>

namespace merkle {

using TransferBytes = std::array<std::uint8_t, 24>;

// Keep SHA-256 words between kernels; only the final digest needs wire byte order.
struct Digest {
    std::array<std::uint32_t, 8> words;

    std::array<std::uint8_t, 32> bytes() const;
};

sycl::event hash_transfers(sycl::queue& queue, sycl::buffer<TransferBytes>& transfers,
                           sycl::buffer<Digest>& output);

// Only the first count digests are active. Input and output must be distinct buffers.
sycl::event hash_pairs(sycl::queue& queue, sycl::buffer<Digest>& input, std::size_t count,
                       sycl::buffer<Digest>& output);

} // namespace merkle
