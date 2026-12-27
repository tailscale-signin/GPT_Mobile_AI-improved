#pragma once

// Pure geometry and profile rules shared by the editor and host regression tests.
#include <cmath>

namespace NexusLink::Recipe
{
enum class Profile { Desktop, VR, Mobile };

struct Budget
{
    int Lods;
    int TextureCap;
    bool UseNanite;
};

constexpr Budget Limits(Profile Target, bool Eligible)
{
    if (Target == Profile::Mobile) return {4, 1024, false};
    if (Target == Profile::VR) return {3, 2048, false};
    return Eligible ? Budget{1, 0, true} : Budget{3, 0, false};
}

constexpr float TriangleRatio(int Index)
{
    return Index == 0 ? 1.0f : Index == 1 ? 0.50f : Index == 2 ? 0.25f : 0.125f;
}

// Reject degenerate and implausibly sized inputs instead of silently changing the requested scale.
inline double Scale(double Height, int Centimetres)
{
    if (!std::isfinite(Height) || Height <= 0.0 || Centimetres < 1 || Centimetres > 10000) return 0;
    const double Factor = Centimetres / Height;
    return Factor >= 0.001 && Factor <= 1000.0 ? Factor : 0;
}

constexpr int Frames = 144;
constexpr int FrameRate = 24;
constexpr int TicksPerFrame = 1000;
struct CameraKey
{
    double X, Y, Z, Pitch, Yaw;
};

// A 35 mm full-frame camera frames the bounding sphere at both ends of the move.
// Use unwrapped yaw so a 360-degree orbit does not snap through the +/-180 boundary.
inline CameraKey Camera(double Radius, bool Orbit, int Frame)
{
    constexpr double Rad = 0.017453292519943295;
    const double T = double(Frame) / Frames;
    const double Ease = T * T * (3.0 - 2.0 * T);
    const double Degrees = 35.0 + (Orbit ? 360.0 * T : 0.0);
    const double Distance = (Radius < 5.0 ? 5.0 : Radius) * (Orbit ? 4.6 : 6.0 - 1.8 * Ease);
    const double Xy = Distance * std::cos(16.0 * Rad);
    return {Xy * std::cos(Degrees * Rad), Xy * std::sin(Degrees * Rad),
            Distance * std::sin(16.0 * Rad), -16.0, Degrees - 180.0};
}
}
