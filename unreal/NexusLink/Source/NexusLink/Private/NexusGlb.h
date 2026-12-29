#pragma once

#include "CoreMinimal.h"

namespace NexusLink
{
struct FReview
{
    int32 Meshes = 0;
    int32 Images = 0;
    int32 Vertices = 0;
    int32 Triangles = 0;
    TArray<FVector3f> Preview;
};

constexpr int32 MaxBytes = 64 * 1024 * 1024;

// Empty on success. A deliberately narrow input profile for trusted studio exports.
FString CheckGlb(const TArray<uint8>& Bytes, FReview& Review);
}
