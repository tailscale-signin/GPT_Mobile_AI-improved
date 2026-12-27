#include "../Source/NexusLink/Private/NexusPolicy.h"
#include <cassert>
#include <limits>
#include <string>

int main()
{
    using namespace NexusLink::Policy;
    using namespace std::literals;
    static_assert(JobId("d1a1beef-5151-4453-bfca-7a5b741c01aa"sv));
    static_assert(JobId(L"d1a1beef-5151-4453-9fca-7a5b741c01aa"sv));
    static_assert(!JobId("D1a1beef-5151-4453-bfca-7a5b741c01aa"sv));
    static_assert(!JobId("d1a1beef-5151-3453-bfca-7a5b741c01aa"sv));
    static_assert(!JobId("d1a1beef-5151-4453-cfca-7a5b741c01aa"sv));
    static_assert(!JobId("d1a1beef-5151-4453-bfca-7a5b741c01aa/.."sv));
    static_assert(!JobId(""sv));
    static_assert(IsLowerHex("0123456789abcdef"sv, 16));
    static_assert(!IsLowerHex("ab\0cd"sv, 5));
    static_assert(!IsLowerHex("ABCDEF"sv, 6));
    static_assert(AssetName("SM_Kestrel04"sv));
    static_assert(!AssetName("../Kestrel"sv));
    static_assert(!AssetName("C:\\Kestrel"sv));
    static_assert(!AssetName("x:zone"sv));
    static_assert(!AssetName(L"ma\u00eetres"sv));
    static_assert(!AssetName("x\0evil"sv));
    static_assert(!AssetName(""sv));
    static_assert(Integer(-180, -180, 180));
    static_assert(Integer(180, -180, 180));
    static_assert(!Integer(180.001, -180, 180));
    static_assert(!Integer(1.3, -180, 180));
    static_assert(!Integer(std::numeric_limits<double>::infinity(), 1, 10000));
    static_assert(!Integer(std::numeric_limits<double>::quiet_NaN(), 1, 10000));

    std::string Name(48, 'A');
    assert(AssetName(std::string_view(Name)));
    Name.push_back('0');
    assert(!AssetName(std::string_view(Name)));

    // A completed import can become available on the first tick after a stall.
    // The deadline is exclusive, including when time advanced exactly to it.
    static_assert(WithinWindow(109.999, 110.0));
    static_assert(!WithinWindow(110.0, 110.0));
    static_assert(!WithinWindow(112.0, 110.0));
    static_assert(!WithinWindow(std::numeric_limits<double>::quiet_NaN(), 110.0));
    static_assert(!WithinWindow(101.0, std::numeric_limits<double>::quiet_NaN()));
    static_assert(!WithinWindow(-1.0, 110.0));

    // Exercise all combinations of approval, active level, unchanged subject
    // and the capture timing boundaries. A late tick must not photograph new work.
    for (unsigned Flags = 0; Flags < 8; ++Flags)
    {
        for (double Now : {99.9, 100.0, 100.2, 104.99, 105.0, 200.0})
        {
            const bool Capture = CanCapture(Now, 100.0, Flags & 1, Flags & 2, Flags & 4);
            assert(Capture == (Flags == 7 && Now >= 100.0 && Now < 105.0));
        }
    }

    // Even an explicit approval loses to cancellation, rejection, expiry or a changed binding.
    for (unsigned Flags = 0; Flags < 32; ++Flags)
    {
        const auto D = Review(Flags & 1, Flags & 2, Flags & 4, Flags & 8, Flags & 16);
        assert((D == Decision::Approve) == (Flags == 24));
        if (Flags & 1) assert(D == Decision::Cancel);
    }
    assert(Review(false, false, false, true, false) == Decision::Wait);
    assert(Review(false, false, false, false, true) == Decision::Expire);
}
