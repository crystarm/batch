#include "test_vectors.hpp"

#include <iostream>

int main(int argc, char** argv) {
    try {
        if (argc != 2) {
            throw std::invalid_argument("Usage: sha256_test <merkle.tsv>");
        }
        const auto vectors = merkle::test::read_vectors(argv[1]);
        sycl::queue queue{sycl::gpu_selector_v};
        std::cout << "GPU: " << queue.get_device().get_info<sycl::info::device::name>() << '\n';

        std::vector<merkle::TransferBytes> transfers;
        for (const auto& vector : vectors) {
            transfers.push_back(vector.transfer);
        }
        sycl::buffer input{transfers.data(), sycl::range<1>{transfers.size()}};
        sycl::buffer<merkle::Digest> leaves{input.get_range()};
        merkle::hash_transfers(queue, input, leaves).wait_and_throw();

        sycl::host_accessor hashes{leaves, sycl::read_only};
        for (std::size_t i = 0; i < vectors.size(); ++i) {
            if (hashes[i].bytes() != vectors[i].leaf) {
                throw std::runtime_error("SHA-256 mismatch for transfer " + std::to_string(i + 1));
            }
        }

        // The unpaired zero digest produces a full 64-byte block of zeros.
        std::array digests{hashes[0], hashes[1], merkle::Digest{}};
        sycl::buffer pair_input{digests.data(), sycl::range<1>{digests.size()}};
        sycl::buffer<merkle::Digest> parents{sycl::range<1>{2}};
        merkle::hash_pairs(queue, pair_input, digests.size(), parents).wait_and_throw();

        sycl::host_accessor results{parents, sycl::read_only};
        if (results[0].bytes() != vectors[1].prefix_root) {
            throw std::runtime_error("SHA-256 mismatch for the first pair of leaf hashes");
        }
        const auto zero_block_hash = merkle::test::decode_hex<32>(
                "f5a5fd42d16a20302798ef6ed309979b43003d2320d9f0e8ea9831a92759fb4b");
        if (results[1].bytes() != zero_block_hash) {
            throw std::runtime_error("SHA-256 mismatch for 64 zero bytes plus padding");
        }
    } catch (const std::exception& error) {
        std::cerr << error.what() << '\n';
        return 1;
    }
}
