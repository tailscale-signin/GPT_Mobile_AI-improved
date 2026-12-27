#pragma once

#include "CoreMinimal.h"

class AActor;
class FJsonObject;

namespace NexusLink
{
// Only the approved editor import completion may call this. No network-callable writes.
bool ApplyStudioPlan(const FJsonObject& Plan, const TArray<UObject*>& Assets, AActor* Selected,
                     TArray<UObject*>& OutAdditionalAssets, FString& OutReport, FString& OutError);
bool StudioPlacementUnchanged();
bool UndoStudioPlacement(FString& OutError);
void ForgetStudioPlacement();
}
