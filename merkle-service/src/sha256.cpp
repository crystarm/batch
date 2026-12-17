#include <merkle/sha256.hpp>

#include <stdexcept>

namespace merkle {
namespace {

using Word = std::uint32_t;
using Block = std::array<Word, 16>;

constexpr Digest initial_state{{
    0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a,
    0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19
}};

constexpr Word round_constants[64] = {
    0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5,
    0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
    0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3,
    0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
    0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc,
    0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7,
    0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
    0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13,
    0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
    0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3,
    0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5,
    0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
    0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208,
    0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2
};

Word rotr(Word x, Word bits) {
    return sycl::rotate(x, 32u - bits);
}

void compress(Digest& state, Block w) {
    auto [a, b, c, d, e, f, g, h] = state.words;

    // The message schedule only depends on the preceding 16 words.
    #pragma unroll
    for (unsigned i = 0; i < 64; ++i) {
        if (i >= 16) {
            const Word x = w[(i - 15) % 16];
            const Word y = w[(i - 2) % 16];
            const Word s0 = rotr(x, 7) ^ rotr(x, 18) ^ (x >> 3);
            const Word s1 = rotr(y, 17) ^ rotr(y, 19) ^ (y >> 10);
            w[i % 16] += s0 + w[(i - 7) % 16] + s1;
        }

        const Word sum1 = rotr(e, 6) ^ rotr(e, 11) ^ rotr(e, 25);
        const Word choose = (e & f) ^ (~e & g);
        const Word t1 = h + sum1 + choose + round_constants[i] + w[i % 16];
        const Word sum0 = rotr(a, 2) ^ rotr(a, 13) ^ rotr(a, 22);
        const Word majority = (a & b) ^ (a & c) ^ (b & c);
        const Word t2 = sum0 + majority;

        h = g;
        g = f;
        f = e;
        e = d + t1;
        d = c;
        c = b;
        b = a;
        a = t1 + t2;
    }

    auto& hash = state.words;
    hash[0] += a;
    hash[1] += b;
    hash[2] += c;
    hash[3] += d;
    hash[4] += e;
    hash[5] += f;
    hash[6] += g;
    hash[7] += h;
}

Digest hash_transfer(const TransferBytes& bytes) {
    Block block{};
    for (unsigned i = 0; i < 6; ++i) {
        block[i] = (Word{bytes[4 * i]} << 24) | (Word{bytes[4 * i + 1]} << 16)
                 | (Word{bytes[4 * i + 2]} << 8) | bytes[4 * i + 3];
    }
    block[6] = 0x80000000;
    block[15] = 24 * 8;

    Digest state = initial_state;
    compress(state, block);
    return state;
}

Digest hash_pair(const Digest& left, const Digest& right) {
    Block block;
    for (unsigned i = 0; i < 8; ++i) {
        block[i] = left.words[i];
        block[i + 8] = right.words[i];
    }
    Digest state = initial_state;
    compress(state, block);

    // Both digests fill the entire first block, so padding needs its own block.
    Block padding{0x80000000};
    padding[15] = 64 * 8;
    compress(state, padding);
    return state;
}

} // namespace

std::array<std::uint8_t, 32> Digest::bytes() const {
    std::array<std::uint8_t, 32> result;
    for (std::size_t i = 0; i < result.size(); ++i) {
        result[i] = static_cast<std::uint8_t>(words[i / 4] >> (24 - 8 * (i % 4)));
    }
    return result;
}

sycl::event hash_transfers(sycl::queue& queue, sycl::buffer<TransferBytes>& transfers,
                           sycl::buffer<Digest>& output) {
    if (transfers.size() == 0 || output.size() < transfers.size()) {
        throw std::invalid_argument("Invalid transfer or digest buffer size");
    }
    return queue.submit([&](sycl::handler& handler) {
        sycl::accessor data{transfers, handler, sycl::read_only};
        sycl::accessor hashes{output, handler, sycl::write_only, sycl::no_init};
        handler.parallel_for(transfers.get_range(), [=](sycl::id<1> i) {
            hashes[i] = hash_transfer(data[i]);
        });
    });
}

sycl::event hash_pairs(sycl::queue& queue, sycl::buffer<Digest>& input, std::size_t count,
                       sycl::buffer<Digest>& output) {
    const std::size_t pairs = (count + 1) / 2;
    if (count < 2 || count > input.size() || output.size() < pairs || input == output) {
        throw std::invalid_argument("Hash pairs require valid sizes and distinct buffers");
    }
    return queue.submit([&](sycl::handler& handler) {
        sycl::accessor data{input, handler, sycl::read_only};
        sycl::accessor hashes{output, handler, sycl::write_only, sycl::no_init};
        handler.parallel_for(sycl::range<1>{pairs}, [=](sycl::id<1> i) {
            const std::size_t left = 2 * i[0];
            const std::size_t right = left + 1 < count ? left + 1 : left;
            hashes[i] = hash_pair(data[left], data[right]);
        });
    });
}

} // namespace merkle
