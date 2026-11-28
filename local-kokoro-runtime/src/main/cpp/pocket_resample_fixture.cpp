// Host-test fixture preparation only. This executable is never linked into an APK.
#include "kaldi-native-fbank/csrc/resample.h"
#include <cmath>
#include <cstdint>
#include <cstring>
#include <fstream>
#include <iostream>
#include <stdexcept>
#include <vector>

namespace {
void Require(bool value, const char *reason) {
  if (!value) throw std::runtime_error(reason);
}

std::vector<float> Read(const char *path) {
  std::ifstream input(path, std::ios::binary | std::ios::ate);
  Require(input.good(), "Cannot open fixture PCM");
  const auto bytes = input.tellg();
  Require(bytes > 0 && bytes <= 24000 * 8 * 4 && bytes % 4 == 0, "Invalid fixture PCM length");
  input.seekg(0);
  std::vector<float> samples(static_cast<size_t>(bytes) / 4);
  for (float &sample : samples) {
    unsigned char data[4];
    input.read(reinterpret_cast<char *>(data), 4);
    Require(input.good(), "Incomplete fixture PCM");
    const uint32_t bits = static_cast<uint32_t>(data[0]) |
        (static_cast<uint32_t>(data[1]) << 8) | (static_cast<uint32_t>(data[2]) << 16) |
        (static_cast<uint32_t>(data[3]) << 24);
    static_assert(sizeof(sample) == sizeof(bits), "Expected float32 PCM");
    std::memcpy(&sample, &bits, sizeof(sample));
    Require(std::isfinite(sample), "Nonfinite fixture PCM");
  }
  return samples;
}

void Write(const char *path, const std::vector<float> &samples) {
  std::ofstream output(path, std::ios::binary | std::ios::trunc);
  Require(output.good(), "Cannot create analysis PCM");
  for (float sample : samples) {
    uint32_t bits;
    std::memcpy(&bits, &sample, sizeof(bits));
    const unsigned char data[] = {static_cast<unsigned char>(bits), static_cast<unsigned char>(bits >> 8),
        static_cast<unsigned char>(bits >> 16), static_cast<unsigned char>(bits >> 24)};
    output.write(reinterpret_cast<const char *>(data), 4);
  }
  output.close();
  Require(output.good(), "Could not write complete analysis PCM");
}
}  // namespace

int main(int argc, char **argv) {
  try {
    Require(argc == 3, "Expected float32LE input and output paths");
    const auto input = Read(argv[1]);
    // Independently prepare the analysis input using the same pinned dependency
    // and declared filter configuration. No production Session or frame mapper
    // is called, and no model emissions are generated or substituted here.
    knf::LinearResample resampler(24000, 16000, .99f * 16000 / 2, 6);
    std::vector<float> analysis;
    resampler.Resample(input.data(), static_cast<int32_t>(input.size()), true, &analysis);
    Require(analysis.size() == (input.size() * 2 + 2) / 3, "Incorrect analysis PCM length");
    Write(argv[2], analysis);
    return 0;
  } catch (const std::exception &error) {
    std::cerr << error.what() << '\n';
    return 1;
  }
}
