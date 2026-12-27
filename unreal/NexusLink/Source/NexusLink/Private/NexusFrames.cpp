#include "NexusFrames.h"

#include "NexusInbox.h"
#include "Components/SceneCaptureComponent2D.h"
#include "Editor.h"
#include "Engine/Scene.h"
#include "Engine/TextureRenderTarget2D.h"
#include "Engine/World.h"
#include "ImageCore.h"
#include "ImageUtils.h"
#include "Misc/App.h"
#include "Subsystems/UnrealEditorSubsystem.h"

namespace NexusLink
{
bool FStudioFrames::Lock()
{
    UUnrealEditorSubsystem* Editor = GEditor ? GEditor->GetEditorSubsystem<UUnrealEditorSubsystem>() : nullptr;
    bLocked = Editor && FApp::CanEverRender() && Editor->GetLevelViewportCameraInfo(Position, Rotation)
        && !Position.ContainsNaN() && !Rotation.ContainsNaN();
    return bLocked;
}

bool FStudioFrames::Capture(UWorld* World, const FString& Id, bool bBefore)
{
    if (!bLocked || !IsValid(World) || World->WorldType != EWorldType::Editor || !World->Scene || Get(bBefore)) return false;

    // Never screenshot a desktop, editor panel, or other project. Reconstruct the same
    // perspective shot from the pose at approval even if the user orbits while importing.
    UTextureRenderTarget2D* Target = NewObject<UTextureRenderTarget2D>(GetTransientPackage(), NAME_None, RF_Transient);
    Target->RenderTargetFormat = RTF_RGBA8_SRGB;
    Target->InitAutoFormat(1280, 720);
    Target->UpdateResourceImmediate(true);

    USceneCaptureComponent2D* Camera = NewObject<USceneCaptureComponent2D>(GetTransientPackage(), NAME_None, RF_Transient);
    Camera->bCaptureEveryFrame = false;
    Camera->bCaptureOnMovement = false;
    Camera->CaptureSource = ESceneCaptureSource::SCS_FinalColorLDR;
    Camera->TextureTarget = Target;
    // A matched 35 mm horizontal lens on a 36 mm sensor, with fixed exposure.
    Camera->FOVAngle = 54.432224f;
    Camera->PostProcessBlendWeight = 1.0f;
    FPostProcessSettings& Exposure = Camera->PostProcessSettings;
    Exposure.bOverride_AutoExposureMethod = true;
    Exposure.AutoExposureMethod = AEM_Manual;
    Exposure.bOverride_AutoExposureApplyPhysicalCameraExposure = true;
    Exposure.AutoExposureApplyPhysicalCameraExposure = false;
    Exposure.bOverride_AutoExposureBias = true;
    Exposure.AutoExposureBias = 0.0f;
    Exposure.bOverride_AutoExposureBiasCurve = true;
    Exposure.AutoExposureBiasCurve = nullptr;
    Camera->SetWorldLocationAndRotation(Position, Rotation);
    Camera->RegisterComponentWithWorld(World);
    if (!Camera->IsRegistered()) return false;
    Camera->CaptureScene();
    FImage Image;
    const bool bCaptured = FImageUtils::GetRenderTargetImage(Target, Image);
    Camera->UnregisterComponent();
    if (!bCaptured || Image.Format != ERawImageFormat::BGRA8) return false;

    for (FColor& Color : Image.AsBGRA8()) Color.A = 255;
    TArray64<uint8> Png;
    if (!FImageUtils::CompressImage(Png, TEXT("png"), Image, 0) || !Inbox::PublishFrame(Id, bBefore, Png)) return false;
    (bBefore ? Before : After).Reset(FImageUtils::CreateTexture2DFromImage(Image));
    return true;
}
}
