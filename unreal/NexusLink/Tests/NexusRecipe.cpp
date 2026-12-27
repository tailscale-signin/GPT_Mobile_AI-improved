// Build this outside UBT to test the same recipe the Editor uses without an engine installation.
#include "../Source/NexusLink/Private/NexusRecipe.h"
#include <cassert>
#include <iostream>
#include <limits>

using namespace NexusLink::Recipe;

static void CheckMove(double Radius, bool Orbit)
{
    constexpr double Rad = 0.017453292519943295;
    auto First = Camera(Radius, Orbit, 0);
    double PreviousDistance = 1e12, PreviousYaw = First.Yaw;
    for (int Frame = 0; Frame <= Frames; ++Frame)
    {
        const auto K = Camera(Radius, Orbit, Frame);
        const double Distance = std::hypot(K.X, K.Y, K.Z);
        // The target is on the optical axis throughout the move.
        assert(std::abs(K.X / Distance + std::cos(K.Yaw * Rad) * std::cos(K.Pitch * Rad)) < 1.e-8);
        assert(std::abs(K.Y / Distance + std::sin(K.Yaw * Rad) * std::cos(K.Pitch * Rad)) < 1.e-8);
        assert(std::abs(K.Z / Distance + std::sin(K.Pitch * Rad)) < 1.e-8);
        // Keep the entire bounding sphere inside a 36 x 20.25 mm filmback.
        assert(Distance * std::sin(std::atan(10.125 / 35.)) > Radius);
        assert(Distance >= 20.);
        if (Frame > 0)
        {
            if (Orbit)
            {
                assert(std::abs(Distance - PreviousDistance) < 1.e-7);
                assert(std::abs(K.Yaw - PreviousYaw - 360. / Frames) < 1.e-8);
            }
            else
            {
                assert(Distance < PreviousDistance);
                assert(K.Yaw == First.Yaw);
            }
        }
        PreviousDistance = Distance;
        PreviousYaw = K.Yaw;
    }
    if (Orbit)
    {
        const auto End = Camera(Radius, true, Frames);
        assert(std::hypot(End.X - First.X, End.Y - First.Y, End.Z - First.Z) < 1.e-7);
    }
}

int main()
{
    static_assert(Frames == 6 * FrameRate && FrameRate * TicksPerFrame == 24000);
    static_assert(Limits(Profile::Desktop, true).UseNanite && Limits(Profile::Desktop, true).Lods == 1);
    static_assert(!Limits(Profile::Desktop, false).UseNanite && Limits(Profile::Desktop, false).Lods == 3);
    static_assert(TriangleRatio(0) == 1 && TriangleRatio(1) == .5f && TriangleRatio(2) == .25f && TriangleRatio(3) == .125f);
    for (bool Eligible : {false, true})
    {
        const auto VR = Limits(Profile::VR, Eligible);
        const auto Mobile = Limits(Profile::Mobile, Eligible);
        assert(!VR.UseNanite && VR.TextureCap == 2048 && VR.Lods == 3);
        assert(!Mobile.UseNanite && Mobile.TextureCap == 1024 && Mobile.Lods == 4);
        for (double Radius : {0., .2, 5., 40., 20000.}) CheckMove(Radius, Eligible);
    }
    assert(Scale(80., 120) == 1.5 && Scale(100., 1) == .01 && Scale(10., 10000) == 1000.);
    for (double Height : {0., -1., 1.e-8, 1.e9, std::numeric_limits<double>::quiet_NaN(), std::numeric_limits<double>::infinity()})
        assert(Scale(Height, 80) == 0.);
    assert(Scale(80., 0) == 0. && Scale(80., 10001) == 0.);
    std::cout << "Nexus Link profile, scale and 1450 camera samples passed.\n";
}
