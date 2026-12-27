#include "NexusShot.h"

#include "NexusRecipe.h"
#include "AssetRegistry/AssetRegistryModule.h"
#include "Channels/MovieSceneChannelProxy.h"
#include "Channels/MovieSceneDoubleChannel.h"
#include "CineCameraActor.h"
#include "CineCameraComponent.h"
#include "Engine/World.h"
#include "LevelSequence.h"
#include "Misc/PackageName.h"
#include "MovieScene.h"
#include "MovieSceneObjectBindingID.h"
#include "Sections/MovieScene3DTransformSection.h"
#include "Sections/MovieSceneCameraCutSection.h"
#include "Tracks/MovieScene3DTransformTrack.h"
#include "Tracks/MovieSceneCameraCutTrack.h"
#include "UObject/Package.h"

namespace NexusLink
{
bool CreateReviewShot(AActor* Subject, const FString& Folder, bool bOrbit, TArray<UObject*>& Outputs, FString& Error)
{
    // Bind a new camera in the reviewed level only. Do not change the active Sequencer or overwrite a shot.
    if (!IsValid(Subject) || !Subject->GetWorld())
    {
        Error = TEXT("A review shot needs a placed subject.");
        return false;
    }
    const FString Name = FString(bOrbit ? TEXT("LS_Orbit_") : TEXT("LS_Dolly_")) +
                         FGuid::NewGuid().ToString(EGuidFormats::Digits);
    const FString PackageName = Folder / Name;
    if (!FPackageName::IsValidLongPackageName(PackageName) || FindPackage(nullptr, *PackageName) ||
        FPackageName::DoesPackageExist(PackageName))
    {
        Error = TEXT("The review sequence needs a fresh package.");
        return false;
    }
    const FBox Bounds = Subject->GetComponentsBoundingBox(true);
    if (!Bounds.IsValid || Bounds.GetCenter().ContainsNaN() || !FMath::IsFinite(Bounds.GetExtent().Size()))
    {
        Error = TEXT("The subject has invalid bounds.");
        return false;
    }
    const double Radius = Bounds.GetExtent().Size();
    const FVector Centre = Bounds.GetCenter();
    UPackage* Package = CreatePackage(*PackageName);
    ULevelSequence* Sequence = NewObject<ULevelSequence>(Package, *Name, RF_Public | RF_Standalone | RF_Transactional);
    Sequence->Initialize();
    UMovieScene* Scene = Sequence->GetMovieScene();
    auto Abort = [&](const TCHAR* Why)
    {
        Error = Why;
        Sequence->ClearFlags(RF_Public | RF_Standalone);
        Sequence->MarkAsGarbage();
        return false;
    };
    if (!Scene) return Abort(TEXT("Unable to initialize the review sequence."));
    constexpr int32 Duration = Recipe::Frames * Recipe::TicksPerFrame;
    Scene->SetTickResolutionDirectly(FFrameRate(Recipe::FrameRate * Recipe::TicksPerFrame, 1));
    Scene->SetDisplayRate(FFrameRate(Recipe::FrameRate, 1));
    Scene->SetPlaybackRange(FFrameNumber(0), Duration, true);
    const FGuid Binding = Scene->AddPossessable(TEXT("Nexus review camera"), ACineCameraActor::StaticClass());
    if (!Binding.IsValid()) return Abort(TEXT("Cannot allocate the review camera binding."));
    auto* Track = Scene->AddTrack<UMovieScene3DTransformTrack>(Binding);
    auto* Cuts = Cast<UMovieSceneCameraCutTrack>(Scene->AddCameraCutTrack(UMovieSceneCameraCutTrack::StaticClass()));
    if (!Track || !Cuts) return Abort(TEXT("Cannot create camera tracks."));
    auto* Transform = Cast<UMovieScene3DTransformSection>(Track->CreateNewSection());
    auto* Cut = Cast<UMovieSceneCameraCutSection>(Cuts->CreateNewSection());
    if (!Transform || !Cut) return Abort(TEXT("Cannot create camera sections."));
    const TRange<FFrameNumber> Range(FFrameNumber(0), FFrameNumber(Duration));
    Transform->SetRange(Range);
    Track->AddSection(*Transform);
    Cut->SetRange(Range);
    Cut->SetCameraBindingID(FMovieSceneObjectBindingID(UE::MovieScene::FRelativeObjectBindingID(Binding)));
    Cuts->AddSection(*Cut);
    auto Channels = Transform->GetChannelProxy().GetChannels<FMovieSceneDoubleChannel>();
    if (Channels.Num() < 9) return Abort(TEXT("The transform channel layout is unsupported."));
    for (int32 Frame = 0; Frame <= Recipe::Frames; ++Frame)
    {
        const auto K = Recipe::Camera(Radius, bOrbit, Frame);
        const double Values[] = {Centre.X + K.X, Centre.Y + K.Y, Centre.Z + K.Z, 0.0, K.Pitch, K.Yaw};
        for (int32 Channel = 0; Channel < 6; ++Channel)
        {
            Channels[Channel]->AddLinearKey(FFrameNumber(Frame * Recipe::TicksPerFrame), Values[Channel]);
        }
    }
    for (int32 I = 6; I < 9; ++I) Channels[I]->SetDefault(1.0);
    FActorSpawnParameters Params;
    Params.OverrideLevel = Subject->GetLevel();
    Params.ObjectFlags |= RF_Transactional;
    Params.SpawnCollisionHandlingOverride = ESpawnActorCollisionHandlingMethod::AlwaysSpawn;
    const auto Initial = Recipe::Camera(Radius, bOrbit, 0);
    ACineCameraActor* Camera = Subject->GetWorld()->SpawnActor<ACineCameraActor>(
        Centre + FVector(Initial.X, Initial.Y, Initial.Z), FRotator(Initial.Pitch, Initial.Yaw, 0.0), Params);
    if (!IsValid(Camera)) return Abort(TEXT("The review camera could not be placed."));
    Camera->SetActorLabel(TEXT("Nexus review camera"));
    FCameraFilmbackSettings Filmback;
    Filmback.SensorWidth = 36.f;
    Filmback.SensorHeight = 20.25f;
    Camera->GetCineCameraComponent()->SetFilmback(Filmback);
    Camera->GetCineCameraComponent()->SetCurrentFocalLength(35.f);
    FCameraFocusSettings Focus;
    Focus.FocusMethod = ECameraFocusMethod::Disable;
    Camera->GetCineCameraComponent()->SetFocusSettings(Focus);
    Sequence->BindPossessableObject(Binding, *Camera, Subject->GetWorld());
    if (Sequence->FindBindingFromObject(Camera, Subject->GetWorld()) != Binding)
    {
        Subject->GetWorld()->EditorDestroyActor(Camera, true);
        return Abort(TEXT("The camera binding did not resolve in this level."));
    }
    FAssetRegistryModule::AssetCreated(Sequence);
    Sequence->MarkPackageDirty();
    Camera->MarkPackageDirty();
    Outputs.Add(Camera);
    Outputs.Add(Sequence);
    return true;
}
}
