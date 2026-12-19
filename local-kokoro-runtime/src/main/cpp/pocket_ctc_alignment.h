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
constexpr int kMaximumNeighborhoodWords = 8;
constexpr int kMaximumPrefixWords = 8;
constexpr int kMaximumPrefixSeconds = 6;
constexpr int kVocabularySize = 10288;
constexpr int kBlank = 0;
constexpr int kSpace = 4;
// Require 160 ms of real right-hand acoustic context before publishing a live
// prefix. This is an admission guard, not a claim of human boundary accuracy.
constexpr int kPrefixStabilityFrames = 8;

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

struct Neighborhood {
  bool valid = false, ambiguous = false;
  int first_token = 0, end_token = 0;
};

/**
 * Source occurrence is separate from an estimated PCM edge. Only known neighboring
 * labels may be skipped at the edges, and every central word remains mandatory.
 * A repeated complete central sequence cannot own an occurrence without a stronger
 * source anchor. Reject it rather than select whichever repeated occurrence is loudest.
 */
inline Neighborhood KnownNeighborhood(const std::vector<int32_t> &targets,
                                      const std::vector<int32_t> &owners,
                                      int first_word, int end_word) {
  Neighborhood result;
  if (targets.empty() || targets.size() != owners.size()) return result;
  const int words = *std::max_element(owners.begin(), owners.end()) + 1;
  if (words < 1 || words > kMaximumNeighborhoodWords || first_word < 0 ||
      end_word <= first_word || end_word > words) return result;
  std::vector<int> starts(words, -1), ends(words, -1);
  for (size_t i = 0; i < owners.size(); ++i) {
    const int word = owners[i];
    if (word < 0) continue;
    if (word >= words) return result;
    if (starts[word] < 0) starts[word] = static_cast<int>(i);
    ends[word] = static_cast<int>(i) + 1;
  }
  if (std::find(starts.begin(), starts.end(), -1) != starts.end()) return result;
  result.first_token = starts[first_word];
  result.end_token = ends[end_word - 1];
  result.valid = true;
  const int length = result.end_token - result.first_token;
  for (int first = 0; first < words; ++first) {
    if (first == first_word) continue;
    for (int end = first; end < words; ++end) {
      if (ends[end] - starts[first] != length) continue;
      if (std::equal(targets.begin() + result.first_token,
                     targets.begin() + result.end_token, targets.begin() + starts[first])) {
        result.ambiguous = true;
        return result;
      }
    }
  }
  return result;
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
 * Complete-target CTC Viterbi, including blank/repetition transitions. Optional
 * edge context is explicit; zero-context calls remain globally constrained.
 * Target-state occupancy gives both ends; unconstrained recognition timestamps
 * are never substituted. Scores reject weak/mismatched paths, not certify truth.
 * Memory is bounded by 400 frames x 1025 states plus two score rows.
 */
inline Result Align(const float *logits, int frames, int vocabulary,
                    const std::vector<int32_t> &targets,
                    const std::vector<int32_t> &owners, int input_rate,
                    int input_frames, const std::function<void()> &check_active,
                    int leading_context = 0, int trailing_context = 0,
                    int first_word = -1, int end_word = -1,
                    bool open_prefix = false, bool final_audio = false) {
  Result result;
  if (!ValidTargets(targets, owners, vocabulary)) {
    result.status = "INVALID_TARGET";
    return result;
  }
  if (!logits || frames <= 0 || frames > kMaximumSeconds * kSampleRate / kFrameStride ||
      vocabulary <= kSpace || vocabulary > kVocabularySize ||
      (input_rate != 16000 && input_rate != 24000) || input_frames <= 0 ||
      input_frames > input_rate * kMaximumSeconds ||
      leading_context < 0 || trailing_context < 0 ||
      leading_context > input_rate / 2 || trailing_context > input_rate / 2 ||
      static_cast<int64_t>(leading_context) + trailing_context >= input_frames) {
    result.status = "INVALID_AUDIO";
    return result;
  }
  const bool neighborhood = first_word >= 0 || end_word >= 0;
  if (open_prefix && (neighborhood || trailing_context != 0 ||
      *std::max_element(owners.begin(), owners.end()) >= kMaximumPrefixWords)) {
    result.status = "INVALID_TARGET";
    return result;
  }
  if (open_prefix && input_frames > input_rate * kMaximumPrefixSeconds) {
    result.status = "AUDIO_LIMIT";
    return result;
  }
  Neighborhood source;
  source.first_token = 0;
  source.end_token = static_cast<int>(targets.size());
  if (neighborhood) {
    source = KnownNeighborhood(targets, owners, first_word, end_word);
    if (!source.valid || leading_context != 0 || trailing_context != 0) {
      result.status = "INVALID_TARGET";
      return result;
    }
    if (source.ambiguous) {
      result.status = "AMBIGUOUS_SOURCE";
      return result;
    }
  } else if (first_word != -1 || end_word != -1) {
    result.status = "INVALID_TARGET";
    return result;
  }
  const std::vector<int32_t> required(targets.begin() + source.first_token,
                                       targets.begin() + source.end_token);
  if (!open_prefix && MinimumEmissionFrames(required) > frames) return result;

  const int states = static_cast<int>(targets.size()) * 2 + 1;
  const float negative = -std::numeric_limits<float>::infinity();
  std::vector<int32_t> labels(states, kBlank);
  for (size_t i = 0; i < targets.size(); ++i) labels[2 * i + 1] = targets[i];
  std::vector<float> previous(states, negative), current(states, negative);
  std::vector<float> normalizers(frames);
  std::vector<uint8_t> back(static_cast<size_t>(frames) * states, 0);
  std::vector<int32_t> greedy;
  std::vector<int32_t> greedy_labels(frames);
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
    greedy_labels[t] = best_label;
    // Only the explicitly copied neighboring context can emit unrelated speech.
    // Interior blank states remain CTC blanks; target words cannot be skipped.
    const bool leading_edge = OriginalSample(t + 1, input_rate, input_frames, true) <= leading_context;
    const bool trailing_edge = OriginalSample(t, input_rate, input_frames, false) >= input_frames - trailing_context;

    if (t == 0) {
      if (neighborhood) {
        // A copied window may begin inside a known prefix word. It cannot begin
        // after the first mandatory token, nor consume arbitrary leading speech.
        for (int s = 0; s <= 2 * source.first_token + 1; ++s)
          previous[s] = row[labels[s]] - normalizer;
      } else {
        previous[0] = (leading_edge ? maximum : row[kBlank]) - normalizer;
        previous[1] = open_prefix && leading_edge ? negative : row[targets[0]] - normalizer;
      }
      continue;
    }
    std::fill(current.begin(), current.end(), negative);
    for (int s = 0; s < states; ++s) {
      // Prefix context ends at an already accepted acoustic onset. Earlier
      // speech may explain state zero, but cannot steal the source occurrence,
      // including when the neighboring word has exactly the same spelling.
      if (open_prefix && leading_edge && s > 0) continue;
      float best = previous[s];
      uint8_t step = 0;
      if (s > 0 && previous[s - 1] > best) { best = previous[s - 1]; step = 1; }
      if (s > 1 && labels[s] != kBlank && labels[s] != labels[s - 2] &&
          previous[s - 2] > best) { best = previous[s - 2]; step = 2; }
      const bool context_state = (s == 0 && leading_edge) || (s == states - 1 && trailing_edge);
      current[s] = best + (context_state ? maximum : row[labels[s]]) - normalizer;
      back[static_cast<size_t>(t) * states + s] = step;
    }
    previous.swap(current);
  }
  int state = previous[states - 1] >= previous[states - 2] ? states - 1 : states - 2;
  if (open_prefix) {
    // The partial audio may stop before ANY future target. Unlike complete-target
    // alignment, no trailing word is forced onto the currently available PCM.
    state = static_cast<int>(std::max_element(previous.begin(), previous.end()) - previous.begin());
  } else if (neighborhood) {
    state = 2 * (source.end_token - 1) + 1;
    for (int s = state + 1; s < states; ++s)
      if (previous[s] > previous[state]) state = s;
  }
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
  if (neighborhood || open_prefix) {
    // Compare against every known label actually traversed, including any partial
    // edge word. Unexplained interior or edge speech still pays the full path gap.
    lexical.clear();
    for (size_t i = 0; i < targets.size(); ++i)
      if (targets[i] != kSpace && counts[i] > 0) lexical.push_back(targets[i]);
    result.agreement = TextAgreement(lexical, greedy);
  }
  int stable_words = 0;
  if (open_prefix) {
    const int stable_end = final_audio ? frames : frames - kPrefixStabilityFrames;
    int end_token = 0;
    const int words = *std::max_element(owners.begin(), owners.end()) + 1;
    for (int word = 0; word < words; ++word) {
      bool complete = true;
      int last = -1;
      for (size_t i = 0; i < owners.size(); ++i) {
        if (owners[i] != word) continue;
        if (counts[i] == 0 || starts[i] >= ends[i] || ends[i] > stable_end) complete = false;
        last = static_cast<int>(i);
      }
      if (!complete || last < 0) break;
      // Internal separators (for example a lexical hyphen) are part of this
      // word's constrained path too. A partially traversed word is never emitted.
      for (int i = end_token; i <= last; ++i) if (counts[i] == 0) complete = false;
      if (!complete) break;
      end_token = last + 1;
      stable_words = word + 1;
    }
    if (stable_words == 0) {
      result.status = "PREFIX_PENDING";
      return result;
    }
    source.end_token = end_token;
    if (leading_context > 0 && starts.front() == 0) {
      result.status = "BOUNDARY_TRUNCATED";
      return result;
    }
  }
  if (leading_context > 0 || trailing_context > 0) {
    const auto decode = [&](int first, int end) {
      std::vector<int32_t> text;
      int previous_label = -1;
      for (int t = first; t < end; ++t) {
        const int label = greedy_labels[t];
        if (label != kBlank && label != previous_label && label != kSpace) text.push_back(label);
        previous_label = label;
      }
      return text;
    };
    // Exclude only declared edge context, not unexplained speech between words or
    // in the non-context core. A whole-utterance call retains its original gate.
    int first = 0;
    while (first < starts.front() && OriginalSample(first + 1, input_rate, input_frames, true) <= leading_context) ++first;
    int end = frames;
    while (end > ends.back() && OriginalSample(end - 1, input_rate, input_frames, false) >= input_frames - trailing_context) --end;
    result.agreement = TextAgreement(lexical, decode(first, end));
    // Repeated complete targets inside an omitted edge cannot establish which
    // occurrence owns these source bytes. Keep those ambiguous windows unqualified.
    const auto contains_target = [&](const std::vector<int32_t> &text) {
      return std::search(text.begin(), text.end(), lexical.begin(), lexical.end()) != text.end();
    };
    if (!open_prefix && (contains_target(decode(0, first)) || contains_target(decode(end, frames)))) {
      result.status = "TEXT_MISMATCH";
      return result;
    }
  }
  const int words = *std::max_element(owners.begin(), owners.end()) + 1;
  std::vector<double> word_log_scores(words, 0);
  std::vector<int> word_counts(words, 0);
  for (int i = source.first_token; i < source.end_token; ++i) {
    if (counts[i] <= 0 || starts[i] >= ends[i]) return result;
    token_log_scores[i] /= counts[i];
    if (owners[i] >= 0) {
      word_log_scores[owners[i]] += token_log_scores[i];
      ++word_counts[owners[i]];
    }
  }
  result.minimum_word_score = 1;
  for (int w = neighborhood ? first_word : 0; w < (open_prefix ? stable_words : neighborhood ? end_word : words); ++w) {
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
  if (neighborhood &&
      ((source.first_token > 0 && starts[source.first_token] == 0) ||
       (source.end_token < static_cast<int>(targets.size()) && ends[source.end_token - 1] == frames))) {
    // A central token touching a clipped edge has no evidence of its complete
    // onset/end. Neighbor words may be partial; published target words may not.
    result.status = "BOUNDARY_TRUNCATED";
    return result;
  }
  result.starts.reserve(targets.size());
  result.ends.reserve(targets.size());
  result.scores.reserve(targets.size());
  for (int i = source.first_token; i < source.end_token; ++i) {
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

/** One known-source lattice reuses a single window's emissions; no model retry. */
inline Result AlignNeighborhood(const float *logits, int frames, int vocabulary,
                                const std::vector<int32_t> &targets,
                                const std::vector<int32_t> &owners,
                                int first_word, int end_word, int input_rate,
                                int input_frames, const std::function<void()> &check_active) {
  if (first_word < 0 || end_word <= first_word) {
    Result invalid;
    invalid.status = "INVALID_TARGET";
    return invalid;
  }
  return Align(logits, frames, vocabulary, targets, owners, input_rate, input_frames,
               check_active, 0, 0, first_word, end_word);
}

/**
 * Open-ended known-source CTC. A single bounded lattice may terminate at any
 * target state; only complete words with real right context are returned. The
 * caller supplies the next source prefix at an established acoustic anchor,
 * never an arbitrary transcript suffix inferred from elapsed wall-clock time.
 * Rebuilding the bounded lattice allows ordinary batch acoustic encoders to
 * support incremental source/audio without pretending they retain encoder state.
 */
inline Result AlignPrefix(const float *logits, int frames, int vocabulary,
                          const std::vector<int32_t> &targets,
                          const std::vector<int32_t> &owners, int input_rate,
                          int input_frames, const std::function<void()> &check_active,
                          int leading_context = 0, bool final_audio = false) {
  return Align(logits, frames, vocabulary, targets, owners, input_rate, input_frames,
               check_active, leading_context, 0, -1, -1, true, final_audio);
}
}  // namespace pocket_alignment
#endif  // GPTMOBILE_POCKET_CTC_ALIGNMENT_H_
