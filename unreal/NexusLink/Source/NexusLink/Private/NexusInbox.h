#pragma once
#include "CoreMinimal.h"
#include "Dom/JsonObject.h"
#include "NexusGlb.h"

namespace NexusLink::Inbox
{
struct FPayload
{
    FString Error;
    FReview Review;
    TArray<uint8> Bytes;
};

bool IsJobId(const FString& Id);
bool Validate(const FJsonObject& Plan, const FString& Id, const FString& Session);
FString Digest(TArray<uint8>& Bytes);
FString Encode(const TSharedRef<FJsonObject>& Object);
TSharedPtr<FJsonObject> ReadRequest(const FString& Id, const FString& Session);
FPayload ReadSource(const FString& Id, const FString& ExpectedDigest, int32 ExpectedSize);
bool Cancelled(const FString& Id);
bool Claim(const FString& Id);
bool Publish(const FString& Id, const FString& Receipt);
bool PublishFrame(const FString& Id, bool bBefore, const TArray64<uint8>& Png);
}
