#pragma once

// Portable checks for the Win64 glTF reader. Keep scalar loads independent of buffer alignment.
#include <cstdint>
#include <cstring>

namespace NexusLink::Geometry
{
constexpr int MaxElements = 500000;
constexpr int MaxPixels = 64 * 1024 * 1024;

inline bool WithinJsonBudget(const std::uint8_t* Bytes, int Length)
{
    int Depth = 0, Fields = 0;
    bool InString = false, Escaped = false;
    for (int I = 0; I < Length; ++I)
    {
        const auto C = Bytes[I];
        if (!C) return false;
        if (Escaped) Escaped = false;
        else if (InString && C == '\\') Escaped = true;
        else if (C == '"') InString = !InString;
        else if (!InString)
        {
            if ((C == '{' || C == '[') && ++Depth > 48) return false;
            if ((C == '}' || C == ']') && --Depth < 0) return false;
            if ((C == ',' || C == ':') && ++Fields > 100000) return false;
        }
    }
    return Depth == 0 && !InString;
}

struct View
{
    int Start = 0;
    int Length = 0;
    int Stride = 0;

    constexpr bool Fits(int Size) const
    {
        return Start >= 0 && Length > 0 && Start <= Size && Length <= Size - Start &&
            (Stride == 0 || (Stride >= 4 && Stride <= 252 && Stride % 4 == 0));
    }
};

struct Accessor
{
    View Region;
    int Offset = 0;
    int Count = 0;
    int Width = 0;
    bool Aligned(int Unit) const
    {
        return Unit > 0 && Offset % Unit == 0 && Region.Start % Unit == 0;
    }
    int Step() const { return Region.Stride ? Region.Stride : Width; }
    bool Fits(int Size) const
    {
        return Region.Fits(Size) && Count > 0 && Count <= MaxElements * 3 &&
            Width > 0 && Width <= 64 && Step() >= Width && Offset >= 0 &&
            std::int64_t(Offset) + std::int64_t(Count - 1) * Step() + Width <= Region.Length;
    }
};

template <typename Sample>
bool Positions(const std::uint8_t* Bin, int Size, const Accessor& A, Sample AddPoint)
{
    if (!A.Fits(Size) || A.Width != 12 || !A.Aligned(4) || A.Count > MaxElements) return false;
    const auto* Start = Bin + A.Region.Start + A.Offset;
    const int Every = (A.Count + 511) / 512;
    for (int I = 0; I < A.Count; ++I)
    {
        float XYZ[3];
        std::memcpy(XYZ, Start + I * A.Step(), sizeof(XYZ));
        for (float Coordinate : XYZ)
        {
            // Test IEEE bits directly so fast-math builds also reject infinities and NaNs.
            std::uint32_t Bits;
            std::memcpy(&Bits, &Coordinate, sizeof(Bits));
            if ((Bits & 0x7f800000u) == 0x7f800000u || Coordinate < -1.e9f || Coordinate > 1.e9f) return false;
        }
        if (I % Every == 0) AddPoint(XYZ[0], XYZ[1], XYZ[2]);
    }
    return true;
}

inline bool Indices(const std::uint8_t* Bin, int Size, const Accessor& A, int Vertices)
{
    if (!A.Fits(Size) || A.Region.Stride != 0 || !A.Aligned(A.Width) || A.Count % 3 || Vertices <= 0 || Vertices > MaxElements ||
        (A.Width != 1 && A.Width != 2 && A.Width != 4)) return false;
    const auto* Start = Bin + A.Region.Start + A.Offset;
    for (int I = 0; I < A.Count; ++I)
    {
        std::uint32_t Index = 0;
        std::memcpy(&Index, Start + I * A.Step(), A.Width);
        // glTF reserves the maximum unsigned value in each index format for primitive restart.
        if (Index >= static_cast<std::uint32_t>(Vertices) || (A.Width == 1 && Index == 255) ||
            (A.Width == 2 && Index == 65535)) return false;
    }
    return true;
}

// Header dimensions bound the decoder workload. Interchange still owns image decoding.
inline int ImagePixels(const std::uint8_t* Bytes, int Size, bool Png)
{
    if (Size < 9 || Size > 20 * 1024 * 1024) return 0;
    auto Pixels = [](std::uint32_t W, std::uint32_t H) -> int
    {
        return W > 0 && H > 0 && W <= 4096 && H <= 4096 ? static_cast<int>(W * H) : 0;
    };
    auto Big16 = [Bytes](int I) -> std::uint32_t { return (std::uint32_t(Bytes[I]) << 8) | Bytes[I+1]; };
    if (Png)
    {
        constexpr std::uint8_t Header[] = {137,80,78,71,13,10,26,10,0,0,0,13,73,72,68,82};
        if (Size < 45 || std::memcmp(Bytes, Header, sizeof(Header)) != 0) return 0;
        return Pixels((Big16(16) << 16) | Big16(18), (Big16(20) << 16) | Big16(22));
    }
    if (Big16(0) != 0xffd8) return 0;
    for (int I = 2; I < Size - 3;)
    {
        if (Bytes[I] != 0xff) return 0;
        while (I < Size && Bytes[I] == 0xff) ++I;
        if (I > Size - 3) return 0;
        const int Marker = Bytes[I++];
        const int Length = static_cast<int>(Big16(I));
        if (Length < 2 || Length > Size - I || Marker == 0xda || Marker == 0xd9) return 0;
        if (Marker >= 0xc0 && Marker <= 0xc2)
            return Length >= 8 ? Pixels(Big16(I + 5), Big16(I + 3)) : 0;
        I += Length;
    }
    return 0;
}
}
