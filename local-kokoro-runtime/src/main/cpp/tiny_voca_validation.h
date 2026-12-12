#pragma once
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <stdexcept>
#include <utility>
#include <vector>

namespace tiny_voca_portuguese {
constexpr int kSampleRate = 24000;
constexpr int kHop = 256;
constexpr int kMaximumTokens = 128;
constexpr int kMaximumFrames = 3000;
constexpr int kVocabularySize = 53;

/** Publisher player mulberry32 / Box-Muller noise; stable across platforms. */
class OscillatorNoise {
 public:
  explicit OscillatorNoise(uint32_t seed) : state_(seed + 0x9e3779b9U) {}

  std::pair<float, float> Pair() {
    const double radius = std::sqrt(-2.0 * std::log(1.0 - Uniform()));
    const double angle = 6.2831853071795864769 * Uniform();
    return {static_cast<float>(radius * std::cos(angle)), static_cast<float>(radius * std::sin(angle))};
  }

 private:
  double Uniform() {
    state_ += 0x6d2b79f5U;
    uint32_t value = (state_ ^ (state_ >> 15)) * (1U | state_);
    value = (value + ((value ^ (value >> 7)) * (61U | value))) ^ value;
    return static_cast<double>(value ^ (value >> 14)) / 4294967296.0;
  }

  uint32_t state_;
};

inline void Require(bool condition, const char *code) {
  if (!condition) throw std::runtime_error(code);
}

inline void ValidateInput(const std::vector<int64_t> &tokens,
                          const std::vector<int64_t> &stress, int speaker) {
  Require(tokens.size() >= 3 && tokens.size() <= kMaximumTokens && stress.size() == tokens.size(),
          "PORTUGUESE_SPEECH_INPUT_LENGTH");
  Require(speaker >= 0 && speaker <= 1, "PORTUGUESE_SPEECH_INVALID_VOICE");
  Require(tokens.front() == 1 && tokens.back() == 2 && stress.front() == 0 && stress.back() == 0,
          "PORTUGUESE_SPEECH_INPUT_EDGES");
  bool has_phone = false;
  for (size_t index = 1; index + 1 < tokens.size(); ++index) {
    const auto token = tokens[index];
    Require(token >= 3 && token < kVocabularySize && token != 4,
            "PORTUGUESE_SPEECH_INVALID_TOKEN");
    Require(stress[index] >= 0 && stress[index] <= 2,
            "PORTUGUESE_SPEECH_INVALID_STRESS");
    if (token < 17) Require(stress[index] == 0, "PORTUGUESE_SPEECH_INVALID_STRESS");
    has_phone |= token >= 17;
  }
  Require(has_phone, "PORTUGUESE_SPEECH_NO_PHONEMES");
}

inline int64_t ValidateDurations(const int64_t *durations, size_t count,
                                 const std::vector<int64_t> &tokens) {
  Require(durations && count == tokens.size(), "PORTUGUESE_SPEECH_TIMING_SHAPE");
  int64_t total = 0;
  for (size_t index = 0; index < count; ++index) {
    const int64_t duration = durations[index];
    // The publisher's neutral-speed duration head bounds each token at 400 frames.
    Require(duration >= 0 && duration <= 400 && (tokens[index] < 17 || duration > 0),
            "PORTUGUESE_SPEECH_INVALID_DURATION");
    Require(total <= kMaximumFrames - duration, "PORTUGUESE_SPEECH_AUDIO_LIMIT");
    total += duration;
  }
  Require(total > 0, "PORTUGUESE_SPEECH_EMPTY_AUDIO");
  return total;
}

inline float ValidateAudio(const float *samples, size_t count, int64_t frames) {
  Require(samples && frames > 0 && frames <= kMaximumFrames &&
          count == static_cast<size_t>(frames * kHop), "PORTUGUESE_SPEECH_AUDIO_TIMING_MISMATCH");
  double energy = 0;
  float peak = 0;
  for (size_t index = 0; index < count; ++index) {
    const float sample = samples[index];
    Require(std::isfinite(sample), "PORTUGUESE_SPEECH_NONFINITE_PCM");
    peak = std::max(peak, std::abs(sample));
    energy += static_cast<double>(sample) * sample;
  }
  Require(energy / count > 1e-12, "PORTUGUESE_SPEECH_SILENT_PCM");
  // Same peak limiting as the publisher's player, preserving relative dynamics.
  return peak > 0.99f ? 0.99f / peak : 1.0f;
}
}  // namespace tiny_voca_portuguese
