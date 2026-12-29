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
TSharedPtr<FJsonObject> ReadRequest(const FString& Id, const FString& Session, TArray<uint8>& Original);
FPayload ReadSource(const FString& Id, const FString& ExpectedDigest, int32 ExpectedSize);
bool Cancelled(const FString& Id);
bool Claim(const FString& Id, const TArray<uint8>& Original);
bool Approved(const FString& Id);
bool Publish(const FString& Id, const FString& Receipt);
bool PublishFrame(const FString& Id, bool bBefore, const TArray64<uint8>& Png);
}
