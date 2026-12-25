#include <jni.h>

#include <algorithm>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>

#include "sherpa-onnx/csrc/onnx-utils.h"
#include "sherpa-onnx/csrc/offline-tts-pocket-impl.h"

namespace {
struct Speaker {
  sherpa_onnx::OfflineTtsPocketImpl model;
  sherpa_onnx::GenerationConfig generation;
  explicit Speaker(const sherpa_onnx::OfflineTtsConfig &config) : model(config) {}
};

void Fail(JNIEnv *env, const char *message) {
  if (!env->ExceptionCheck()) {
    env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), message);
  }
}
}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_dev_melo_kokoro_PocketPortugalSpeech_open(JNIEnv *env, jclass, jstring directory,
                                               jfloatArray reference, jint threads) {
  try {
    const char *chars = env->GetStringUTFChars(directory, nullptr);
    if (!chars) return 0;
    std::unique_ptr<const char, std::function<void(const char *)>> path(
        chars, [&](const char *p) { env->ReleaseStringUTFChars(directory, p); });
    const std::string prefix = std::string(path.get()) + "/";
    sherpa_onnx::OfflineTtsConfig config;
    auto &pack = config.model.pocket;
    pack.lm_flow = prefix + "lm_flow.int8.onnx";
    pack.lm_main = prefix + "lm_main.int8.onnx";
    pack.encoder = prefix + "encoder.onnx";
    pack.decoder = prefix + "decoder.int8.onnx";
    pack.text_conditioner = prefix + "text_conditioner.onnx";
    pack.vocab_json = prefix + "vocab.json";
    pack.token_scores_json = prefix + "token_scores.json";
    pack.voice_embedding_cache_capacity = 1;
    config.model.num_threads = std::clamp<int>(threads, 1, 4);
    config.model.provider = "cpu";
    const auto frames = env->GetArrayLength(reference);
    if (frames < 24000 || frames > 240000) throw std::invalid_argument("Invalid Tugão reference.");
    auto speaker = std::make_unique<Speaker>(config);
    speaker->generation.reference_audio.resize(frames);
    env->GetFloatArrayRegion(reference, 0, frames, speaker->generation.reference_audio.data());
    if (env->ExceptionCheck()) return 0;
    speaker->generation.reference_sample_rate = 24000;
    speaker->generation.num_steps = 2;
    // A repeat uses the same flow sampling sequence for this speaker.
    speaker->generation.extra["seed"] = "1024";
    speaker->generation.extra["chunk_size"] = "4";
    speaker->generation.extra["stream_decoder"] = "1";
    // Pocket upstream ignores early end-of-speech logits before a short word starts.
    speaker->generation.extra["min_frames_before_eos"] = "6";
    return reinterpret_cast<jlong>(speaker.release());
  } catch (const std::exception &e) {
    Fail(env, e.what());
    return 0;
  }
}

extern "C" JNIEXPORT void JNICALL
Java_dev_melo_kokoro_PocketPortugalSpeech_generate(JNIEnv *env, jclass, jlong handle,
                                                   jbyteArray utf8, jobject sink) {
  try {
    auto *speaker = reinterpret_cast<Speaker *>(handle);
    std::string text(env->GetArrayLength(utf8), '\0');
    env->GetByteArrayRegion(utf8, 0, text.size(), reinterpret_cast<jbyte *>(&text[0]));
    if (env->ExceptionCheck()) return;
    jclass type = env->GetObjectClass(sink);
    jmethodID accept = env->GetMethodID(type, "accept", "([F)Z");
    if (!accept) return;
    bool emitted = false;
    bool active = true;
    speaker->model.Generate(text, speaker->generation, [&](const float *samples, int32_t n, float) {
      if (!active || env->ExceptionCheck()) return 0;
      jfloatArray chunk = env->NewFloatArray(n);
      if (!chunk) return 0;
      env->SetFloatArrayRegion(chunk, 0, n, samples);
      active = !env->ExceptionCheck() && env->CallBooleanMethod(sink, accept, chunk);
      env->DeleteLocalRef(chunk);
      emitted |= n > 0;
      return active && !env->ExceptionCheck() ? 1 : 0;
    });
    if (!emitted) Fail(env, "Pocket produced no Portuguese speech.");
  } catch (const std::exception &e) {
    Fail(env, e.what());
  }
}

extern "C" JNIEXPORT void JNICALL
Java_dev_melo_kokoro_PocketPortugalSpeech_destroy(JNIEnv *, jclass, jlong handle) {
  delete reinterpret_cast<Speaker *>(handle);
}
