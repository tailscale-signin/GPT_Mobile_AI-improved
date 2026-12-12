#include "pocket_ctc_alignment.h"
#include <iostream>
#include <stdexcept>

namespace {
void Check(bool value, const char *reason) {
  if (!value) throw std::runtime_error(reason);
}

std::vector<float> Peaks(const std::vector<int> &path, int vocabulary = 12) {
  std::vector<float> logits(path.size() * vocabulary, -12);
  for (size_t t = 0; t < path.size(); ++t) logits[t * vocabulary + path[t]] = 0;
  return logits;
}

pocket_alignment::Result Run(const std::vector<float> &logits,
                            const std::vector<int32_t> &targets,
                            const std::vector<int32_t> &owners, int rate = 16000,
                            int leading_context = 0, int trailing_context = 0) {
  const int frames = static_cast<int>(logits.size() / 12);
  const int input = (400 + (frames - 1) * 320) * rate / 16000;
  return pocket_alignment::Align(logits.data(), frames, 12, targets, owners, rate, input, [] {}, leading_context, trailing_context);
}

pocket_alignment::Result RunNeighborhood(const std::vector<float> &logits,
                                        const std::vector<int32_t> &targets,
                                        const std::vector<int32_t> &owners,
                                        int first_word, int end_word, int rate = 16000) {
  const int frames = static_cast<int>(logits.size() / 12);
  const int input = (400 + (frames - 1) * 320) * rate / 16000;
  return pocket_alignment::AlignNeighborhood(logits.data(), frames, 12, targets, owners,
                                             first_word, end_word, rate, input, [] {});
}

pocket_alignment::Result RunPrefix(const std::vector<float> &logits,
                                  const std::vector<int32_t> &targets,
                                  const std::vector<int32_t> &owners,
                                  bool final_audio = false, int rate = 16000,
                                  int leading_context = 0) {
  const int frames = static_cast<int>(logits.size() / 12);
  const int input = (400 + (frames - 1) * 320) * rate / 16000;
  return pocket_alignment::AlignPrefix(logits.data(), frames, 12, targets, owners,
                                       rate, input, [] {}, leading_context, final_audio);
}

// Independent exhaustive oracle for tiny paths: enumerate every valid state
// sequence, including required blank states between identical target labels.
double Oracle(const std::vector<float> &logits, const std::vector<int32_t> &target,
              bool open_prefix = false) {
  const int frames = static_cast<int>(logits.size() / 12);
  std::vector<int> labels(target.size() * 2 + 1, 0);
  for (size_t i = 0; i < target.size(); ++i) labels[2 * i + 1] = target[i];
  double best = -std::numeric_limits<double>::infinity();
  std::function<void(int, int, double)> visit = [&](int t, int state, double score) {
    if (t == frames) {
      if (open_prefix || state >= static_cast<int>(labels.size()) - 2) best = std::max(best, score);
      return;
    }
    const float *row = logits.data() + t * 12;
    const double maximum = *std::max_element(row, row + 12);
    double total = 0;
    for (int v = 0; v < 12; ++v) total += std::exp(row[v] - maximum);
    const double normalizer = maximum + std::log(total);
    for (int next = state; next <= state + 2 && next < static_cast<int>(labels.size()); ++next) {
      if (t == 0 && next > 1) continue;
      if (next == state + 2 && (labels[next] == 0 || labels[next] == labels[state])) continue;
      visit(t + 1, next, score + row[labels[next]] - normalizer);
    }
  };
  visit(0, 0, 0);
  return best / frames;
}

void ExhaustiveScores() {
  int examples = 0;
  for (int length = 1; length <= 3; ++length) {
    for (int pattern = 0; pattern < (1 << length); ++pattern) {
      std::vector<int32_t> targets(length), owners(length, 0);
      for (int i = 0; i < length; ++i) targets[i] = 5 + ((pattern >> i) & 1);
      const int minimum = pocket_alignment::MinimumEmissionFrames(targets);
      for (int frames = minimum; frames <= minimum + 2; ++frames) {
        std::vector<float> logits(frames * 12);
        for (size_t i = 0; i < logits.size(); ++i)
          logits[i] = static_cast<float>((i * 17 + pattern * 7) % 23) / 7 - 3;
        const auto actual = Run(logits, targets, owners);
        Check(std::abs(actual.path_score - Oracle(logits, targets)) < 2e-6,
              "constrained score differs from exhaustive CTC oracle");
        ++examples;
      }
    }
  }
  Check(examples == 42, "missing oracle examples");
}

void RepetitionsAndSilence() {
  const auto logits = Peaks({0, 5, 0, 5, 0, 4, 0, 6, 0});
  const auto result = Run(logits, {5, 5, 4, 6}, {0, 0, -1, 1});
  Check(result.status == "ALIGNED", "repeated letters must align through a blank");
  Check(result.starts == std::vector<int32_t>({360, 1000, 1640, 2280}), "incorrect CTC starts");
  Check(result.ends == std::vector<int32_t>({680, 1320, 1960, 2600}), "incorrect CTC ends");
  Check(result.starts[1] > result.ends[0], "blank gap must not be stretched into a token");
  const auto scaled = Run(logits, {5, 5, 4, 6}, {0, 0, -1, 1}, 24000);
  Check(scaled.status == "ALIGNED", "24 kHz original-domain mapping failed");
  for (size_t i = 0; i < result.starts.size(); ++i) {
    Check(scaled.starts[i] == result.starts[i] * 3 / 2, "incorrect source start mapping");
    Check(scaled.ends[i] == result.ends[i] * 3 / 2, "incorrect source end mapping");
  }
  Check(Run(Peaks({5, 5}), {5, 5}, {0, 0}).status == "NO_PATH",
        "repeated letters need another emission frame");
}

void WordMismatch() {
  const std::vector<int32_t> target{5, 6, 4, 7, 8, 4, 5, 8, 4, 6, 7, 4, 5, 6};
  const std::vector<int32_t> owners{0, 0, -1, 1, 1, -1, 2, 2, -1, 3, 3, -1, 4, 4};
  std::vector<int> path(50, 0);
  for (int token : target) { path.push_back(token); path.push_back(0); }
  path[50 + 2 * 3] = 9;
  path[50 + 2 * 4] = 10;
  path.resize(120, 0);
  const auto result = Run(Peaks(path), target, owners);
  Check(result.agreement > .55f && result.path_gap < .50f,
        "fixture must isolate the per-word quality gate");
  Check(result.minimum_word_score < .005f && result.status == "TEXT_MISMATCH",
        "one unsupported word must reject an otherwise matching sentence");
  Check(result.starts.empty() && result.ends.empty() && result.scores.empty(),
        "rejected paths must not leak plausible-looking spans");
}

void StreamingContext() {
  const std::vector<int32_t> target{5, 6, 4, 7, 8};
  const std::vector<int32_t> owners{0, 0, -1, 1, 1};
  const std::vector<int> path{9, 0, 10, 0, 9, 0, 5, 0, 6, 0, 4, 0, 7, 0, 8, 0, 10, 0, 9, 0};
  const auto logits = Peaks(path);
  Check(Run(logits, target, owners).status == "TEXT_MISMATCH",
        "whole utterance must still reject unexplained neighboring speech");
  const auto contextual = Run(logits, target, owners, 16000, 1960, 1680);
  Check(contextual.status == "ALIGNED", "exact target inside declared edge context must align");
  Check(contextual.starts == std::vector<int32_t>({1960, 2600, 3240, 3880, 4520}),
        "context handling must preserve target positions inside original PCM");
  Check(contextual.ends == std::vector<int32_t>({2280, 2920, 3560, 4200, 4840}),
        "edge speech must not be stretched into target word endings");
  Check(contextual.agreement == 1 && contextual.minimum_word_score > .99f,
        "context acceptance must retain complete target evidence");
  const auto scaled = Run(logits, target, owners, 24000, 2940, 2520);
  Check(scaled.status == "ALIGNED", "context bounds must use the original 24 kHz domain");
  for (size_t i = 0; i < target.size(); ++i) {
    Check(scaled.starts[i] == contextual.starts[i] * 3 / 2, "context start double-scaled");
    Check(scaled.ends[i] == contextual.ends[i] * 3 / 2, "context end double-scaled");
  }
  Check(Run(logits, target, owners, 16000, 0, 1680).status == "TEXT_MISMATCH",
        "trailing permission must not hide undeclared leading speech");
  Check(Run(logits, target, owners, 16000, 1960, 0).status == "TEXT_MISMATCH",
        "leading permission must not hide undeclared trailing speech");
  auto substituted = path;
  substituted[12] = 11;
  Check(Run(Peaks(substituted), target, owners, 16000, 1960, 1680).status == "TEXT_MISMATCH",
        "context must not excuse an interior substituted target word");
  Check(Run(Peaks(std::vector<int>(path.size(), 0)), target, owners, 16000, 1960, 1680).status == "TEXT_MISMATCH",
        "silent core must not produce contextual word bounds");
  Check(Run(logits, {11, 11}, {0, 0}, 16000, 1960, 1680).status == "TEXT_MISMATCH",
        "unrelated text must remain rejected with context");
  const auto outside = Peaks({5, 0, 6, 0, 4, 0, 7, 0, 8, 0, 9, 0, 10, 0, 9, 0, 10, 0, 9, 0});
  Check(Run(outside, target, owners, 16000, 1960, 1680).status == "TEXT_MISMATCH",
        "a correct target in the wrong window cannot explain unrelated core speech");
  const auto ambiguous = Peaks({5, 0, 6, 0, 0, 0, 5, 0, 6, 0});
  Check(Run(ambiguous, {5, 6}, {0, 0}, 16000, 1320, 1320).status == "TEXT_MISMATCH",
        "omitting a repeated complete target must retain ambiguous status");
  Check(Run(logits, target, owners, 16000, -1, 0).status == "INVALID_AUDIO",
        "negative context must be rejected");
  Check(Run(logits, target, owners, 16000, 8001, 0).status == "INVALID_AUDIO",
        "streaming context cannot exceed half a second");
  Check(Run(logits, target, owners, 16000, 4000, 4000).status == "INVALID_AUDIO",
        "context cannot consume the whole audio window");
}

void KnownSourceNeighborhood() {
  const std::vector<int32_t> source{11, 9, 10, 9, 4, 5, 6, 4, 7, 8, 4, 10, 9, 11};
  const std::vector<int32_t> owners{0, 0, 0, 0, -1, 1, 1, -1, 2, 2, -1, 3, 3, 3};
  const std::vector<int> path{9, 0, 10, 0, 9, 4, 5, 0, 6, 0, 4, 0, 7, 0, 8, 4, 10, 0, 9, 0};
  const auto logits = Peaks(path);
  const auto result = RunNeighborhood(logits, source, owners, 1, 3);
  Check(result.status == "ALIGNED", "known partial edge words must explain neighboring speech");
  Check(result.starts == std::vector<int32_t>({1960, 2600, 3240, 3880, 4520}),
        "only complete required targets may publish source bounds");
  Check(result.ends == std::vector<int32_t>({2280, 2920, 3560, 4200, 4840}),
        "neighbor occupancy cannot extend central token ends");
  Check(result.path_gap < .001f && result.agreement == 1 && result.minimum_word_score > .99f,
        "complete central evidence and all heard neighboring labels are required");
  Check(Run(logits, {5, 6, 4, 7, 8}, {0, 0, -1, 1, 1}, 16000, 1320, 1680).status == "TEXT_MISMATCH",
        "fixture must reproduce guessed-edge failure on the prior streaming contract");
  const auto scaled = RunNeighborhood(logits, source, owners, 1, 3, 24000);
  Check(scaled.status == "ALIGNED", "known source alignment must preserve original 24 kHz frames");
  for (size_t i = 0; i < result.starts.size(); ++i) {
    Check(scaled.starts[i] == result.starts[i] * 3 / 2, "known source start rescaled twice");
    Check(scaled.ends[i] == result.ends[i] * 3 / 2, "known source end rescaled twice");
  }
  auto substituted = path;
  substituted[12] = 11;
  Check(RunNeighborhood(Peaks(substituted), source, owners, 1, 3).status == "TEXT_MISMATCH",
        "known neighbors cannot excuse a substituted central word");
  auto unrelated = path;
  unrelated[2] = 8;
  unrelated[4] = 8;
  Check(RunNeighborhood(Peaks(unrelated), source, owners, 1, 3).status == "TEXT_MISMATCH",
        "known-neighbor contract must not become wildcard edge speech");
  Check(RunNeighborhood(Peaks(std::vector<int>(path.size(), 0)), source, owners, 1, 3).status == "TEXT_MISMATCH",
        "silent input cannot own complete source words");
  const auto ambiguous = RunNeighborhood(Peaks({0, 5, 0, 6, 0}),
                                         {5, 6, 4, 5, 6, 4, 7, 8},
                                         {0, 0, -1, 1, 1, -1, 2, 2}, 1, 2);
  Check(ambiguous.status == "AMBIGUOUS_SOURCE" && ambiguous.starts.empty(),
        "repeated complete target at another source occurrence must stay unqualified");
  Check(RunNeighborhood(Peaks({5, 0, 6, 0}), {9, 4, 5, 6}, {0, -1, 1, 1}, 1, 2).status == "BOUNDARY_TRUNCATED",
        "a mandatory word touching a clipped leading edge has no complete onset evidence");
  Check(RunNeighborhood(Peaks({0, 5, 0, 6}), {5, 6, 4, 9}, {0, 0, -1, 1}, 0, 1).status == "BOUNDARY_TRUNCATED",
        "a mandatory word touching a clipped trailing edge has no complete end evidence");
  Check(RunNeighborhood(logits, source, owners, -1, 3).status == "INVALID_TARGET",
        "invalid known-source selection cannot fall back to whole utterance mode");
  Check(RunNeighborhood(logits, source, owners, 1, 5).status == "INVALID_TARGET",
        "known-source required range cannot escape its source");
}

// Independent enumeration of optional known prefix/suffix states. The required
// word is always traversed; no unconstrained emission state exists in the oracle.
void ExhaustiveNeighborhoodScores() {
  const std::vector<int32_t> source{5, 4, 6, 4, 7}, owners{0, -1, 1, -1, 2};
  const std::vector<int> labels{0, 5, 0, 4, 0, 6, 0, 4, 0, 7, 0};
  for (int frames = 1; frames <= 5; ++frames) {
    for (int pattern = 0; pattern < 7; ++pattern) {
      std::vector<float> logits(frames * 12);
      for (size_t i = 0; i < logits.size(); ++i)
        logits[i] = static_cast<float>((i * 11 + pattern * 13) % 29) / 9 - 2;
      std::vector<double> normalizers(frames);
      for (int t = 0; t < frames; ++t) {
        const float *row = logits.data() + t * 12;
        const double maximum = *std::max_element(row, row + 12);
        double total = 0;
        for (int v = 0; v < 12; ++v) total += std::exp(row[v] - maximum);
        normalizers[t] = maximum + std::log(total);
      }
      double best = -std::numeric_limits<double>::infinity();
      std::function<void(int, int, double)> visit = [&](int t, int state, double score) {
        if (t == frames) {
          if (state >= 5) best = std::max(best, score);
          return;
        }
        for (int next = state; next <= state + 2 && next < static_cast<int>(labels.size()); ++next) {
          if (next == state + 2 && (labels[next] == 0 || labels[next] == labels[state])) continue;
          visit(t + 1, next, score + logits[t * 12 + labels[next]] - normalizers[t]);
        }
      };
      for (int initial = 0; initial <= 5; ++initial)
        visit(1, initial, logits[labels[initial]] - normalizers[0]);
      const auto actual = RunNeighborhood(logits, source, owners, 1, 2);
      Check(std::abs(actual.path_score - best / frames) < 2e-6,
            "known source score differs from exhaustive optional-edge oracle");
    }
  }
}

void OriginalDomainClipping() {
  using pocket_alignment::OriginalSample;
  // Independent golden coordinates for the same emission boundaries. The
  // original-domain cap must not be replaced with the shorter analysis length.
  Check(OriginalSample(0, 24000, 192000, false) == 60, "24 kHz fixed cell origin changed");
  Check(OriginalSample(399, 24000, 192000, false) == 191580, "24 kHz last cell origin changed");
  Check(OriginalSample(400, 24000, 192000, true) == 192000, "source end was not clipped to original PCM");
  Check(OriginalSample(400, 24000, 191999, true) == 191999, "odd source length was lost during clipping");
  Check(OriginalSample(3, 24000, 1001, false) == 1001, "source start was not clipped in its own domain");
  Check(OriginalSample(3, 24000, 1600, true) == 1500, "source bound was clipped to analysis length");
  Check(OriginalSample(400, 16000, 128000, true) == 128000, "16 kHz source end clipping changed");
}

void OpenPrefix() {
  const std::vector<int32_t> targets{5, 5, 4, 6, 7, 4, 8, 9};
  const std::vector<int32_t> owners{0, 0, -1, 1, 1, -1, 2, 2};
  // The first complete word and the beginning of the next are heard. The model
  // cannot manufacture the unseen final letter or any future source word.
  const std::vector<int> partial{0, 5, 0, 5, 0, 4, 0, 6, 0, 0, 0, 0, 0, 0};
  const auto prefix = RunPrefix(Peaks(partial), targets, owners);
  Check(prefix.status == "ALIGNED", "open CTC must admit an acoustically complete prefix");
  Check(prefix.starts == std::vector<int32_t>({360, 1000}) &&
        prefix.ends == std::vector<int32_t>({680, 1320}),
        "partial and future source words leaked into the live prefix");
  Check(prefix.agreement == 1 && prefix.path_gap < .001f,
        "partial known-source speech must remain acoustically constrained");
  Check(Run(Peaks(partial), targets, owners).status == "TEXT_MISMATCH",
        "fixture must distinguish open prefix from complete-window forced alignment");
  const auto scaled = RunPrefix(Peaks(partial), targets, owners, false, 24000);
  Check(scaled.status == "ALIGNED", "prefix did not map to post-tempo 24 kHz samples");
  for (size_t i = 0; i < prefix.starts.size(); ++i) {
    Check(scaled.starts[i] == prefix.starts[i] * 3 / 2, "prefix start used analysis frames");
    Check(scaled.ends[i] == prefix.ends[i] * 3 / 2, "prefix end used analysis frames");
  }
  Check(RunPrefix(Peaks({0, 5, 0, 5, 0}), targets, owners).status == "PREFIX_PENDING",
        "a live edge without sufficient real right context must wait");
  const auto final = RunPrefix(Peaks({0, 5, 0, 5, 0}), targets, owners, true);
  Check(final.status == "ALIGNED" && final.starts.size() == 2,
        "final PCM must release only the complete prefix, never force future words");
  Check(RunPrefix(Peaks({0, 5, 0, 0, 0, 0, 0, 0, 0, 0, 0}), targets, owners).status == "PREFIX_PENDING",
        "one repeated label is not the complete repeated-letter word");
  Check(RunPrefix(Peaks(std::vector<int>(20, 0)), targets, owners).status == "PREFIX_PENDING",
        "silence cannot advance a source prefix");
  const auto mismatch = RunPrefix(Peaks({0, 11, 0, 11, 0, 0, 0, 0, 0, 0, 0, 0}), targets, owners);
  Check(mismatch.status != "ALIGNED" && mismatch.starts.empty(),
        "unrelated speech cannot publish a known-source prefix");
  const auto complete = RunPrefix(Peaks({0, 5, 0, 5, 4, 6, 0, 7, 4, 8, 0, 9, 0}), targets, owners, true);
  Check(complete.status == "ALIGNED" && complete.starts.size() == targets.size(),
        "final complete source must retain all real token bounds");
  const auto clipped = RunPrefix(Peaks({5, 0, 5, 0, 0, 0, 0, 0, 0, 0, 0, 0}), targets, owners, false, 16000, 640);
  Check(clipped.status != "ALIGNED" && clipped.starts.empty(), "an anchored prefix cannot invent a clipped word onset");
  std::vector<int32_t> too_many, too_many_owners;
  for (int word = 0; word < 9; ++word) {
    if (word > 0) { too_many.push_back(4); too_many_owners.push_back(-1); }
    too_many.push_back(5); too_many_owners.push_back(word);
  }
  Check(RunPrefix(Peaks(std::vector<int>(40, 0)), too_many, too_many_owners).status == "INVALID_TARGET",
        "open-prefix known-source work must remain bounded to eight words");
  Check(RunPrefix(Peaks(std::vector<int>(301, 0)), {5}, {0}).status == "AUDIO_LIMIT",
        "open-prefix PCM cannot exceed the six-second retained ring");
  const std::vector<int32_t> hyphen{5, 6, 4, 7, 8}, hyphen_owners{0, 0, -1, 0, 0};
  Check(RunPrefix(Peaks({0, 5, 0, 6, 0, 4, 0, 0, 0, 0, 0, 0, 0}), hyphen, hyphen_owners).status == "PREFIX_PENDING",
        "an internal lexical separator cannot turn half a word into a prefix");
  const auto hyphenated = RunPrefix(Peaks({0, 5, 0, 6, 4, 7, 0, 8, 0, 0, 0, 0, 0, 0, 0, 0}), hyphen, hyphen_owners);
  Check(hyphenated.status == "ALIGNED" && hyphenated.starts.size() == 5,
        "a complete hyphenated source word must retain its internal token occupancy");
  const auto repeated_word = RunPrefix(Peaks({0, 5, 0, 6, 0, 0, 0, 0, 0, 0, 0, 0}),
                                       {5, 6, 4, 5, 6}, {0, 0, -1, 1, 1});
  Check(repeated_word.status == "ALIGNED" && repeated_word.starts.size() == 2,
        "the first exact source anchor cannot be reassigned to an unheard repeated word");
  const auto anchored_repeat = RunPrefix(Peaks({0, 5, 0, 6, 0, 0, 0, 5, 0, 6, 0, 0, 0, 0, 0, 0, 0, 0}),
                                        {5, 6, 4, 5, 6}, {0, 0, -1, 1, 1}, false, 16000, 2280);
  Check(anchored_repeat.status == "ALIGNED" && anchored_repeat.starts == std::vector<int32_t>({2280, 2920}),
        "leading context stole an earlier repeated occurrence before the real acoustic anchor");
  bool cancelled = false;
  const auto logits = Peaks(partial);
  try {
    pocket_alignment::AlignPrefix(logits.data(), partial.size(), 12, targets, owners,
                                   16000, 4560, [] { throw std::runtime_error("cancelled"); });
  } catch (const std::runtime_error &error) { cancelled = std::string(error.what()) == "cancelled"; }
  Check(cancelled, "open-prefix cancellation did not interrupt the lattice");
}

// The independent recursive oracle accepts every legal terminal state. Include
// shorter-than-transcript audio, repetitions, and endings inside a future word.
void ExhaustivePrefixScores() {
  int examples = 0;
  for (int length = 1; length <= 4; ++length) {
    for (int pattern = 0; pattern < (1 << length); ++pattern) {
      std::vector<int32_t> targets(length), owners(length, 0);
      for (int i = 0; i < length; ++i) targets[i] = 5 + ((pattern >> i) & 1);
      for (int frames = 1; frames <= 6; ++frames) {
        std::vector<float> logits(frames * 12);
        for (size_t i = 0; i < logits.size(); ++i)
          logits[i] = static_cast<float>((i * 17 + pattern * 7) % 23) / 7 - 3;
        const auto actual = RunPrefix(logits, targets, owners, true);
        Check(std::abs(actual.path_score - Oracle(logits, targets, true)) < 2e-6,
              "open-prefix score differs from exhaustive free-terminal oracle");
        ++examples;
      }
    }
  }
  Check(examples == 180, "missing independent open-prefix oracle examples");
}

void InvalidInputAndCancellation() {
  using pocket_alignment::ValidTargets;
  Check(ValidTargets({5, 4, 6, 4, 7}, {0, -1, 0, -1, 1}, 12), "hyphen word owner rejected");
  Check(!ValidTargets({5, 6}, {0, 2}, 12), "skipped word owner accepted");
  Check(!ValidTargets({5, 6}, {1, 0}, 12), "out-of-order owner accepted");
  Check(!ValidTargets({5, 4, 6}, {0, 0, 1}, 12), "space owner accepted");
  Check(!ValidTargets({4, 5}, {-1, 0}, 12), "leading separator accepted");
  Check(!ValidTargets({5, 4, 4, 6}, {0, -1, -1, 1}, 12), "duplicate separator accepted");
  Check(!ValidTargets({0}, {0}, 12), "blank accepted as a source target");
  Check(!ValidTargets(std::vector<int32_t>(513, 5), std::vector<int32_t>(513, 0), 12), "target limit bypassed");
  auto logits = Peaks({0, 5, 0});
  logits[3] = std::numeric_limits<float>::quiet_NaN();
  Check(Run(logits, {5}, {0}).status == "INVALID_AUDIO", "nonfinite model output accepted");
  logits = Peaks({0, 5, 0});
  bool cancelled = false;
  try {
    pocket_alignment::Align(logits.data(), 3, 12, {5}, {0}, 16000, 1040,
                            [] { throw std::runtime_error("cancelled"); });
  } catch (const std::runtime_error &error) { cancelled = std::string(error.what()) == "cancelled"; }
  Check(cancelled, "cancellation ignored during alignment");
}
}  // namespace

int main() {
  try {
    ExhaustiveScores();
    RepetitionsAndSilence();
    OriginalDomainClipping();
    WordMismatch();
    StreamingContext();
    KnownSourceNeighborhood();
    ExhaustiveNeighborhoodScores();
    OpenPrefix();
    ExhaustivePrefixScores();
    InvalidInputAndCancellation();
    std::cout << "PASS: 42 exhaustive CTC paths, repeated labels, acoustic gaps, source-domain bounds, "
                 "word mismatch, bounded streaming context, 35 exhaustive known-source paths, "
                 "partial known neighbors, 180 exhaustive open-prefix paths, live right context, "
                 "unfinished words, occurrence ambiguity, malformed targets and cancellation\n";
    return 0;
  } catch (const std::exception &error) {
    std::cerr << error.what() << '\n';
    return 1;
  }
}
