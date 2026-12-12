#include "tiny_voca_validation.h"
#include <iostream>
#include <limits>
#include <string>

using namespace tiny_voca_portuguese;
int checks = 0;

void Check(bool value) {
  if (!value) throw std::logic_error("Portuguese speech boundary check failed");
}

template <class Action> void Reject(const char *code, Action action) {
  bool rejected = false;
  try { action(); }
  catch (const std::runtime_error &error) { Check(std::string(error.what()) == code); rejected = true; }
  Check(rejected);
  ++checks;
}

int main() {
  // Independently evaluated publisher JavaScript mulberry32 / Box-Muller
  // output. The v2 waveform input must retain noise, not a zero tensor.
  const float reference[] = {0.74176538f, 0.58214480f, 1.30486965f, -0.73956990f,
                             -0.14579916f, 0.43928519f, -0.21998005f, 0.04716577f};
  OscillatorNoise first(0), replay(0), different(1);
  for (size_t i = 0; i < 8; i += 2) {
    const auto pair = first.Pair(), same = replay.Pair();
    Check(std::abs(pair.first - reference[i]) < 1e-7f && std::abs(pair.second - reference[i + 1]) < 1e-7f);
    Check(pair == same);
    ++checks;
  }
  Check(different.Pair().first != reference[0]);
  ++checks;
  double sum = 0, squares = 0;
  for (int i = 0; i < 50000; ++i) {
    const auto pair = first.Pair();
    Check(std::isfinite(pair.first) && std::isfinite(pair.second));
    sum += pair.first + pair.second;
    squares += pair.first * pair.first + pair.second * pair.second;
  }
  Check(std::abs(sum / 100000) < .02 && std::abs(squares / 100000 - 1) < .02);
  ++checks;
  const std::vector<int64_t> valid{1, 44, 32, 41, 6, 2};
  const std::vector<int64_t> stress{0, 0, 0, 1, 0, 0};
  ValidateInput(valid, stress, 0);
  ValidateInput(valid, stress, 1);
  checks += 2;
  Reject("PORTUGUESE_SPEECH_INPUT_LENGTH", [&] { ValidateInput({}, {}, 0); });
  Reject("PORTUGUESE_SPEECH_INPUT_LENGTH", [&] { ValidateInput(valid, {0}, 0); });
  Reject("PORTUGUESE_SPEECH_INPUT_LENGTH", [&] {
    ValidateInput(std::vector<int64_t>(129, 17), std::vector<int64_t>(129, 0), 0);
  });
  Reject("PORTUGUESE_SPEECH_INVALID_VOICE", [&] { ValidateInput(valid, stress, 2); });
  Reject("PORTUGUESE_SPEECH_INVALID_VOICE", [&] { ValidateInput(valid, stress, -1); });
  for (int64_t token : {0, 1, 2, 4, 53, -1}) {
    auto input = valid;
    input[2] = token;
    Reject("PORTUGUESE_SPEECH_INVALID_TOKEN", [&] { ValidateInput(input, stress, 0); });
  }
  auto invalid_stress = stress;
  invalid_stress[2] = 3;
  Reject("PORTUGUESE_SPEECH_INVALID_STRESS", [&] { ValidateInput(valid, invalid_stress, 0); });
  invalid_stress = stress;
  invalid_stress[4] = 1;
  Reject("PORTUGUESE_SPEECH_INVALID_STRESS", [&] { ValidateInput(valid, invalid_stress, 0); });
  auto bad_edges = valid;
  bad_edges.back() = 1;
  Reject("PORTUGUESE_SPEECH_INPUT_EDGES", [&] { ValidateInput(bad_edges, stress, 0); });
  Reject("PORTUGUESE_SPEECH_NO_PHONEMES", [&] { ValidateInput({1, 3, 6, 2}, {0, 0, 0, 0}, 0); });

  const std::vector<int64_t> durations{0, 3, 2, 5, 1, 0};
  Check(ValidateDurations(durations.data(), durations.size(), valid) == 11);
  ++checks;
  Reject("PORTUGUESE_SPEECH_TIMING_SHAPE", [&] { ValidateDurations(durations.data(), 1, valid); });
  for (int64_t duration : {-1, 0, 401}) {
    auto bad = durations;
    bad[1] = duration;
    Reject("PORTUGUESE_SPEECH_INVALID_DURATION", [&] { ValidateDurations(bad.data(), bad.size(), valid); });
  }
  std::vector<int64_t> long_tokens(12, 17), long_duration(12, 400);
  Reject("PORTUGUESE_SPEECH_AUDIO_LIMIT", [&] {
    ValidateDurations(long_duration.data(), long_duration.size(), long_tokens);
  });
  auto overflow = durations;
  overflow[1] = std::numeric_limits<int64_t>::max();
  Reject("PORTUGUESE_SPEECH_INVALID_DURATION", [&] { ValidateDurations(overflow.data(), overflow.size(), valid); });

  std::vector<float> pcm(11 * kHop, 0.2f);
  Check(ValidateAudio(pcm.data(), pcm.size(), 11) == 1);
  ++checks;
  pcm[0] = -2;
  const float gain = ValidateAudio(pcm.data(), pcm.size(), 11);
  Check(std::abs(gain - 0.495f) < 1e-7);
  ++checks;
  Reject("PORTUGUESE_SPEECH_AUDIO_TIMING_MISMATCH", [&] { ValidateAudio(pcm.data(), pcm.size(), 12); });
  for (float sample : {std::numeric_limits<float>::infinity(), std::numeric_limits<float>::quiet_NaN()}) {
    pcm[0] = sample;
    Reject("PORTUGUESE_SPEECH_NONFINITE_PCM", [&] { ValidateAudio(pcm.data(), pcm.size(), 11); });
  }
  std::fill(pcm.begin(), pcm.end(), 0);
  Reject("PORTUGUESE_SPEECH_SILENT_PCM", [&] { ValidateAudio(pcm.data(), pcm.size(), 11); });
  std::cout << "Portuguese speech boundary: " << checks << " checks passed\n";
}
