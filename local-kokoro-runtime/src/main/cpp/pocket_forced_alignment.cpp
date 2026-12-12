#include <jni.h>
#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <filesystem>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <string>
#include <unordered_map>
#include <vector>
#include "onnxruntime_cxx_api.h"
#include "kaldi-native-fbank/csrc/resample.h"
#include "pocket_ctc_alignment.h"

namespace {
using Clock = std::chrono::steady_clock;
using pocket_alignment::kMaximumSeconds;
using pocket_alignment::kMaximumTargets;
using pocket_alignment::kSampleRate;
using pocket_alignment::kVocabularySize;

struct NativeResult {
  pocket_alignment::Result alignment;
  int input_rate = 0, input_frames = 0, analysis_frames = 0, emission_frames = 0;
  int64_t inference_micros = 0, alignment_micros = 0;
};

int64_t Micros(Clock::time_point start) {
  return std::chrono::duration_cast<std::chrono::microseconds>(Clock::now() - start).count();
}

void Require(bool value, const char *code) {
  if (!value) throw std::runtime_error(code);
}

std::string String(JNIEnv *env, jstring value) {
  Require(value != nullptr, "CAPTION_ALIGNMENT_INVALID_MODEL");
  const char *bytes = env->GetStringUTFChars(value, nullptr);
  Require(bytes != nullptr, "CAPTION_ALIGNMENT_ALLOCATION_FAILED");
  std::string result;
  try { result = bytes; } catch (...) { env->ReleaseStringUTFChars(value, bytes); throw; }
  env->ReleaseStringUTFChars(value, bytes);
  return result;
}

void Failure(JNIEnv *env, const std::exception &error) {
  if (env->ExceptionCheck()) return;
  std::string code = error.what();
  if (code.rfind("CAPTION_ALIGNMENT_", 0) != 0 || code.size() > 96 ||
      code.find_first_not_of("ABCDEFGHIJKLMNOPQRSTUVWXYZ_0123456789") != std::string::npos)
    code = "CAPTION_ALIGNMENT_NATIVE_FAILURE";
  jclass type = env->FindClass("dev/melo/kokoro/PocketForcedAlignment$Failure");
  if (!type || env->ExceptionCheck()) return;
  jmethodID constructor = env->GetMethodID(type, "<init>", "(Ljava/lang/String;)V");
  if (!constructor || env->ExceptionCheck()) return;
  jstring message = env->NewStringUTF(code.c_str());
  if (!message || env->ExceptionCheck()) return;
  auto failure = static_cast<jthrowable>(env->NewObject(type, constructor, message));
  if (!failure || env->ExceptionCheck()) return;
  env->Throw(failure);
}

jobject JavaResult(JNIEnv *env, const NativeResult &value) {
  const auto &alignment = value.alignment;
  const jsize size = static_cast<jsize>(alignment.starts.size());
  Require(alignment.ends.size() == static_cast<size_t>(size) &&
          alignment.scores.size() == static_cast<size_t>(size), "CAPTION_ALIGNMENT_RESULT_SHAPE");
  jclass type = env->FindClass("dev/melo/kokoro/PocketForcedAlignment$Result");
  if (!type || env->ExceptionCheck()) return nullptr;
  jmethodID constructor = env->GetMethodID(type, "<init>", "(Ljava/lang/String;[I[I[FIIIIFFFFJJ)V");
  if (!constructor || env->ExceptionCheck()) return nullptr;
  jstring status = env->NewStringUTF(alignment.status.c_str());
  if (!status || env->ExceptionCheck()) return nullptr;
  jintArray starts = env->NewIntArray(size);
  if (!starts || env->ExceptionCheck()) return nullptr;
  jintArray ends = env->NewIntArray(size);
  if (!ends || env->ExceptionCheck()) return nullptr;
  jfloatArray scores = env->NewFloatArray(size);
  if (!scores || env->ExceptionCheck()) return nullptr;
  if (size > 0) {
    env->SetIntArrayRegion(starts, 0, size, alignment.starts.data());
    if (env->ExceptionCheck()) return nullptr;
    env->SetIntArrayRegion(ends, 0, size, alignment.ends.data());
    if (env->ExceptionCheck()) return nullptr;
    env->SetFloatArrayRegion(scores, 0, size, alignment.scores.data());
    if (env->ExceptionCheck()) return nullptr;
  }
  return env->NewObject(type, constructor, status, starts, ends, scores,
      value.input_rate, value.input_frames, value.analysis_frames, value.emission_frames,
      alignment.path_score, alignment.path_gap, alignment.agreement, alignment.minimum_word_score,
      static_cast<jlong>(value.inference_micros), static_cast<jlong>(value.alignment_micros));
}

struct ActiveRun {
  Ort::RunOptions options;
  std::atomic<bool> cancelled{false};
  void Check() const {
    Require(!cancelled.load(), "CAPTION_ALIGNMENT_CANCELLED");
  }
};

class Session {
 public:
  Session(const std::string &path, int threads) : environment_(ORT_LOGGING_LEVEL_ERROR, "PocketAlignment") {
    environment_.DisableTelemetryEvents();
    Require(threads >= 1 && threads <= 8, "CAPTION_ALIGNMENT_INVALID_THREADS");
    Require(!path.empty() && path.front() == '/' && std::filesystem::is_regular_file(path) &&
            std::filesystem::file_size(path) > 0, "CAPTION_ALIGNMENT_MODEL_UNAVAILABLE");
    Ort::SessionOptions options;
    options.SetIntraOpNumThreads(threads);
    options.SetInterOpNumThreads(1);
    options.SetExecutionMode(ORT_SEQUENTIAL);
    // Alignment runs beside CPU speech synthesis. Idle alignment workers must
    // sleep instead of competing with the next Pocket audio packet for a core.
    options.AddConfigEntry("session.intra_op.allow_spinning", "0");
    options.AddConfigEntry("session.inter_op.allow_spinning", "0");
    options.SetGraphOptimizationLevel(ORT_ENABLE_ALL);
    options.DisableCpuMemArena();
    options.DisableMemPattern();
    // No provider append or implicit accelerator fallback: this pack is CPU.
    model_ = std::make_unique<Ort::Session>(environment_, path.c_str(), options);
    Require(model_->GetInputCount() == 1 && model_->GetOutputCount() == 1,
            "CAPTION_ALIGNMENT_MODEL_SCHEMA");
    Ort::AllocatorWithDefaultOptions allocator;
    auto input_name = model_->GetInputNameAllocated(0, allocator);
    auto output_name = model_->GetOutputNameAllocated(0, allocator);
    Require(input_name && std::string(input_name.get()) == "x" && output_name &&
            std::string(output_name.get()) == "logits", "CAPTION_ALIGNMENT_MODEL_SCHEMA");
    auto input_type = model_->GetInputTypeInfo(0);
    auto output_type = model_->GetOutputTypeInfo(0);
    auto input = input_type.GetTensorTypeAndShapeInfo();
    auto output = output_type.GetTensorTypeAndShapeInfo();
    Require(input.GetElementType() == ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT &&
            input.GetShape().size() == 2 && output.GetElementType() == ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT &&
            output.GetShape().size() == 3 && output.GetShape()[2] == kVocabularySize,
            "CAPTION_ALIGNMENT_MODEL_SCHEMA");
    auto metadata = model_->GetModelMetadata();
    auto kind = metadata.LookupCustomMetadataMapAllocated("model_type", allocator);
    auto rate = metadata.LookupCustomMetadataMapAllocated("sample_rate", allocator);
    Require(kind && std::string(kind.get()) == "omnilingual-asr" && rate &&
            std::string(rate.get()) == "16000", "CAPTION_ALIGNMENT_MODEL_SCHEMA");
  }

  void Cancel() {
    std::lock_guard<std::mutex> lock(active_mutex_);
    if (active_) {
      active_->cancelled.store(true);
      active_->options.SetTerminate();
    }
  }

  NativeResult Align(std::vector<float> samples, int sample_rate,
                     const std::vector<int32_t> &targets, const std::vector<int32_t> &owners,
                     int leading_context, int trailing_context, int first_word, int end_word,
                     bool open_prefix, bool final_audio) {
    std::lock_guard<std::mutex> serial(execution_mutex_);
    auto run = std::make_shared<ActiveRun>();
    {
      std::lock_guard<std::mutex> lock(active_mutex_);
      active_ = run;
    }
    struct ReleaseRun {
      Session &owner;
      ~ReleaseRun() { std::lock_guard<std::mutex> lock(owner.active_mutex_); owner.active_.reset(); }
    } release{*this};
    NativeResult result;
    result.input_rate = sample_rate;
    result.input_frames = static_cast<int>(samples.size());
    run->Check();
    if (!pocket_alignment::ValidTargets(targets, owners, kVocabularySize)) {
      result.alignment.status = "INVALID_TARGET";
      return result;
    }
    const bool neighborhood = first_word >= 0 || end_word >= 0;
    if (open_prefix && (neighborhood || trailing_context != 0 ||
        *std::max_element(owners.begin(), owners.end()) >= pocket_alignment::kMaximumPrefixWords)) {
      result.alignment.status = "INVALID_TARGET";
      return result;
    }
    auto source = pocket_alignment::Neighborhood{};
    source.end_token = static_cast<int>(targets.size());
    if (neighborhood) {
      source = pocket_alignment::KnownNeighborhood(targets, owners, first_word, end_word);
      if (!source.valid || leading_context != 0 || trailing_context != 0) {
        result.alignment.status = "INVALID_TARGET";
        return result;
      }
      if (source.ambiguous) {
        result.alignment.status = "AMBIGUOUS_SOURCE";
        return result;
      }
    } else if (first_word != -1 || end_word != -1) {
      result.alignment.status = "INVALID_TARGET";
      return result;
    }
    if ((sample_rate != 16000 && sample_rate != 24000) ||
        leading_context < 0 || trailing_context < 0 ||
        leading_context > sample_rate / 2 || trailing_context > sample_rate / 2) {
      result.alignment.status = "INVALID_AUDIO";
      return result;
    }
    if (static_cast<int64_t>(leading_context) + trailing_context >= static_cast<int64_t>(samples.size())) {
      result.alignment.status = "INVALID_AUDIO";
      return result;
    }
    const int maximum_seconds = open_prefix ? pocket_alignment::kMaximumPrefixSeconds : kMaximumSeconds;
    if (samples.size() > static_cast<size_t>(sample_rate * maximum_seconds)) {
      result.alignment.status = "AUDIO_LIMIT";
      return result;
    }
    double sum = 0;
    for (float value : samples) {
      if (!std::isfinite(value)) {
        result.alignment.status = "INVALID_AUDIO";
        return result;
      }
      sum += value;
    }
    if (samples.empty()) {
      result.alignment.status = "INVALID_AUDIO";
      return result;
    }
    const double initial_mean = sum / samples.size();
    double energy = 0;
    for (float value : samples) energy += (value - initial_mean) * (value - initial_mean);
    if (energy / samples.size() <= 1e-10) {
      result.alignment.status = "SILENCE";
      return result;
    }
    if (sample_rate != kSampleRate) {
      knf::LinearResample resampler(sample_rate, kSampleRate, .99f * kSampleRate / 2, 6);
      std::vector<float> analysis;
      resampler.Resample(samples.data(), static_cast<int32_t>(samples.size()), true, &analysis);
      const int64_t expected = (static_cast<int64_t>(samples.size()) * kSampleRate + sample_rate - 1) / sample_rate;
      Require(static_cast<int64_t>(analysis.size()) == expected, "CAPTION_ALIGNMENT_RESAMPLE_SHAPE");
      samples = std::move(analysis);
    }
    result.analysis_frames = static_cast<int>(samples.size());
    if (samples.size() < pocket_alignment::kReceptiveField) {
      result.alignment.status = "INVALID_AUDIO";
      return result;
    }
    const int expected_frames = 1 + (result.analysis_frames - pocket_alignment::kReceptiveField) / pocket_alignment::kFrameStride;
    const std::vector<int32_t> required(targets.begin() + source.first_token,
                                         targets.begin() + source.end_token);
    if (!open_prefix && pocket_alignment::MinimumEmissionFrames(required) > expected_frames) return result;
    run->Check();
    // Match the publisher's whole-utterance zero-mean/unit-variance input.
    // Center before squaring to avoid cancellation for nearly constant PCM.
    sum = 0;
    for (float value : samples) {
      if (!std::isfinite(value)) {
        result.alignment.status = "INVALID_AUDIO";
        return result;
      }
      sum += value;
    }
    const double mean = sum / samples.size();
    double variance = 0;
    for (float value : samples) variance += (value - mean) * (value - mean);
    const double scale = 1.0 / std::sqrt(variance / samples.size() + 1e-5);
    for (float &value : samples) value = static_cast<float>((value - mean) * scale);
    auto memory = Ort::MemoryInfo::CreateCpu(OrtDeviceAllocator, OrtMemTypeDefault);
    const int64_t shape[] = {1, result.analysis_frames};
    auto input = Ort::Value::CreateTensor<float>(memory, samples.data(), samples.size(), shape, 2);
    const char *inputs[] = {"x"};
    const char *outputs[] = {"logits"};
    const auto started = Clock::now();
    std::vector<Ort::Value> values;
    try {
      run->Check();
      values = model_->Run(run->options, inputs, &input, 1, outputs, 1);
    } catch (...) {
      run->Check();
      throw;
    }
    result.inference_micros = Micros(started);
    run->Check();
    Require(values.size() == 1 && values[0].IsTensor(), "CAPTION_ALIGNMENT_OUTPUT_SCHEMA");
    auto info = values[0].GetTensorTypeAndShapeInfo();
    auto output_shape = info.GetShape();
    Require(info.GetElementType() == ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT && output_shape.size() == 3 &&
            output_shape[0] == 1 && output_shape[1] == expected_frames && output_shape[2] == kVocabularySize,
            "CAPTION_ALIGNMENT_OUTPUT_SCHEMA");
    result.emission_frames = expected_frames;
    const auto alignment_started = Clock::now();
    result.alignment = open_prefix ?
        pocket_alignment::AlignPrefix(values[0].GetTensorData<float>(), expected_frames, kVocabularySize,
            targets, owners, sample_rate, result.input_frames, [&] { run->Check(); }, leading_context, final_audio) : neighborhood ?
        pocket_alignment::AlignNeighborhood(values[0].GetTensorData<float>(), expected_frames, kVocabularySize,
            targets, owners, first_word, end_word, sample_rate, result.input_frames, [&] { run->Check(); }) :
        pocket_alignment::Align(values[0].GetTensorData<float>(), expected_frames, kVocabularySize,
            targets, owners, sample_rate, result.input_frames, [&] { run->Check(); }, leading_context, trailing_context);
    result.alignment_micros = Micros(alignment_started);
    return result;
  }

 private:
  Ort::Env environment_;
  std::unique_ptr<Ort::Session> model_;
  std::mutex execution_mutex_, active_mutex_;
  std::shared_ptr<ActiveRun> active_;
};

std::mutex handles_mutex;
std::unordered_map<jlong, std::shared_ptr<Session>> handles;
std::atomic<jlong> next_handle{1};

std::shared_ptr<Session> Borrow(jlong handle) {
  std::lock_guard<std::mutex> lock(handles_mutex);
  auto found = handles.find(handle);
  Require(found != handles.end(), "CAPTION_ALIGNMENT_CLOSED");
  return found->second;
}
}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_dev_melo_kokoro_PocketForcedAlignment_nativeCreate(JNIEnv *env, jclass, jstring path, jint threads) {
  try {
    auto model = std::make_shared<Session>(String(env, path), threads);
    const jlong handle = next_handle.fetch_add(1);
    Require(handle > 0, "CAPTION_ALIGNMENT_HANDLE_LIMIT");
    std::lock_guard<std::mutex> lock(handles_mutex);
    handles.emplace(handle, std::move(model));
    return handle;
  } catch (const std::exception &error) { Failure(env, error); return 0; }
}

extern "C" JNIEXPORT jobject JNICALL
Java_dev_melo_kokoro_PocketForcedAlignment_nativeAlign(JNIEnv *env, jclass, jlong handle, jfloatArray mono,
                                                     jint sample_rate, jintArray token_ids, jintArray word_indices,
                                                     jint leading_context, jint trailing_context,
                                                     jint first_word, jint end_word,
                                                     jboolean open_prefix, jboolean final_audio) {
  try {
    auto model = Borrow(handle);
    NativeResult rejected;
    rejected.input_rate = sample_rate;
    if (!mono) {
      rejected.alignment.status = "INVALID_AUDIO";
      return JavaResult(env, rejected);
    }
    const jsize frames = env->GetArrayLength(mono);
    if (env->ExceptionCheck()) return nullptr;
    rejected.input_frames = frames;
    if ((sample_rate != 16000 && sample_rate != 24000) ||
        leading_context < 0 || trailing_context < 0 ||
        leading_context > sample_rate / 2 || trailing_context > sample_rate / 2) {
      rejected.alignment.status = "INVALID_AUDIO";
      return JavaResult(env, rejected);
    }
    if (static_cast<int64_t>(leading_context) + trailing_context >= frames) {
      rejected.alignment.status = "INVALID_AUDIO";
      return JavaResult(env, rejected);
    }
    if (frames > sample_rate * kMaximumSeconds) {
      rejected.alignment.status = "AUDIO_LIMIT";
      return JavaResult(env, rejected);
    }
    if (!token_ids || !word_indices) {
      rejected.alignment.status = "INVALID_TARGET";
      return JavaResult(env, rejected);
    }
    const jsize count = env->GetArrayLength(token_ids);
    if (env->ExceptionCheck()) return nullptr;
    const jsize owner_count = env->GetArrayLength(word_indices);
    if (env->ExceptionCheck()) return nullptr;
    if (count <= 0 || count > kMaximumTargets || owner_count != count) {
      rejected.alignment.status = "INVALID_TARGET";
      return JavaResult(env, rejected);
    }
    std::vector<float> samples(frames);
    std::vector<int32_t> targets(count), owners(count);
    if (frames > 0) env->GetFloatArrayRegion(mono, 0, frames, samples.data());
    if (env->ExceptionCheck()) return nullptr;
    env->GetIntArrayRegion(token_ids, 0, count, targets.data());
    if (env->ExceptionCheck()) return nullptr;
    env->GetIntArrayRegion(word_indices, 0, count, owners.data());
    if (env->ExceptionCheck()) return nullptr;
    return JavaResult(env, model->Align(std::move(samples), sample_rate, targets, owners,
                                      leading_context, trailing_context, first_word, end_word,
                                      open_prefix == JNI_TRUE, final_audio == JNI_TRUE));
  } catch (const std::exception &error) { Failure(env, error); return nullptr; }
}

extern "C" JNIEXPORT void JNICALL
Java_dev_melo_kokoro_PocketForcedAlignment_nativeCancel(JNIEnv *env, jclass, jlong handle) {
  try { Borrow(handle)->Cancel(); } catch (const std::exception &error) { Failure(env, error); }
}

extern "C" JNIEXPORT void JNICALL
Java_dev_melo_kokoro_PocketForcedAlignment_nativeDelete(JNIEnv *env, jclass, jlong handle) {
  try {
    // Keep the registry owner intact until cancellation is confirmed. A failed
    // retirement must not manufacture a closed handle while work may remain.
    auto model = Borrow(handle);
    model->Cancel();
    {
      std::lock_guard<std::mutex> lock(handles_mutex);
      auto found = handles.find(handle);
      Require(found != handles.end(), "CAPTION_ALIGNMENT_CLOSED");
      handles.erase(found);
    }
    // Borrowed holders retain the CPU session until their active operation has
    // unwound. Java close additionally waits for its serial inference monitor.
    model.reset();
  } catch (const std::exception &error) { Failure(env, error); }
}
