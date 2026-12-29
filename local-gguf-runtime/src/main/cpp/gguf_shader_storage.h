#pragma once

#include <array>
#include <cstdint>
#include <cstring>
#include <stdexcept>
#include <string>
#include <vector>

// Storage only. The host generator verifies every module against the original
// compiler output. Only the requested pipeline owns a decoded copy on Android.
namespace gguf_shader_storage {
constexpr uint32_t magic = 0x07230203;
constexpr size_t header_words = 5;
constexpr size_t max_bytes = 4 * 1024 * 1024;
using History = std::array<uint32_t, 4096>;

inline size_t checked_words(size_t bytes) {
    if (bytes <= header_words * 4 || bytes > max_bytes || bytes % 4 != 0) {
        throw std::runtime_error("Invalid embedded SPIR-V length");
    }
    return bytes / 4;
}

// The same operand position often names consecutive IDs. Collisions only
// affect compression, since the two passes visit operands in the same order.
inline uint32_t &last(History &history, uint32_t instruction, size_t operand) {
    return history[((instruction & 0xffffu) * 8 + operand) % history.size()];
}

inline size_t checked_length(uint32_t instruction, size_t remaining) {
    const size_t length = instruction >> 16;
    if (!length || length > remaining) throw std::runtime_error("Invalid embedded SPIR-V instruction");
    return length;
}

inline std::vector<uint32_t> unpack(const void *data, size_t bytes) {
    const size_t count = checked_words(bytes);
    const auto *raw = static_cast<const uint8_t *>(data);
    if (!raw || std::memcmp(raw, "GSV1", 4) != 0) throw std::runtime_error("Unexpected shader storage format");
    const size_t plane = count - 1;
    const auto read = [&](size_t i) -> uint32_t {
        const auto *p = raw + 4 + (i - 1);
        return static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[plane]) << 8) |
               (static_cast<uint32_t>(p[2 * plane]) << 16) | (static_cast<uint32_t>(p[3 * plane]) << 24);
    };

    std::vector<uint32_t> words(count);
    words[0] = magic;
    for (size_t i = 1; i < header_words; ++i) words[i] = read(i);
    size_t operand = header_words;
    for (size_t i = header_words; i < count;) {
        words[i] = read(operand++);
        i += checked_length(words[i], count - i);
    }
    History history{};
    for (size_t i = header_words; i < count;) {
        const size_t length = words[i] >> 16;
        for (size_t j = 1; j < length; ++j) {
            const uint32_t value = read(operand++);
            auto &prev = last(history, words[i], j);
            prev += (value >> 1) ^ (0u - (value & 1u));
            words[i + j] = prev;
        }
        i += length;
    }
    return words;
}

// Split instruction headers from operands and transpose the four byte
// planes so that the APK's existing DEFLATE pass sees long repeated runs.
inline std::string pack(const std::string &input) {
    const size_t count = checked_words(input.size());
    std::vector<uint32_t> words(count);
    std::memcpy(words.data(), input.data(), input.size());
    if (words[0] != magic) throw std::runtime_error("Expected little-endian SPIR-V");
    std::string result("GSV1");
    result.resize(input.size());
    auto *raw = reinterpret_cast<uint8_t *>(&result[0]);
    const auto put = [&](size_t i, uint32_t value) {
        for (size_t j = 0; j < 4; ++j) raw[4 + (i - 1) + j * (count - 1)] = static_cast<uint8_t>(value >> (j * 8));
    };
    for (size_t i = 1; i < header_words; ++i) put(i, words[i]);
    size_t operand = header_words;
    for (size_t i = header_words; i < count;) {
        put(operand++, words[i]);
        i += checked_length(words[i], count - i);
    }
    History history{};
    for (size_t i = header_words; i < count;) {
        const size_t length = words[i] >> 16;
        for (size_t j = 1; j < length; ++j) {
            auto &prev = last(history, words[i], j);
            const uint32_t delta = words[i + j] - prev;
            prev = words[i + j];
            put(operand++, (delta << 1) ^ (0u - (delta >> 31)));
        }
        i += length;
    }
    if (unpack(result.data(), result.size()) != words) throw std::runtime_error("SPIR-V storage round trip failed");
    return result;
}
} // namespace gguf_shader_storage
