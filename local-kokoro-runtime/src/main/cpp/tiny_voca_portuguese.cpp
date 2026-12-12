#include <jni.h>
#include <atomic>
#include <chrono>
#include <filesystem>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>
#include "onnxruntime_cxx_api.h"
#include "tiny_voca_validation.h"

namespace {
using tiny_voca_portuguese::Require;
using Clock = std::chrono::steady_clock;

std::string String(JNIEnv *env, jstring value) {
  Require(value != nullptr, "PORTUGUESE_SPEECH_INVALID_MODEL");
  const char *bytes = env->GetStringUTFChars(value, nullptr);
  Require(bytes != nullptr, "PORTUGUESE_SPEECH_ALLOCATION_FAILED");
  std::string result;
  try { result = bytes; } catch (...) { env->ReleaseStringUTFChars(value, bytes); throw; }
  env->ReleaseStringUTFChars(value, bytes);
  return result;
}

void Failure(JNIEnv *env, const std::exception &error) {
  if (env->ExceptionCheck()) return;
  std::string code = error.what();
  if (code.rfind("PORTUGUESE_SPEECH_", 0) != 0 || code.size() > 96 ||
      code.find_first_not_of("ABCDEFGHIJKLMNOPQRSTUVWXYZ_0123456789") != std::string::npos)
    code = "PORTUGUESE_SPEECH_NATIVE_FAILURE";
  auto type = env->FindClass("dev/melo/kokoro/TinyVocaPortuguese$Failure");
  if (!type || env->ExceptionCheck()) return;
  auto constructor = env->GetMethodID(type, "<init>", "(Ljava/lang/String;)V");
  if (!constructor || env->ExceptionCheck()) return;
  auto message = env->NewStringUTF(code.c_str());
  if (!message || env->ExceptionCheck()) return;
  auto failure = static_cast<jthrowable>(env->NewObject(type, constructor, message));
  if (failure && !env->ExceptionCheck()) env->Throw(failure);
}

struct Audio {
  std::vector<float> samples;
  std::vector<int64_t> durations;
  float applied_gain = 1;
  int64_t inference_micros = 0;
};

jobject JavaAudio(JNIEnv *env, const Audio &audio) {
  auto type = env->FindClass("dev/melo/kokoro/TinyVocaPortuguese$Audio");
  if (!type || env->ExceptionCheck()) return nullptr;
  auto constructor = env->GetMethodID(type, "<init>", "([F[JFJ)V");
  if (!constructor || env->ExceptionCheck()) return nullptr;
  auto samples = env->NewFloatArray(static_cast<jsize>(audio.samples.size()));
  if (!samples || env->ExceptionCheck()) return nullptr;
  auto durations = env->NewLongArray(static_cast<jsize>(audio.durations.size()));
  if (!durations || env->ExceptionCheck()) return nullptr;
  env->SetFloatArrayRegion(samples, 0, static_cast<jsize>(audio.samples.size()), audio.samples.data());
  if (env->ExceptionCheck()) return nullptr;
  // jlong and int64_t need not be typedefs of the same C++ fundamental type.
  std::vector<jlong> timing(audio.durations.begin(), audio.durations.end());
  env->SetLongArrayRegion(durations, 0, static_cast<jsize>(timing.size()), timing.data());
  if (env->ExceptionCheck()) return nullptr;
  return env->NewObject(type, constructor, samples, durations, audio.applied_gain,
                        static_cast<jlong>(audio.inference_micros));
}

class Session {
 public:
  Session(const std::string &path, int threads) : environment_(ORT_LOGGING_LEVEL_ERROR, "PortugueseSpeech") {
    Require(threads >= 1 && threads <= 8, "PORTUGUESE_SPEECH_INVALID_THREADS");
    Require(!path.empty() && path.front() == '/' && !std::filesystem::is_symlink(path) &&
            std::filesystem::is_regular_file(path) && std::filesystem::file_size(path) > 0 &&
            std::filesystem::file_size(path) <= 48 * 1024 * 1024,
            "PORTUGUESE_SPEECH_MODEL_UNAVAILABLE");
    Ort::SessionOptions options;
    options.SetIntraOpNumThreads(threads);
    options.SetInterOpNumThreads(1);
    options.SetExecutionMode(ORT_SEQUENTIAL);
    options.AddConfigEntry("session.intra_op.allow_spinning", "0");
    options.AddConfigEntry("session.inter_op.allow_spinning", "0");
    options.SetGraphOptimizationLevel(ORT_ENABLE_ALL);
    options.DisableCpuMemArena();
    options.DisableMemPattern();
    // No accelerator is appended: this is a separate, explicit CPU speech route.
    model_ = std::make_unique<Ort::Session>(environment_, path.c_str(), options);
    wave_heads_ = model_->GetInputCount() == 9 && model_->GetOutputCount() == 7;
    Require(wave_heads_ || (model_->GetInputCount() == 6 && model_->GetOutputCount() == 2),
            "PORTUGUESE_SPEECH_MODEL_SCHEMA");
    const char *inputs[] = {"tokens", "stress", "voice", "speed", "pitch_shift", "pitch_range",
                            "noise", "pitch_offset", "voice_boost"};
    const char *outputs[] = {"audio", "durations", "pitch", "voicing", "energy", "voice_ratio", "f0"};
    Ort::AllocatorWithDefaultOptions allocator;
    for (size_t index = 0; index < model_->GetInputCount(); ++index) {
      auto name = model_->GetInputNameAllocated(index, allocator);
      auto type = model_->GetInputTypeInfo(index);
      auto tensor = type.GetTensorTypeAndShapeInfo();
      const auto shape = tensor.GetShape();
      const bool sequence = index < 2 || index >= 6;
      Require(name && std::string(name.get()) == inputs[index] &&
              tensor.GetElementType() == (index < 3 ? ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64 : ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT) &&
              shape.size() == (sequence ? 2 : 1) && shape[0] == 1 &&
              (!sequence || shape[1] == -1), "PORTUGUESE_SPEECH_MODEL_SCHEMA");
    }
    for (size_t index = 0; index < model_->GetOutputCount(); ++index) {
      auto name = model_->GetOutputNameAllocated(index, allocator);
      auto type = model_->GetOutputTypeInfo(index);
      auto tensor = type.GetTensorTypeAndShapeInfo();
      const auto shape = tensor.GetShape();
      Require(name && std::string(name.get()) == outputs[index] &&
              tensor.GetElementType() == (index == 1 ? ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64 : ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT) &&
              shape.size() == 2 && (shape[0] == 1 || shape[0] == -1) && shape[1] == -1,
              "PORTUGUESE_SPEECH_MODEL_SCHEMA");
    }
  }

  void Cancel() {
    std::lock_guard<std::mutex> lock(active_mutex_);
    cancelled_.store(true);
    if (active_) active_->SetTerminate();
  }

  void Reset() {
    std::lock_guard<std::mutex> lock(active_mutex_);
    Require(!active_, "PORTUGUESE_SPEECH_STILL_RUNNING");
    cancelled_.store(false);
  }

  bool Running() {
    std::lock_guard<std::mutex> lock(active_mutex_);
    return active_ != nullptr;
  }

  Audio Generate(std::vector<int64_t> tokens, std::vector<int64_t> stress, int speaker) {
    std::lock_guard<std::mutex> serial(execution_mutex_);
    tiny_voca_portuguese::ValidateInput(tokens, stress, speaker);
    auto run = std::make_shared<Ort::RunOptions>();
    {
      std::lock_guard<std::mutex> lock(active_mutex_);
      CheckCancellation();
      active_ = run;
    }
    struct ReleaseActive {
      Session &owner;
      ~ReleaseActive() { std::lock_guard<std::mutex> lock(owner.active_mutex_); owner.active_.reset(); }
    } release{*this};
    auto memory = Ort::MemoryInfo::CreateCpu(OrtDeviceAllocator, OrtMemTypeDefault);
    const int64_t sequence_shape[] = {1, static_cast<int64_t>(tokens.size())};
    const int64_t scalar_shape[] = {1};
    int64_t voice[] = {speaker};
    float speed[] = {1}, pitch_shift[] = {0}, pitch_range[] = {1};
    // The v2 publisher graph includes each speaker's learned waveform head.
    // Its oscillator noise is an explicit input, with the same Gaussian law as
    // the publisher's player. Supplying silence here would change consonants.
    // Optional question-rise controls stay neutral, like ordinary synthesis;
    // playback tempo still has one owner outside the graph.
    std::vector<float> noise;
    if (wave_heads_) {
      noise.resize(tiny_voca_portuguese::kMaximumFrames * tiny_voca_portuguese::kHop);
      tiny_voca_portuguese::OscillatorNoise generator(noise_sequence_++);
      for (size_t offset = 0; offset < noise.size(); offset += 2) {
        if (offset % 4096 == 0) CheckCancellation();
        const auto pair = generator.Pair();
        noise[offset] = pair.first;
        noise[offset + 1] = pair.second;
      }
    }
    float neutral[] = {0};
    const int64_t noise_shape[] = {1, static_cast<int64_t>(noise.size())};
    const int64_t neutral_shape[] = {1, 1};
    std::vector<Ort::Value> inputs;
    inputs.reserve(wave_heads_ ? 9 : 6);
    inputs.emplace_back(Ort::Value::CreateTensor<int64_t>(memory, tokens.data(), tokens.size(), sequence_shape, 2));
    inputs.emplace_back(Ort::Value::CreateTensor<int64_t>(memory, stress.data(), stress.size(), sequence_shape, 2));
    inputs.emplace_back(Ort::Value::CreateTensor<int64_t>(memory, voice, 1, scalar_shape, 1));
    inputs.emplace_back(Ort::Value::CreateTensor<float>(memory, speed, 1, scalar_shape, 1));
    inputs.emplace_back(Ort::Value::CreateTensor<float>(memory, pitch_shift, 1, scalar_shape, 1));
    inputs.emplace_back(Ort::Value::CreateTensor<float>(memory, pitch_range, 1, scalar_shape, 1));
    if (wave_heads_) {
      inputs.emplace_back(Ort::Value::CreateTensor<float>(memory, noise.data(), noise.size(), noise_shape, 2));
      inputs.emplace_back(Ort::Value::CreateTensor<float>(memory, neutral, 1, neutral_shape, 2));
      inputs.emplace_back(Ort::Value::CreateTensor<float>(memory, neutral, 1, neutral_shape, 2));
    }
    const char *input_names[] = {"tokens", "stress", "voice", "speed", "pitch_shift", "pitch_range",
                                 "noise", "pitch_offset", "voice_boost"};
    const char *output_names[] = {"audio", "durations"};
    const auto started = Clock::now();
    std::vector<Ort::Value> output;
    try {
      CheckCancellation();
      output = model_->Run(*run, input_names, inputs.data(), inputs.size(), output_names, 2);
    } catch (...) {
      CheckCancellation();
      throw;
    }
    CheckCancellation();
    Audio audio;
    audio.inference_micros = std::chrono::duration_cast<std::chrono::microseconds>(Clock::now() - started).count();
    Require(output.size() == 2 && output[0].IsTensor() && output[1].IsTensor(),
            "PORTUGUESE_SPEECH_OUTPUT_SCHEMA");
    auto pcm = output[0].GetTensorTypeAndShapeInfo();
    auto duration = output[1].GetTensorTypeAndShapeInfo();
    const auto pcm_shape = pcm.GetShape(), duration_shape = duration.GetShape();
    Require(pcm.GetElementType() == ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT && pcm_shape.size() == 2 &&
            pcm_shape[0] == 1 && pcm_shape[1] > 0 &&
            pcm_shape[1] <= tiny_voca_portuguese::kMaximumFrames * tiny_voca_portuguese::kHop &&
            duration.GetElementType() == ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64 &&
            duration_shape == std::vector<int64_t>({1, static_cast<int64_t>(tokens.size())}),
            "PORTUGUESE_SPEECH_OUTPUT_SCHEMA");
    const auto *durations = output[1].GetTensorData<int64_t>();
    const int64_t frames = tiny_voca_portuguese::ValidateDurations(durations, tokens.size(), tokens);
    const auto *samples = output[0].GetTensorData<float>();
    audio.applied_gain = tiny_voca_portuguese::ValidateAudio(samples, static_cast<size_t>(pcm_shape[1]), frames);
    audio.durations.assign(durations, durations + tokens.size());
    audio.samples.assign(samples, samples + pcm_shape[1]);
    for (float &sample : audio.samples) sample *= audio.applied_gain;
    CheckCancellation();
    return audio;
  }

 private:
  void CheckCancellation() const {
    Require(!cancelled_.load(), "PORTUGUESE_SPEECH_CANCELLED");
  }
  Ort::Env environment_;
  std::unique_ptr<Ort::Session> model_;
  bool wave_heads_ = false;
  uint32_t noise_sequence_ = 0;
  std::mutex execution_mutex_, active_mutex_;
  std::shared_ptr<Ort::RunOptions> active_;
  std::atomic<bool> cancelled_{false};
};

std::mutex handles_mutex;
std::unordered_map<jlong, std::shared_ptr<Session>> handles;
std::atomic<jlong> next_handle{1};

std::shared_ptr<Session> Borrow(jlong handle) {
  std::lock_guard<std::mutex> lock(handles_mutex);
  auto found = handles.find(handle);
  Require(found != handles.end(), "PORTUGUESE_SPEECH_CLOSED");
  return found->second;
}
}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_dev_melo_kokoro_TinyVocaPortuguese_nativeCreate(JNIEnv *env, jclass, jstring path, jint threads) {
  try {
    auto model = std::make_shared<Session>(String(env, path), threads);
    const jlong handle = next_handle.fetch_add(1);
    Require(handle > 0, "PORTUGUESE_SPEECH_HANDLE_LIMIT");
    std::lock_guard<std::mutex> lock(handles_mutex);
    handles.emplace(handle, std::move(model));
    return handle;
  } catch (const std::exception &error) { Failure(env, error); return 0; }
}

extern "C" JNIEXPORT jobject JNICALL
Java_dev_melo_kokoro_TinyVocaPortuguese_nativeGenerate(JNIEnv *env, jclass, jlong handle,
                                                     jlongArray tokens, jlongArray stress, jint voice) {
  try {
    auto model = Borrow(handle);
    Require(tokens && stress, "PORTUGUESE_SPEECH_INPUT_LENGTH");
    const jsize count = env->GetArrayLength(tokens);
    if (env->ExceptionCheck()) return nullptr;
    const jsize stress_count = env->GetArrayLength(stress);
    if (env->ExceptionCheck()) return nullptr;
    Require(count >= 3 && count <= tiny_voca_portuguese::kMaximumTokens && count == stress_count,
            "PORTUGUESE_SPEECH_INPUT_LENGTH");
    std::vector<jlong> java_tokens(count), java_stress(count);
    env->GetLongArrayRegion(tokens, 0, count, java_tokens.data());
    if (env->ExceptionCheck()) return nullptr;
    env->GetLongArrayRegion(stress, 0, count, java_stress.data());
    if (env->ExceptionCheck()) return nullptr;
    return JavaAudio(env, model->Generate(std::vector<int64_t>(java_tokens.begin(), java_tokens.end()),
                                        std::vector<int64_t>(java_stress.begin(), java_stress.end()), voice));
  } catch (const std::exception &error) { Failure(env, error); return nullptr; }
}

extern "C" JNIEXPORT void JNICALL
Java_dev_melo_kokoro_TinyVocaPortuguese_nativeCancel(JNIEnv *env, jclass, jlong handle) {
  try { Borrow(handle)->Cancel(); } catch (const std::exception &error) { Failure(env, error); }
}

extern "C" JNIEXPORT void JNICALL
Java_dev_melo_kokoro_TinyVocaPortuguese_nativeReset(JNIEnv *env, jclass, jlong handle) {
  try { Borrow(handle)->Reset(); } catch (const std::exception &error) { Failure(env, error); }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_melo_kokoro_TinyVocaPortuguese_nativeRunning(JNIEnv *env, jclass, jlong handle) {
  try { return Borrow(handle)->Running() ? JNI_TRUE : JNI_FALSE; }
  catch (const std::exception &error) { Failure(env, error); return JNI_FALSE; }
}

extern "C" JNIEXPORT void JNICALL
Java_dev_melo_kokoro_TinyVocaPortuguese_nativeDelete(JNIEnv *env, jclass, jlong handle) {
  try {
    auto model = Borrow(handle);
    model->Cancel();
    {
      std::lock_guard<std::mutex> lock(handles_mutex);
      Require(handles.erase(handle) == 1, "PORTUGUESE_SPEECH_CLOSED");
    }
    // Any independently borrowed holder keeps the session alive until its call returns.
    model.reset();
  } catch (const std::exception &error) { Failure(env, error); }
}
