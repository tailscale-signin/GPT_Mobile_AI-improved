#pragma once

#include <cstddef>
#include <string_view>

// Host-testable rules. Used directly by the editor's ingress and approval loop.
namespace NexusLink::Policy
{
template <class C>
constexpr bool IsHex(C Ch)
{
    return (Ch >= '0' && Ch <= '9') || (Ch >= 'a' && Ch <= 'f');
}

template <class C>
constexpr bool IsLowerHex(std::basic_string_view<C> Text, std::size_t Length)
{
    if (Text.size() != Length) return false;
    for (C Ch : Text) if (!IsHex(Ch)) return false;
    return true;
}

template <class C>
constexpr bool JobId(std::basic_string_view<C> Id)
{
    if (Id.size() != 36 || Id[14] != '4' || (Id[19] != '8' && Id[19] != '9' && Id[19] != 'a' && Id[19] != 'b'))
        return false;
    for (std::size_t I = 0; I < Id.size(); ++I)
    {
        if (I == 8 || I == 13 || I == 18 || I == 23)
        {
            if (Id[I] != '-') return false;
        }
        else if (!IsHex(Id[I])) return false;
    }
    return true;
}

template <class C>
constexpr bool AssetName(std::basic_string_view<C> Name)
{
    if (Name.empty() || Name.size() > 48) return false;
    for (C Ch : Name)
    {
        if (!(Ch >= '0' && Ch <= '9') && !(Ch >= 'A' && Ch <= 'Z') && !(Ch >= 'a' && Ch <= 'z') && Ch != '_') return false;
    }
    return true;
}

constexpr bool Integer(double Value, int Lower, int Upper)
{
    return Value >= Lower && Value <= Upper && Value == static_cast<int>(Value);
}

// A stale completion must never win merely because the game thread resumed late.
constexpr bool WithinWindow(double Now, double Deadline)
{
    return Now >= 0.0 && Now < Deadline;
}

// A matched frame must come from the originally reviewed scene. Never capture
// after an editor stall, a removed handoff, or a subsequent edit to the subject.
constexpr bool CanCapture(double Now, double Due, bool ApprovalPresent, bool SameLevel, bool SubjectMatches)
{
    return ApprovalPresent && SameLevel && SubjectMatches && Now >= Due && WithinWindow(Now, Due + 5.0);
}

enum class Decision { Wait, Decline, Cancel, Expire, Approve };

constexpr Decision Review(bool Cancelled, bool Declined, bool Expired, bool Bound, bool Approved)
{
    if (Cancelled) return Decision::Cancel;
    if (Declined) return Decision::Decline;
    if (Expired || !Bound) return Decision::Expire;
    return Approved ? Decision::Approve : Decision::Wait;
}
}
