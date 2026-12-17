#include <merkle/tree.hpp>

#include <stdexcept>
#include <utility>

namespace merkle {

std::array<std::uint8_t, 32> compute_root(sycl::queue& queue,
                                         const std::vector<TransferBytes>& transfers) {
    std::size_t count = transfers.size();
    if (count == 0) {
        throw std::invalid_argument("Expected at least one transfer");
    }

    sycl::buffer<TransferBytes> input{transfers.data(), sycl::range<1>{count}};
    sycl::buffer<Digest> current{sycl::range<1>{count}};
    sycl::buffer<Digest> next{sycl::range<1>{(count + 1) / 2}};

    // Accessors order both reads and buffer reuse, even on an out-of-order queue.
    hash_transfers(queue, input, current);
    while (count > 1) {
        hash_pairs(queue, current, count, next);
        count = (count + 1) / 2;
        std::swap(current, next);
    }

    // The final buffer can still hold an entire level. Copy only its first digest.
    Digest root;
    queue.submit([&](sycl::handler& handler) {
        sycl::accessor first{current, handler, sycl::range<1>{1}, sycl::read_only};
        handler.copy(first, &root);
    }).wait_and_throw();
    return root.bytes();
}

} // namespace merkle
