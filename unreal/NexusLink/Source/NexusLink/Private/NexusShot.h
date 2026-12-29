#pragma once
#include "CoreMinimal.h"

class AActor;

namespace NexusLink
{
bool CreateReviewShot(AActor* Subject, const FString& Folder, bool bOrbit, TArray<UObject*>& Outputs, FString& Error);
}
