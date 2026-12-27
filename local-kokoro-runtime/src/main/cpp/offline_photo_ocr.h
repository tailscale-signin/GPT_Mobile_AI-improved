#pragma once

// CPU-only inference for the two pinned PP-OCRv6 TinyOCR graphs. The caller
// supplies verified packaged model bytes and a straight-alpha ARGB_8888 image.
// A model cache may retain immutable sessions but never pixels or recognized text.
#include <onnxruntime_c_api.h>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <memory>
#include <stdexcept>
#include <string>
#include <utility>
#include <vector>

namespace photo_ocr {
struct Line {
    int left, top, right, bottom;  // half-open pixel bounds in the source image
    std::string text;              // UTF-8
};

namespace detail {
using Clock = std::chrono::steady_clock;
constexpr int kClasses = 6906;  // CTC blank + 6904 dictionary entries + space
constexpr int kMaxWidth = 1280;
constexpr int kMaxBoxes = 512;

inline void require(bool condition) {
    if (!condition) throw std::runtime_error("Invalid offline OCR input or model output");
}

struct Timeout : std::runtime_error {
    Timeout() : std::runtime_error("Offline OCR time limit") {}
};

inline void checkpoint(Clock::time_point deadline) {
    if (Clock::now() >= deadline) throw Timeout();
}

template<class Operation>
inline std::vector<Line> collect(bool* incomplete, Operation operation) {
    std::vector<Line> lines;
    if (incomplete) *incomplete = false;
    try {
        operation(lines);
    } catch (const Timeout&) {
        // Never hand a partial transcript to a caller that cannot display its warning.
        if (!incomplete || lines.empty()) throw;
        *incomplete = true;
    }
    return lines;
}

inline void check(const OrtApi& api, OrtStatus* status) {
    if (status) {
        api.ReleaseStatus(status);
        throw std::runtime_error("Offline OCR inference failed");
    }
}

template<class T, class Deleter>
inline auto own(T* p, Deleter release) {
    require(p != nullptr);
    return std::unique_ptr<T, Deleter>(p, release);
}

inline std::vector<std::string> vocabulary(const OrtApi& api, OrtSession* session) {
    OrtAllocator* allocator = nullptr;
    check(api, api.GetAllocatorWithDefaultOptions(&allocator));
    OrtModelMetadata* raw = nullptr;
    check(api, api.SessionGetModelMetadata(session, &raw));
    const auto metadata = own(raw, api.ReleaseModelMetadata);
    char* value = nullptr;
    check(api, api.ModelMetadataLookupCustomMetadataMap(metadata.get(), allocator, "character", &value));
    const auto dictionary = own(value, [allocator](char* p) { allocator->Free(allocator, p); });
    const std::string bytes(dictionary.get());
    require(bytes.size() == 27155);
    std::vector<std::string> labels(1);
    labels.reserve(kClasses);
    size_t begin = 0;
    for (;;) {
        const auto end = bytes.find('\n', begin);
        labels.push_back(bytes.substr(begin, end - begin));
        if (end == std::string::npos) break;
        begin = end + 1;
    }
    labels.emplace_back(" ");
    require(labels.size() == kClasses);
    return labels;
}

// Consume the tensor inside its lifetime. Both models have one float input and
// one float output, with different ranks. Never infer a stride from byte length.
template<class Consumer>
inline void infer(const OrtApi& api, OrtSession* session, OrtMemoryInfo* memory,
                  std::vector<float>& pixels, int w, int h, bool detection, Consumer consume) {
    const int64_t shape[] = {1, 3, h, w};
    const char* names[] = {"x"};
    const char* outputs[] = {"fetch_name_0"};
    OrtValue* raw = nullptr;
    check(api, api.CreateTensorWithDataAsOrtValue(memory, pixels.data(), pixels.size() * sizeof(float),
          shape, 4, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &raw));
    const auto input = own(raw, api.ReleaseValue);
    const OrtValue* inputs[] = {input.get()};
    OrtValue* result = nullptr;
    check(api, api.Run(session, nullptr, names, inputs, 1, outputs, 1, &result));
    const auto output = own(result, api.ReleaseValue);
    OrtTensorTypeAndShapeInfo* info = nullptr;
    check(api, api.GetTensorTypeAndShape(output.get(), &info));
    const auto guard = own(info, api.ReleaseTensorTypeAndShapeInfo);
    ONNXTensorElementDataType type;
    size_t rank = 0;
    check(api, api.GetTensorElementType(info, &type));
    check(api, api.GetDimensionsCount(info, &rank));
    require(type == ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT && rank == (detection ? 4u : 3u));
    int64_t dims[4]{};
    check(api, api.GetDimensions(info, dims, rank));
    require(dims[0] == 1);
    if (detection) {
        require(dims[1] == 1 && dims[2] == h && dims[3] == w);
    } else {
        require(dims[1] > 0 && dims[1] <= kMaxWidth / 8 && dims[2] == kClasses);
    }
    void* values = nullptr;
    check(api, api.GetTensorMutableData(output.get(), &values));
    require(values != nullptr);
    consume(static_cast<float*>(values), static_cast<int>(dims[1]));
}

struct Rect {
    int left, top, right, bottom;
    int width() const { return right - left; }
    int height() const { return bottom - top; }
};

struct Sample {
    int lo, hi;
    float fraction;
};

inline Sample sample(int i, int start, int size, int count) {
    const float p = std::max(0.0f, (i + 0.5f) * size / count - 0.5f);
    const int lo = static_cast<int>(p);
    return {start + lo, start + std::min(lo + 1, size - 1), p - lo};
}

inline float channel(uint32_t pixel, int shift) {
    const float alpha = static_cast<float>(pixel >> 24) / 255.0f;
    return 1.0f - alpha * (1.0f - static_cast<float>((pixel >> shift) & 255u) / 255.0f);
}

// Bilinear BGR sampling with white compositing. Keep right-hand recognition
// padding at zero in normalized space, matching the upstream CTC preprocessing.
inline std::vector<float> resize(const uint32_t* image, int stride, Rect crop, int w, int h,
                                 int paddedWidth, bool detection, Clock::time_point deadline) {
    constexpr float mean[] = {0.485f, 0.456f, 0.406f};
    constexpr float deviation[] = {0.229f, 0.224f, 0.225f};
    const int plane = paddedWidth * h;
    std::vector<float> pixels(3 * plane);
    for (int y = 0; y < h; ++y) {
        if ((y & 63) == 0) checkpoint(deadline);
        const auto row = sample(y, crop.top, crop.height(), h);
        const auto* upper = image + row.lo * stride;
        const auto* lower = image + row.hi * stride;
        for (int x = 0; x < w; ++x) {
            const auto col = sample(x, crop.left, crop.width(), w);
            for (int c = 0; c < 3; ++c) {
                const int shift = c * 8;
                const float a = channel(upper[col.lo], shift) * (1 - col.fraction) +
                                channel(upper[col.hi], shift) * col.fraction;
                const float b = channel(lower[col.lo], shift) * (1 - col.fraction) +
                                channel(lower[col.hi], shift) * col.fraction;
                const float value = a + row.fraction * (b - a);
                pixels[c * plane + y * paddedWidth + x] = detection
                    ? (value - mean[c]) / deviation[c] : value * 2 - 1;
            }
        }
    }
    return pixels;
}

// Each detector island owns a crop. Do not join neighbors just because their
// baselines agree: two prices on the same chart row are separate observations.
inline std::vector<Rect> regions(float* map, int w, int h, int sourceW, int sourceH,
                                 Clock::time_point deadline) {
    constexpr float threshold = 0.20f;
    std::vector<Rect> boxes;
    std::vector<int> pending;
    pending.reserve(w * h);
    for (int start = 0; start < w * h; ++start) {
        if ((start & 16383) == 0) checkpoint(deadline);
        if (!(map[start] > threshold)) continue;
        int l = start % w, r = l, t = start / w, b = t;
        float sum = map[start];
        pending.clear();
        pending.push_back(start);
        map[start] = 0;
        for (size_t cursor = 0; cursor < pending.size(); ++cursor) {
            if ((cursor & 16383) == 0) checkpoint(deadline);
            const int x = pending[cursor] % w, y = pending[cursor] / w;
            l = std::min(l, x);
            r = std::max(r, x);
            t = std::min(t, y);
            b = std::max(b, y);
            for (int j = std::max(0, y - 1); j <= std::min(h - 1, y + 1); ++j) {
                for (int i = std::max(0, x - 1); i <= std::min(w - 1, x + 1); ++i) {
                    const int at = j * w + i;
                    if (map[at] > threshold) {
                        sum += map[at];
                        map[at] = 0;
                        pending.push_back(at);
                    }
                }
            }
        }
        const int bw = r + 1 - l, bh = b + 1 - t;
        if (std::min(bw, bh) < 3 || sum < 0.40f * bw * bh) continue;
        const int margin = static_cast<int>(std::lround(0.7 * bw * bh / (bw + bh)));
        const Rect box{
            std::max(0, l - margin) * sourceW / w,
            std::max(0, t - margin) * sourceH / h,
            (std::min(w, r + 1 + margin) * sourceW + w - 1) / w,
            (std::min(h, b + 1 + margin) * sourceH + h - 1) / h
        };
        if (box.width() < 3 || box.height() < 3) continue;
        if (boxes.size() >= kMaxBoxes) throw std::runtime_error("Too many offline OCR regions");
        boxes.push_back(box);
    }
    // Sort before row grouping to keep the comparator transitive.
    std::sort(boxes.begin(), boxes.end(), [](const Rect& a, const Rect& b) {
        return a.top == b.top ? a.left < b.left : a.top < b.top;
    });
    for (auto first = boxes.begin(); first != boxes.end();) {
        auto end = first + 1;
        while (end != boxes.end() && end->top - first->top < std::min(first->height(), end->height()) / 2) ++end;
        std::sort(first, end, [](const Rect& a, const Rect& b) { return a.left < b.left; });
        first = end;
    }
    return boxes;
}

inline std::string decode(const float* frames, int count, const std::vector<std::string>& labels, bool* incomplete = nullptr) {
    int previous = 0;
    double confidence = 0;
    int length = 0;
    std::string text;
    for (int i = 0; i < count; ++i) {
        const float* row = frames + i * kClasses;
        const int id = static_cast<int>(std::max_element(row, row + kClasses) - row);
        if (id != 0 && id != previous) {
            text += labels[id];
            confidence += row[id];
            ++length;
        }
        previous = id;
    }
    if (length == 0) return {};
    if (!(confidence / length >= 0.55)) {
        if (incomplete) *incomplete = true;
        return {};
    }
    const auto start = text.find_first_not_of(' ');
    if (start == std::string::npos) return {};
    return text.substr(start, text.find_last_not_of(' ') - start + 1);
}
}  // namespace detail

// Only verified, packaged models enter this cache. Sessions run sequentially with
// arenas and memory patterns disabled. All inputs and outputs remain per-call.
struct Models {
    const OrtApi* runtime;
    std::shared_ptr<OrtEnv> env;
    std::shared_ptr<OrtSession> detector, recognizer;
    std::vector<std::string> labels;
};

inline Models load(const uint8_t* detector, size_t detector_bytes,
                   const uint8_t* recognizer, size_t recognizer_bytes,
                   const OrtApiBase* base, detail::Clock::time_point deadline) {
    using namespace detail;
    require(detector && detector_bytes == 1829618 && recognizer && recognizer_bytes == 1269595);
    require(base != nullptr);
    const OrtApi* requested = base->GetApi(ORT_API_VERSION);
    require(requested != nullptr);
    const OrtApi& api = *requested;
    OrtEnv* rawEnv = nullptr;
    check(api, api.CreateEnv(ORT_LOGGING_LEVEL_ERROR, "photo-ocr", &rawEnv));
    auto env = own(rawEnv, api.ReleaseEnv);
    OrtSessionOptions* rawOptions = nullptr;
    check(api, api.CreateSessionOptions(&rawOptions));
    const auto options = own(rawOptions, api.ReleaseSessionOptions);
    check(api, api.SetIntraOpNumThreads(rawOptions, 1));
    check(api, api.SetInterOpNumThreads(rawOptions, 1));
    check(api, api.SetSessionExecutionMode(rawOptions, ORT_SEQUENTIAL));
    check(api, api.DisableCpuMemArena(rawOptions));
    check(api, api.DisableMemPattern(rawOptions));
    auto open = [&](const uint8_t* bytes, size_t size) {
        checkpoint(deadline);
        OrtSession* raw = nullptr;
        check(api, api.CreateSessionFromArray(env.get(), bytes, size, options.get(), &raw));
        return own(raw, api.ReleaseSession);
    };

    auto detection = open(detector, detector_bytes);
    auto recognition = open(recognizer, recognizer_bytes);
    auto labels = vocabulary(api, recognition.get());
    return {requested, std::move(env), std::move(detection), std::move(recognition), std::move(labels)};
}

inline std::vector<Line> scan(const uint32_t* argb, int width, int height, const Models& models,
                              detail::Clock::time_point deadline, bool* incomplete) {
    using namespace detail;
    require(argb && width > 0 && width <= 4096 && height > 0 && height <= 4096 &&
            width * height <= 16000000);
    const OrtApi& api = *models.runtime;
    OrtMemoryInfo* rawMem = nullptr;
    check(api, api.CreateCpuMemoryInfo(OrtDeviceAllocator, OrtMemTypeDefault, &rawMem));
    const auto memory = own(rawMem, api.ReleaseMemoryInfo);
    std::vector<Rect> boxes;
    {
        const int side = std::max(width, height);
        const double scale = static_cast<double>(std::max(320, std::min(960, side))) / side;
        const auto rounded = [scale](int d) {
            return std::max(1, static_cast<int>(std::lround(d * scale / 32))) * 32;
        };
        const int w = rounded(width), h = rounded(height);
        auto input = resize(argb, width, {0, 0, width, height}, w, h, w, true, deadline);
        infer(api, models.detector.get(), memory.get(), input, w, h, true, [&](float* map, int) {
            boxes = regions(map, w, h, width, height, deadline);
        });
    }
    checkpoint(deadline);
    if (boxes.empty()) return {};

    return collect(incomplete, [&](std::vector<Line>& lines) {
        for (const Rect& box : boxes) {
            checkpoint(deadline);
            const int w = std::min(kMaxWidth, (48 * box.width() + box.height() - 1) / box.height());
            const int padded = std::max(320, (w + 7) / 8 * 8);
            auto input = resize(argb, width, box, w, 48, padded, false, deadline);
            infer(api, models.recognizer.get(), memory.get(), input, padded, 48, false, [&](float* frames, int count) {
                auto text = decode(frames, count, models.labels, incomplete);
                if (!text.empty()) lines.push_back({box.left, box.top, box.right, box.bottom, std::move(text)});
            });
        }
        checkpoint(deadline);
    });
}

inline std::vector<Line> recognize(const uint32_t* argb, int width, int height,
                                   const uint8_t* detector, size_t detector_bytes,
                                   const uint8_t* recognizer, size_t recognizer_bytes,
                                   const OrtApiBase* base = OrtGetApiBase()) {
    const auto deadline = detail::Clock::now() + std::chrono::seconds(8);
    const auto models = load(detector, detector_bytes, recognizer, recognizer_bytes, base, deadline);
    return scan(argb, width, height, models, deadline, nullptr);
}
}  // namespace photo_ocr
