#pragma once

#include "CoreMinimal.h"
#include "Engine/Texture2D.h"
#include "UObject/StrongObjectPtr.h"

namespace NexusLink
{
class FStudioFrames
{
public:
    bool Lock();
    bool Capture(UWorld* World, const FString& Id, bool bBefore);
    UTexture2D* Get(bool bBefore) const { return bBefore ? Before.Get() : After.Get(); }
private:
    FVector Position = FVector::ZeroVector;
    FRotator Rotation = FRotator::ZeroRotator;
    bool bLocked = false;
    TStrongObjectPtr<UTexture2D> Before;
    TStrongObjectPtr<UTexture2D> After;
};
}
