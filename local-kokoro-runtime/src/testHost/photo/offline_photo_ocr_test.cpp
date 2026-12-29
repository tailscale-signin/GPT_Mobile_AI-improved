// Host fixture. Run with test_offline_photo_ocr.py, which provides ARGB test images.
#include "offline_photo_ocr.h"
#include <fstream>
#include <iostream>
#include <iterator>

static std::vector<uint8_t> bytes(const char* path) {
    std::ifstream file(path, std::ios::binary);
    if (!file) throw std::runtime_error("Could not read fixture");
    return {std::istreambuf_iterator<char>(file), std::istreambuf_iterator<char>()};
}

template<class Operation>
static void rejected(Operation f) {
    try { f(); } catch (const std::runtime_error&) { return; }
    throw std::runtime_error("Invalid input was accepted");
}

static void regressions() {
    using namespace photo_ocr::detail;
    std::vector<std::string> labels(kClasses);
    labels[1] = "A";
    labels[2] = "é";
    labels.back() = " ";
    const int ids[] = {1, 1, 0, 1, kClasses - 1, 2, 2, 0};
    std::vector<float> frames(8 * kClasses);
    for (int i = 0; i < 8; ++i) frames[i * kClasses + ids[i]] = 0.95f;
    require(decode(frames.data(), 8, labels) == "AA é");
    frames[1] = 0.20f;
    require(decode(frames.data(), 1, labels).empty());
    bool incomplete = false;
    require(decode(frames.data(), 1, labels, &incomplete).empty() && incomplete);
    auto timeout = [](auto& lines) {
        lines.push_back({0, 0, 1, 1, "first"});
        throw Timeout();
    };
    const auto partial = collect(&incomplete, timeout);
    require(incomplete && partial.size() == 1 && partial.front().text == "first");
    rejected([&] { collect(nullptr, timeout); });
    rejected([&] { collect(&incomplete, [](auto&) { throw Timeout(); }); });
    rejected([&] { collect(&incomplete, [](auto& lines) {
        lines.push_back({0, 0, 1, 1, "first"});
        throw std::runtime_error("inference failure");
    }); });
    rejected([] { checkpoint(Clock::now() - std::chrono::seconds(1)); });
    std::vector<float> islands(128 * 128);
    for (int y = 0; y < 128; ++y) {
        for (int x = 0; x < 128; ++x) {
            if (x % 4 != 3 && y % 4 != 3) islands[y * 128 + x] = 1;
        }
    }
    rejected([&] { regions(islands.data(), 128, 128, 128, 128, Clock::now() + std::chrono::seconds(1)); });
}

int main(int argc, char** argv) try {
    if (argc != 6) return 2;
    regressions();
    const auto det = bytes(argv[1]), rec = bytes(argv[2]);
    const int width = std::stoi(argv[3]), height = std::stoi(argv[4]);
    if (width < 1 || width > 4096 || height < 1 || height > 4096) return 3;
    std::vector<uint32_t> argb(width * height);
    std::ifstream input(argv[5], std::ios::binary);
    if (!input.read(reinterpret_cast<char*>(argb.data()), static_cast<std::streamsize>(argb.size() * 4))) return 4;
    const auto read = [&](const uint32_t* p, int w, int h, size_t len) {
        return photo_ocr::recognize(p, w, h, det.data(), len, rec.data(), rec.size());
    };
    rejected([&] { read(nullptr, width, height, det.size()); });
    rejected([&] { read(argb.data(), 4097, height, det.size()); });
    rejected([&] { read(argb.data(), width, height, det.size() - 1); });
    const auto lines = read(argb.data(), width, height, det.size());
    const auto deadline = photo_ocr::detail::Clock::now() + std::chrono::seconds(8);
    const auto models = photo_ocr::load(det.data(), det.size(), rec.data(), rec.size(), OrtGetApiBase(), deadline);
    for (int pass = 0; pass < 2; ++pass) {
        bool incomplete = false;
        const auto warm = photo_ocr::scan(argb.data(), width, height, models, deadline, &incomplete);
        photo_ocr::detail::require(!incomplete && warm.size() == lines.size());
        for (size_t i = 0; i < lines.size(); ++i) photo_ocr::detail::require(warm[i].text == lines[i].text);
    }
    for (const auto& line : lines) {
        if (line.left < 0 || line.top < 0 || line.right > width || line.bottom > height ||
            line.right <= line.left || line.bottom <= line.top || line.text.empty()) return 5;
        std::cout << line.left << ' ' << line.top << ' ' << line.right << ' ' << line.bottom << ' ' << line.text << '\n';
    }
    return 0;
} catch (const std::exception& e) {
    std::cerr << e.what() << '\n';
    return 1;
}
