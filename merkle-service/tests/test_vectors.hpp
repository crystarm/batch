#pragma once

#include <merkle/sha256.hpp>

#include <charconv>
#include <fstream>
#include <sstream>
#include <stdexcept>
#include <string>
#include <vector>

namespace merkle::test {

struct TestVector {
    TransferBytes transfer;
    std::array<std::uint8_t, 32> leaf;
    std::array<std::uint8_t, 32> prefix_root;
};

template <std::size_t N>
std::array<std::uint8_t, N> decode_hex(const std::string& hex) {
    if (hex.size() != 2 * N) {
        throw std::runtime_error("Unexpected hex length in test vector");
    }
    std::array<std::uint8_t, N> bytes;
    for (std::size_t i = 0; i < N; ++i) {
        const char* start = hex.data() + 2 * i;
        auto [end, error] = std::from_chars(start, start + 2, bytes[i], 16);
        if (error != std::errc{} || end != start + 2) {
            throw std::runtime_error("Invalid hex in test vector");
        }
    }
    return bytes;
}

inline std::vector<TestVector> read_vectors(const char* path) {
    std::ifstream file(path);
    std::string line;
    if (!std::getline(file, line)) {
        throw std::runtime_error(std::string("Cannot read test vectors: ") + path);
    }

    std::vector<TestVector> vectors;
    while (std::getline(file, line)) {
        std::istringstream row(line);
        std::uint64_t sender, recipient, amount;
        std::string transfer, leaf, root;
        if (!(row >> sender >> recipient >> amount >> transfer >> leaf >> root)) {
            throw std::runtime_error("Malformed test vector: " + line);
        }
        vectors.push_back({decode_hex<24>(transfer), decode_hex<32>(leaf), decode_hex<32>(root)});
    }
    if (vectors.size() != 5) {
        throw std::runtime_error("Expected five Merkle test vectors");
    }
    return vectors;
}

} // namespace merkle::test
