#pragma once

#include "CoreMinimal.h"
#include "NexusFrames.h"

class SWindow;

namespace NexusLink
{
enum class EReviewAction : uint8 { None, Approve, Decline, Undo, Save, Close };

struct FReviewState
{
    FString Heading;
    FString Project;
    FString Status;
    FString Details;
    FString Report;
    TArray<TPair<FString, FString>> Rows;
    TSharedPtr<FStudioFrames> Frames;
    TArray<FVector3f> Preview;
    double Deadline = 0;
    bool bPending = false;
    bool bUndo = false;
    bool bSave = false;
    bool bBusy = false;
    bool bError = false;
};

class FReviewWindow
{
public:
    void Show(const FReviewState& State, TFunction<void(EReviewAction)> Act);
    void Close();
    bool IsOpen() const { return Window.IsValid(); }
private:
    TWeakPtr<SWindow> Window;
};
}
