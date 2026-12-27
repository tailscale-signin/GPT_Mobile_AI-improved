#include <jni.h>
#include "offline_photo_ocr.h"

extern "C" const OrtApiBase* nexus_photo_cpu_runtime() noexcept;

namespace {
jobjectArray output(JNIEnv* env, const std::vector<photo_ocr::Line>& lines) {
    auto strings = env->FindClass("java/lang/String");
    if (!strings) return nullptr;
    auto ctor = env->GetMethodID(strings, "<init>", "([BLjava/lang/String;)V");
    if (!ctor) return nullptr;
    auto utf8 = env->NewStringUTF("UTF-8");
    if (!utf8) return nullptr;
    auto result = env->NewObjectArray(static_cast<jsize>(lines.size()), strings, nullptr);
    if (!result) return nullptr;
    jsize index = 0;
    for (const auto& line : lines) {
        // Dictionary entries are standard UTF-8. JNI NewStringUTF expects
        // modified UTF-8, which cannot represent arbitrary text from a model.
        const std::string row = std::to_string(line.left) + "\t" + std::to_string(line.top) + "\t" +
                                std::to_string(line.right) + "\t" + std::to_string(line.bottom) + "\t" + line.text;
        const auto size = static_cast<jsize>(row.size());
        auto bytes = env->NewByteArray(size);
        if (!bytes) return nullptr;
        env->SetByteArrayRegion(bytes, 0, size, reinterpret_cast<const jbyte*>(row.data()));
        if (env->ExceptionCheck()) return nullptr;
        auto text = env->NewObject(strings, ctor, bytes, utf8);
        env->DeleteLocalRef(bytes);
        if (!text) return nullptr;
        env->SetObjectArrayElement(result, index++, text);
        env->DeleteLocalRef(text);
        if (env->ExceptionCheck()) return nullptr;
    }
    return result;
}
} // namespace

extern "C" JNIEXPORT jobjectArray JNICALL
Java_dev_chungjungsoo_gptmobile_util_OfflinePhotoOcr_recognize(
    JNIEnv* env, jclass, jintArray pixels, jint width, jint height, jbyteArray detector, jbyteArray recognizer) {
    try {
        if (!pixels || !detector || !recognizer || width <= 0 || height <= 0 || width > 1600 || height > 1600 ||
            env->GetArrayLength(pixels) != width * height || env->GetArrayLength(detector) != 1829618 ||
            env->GetArrayLength(recognizer) != 1269595) throw std::invalid_argument("Invalid OCR inputs");

        // Don't pin the managed heap during inference or retain a bitmap after cancellation.
        std::vector<uint32_t> argb(width * height);
        std::vector<uint8_t> det(env->GetArrayLength(detector)), rec(env->GetArrayLength(recognizer));
        env->GetIntArrayRegion(pixels, 0, width * height, reinterpret_cast<jint*>(argb.data()));
        if (env->ExceptionCheck()) return nullptr;
        env->GetByteArrayRegion(detector, 0, static_cast<jsize>(det.size()), reinterpret_cast<jbyte*>(det.data()));
        if (env->ExceptionCheck()) return nullptr;
        env->GetByteArrayRegion(recognizer, 0, static_cast<jsize>(rec.size()), reinterpret_cast<jbyte*>(rec.data()));
        if (env->ExceptionCheck()) return nullptr;

        const auto lines = photo_ocr::recognize(argb.data(), width, height, det.data(), det.size(), rec.data(), rec.size(), nexus_photo_cpu_runtime());
        return output(env, lines);
    } catch (...) {
        if (!env->ExceptionCheck()) {
            auto failure = env->FindClass("java/lang/IllegalStateException");
            if (failure) env->ThrowNew(failure, "Unable to read this image on the device.");
        }
        return nullptr;
    }
}
