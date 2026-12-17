#include <merkle/tree.hpp>

#include "test_vectors.hpp"

#include <iostream>
#include <stdexcept>
#include <string>
#include <vector>

namespace {

using merkle::compute_root;
using merkle::TransferBytes;
using merkle::test::TestVector;

void check_empty_batch(sycl::queue& queue) {
    try {
        compute_root(queue, {});
    } catch (const std::invalid_argument&) {
        return;
    }
    throw std::runtime_error("Empty batch was accepted");
}

void check_prefixes(sycl::queue& queue, const std::vector<TestVector>& vectors) {
    std::vector<TransferBytes> transfers;
    for (const auto& vector : vectors) {
        transfers.push_back(vector.transfer);
        if (compute_root(queue, transfers) != vector.prefix_root) {
            throw std::runtime_error("Wrong root for prefix of size " + std::to_string(transfers.size()));
        }
    }
}

void check_order_and_padding(sycl::queue& queue, const std::vector<TestVector>& vectors) {
    const auto& a = vectors[0].transfer;
    const auto& b = vectors[1].transfer;
    const auto& c = vectors[2].transfer;

    if (compute_root(queue, {a}) != vectors[0].leaf) {
        throw std::runtime_error("A single leaf must be its own root");
    }
    const auto abc = compute_root(queue, {a, b, c});
    if (compute_root(queue, {a, b, c, c}) != abc) {
        throw std::runtime_error("Duplicating the unpaired last leaf changed the root");
    }
    if (compute_root(queue, {b, a, c}) == abc) {
        throw std::runtime_error("Swapping the first two transfers did not change the root");
    }
}

void check_deep_trees(sycl::queue& queue, const std::vector<TestVector>& vectors) {
    // Cycle the five TSV rows. At 2^12 + 1 the last node is unpaired on 12 levels.
    struct Example {
        std::size_t count;
        const char* expected;
    };
    const Example examples[] = {
        {4095, "4a6bfe4d5d613c4d16d2d02d320b4b864a31a0ee93205dc3d0bcf43bff154f89"},
        {4096, "b5012528f2a3fb9b1ea8ac8eccd9e1180478d0942e478b3e1c03d99584d58101"},
        {4097, "f20b4e7dcee9b16ece19b582e261b0a650d2c249c02d56f73957942536d5549c"}
    };

    for (const auto& [count, expected] : examples) {
        std::vector<TransferBytes> transfers;
        transfers.reserve(count);
        for (std::size_t i = 0; i < count; ++i) {
            transfers.push_back(vectors[i % vectors.size()].transfer);
        }
        if (compute_root(queue, transfers) != merkle::test::decode_hex<32>(expected)) {
            throw std::runtime_error("Wrong root for " + std::to_string(count) + " transfers");
        }
    }
}

} // namespace

int main(int argc, char** argv) {
    try {
        if (argc != 2) {
            throw std::invalid_argument("Usage: tree_test <merkle.tsv>");
        }
        const auto vectors = merkle::test::read_vectors(argv[1]);
        sycl::queue queue{sycl::gpu_selector_v};
        std::cout << "GPU: " << queue.get_device().get_info<sycl::info::device::name>() << '\n';

        check_empty_batch(queue);
        check_prefixes(queue, vectors);
        check_order_and_padding(queue, vectors);
        check_deep_trees(queue, vectors);
    } catch (const std::exception& error) {
        std::cerr << error.what() << '\n';
        return 1;
    }
}
