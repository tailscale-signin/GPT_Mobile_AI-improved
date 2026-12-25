#include <jni.h>
#include <algorithm>
#include <cstdint>
#include <cstdlib>
#include <exception>
#include <string>
#include <thread>
#include <vector>
#include "stable-diffusion.h"

static std::string read_utf8(JNIEnv* env, jbyteArray bytes) {
    if (!bytes) return {};
    const auto length = env->GetArrayLength(bytes);
    std::string result(length, '\0');
    env->GetByteArrayRegion(bytes, 0, length, reinterpret_cast<jbyte*>(result.data()));
    return result;
}

// One invocation owns its context and all native allocations.
extern "C" JNIEXPORT jintArray JNICALL
Java_dev_chungjungsoo_gptmobile_studio_ImageDiffusion_generate(
    JNIEnv* env, jobject, jbyteArray model, jbyteArray prompt, jbyteArray negative,
    jintArray input, jint width, jint height, jint steps, jlong seed, jfloat strength) {
    if (width != 512 || height != 512 || steps < 1 || steps > 50) return nullptr;
    const auto model_path = read_utf8(env, model);
    const auto text = read_utf8(env, prompt);
    const auto negative_text = read_utf8(env, negative);
    if (model_path.empty() || text.empty()) return nullptr;
    sd_ctx_t* context = nullptr;
    sd_image_t* images = nullptr;
    try {
        sd_ctx_params_t config;
        sd_ctx_params_init(&config);
        config.model_path = model_path.c_str();
        config.n_threads = std::clamp(static_cast<int>(std::thread::hardware_concurrency()), 1, 4);
        config.enable_mmap = true;
        config.free_params_immediately = false;
        config.vae_decode_only = input == nullptr;
        context = new_sd_ctx(&config);
        if (!context) return nullptr;
        sd_img_gen_params_t params;
        sd_img_gen_params_init(&params);
        params.prompt = text.c_str();
        params.negative_prompt = negative_text.c_str();
        params.width = width;
        params.height = height;
        params.seed = seed;
        params.batch_count = 1;
        params.sample_params.sample_steps = steps;
        params.strength = std::clamp(strength, 0.01f, 1.0f);
        std::vector<uint8_t> rgb;
        if (input) {
            const int count = width * height;
            if (env->GetArrayLength(input) != count) {
                free_sd_ctx(context);
                return nullptr;
            }
            std::vector<jint> pixels(count);
            env->GetIntArrayRegion(input, 0, count, pixels.data());
            rgb.resize(count * 3);
            for (int i = 0; i < count; ++i) {
                rgb[i * 3] = (pixels[i] >> 16) & 255;
                rgb[i * 3 + 1] = (pixels[i] >> 8) & 255;
                rgb[i * 3 + 2] = pixels[i] & 255;
            }
            params.init_image = {static_cast<uint32_t>(width), static_cast<uint32_t>(height), 3, rgb.data()};
        }
        images = generate_image(context, &params);
        if (!images || !images[0].data || images[0].width != width ||
            images[0].height != height || images[0].channel < 3) {
            if (images) { std::free(images[0].data); std::free(images); }
            free_sd_ctx(context);
            return nullptr;
        }
        std::vector<jint> pixels(width * height);
        for (int i = 0; i < width * height; ++i) {
            const auto* p = images[0].data + i * images[0].channel;
            pixels[i] = static_cast<jint>(0xff000000u | (p[0] << 16) | (p[1] << 8) | p[2]);
        }
        jintArray result = env->NewIntArray(width * height);
        if (result) env->SetIntArrayRegion(result, 0, width * height, pixels.data());
        std::free(images[0].data);
        std::free(images);
        free_sd_ctx(context);
        return result;
    } catch (const std::exception&) {
        if (images) { std::free(images[0].data); std::free(images); }
        if (context) free_sd_ctx(context);
        return nullptr;
    }
}
