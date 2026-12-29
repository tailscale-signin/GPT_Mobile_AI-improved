#include "gguf_vulkan_policy.h"
#include "gguf_shader_storage.h"
#include <cassert>

static void shader_storage_cases() {
    // Zero-operand instructions, repeated operands, negative deltas, and
    // different operand counts for the same opcode must survive exactly.
    const std::vector<uint32_t> words = {
        0x07230203, 0x00010000, 0, 12, 0, 0x00020011, 1, 0x0003000e, 0, 1,
        0x0004002b, 0x80000000, 7, 42, 0x0004002b, 0, 2, 0xffffffff,
        0x0003002b, 0x80000000, 9, 0x00010038
    };
    const std::string original(reinterpret_cast<const char *>(words.data()), words.size() * 4);
    auto stored = gguf_shader_storage::pack(original);
    assert(stored.size() == original.size() && stored != original);
    assert(gguf_shader_storage::unpack(stored.data(), stored.size()) == words);

    auto rejects = [](auto operation) {
        try { operation(); } catch (const std::runtime_error &) { return; }
        assert(false);
    };
    rejects([&] { gguf_shader_storage::pack(original.substr(0, original.size() - 1)); });
    rejects([&] { gguf_shader_storage::unpack(original.data(), original.size()); });
    rejects([&] { gguf_shader_storage::unpack(nullptr, 0); });
    rejects([&] { gguf_shader_storage::unpack(nullptr, gguf_shader_storage::max_bytes + 4); });
    const auto plane = words.size() - 1;
    for (unsigned char length : {0, 255}) {
        stored[4 + 4 + 2 * plane] = static_cast<char>(length);
        rejects([&] { gguf_shader_storage::unpack(stored.data(), stored.size()); });
    }
}

int main() {
    shader_storage_cases();
    assert(gguf_portable_vulkan(0x5143, true));
    assert(!gguf_portable_vulkan(0x5143, false));
    assert(!gguf_portable_vulkan(0x10de, true));
    assert(!gguf_portable_vulkan(0x13b5, true));
    assert(!gguf_portable_vulkan(0, true));
}
