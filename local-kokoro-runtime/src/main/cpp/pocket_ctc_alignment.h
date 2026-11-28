#ifndef GPTMOBILE_POCKET_CTC_ALIGNMENT_H_
#define GPTMOBILE_POCKET_CTC_ALIGNMENT_H_

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <functional>
#include <limits>
#include <numeric>
#include <string>
#include <vector>

namespace pocket_alignment {
constexpr int kSampleRate = 16000;
constexpr int kFrameStride = 320;
constexpr int kReceptiveField = 400;
// The first unpadded feature cell is centered at 199.5 samples. Consecutive
// centers are 320 samples apart; their midpoint cells start at 39.5 samples.
// Round the fixed half-sample origin once. Do not stretch cells to audio length
// or append the trailing receptive field as an invented word duration.
constexpr int kFrameOffset = (kReceptiveField - kFrameStride) / 2;
constexpr int kMaximumSeconds = 8;
constexpr int kMaximumTargets = 512;
constexpr int kVocabularySize = 10288;
constexpr int kBlank = 0;
constexpr int kSpace = 4;

struct Result {
  std::string status = "NO_PATH";
  std::vector<int32_t> starts, ends;
  std::vector<float> scores;
  float path_score = 0, path_gap = 0, agreement = 0, minimum_word_score = 0;
};

inline bool ValidTargets(const std::vector<int32_t> &targets,
                         const std::vector<int32_t> &owners, int vocabulary) {
  if (targets.empty() || targets.size() > kMaximumTargets ||
      targets.size() != owners.size() || targets.front() == kSpace ||
      targets.back() == kSpace) return false;
  int previous = -1;
  for (size_t i = 0; i < targets.size(); ++i) {
    if (targets[i] < kSpace || targets[i] >= vocabulary) return false;
    if (targets[i] == kSpace) {
      if (owners[i] != -1 || (i > 0 && targets[i - 1] == kSpace)) return false;
    } else {
      if (owners[i] < 0 || owners[i] < previous || owners[i] > previous + 1)
        return false;
      previous = owners[i];
    }
  }
  return previous >= 0;
}

inline int MinimumEmissionFrames(const std::vector<int32_t> &targets) {
  int required = static_cast<int>(targets.size());
  for (size_t i = 1; i < targets.size(); ++i)
    if (targets[i] == targets[i - 1]) ++required;
  return required;
}

inline float TextAgreement(const std::vector<int32_t> &a,
                           const std::vector<int32_t> &b) {
  std::vector<int> previous(b.size() + 1), current(b.size() + 1);
  std::iota(previous.begin(), previous.end(), 0);
  for (size_t i = 0; i < a.size(); ++i) {
    current[0] = static_cast<int>(i) + 1;
    for (size_t j = 0; j < b.size(); ++j) {
      current[j + 1] = std::min({previous[j + 1] + 1, current[j] + 1,
                               previous[j] + (a[i] != b[j])});
    }
    previous.swap(current);
  }
  return 1.0f - static_cast<float>(previous.back()) /
                    std::max<size_t>(1, std::max(a.size(), b.size()));
}

inline int OriginalSample(int emission_boundary, int input_rate, int input_frames,
                          bool end) {
  const int64_t analysis_sample =
      static_cast<int64_t>(emission_boundary) * kFrameStride + kFrameOffset;
  const int64_t numerator = analysis_sample * input_rate;
  const int64_t result = (numerator + (end ? kSampleRate - 1 : 0)) / kSampleRate;
  return static_cast<int>(std::clamp<int64_t>(result, 0, input_frames));
}

/**
 * Globally constrained CTC Viterbi, including blank/repetition transitions.
 * Target-state occupancy gives both ends; unconstrained recognition timestamps
 * are never substituted. Scores reject weak/mismatched paths, not certify truth.
 * Memory is bounded by 400 frames x 1025 states plus two score rows.
 */
inline Result Align(const float *logits, int frames, int vocabulary,
                    const std::vector<int32_t> &targets,
                    const std::vector<int32_t> &owners, int input_rate,
                    int input_frames, const std::function<void()> &check_active) {
  Result result;
  if (!ValidTargets(targets, owners, vocabulary)) {
    result.status = "INVALID_TARGET";
    return result;
  }
  if (!logits || frames <= 0 || frames > kMaximumSeconds * kSampleRate / kFrameStride ||
      vocabulary <= kSpace || vocabulary > kVocabularySize ||
      (input_rate != 16000 && input_rate != 24000) || input_frames <= 0 ||
      input_frames > input_rate * kMaximumSeconds) {
    result.status = "INVALID_AUDIO";
    return result;
  }
  if (MinimumEmissionFrames(targets) > frames) return result;

  const int states = static_cast<int>(targets.size()) * 2 + 1;
  const float negative = -std::numeric_limits<float>::infinity();
  std::vector<int32_t> labels(states, kBlank);
  for (size_t i = 0; i < targets.size(); ++i) labels[2 * i + 1] = targets[i];
  std::vector<float> previous(states, negative), current(states, negative);
  std::vector<float> normalizers(frames);
  std::vector<uint8_t> back(static_cast<size_t>(frames) * states, 0);
  std::vector<int32_t> greedy;
  int last_greedy = -1;
  double unconstrained_score = 0;

  for (int t = 0; t < frames; ++t) {
    if ((t & 7) == 0) check_active();
    const float *row = logits + static_cast<size_t>(t) * vocabulary;
    float maximum = negative;
    int best_label = 0;
    for (int v = 0; v < vocabulary; ++v) {
      if (!std::isfinite(row[v])) {
        result.status = "INVALID_AUDIO";
        return result;
      }
      if (row[v] > maximum) { maximum = row[v]; best_label = v; }
    }
    double sum = 0;
    for (int v = 0; v < vocabulary; ++v) sum += std::exp(static_cast<double>(row[v]) - maximum);
    const float normalizer = static_cast<float>(maximum + std::log(sum));
    normalizers[t] = normalizer;
    unconstrained_score += maximum - normalizer;
    if (best_label != kBlank && best_label != last_greedy && best_label != kSpace)
      greedy.push_back(best_label);
    last_greedy = best_label;

    if (t == 0) {
      previous[0] = row[kBlank] - normalizer;
      previous[1] = row[targets[0]] - normalizer;
      continue;
    }
    std::fill(current.begin(), current.end(), negative);
    for (int s = 0; s < states; ++s) {
      float best = previous[s];
      uint8_t step = 0;
      if (s > 0 && previous[s - 1] > best) { best = previous[s - 1]; step = 1; }
      if (s > 1 && labels[s] != kBlank && labels[s] != labels[s - 2] &&
          previous[s - 2] > best) { best = previous[s - 2]; step = 2; }
      current[s] = best + row[labels[s]] - normalizer;
      back[static_cast<size_t>(t) * states + s] = step;
    }
    previous.swap(current);
  }
  int state = previous[states - 1] >= previous[states - 2] ? states - 1 : states - 2;
  const double score = previous[state];
  if (!std::isfinite(score)) return result;
  result.path_score = static_cast<float>(score / frames);
  result.path_gap = static_cast<float>(std::max(0.0, unconstrained_score - score) / frames);
  std::vector<int32_t> lexical;
  for (int32_t target : targets) if (target != kSpace) lexical.push_back(target);
  result.agreement = TextAgreement(lexical, greedy);

  std::vector<int> starts(targets.size(), frames), ends(targets.size(), 0), counts(targets.size(), 0);
  std::vector<double> token_log_scores(targets.size(), 0);
  for (int t = frames - 1; t >= 0; --t) {
    if ((t & 15) == 0) check_active();
    if ((state & 1) != 0) {
      const int token = state / 2;
      starts[token] = std::min(starts[token], t);
      ends[token] = std::max(ends[token], t + 1);
      token_log_scores[token] += logits[static_cast<size_t>(t) * vocabulary + targets[token]] - normalizers[t];
      ++counts[token];
    }
    state -= back[static_cast<size_t>(t) * states + state];
  }
  const int words = *std::max_element(owners.begin(), owners.end()) + 1;
  std::vector<double> word_log_scores(words, 0);
  std::vector<int> word_counts(words, 0);
  for (size_t i = 0; i < targets.size(); ++i) {
    if (counts[i] <= 0 || starts[i] >= ends[i]) return result;
    token_log_scores[i] /= counts[i];
    if (owners[i] >= 0) {
      word_log_scores[owners[i]] += token_log_scores[i];
      ++word_counts[owners[i]];
    }
  }
  result.minimum_word_score = 1;
  for (int w = 0; w < words; ++w) {
    if (word_counts[w] == 0) return result;
    result.minimum_word_score = std::min(result.minimum_word_score,
        static_cast<float>(std::exp(word_log_scores[w] / word_counts[w])));
  }

  // Whole-path margin catches forced unrelated transcripts; per-word evidence
  // also rejects a substituted word inside an otherwise matching sentence.
  // These conservative admission thresholds do not claim calibrated accuracy.
  if (result.agreement < .55f || result.path_gap > .50f || result.minimum_word_score < .005f) {
    result.status = "TEXT_MISMATCH";
    return result;
  }
  result.starts.reserve(targets.size());
  result.ends.reserve(targets.size());
  result.scores.reserve(targets.size());
  for (size_t i = 0; i < targets.size(); ++i) {
    const int start = OriginalSample(starts[i], input_rate, input_frames, false);
    const int end = OriginalSample(ends[i], input_rate, input_frames, true);
    if (start >= end || (!result.ends.empty() && start < result.ends.back())) {
      result.status = "INVALID_AUDIO";
      result.starts.clear(); result.ends.clear(); result.scores.clear();
      return result;
    }
    result.starts.push_back(start);
    result.ends.push_back(end);
    result.scores.push_back(static_cast<float>(std::exp(token_log_scores[i])));
  }
  check_active();
  result.status = "ALIGNED";
  return result;
}
}  // namespace pocket_alignment
#endif  // GPTMOBILE_POCKET_CTC_ALIGNMENT_H_
