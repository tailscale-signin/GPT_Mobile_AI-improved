// No engine dependency. Exercises the same bounded byte reads as the Editor import and preview.
#include "../Source/NexusLink/Private/NexusGeometry.h"
#include <array>
#include <cassert>
#include <climits>
#include <iostream>
#include <limits>
#include <string>

using namespace NexusLink::Geometry;

static bool AcceptJson(const std::string& Text)
{
    return WithinJsonBudget(reinterpret_cast<const std::uint8_t*>(Text.data()), static_cast<int>(Text.size()));
}

int main()
{
    assert(AcceptJson(R"({"name":"mesh with \"[{]}","positions":[1,2]})"));
    assert(AcceptJson(std::string(48, '[') + std::string(48, ']')));
    assert(!AcceptJson(std::string(49, '[') + std::string(49, ']')));
    assert(!AcceptJson(std::string(100001, ',')));
    assert(!AcceptJson(std::string("{}\0{}", 5)));
    assert(!AcceptJson("]"));
    assert(!AcceptJson("\"unfinished"));
    static_assert(View{12, 16, 12}.Fits(28));
    static_assert(!View{1, INT_MAX, 0}.Fits(64));
    static_assert(!View{0, 6, 2}.Fits(6));
    static_assert(!View{0, 6, 256}.Fits(6));
    static_assert(!View{-1, 6, 0}.Fits(6));
    static_assert(!View{0, 0, 0}.Fits(6));
    assert(!(Accessor{{0,36,0}, INT_MAX, 3, 12}.Fits(36)));
    assert(!(Accessor{{0,36,0}, 0, INT_MAX, 12}.Fits(36)));
    assert(!(Accessor{{0,36,8}, 0, 3, 12}.Fits(36)));
    assert(!(Accessor{{0,36,0}, 0, 3, -1}.Fits(36)));
    std::array<std::uint8_t, 64> Data{};
    const Accessor P{{4, 48, 16}, 4, 3, 12};
    const float XYZ[] = {1.f, 2.f, 3.f};
    for (int I = 0; I < 3; ++I) std::memcpy(Data.data() + 8 + 16 * I, XYZ, 12);
    int Seen = 0;
    auto Sample = [&Seen](float X, float Y, float Z)
    {
        assert(X == 1.f && Y == 2.f && Z == 3.f);
        ++Seen;
    };
    assert(Positions(Data.data(), 52, P, Sample) && Seen == 3);
    assert(!Positions(Data.data(), 51, P, Sample));
    for (const float Bad : {std::numeric_limits<float>::infinity(), std::numeric_limits<float>::quiet_NaN(), 1.e18f})
    {
        std::memcpy(Data.data() + 48, &Bad, 4);
        assert(!Positions(Data.data(), 52, P, Sample));
    }
    // The invalid coordinate is between preview samples.
    std::array<std::uint8_t, 1024 * 12> Many{};
    const Accessor Full{{0, 1024 * 12, 0}, 0, 1024, 12};
    Seen = 0;
    auto Count = [&Seen](float, float, float) { ++Seen; };
    assert(Positions(Many.data(), Many.size(), Full, Count) && Seen == 512);
    Many[13] = 0xff;
    Many[14] = 0xff;
    Many[15] = 0x7f;
    assert(!Positions(Many.data(), Many.size(), Full, Count));
    for (const int Width : {1, 2, 4})
    {
        Data.fill(0);
        Data[Width] = 1;
        Data[2 * Width] = 2;
        const Accessor Faces{{0, 3 * Width, 0}, 0, 3, Width};
        assert(Indices(Data.data(), 3 * Width, Faces, 3));
        assert(!Indices(Data.data(), 3 * Width - 1, Faces, 3));
        Data[3 * Width - 1] = 0xff;
        assert(!Indices(Data.data(), 3 * Width, Faces, 3));
    }
    Data.fill(0);
    assert(!Indices(Data.data(), 6, {{0,6,0},0,2,2}, 3));
    assert(!Indices(Data.data(), 12, {{0,12,4},0,3,2}, 3));
    assert(!Indices(Data.data(), 8, {{1,6,0},0,3,2}, 3));
    assert(!Indices(Data.data(), 8, {{1,7,0},1,3,2}, 3));
    assert(!Positions(Data.data(), 64, {{0,40,0},2,3,12}, Count));
    Data[0] = 255;
    assert(!Indices(Data.data(), 3, {{0,3,0},0,3,1}, 300));
    assert(Indices(Data.data(), 6, {{0,6,0},0,3,2}, 300));
    Data[1] = 255;
    assert(!Indices(Data.data(), 6, {{0,6,0},0,3,2}, 70000));
    std::uint8_t Png[45] = {137,80,78,71,13,10,26,10,0,0,0,13,73,72,68,82,0,0,16,0,0,0,16,0};
    assert(ImagePixels(Png, sizeof(Png), true) == 4096 * 4096);
    Png[19] = 1;
    assert(!ImagePixels(Png, sizeof(Png), true));
    const std::uint8_t Jpeg[] = {255,216,255,224,0,3,0,255,194,0,8,8,0,6,0,7,0};
    assert(ImagePixels(Jpeg, sizeof(Jpeg), false) == 42);
    for (int N = 0; N < static_cast<int>(sizeof(Jpeg)); ++N) assert(!ImagePixels(Jpeg, N, false));
    const std::uint8_t BadMarker[] = {255,216,255,255,255,255,255,255,255,255};
    assert(!ImagePixels(BadMarker, sizeof(BadMarker), false));
    std::cout << "GLB budgets, layouts, interleaved positions, indices and image headers passed.\n";
}
