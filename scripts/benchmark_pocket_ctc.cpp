// Host-only benchmark bridge. Use the same resampler, frame mapping and
// acoustic acceptance thresholds for both encoders. Never linked into an APK.
#include "kaldi-native-fbank/csrc/resample.h"
#include "pocket_ctc_alignment.h"

namespace pa = pocket_alignment;

extern "C" int prepare(const float *mono, int size, int rate, int normalize,
                       float *out, int capacity) noexcept {
  try {
    if (rate == 24000) {
      knf::LinearResample resampler(rate, pa::kSampleRate, .99f * pa::kSampleRate / 2, 6);
      std::vector<float> pcm;
      resampler.Resample(mono, size, true, &pcm);
      if (pcm.size() != static_cast<size_t>(capacity)) return -1;
      std::copy(pcm.begin(), pcm.end(), out);
    } else if (rate == pa::kSampleRate && size == capacity) {
      std::copy_n(mono, size, out);
    } else {
      return -1;
    }
    // The teacher expects normalized audio. The S6 graph normalizes internally.
    if (normalize) {
      const double mean = std::accumulate(out, out + capacity, 0.0) / capacity;
      double variance = 0;
      for (int i = 0; i < capacity; ++i) variance += (out[i] - mean) * (out[i] - mean);
      const double scale = 1.0 / std::sqrt(variance / capacity + 1e-5);
      for (int i = 0; i < capacity; ++i) out[i] = static_cast<float>((out[i] - mean) * scale);
    }
    return capacity;
  } catch (...) {
    return -1;
  }
}

extern "C" int decode(const float *logits, int frames, int rate, int samples,
                      const int32_t *ids, const int32_t *owners, int count,
                      int prefix, int32_t *starts, int32_t *ends, char *status,
                      int capacity, float *evidence) noexcept {
  try {
    const std::vector<int32_t> targets(ids, ids + count), words(owners, owners + count);
    auto result = prefix
        ? pa::AlignPrefix(logits, frames, pa::kVocabularySize, targets, words, rate, samples, [] {})
        : pa::Align(logits, frames, pa::kVocabularySize, targets, words, rate, samples, [] {});
    if (result.status.size() >= static_cast<size_t>(capacity) ||
        result.starts.size() != result.ends.size() || result.starts.size() > targets.size()) return -1;
    std::copy_n(result.status.c_str(), result.status.size() + 1, status);
    evidence[0] = result.agreement;
    evidence[1] = result.path_gap;
    evidence[2] = result.minimum_word_score;
    if (result.status != "ALIGNED") return 0;
    std::copy(result.starts.begin(), result.starts.end(), starts);
    std::copy(result.ends.begin(), result.ends.end(), ends);
    return static_cast<int>(result.starts.size());
  } catch (...) {
    return -1;
  }
}
