#include "NexusOperations.h"

#include "NexusRecipe.h"
#include "NexusShot.h"
#include "AssetRegistry/AssetRegistryModule.h"
#include "Components/ActorComponent.h"
#include "Components/StaticMeshComponent.h"
#include "Dom/JsonObject.h"
#include "Editor.h"
#include "Engine/Level.h"
#include "Engine/StaticMesh.h"
#include "Engine/StaticMeshActor.h"
#include "Engine/Texture2D.h"
#include "Engine/World.h"
#include "LevelUtils.h"
#include "Materials/MaterialInstanceConstant.h"
#include "Materials/MaterialInterface.h"
#include "Misc/PackageName.h"
#include "RenderUtils.h"
#include "RHI.h"
#include "ScopedTransaction.h"
#include "StaticMeshCompiler.h"
#include "StaticMeshEditorSubsystem.h"
#include "StaticMeshEditorSubsystemHelpers.h"
#include "UObject/Package.h"
#include "UObject/StrongObjectPtr.h"

namespace NexusLink
{
namespace Operations
{
static bool Fail(FString& Error, const TCHAR* Message)
{
    Error = Message;
    return false;
}

static bool CanEdit(ULevel* Level)
{
    return IsValid(Level) && GEditor && !GEditor->PlayWorld && GEditor->GetEditorWorldContext().World() &&
        GEditor->GetEditorWorldContext().World()->GetCurrentLevel() == Level &&
        !FLevelUtils::IsLevelLocked(Level) && FLevelUtils::IsLevelVisible(Level);
}

// This is an inverse for one specific actor, never a global editor Undo. A distant
// click on a phone cannot remove somebody else's latest transaction.
struct FPlacement
{
    TWeakObjectPtr<AStaticMeshActor> Actor;
    TWeakObjectPtr<UStaticMesh> AppliedMesh;
    TStrongObjectPtr<UStaticMesh> OriginalMesh;
    FTransform Initial = FTransform::Identity;
    FTransform Applied = FTransform::Identity;
    TArray<TWeakObjectPtr<UMaterialInterface>> Materials;
    TArray<TWeakObjectPtr<UMaterialInterface>> Overrides;
    TArray<TWeakObjectPtr<UActorComponent>> Components;
    TArray<FName> Tags;
    bool bHidden = false;
    FGuid Guid;
    FString Label;
    bool bInitiallyCollides = true;
    bool bAppliedCollision = true;
    bool bReplacement = false;
};
static TUniquePtr<FPlacement> Last;

static void FinishMesh(UStaticMesh* Mesh)
{
    UStaticMesh* ToFinish[] = {Mesh};
    FStaticMeshCompilingManager::Get().FinishCompilation(MakeArrayView(ToFinish), {});
}

static bool PrepareGeometry(UStaticMesh* Mesh, UStaticMeshEditorSubsystem* Tools,
                            const Recipe::Budget& Budget, const FJsonObject& Plan, FString& Report, FString& Error)
{
    FinishMesh(Mesh);
    if (Tools->GetLodCount(Mesh) < 1)
        return Fail(Error, TEXT("Interchange did not return a usable mesh LOD."));
    const int32 Height = Plan.GetIntegerField(TEXT("heightCm"));
    const double Factor = Recipe::Scale(Mesh->GetBounds().BoxExtent.Z * 2., Height);
    if (!Factor) return Fail(Error, TEXT("The source height or requested scale is outside the supported range."));
    Mesh->Modify();
    if (!FMath::IsNearlyEqual(Factor, 1.0, 0.0001))
    {
        FMeshBuildSettings Build;
        Tools->GetLodBuildSettings(Mesh, 0, Build);
        Build.BuildScale3D *= Factor;
        Tools->SetLodBuildSettings(Mesh, 0, Build);
        FinishMesh(Mesh);
    }
    auto Settings = Tools->GetNaniteSettings(Mesh);
    if (!!Settings.bEnabled != Budget.UseNanite)
    {
        Settings.bEnabled = Budget.UseNanite;
        Tools->SetNaniteSettings(Mesh, Settings, true);
        FinishMesh(Mesh);
    }
    if (!Budget.UseNanite)
    {
        FStaticMeshReductionOptions Reduction;
        Reduction.bAutoComputeLODScreenSize = true;
        Reduction.ReductionSettings.Reset();
        for (int32 I = 0; I < Budget.Lods; ++I)
        {
            FStaticMeshReductionSettings Step;
            Step.PercentTriangles = Recipe::TriangleRatio(I);
            Reduction.ReductionSettings.Add(Step);
        }
        Tools->SetLods(Mesh, Reduction);
        FinishMesh(Mesh);
    }
    const int32 Count = Tools->GetLodCount(Mesh);
    if (Count < Budget.Lods || !!Tools->GetNaniteSettings(Mesh).bEnabled != Budget.UseNanite)
        return Fail(Error, TEXT("Mesh build settings differ from the approved profile. Review the import."));
    const double Measured = Mesh->GetBounds().BoxExtent.Z * 2.;
    if (!FMath::IsNearlyEqual(Measured, double(Height), FMath::Max(.1, Height * .015)))
        return Fail(Error, TEXT("Mesh height read-back failed. Check the import scale before placing."));
    const FString Collision = Plan.GetStringField(TEXT("collision"));
    // Only the fresh import may be modified. Never regenerate collision on a source referenced by a prior revision.
    if (Tools->GetSimpleCollisionCount(Mesh) > 0 && !Tools->RemoveCollisions(Mesh))
        return Fail(Error, TEXT("Could not reset automatic import collision."));
    if (Collision == TEXT("box") && Tools->AddSimpleCollisions(Mesh, EScriptCollisionShapeType::Box) < 0)
        return Fail(Error, TEXT("Box collision failed."));
    if (Collision == TEXT("hulls") && !Tools->SetConvexDecompositionCollisions(Mesh, 1, 32, 100000))
        return Fail(Error, TEXT("Convex hull could not be built. Try box collision."));
    FinishMesh(Mesh);
    const int32 Shapes = Tools->GetSimpleCollisionCount(Mesh);
    if ((Collision == TEXT("none") && Shapes != 0) || (Collision != TEXT("none") && Shapes < 1))
        return Fail(Error, TEXT("Collision does not match the requested recipe."));
    Report += FString::Printf(TEXT("%.1f cm | %s | %d collision shapes\n"), Measured,
        Budget.UseNanite ? TEXT("Nanite with fallback") : TEXT("Conventional LODs"), Shapes);
    for (int32 I = 0; I < FMath::Min(Count, 8); ++I)
    {
        const int32 Triangles = Mesh->GetNumTriangles(I);
        if (Triangles <= 0) return Fail(Error, TEXT("Mesh build produced an empty LOD."));
        Report += FString::Printf(TEXT("LOD%d: %d triangles, %d vertices\n"), I, Triangles, Tools->GetNumberVerts(Mesh, I));
    }
    Mesh->MarkPackageDirty();
    return true;
}

static bool ConfigureMaterials(UStaticMesh* Mesh, const FJsonObject& Plan, const FString& Folder,
                               TArray<UObject*>& Outputs, FString& Report, FString& Error)
{
    const int32 Slot = Plan.GetIntegerField(TEXT("slot"));
    const int32 Percent = Plan.GetIntegerField(TEXT("roughness"));
    const int32 Count = Mesh->GetStaticMaterials().Num();
    if (Percent >= 0 && (Slot >= Count || Count == 0))
        return Fail(Error, TEXT("Requested material slot is missing. Review the imported slot mapping."));
    Report += FString::Printf(TEXT("%d material slots. "), Count);
    if (Count > 4) Report += TEXT("Consider combining compatible slots to reduce section draws. ");
    Report += TEXT("\n");
    TArray<TPair<int32, FMaterialParameterInfo>> Edits;
    for (int32 Index = 0; Index < Count; ++Index)
    {
        UMaterialInterface* Material = Mesh->GetMaterial(Index);
        if (!Material) return Fail(Error, TEXT("A material slot could not be resolved."));
        TArray<FMaterialParameterInfo> Parameters;
        TArray<FGuid> Ids;
        Material->GetAllScalarParameterInfo(Parameters, Ids);
        const auto* Match = Parameters.FindByPredicate([](const FMaterialParameterInfo& P)
        {
            FString Key = P.Name.ToString().ToLower().Replace(TEXT("_"), TEXT("")).Replace(TEXT(" "), TEXT(""));
            return P.Association == EMaterialParameterAssociation::GlobalParameter &&
                (Key == TEXT("roughness") || Key == TEXT("roughnessfactor") || Key == TEXT("roughnessmultiplier"));
        });
        float Value = 0;
        const bool bEditable = Match && Material->GetScalarParameterValue(*Match, Value);
        if (Index < 8)
        {
            Report += FString::Printf(TEXT("Slot %d: %s\n"), Index,
                bEditable ? *FString::Printf(TEXT("roughness %.2f"), Value) : TEXT("no scalar roughness control"));
        }
        if (Percent >= 0 && (Slot == -1 || Slot == Index))
        {
            if (!bEditable) return Fail(Error, TEXT("A requested slot has no supported roughness parameter. Its parent was left intact."));
            Edits.Emplace(Index, *Match);
        }
    }
    for (const auto& Edit : Edits)
    {
        const FString Name = TEXT("MI_Nexus_") + FGuid::NewGuid().ToString(EGuidFormats::Digits);
        const FString Destination = Folder / Name;
        if (!FPackageName::IsValidLongPackageName(Destination) || FindPackage(nullptr, *Destination) ||
            FPackageName::DoesPackageExist(Destination))
            return Fail(Error, TEXT("A fresh material package could not be allocated."));
        UMaterialInstanceConstant* Instance = NewObject<UMaterialInstanceConstant>(
            CreatePackage(*Destination), *Name, RF_Public | RF_Standalone | RF_Transactional);
        Instance->SetParentEditorOnly(Mesh->GetMaterial(Edit.Key), false);
        Instance->SetScalarParameterValueEditorOnly(Edit.Value, Percent / 100.f);
        Instance->PostEditChange();
        FAssetRegistryModule::AssetCreated(Instance);
        Instance->MarkPackageDirty();
        Outputs.Add(Instance);
        float Actual = 0.f;
        if (!Instance->GetScalarParameterValue(Edit.Value, Actual) || !FMath::IsNearlyEqual(Actual, Percent / 100.f))
            return Fail(Error, TEXT("Could not verify the new roughness override."));
        Mesh->SetMaterial(Edit.Key, Instance);
        if (Mesh->GetMaterial(Edit.Key) != Instance) return Fail(Error, TEXT("Material slot assignment failed."));
    }
    if (Edits.Num())
    {
        Mesh->MarkPackageDirty();
        Report += FString::Printf(TEXT("Roughness %d%% verified on %d new instances.\n"), Percent, Edits.Num());
    }
    return true;
}

static void ProfileAssets(UStaticMesh* Mesh, const TArray<UObject*>& Assets, const Recipe::Budget& Budget, FString& Report)
{
    int32 TextureCount = 0, Capped = 0, LargestIndex = -1, Warnings = 0;
    int64 Largest = 0, Total = 0;
    for (UObject* Object : Assets)
    {
        UTexture2D* Texture = Cast<UTexture2D>(Object);
        if (!Texture) continue;
        if (Budget.TextureCap && (Texture->MaxTextureSize == 0 || Texture->MaxTextureSize > Budget.TextureCap))
        {
            Texture->Modify();
            Texture->MaxTextureSize = Budget.TextureCap;
            Texture->PostEditChange();
            Texture->MarkPackageDirty();
            ++Capped;
        }
        const FString Key = Texture->GetName().ToLower();
        const bool bData = Texture->CompressionSettings == TC_Normalmap || Key.Contains(TEXT("roughness")) ||
            Key.Contains(TEXT("metallic")) || Key.Contains(TEXT("occlusion")) || Key.Contains(TEXT("_orm"));
        if ((bData && Texture->SRGB) || (Key.Contains(TEXT("basecolor")) && !Texture->SRGB)) ++Warnings;
        const int64 Size = Texture->GetResourceSizeBytes(EResourceSizeMode::Exclusive);
        Total += Size;
        if (Size > Largest) { Largest = Size; LargestIndex = TextureCount; }
        ++TextureCount;
    }
    constexpr double MiB = 1048576.;
    Report += FString::Printf(TEXT("Editor resources: mesh %.2f MiB, %d textures %.2f MiB (%d capped).\n"),
        Mesh->GetResourceSizeBytes(EResourceSizeMode::Exclusive) / MiB, TextureCount, Total / MiB, Capped);
    if (LargestIndex >= 0) Report += FString::Printf(TEXT("Largest texture #%d: %.2f MiB. "), LargestIndex, Largest / MiB);
    if (Warnings) Report += FString::Printf(TEXT("Check colour space on %d texture(s). "), Warnings);
    if (Largest >= 16 * MiB) Report += TEXT("Try a lower texture cap. ");
    Report += TEXT("Resource snapshot, not target-device frame time.\n");
}

static bool SnapshotMatches(const FPlacement& P)
{
    const AStaticMeshActor* Actor = P.Actor.Get();
    if (!Actor || !P.AppliedMesh.IsValid() || !CanEdit(Actor->GetLevel()) || Actor->GetActorGuid() != P.Guid ||
        Actor->GetActorLabel() != P.Label || Actor->GetAttachParentActor() || Actor->IsLockLocation() ||
        Actor->Tags != P.Tags || Actor->IsHidden() != P.bHidden ||
        !Actor->GetActorTransform().Equals(P.Applied) || Actor->GetActorEnableCollision() != P.bAppliedCollision)
        return false;
    auto* Component = Actor->GetStaticMeshComponent();
    if (!Component || Component->GetStaticMesh() != P.AppliedMesh.Get() || Component->GetNumMaterials() != P.Materials.Num())
        return false;
    if (Actor->GetComponents().Num() != P.Components.Num() || Component->OverrideMaterials.Num() != P.Overrides.Num())
        return false;
    for (const auto& Part : P.Components)
        if (!Part.IsValid() || !Actor->GetComponents().Contains(Part.Get())) return false;
    for (int32 I = 0; I < P.Overrides.Num(); ++I)
        if (P.Overrides[I].IsStale() || P.Overrides[I].Get() != Component->OverrideMaterials[I].Get()) return false;
    for (int32 I = 0; I < P.Materials.Num(); ++I)
        if (P.Materials[I].IsStale() || P.Materials[I].Get() != Component->GetMaterial(I)) return false;
    TArray<AActor*> Attached;
    Actor->GetAttachedActors(Attached);
    return Attached.IsEmpty();
}
}

bool StudioPlacementUnchanged()
{
    return Operations::Last && Operations::SnapshotMatches(*Operations::Last);
}

void ForgetStudioPlacement()
{
    Operations::Last.Reset();
}

bool UndoStudioPlacement(FString& OutError)
{
    using namespace Operations;
    if (!Last || !SnapshotMatches(*Last))
        return Fail(OutError, TEXT("The actor or level changed. Inspect the placement in the editor."));
    auto* Actor = Last->Actor.Get();
    FScopedTransaction Undo(NSLOCTEXT("NexusLink", "Inverse", "Restore previous Nexus placement"));
    Actor->GetLevel()->Modify();
    Actor->Modify();
    if (Last->bReplacement)
    {
        UStaticMeshComponent* Component = Actor->GetStaticMeshComponent();
        Component->Modify();
        if (!Last->OriginalMesh.IsValid() || !Component->SetStaticMesh(Last->OriginalMesh.Get()))
            return Fail(OutError, TEXT("Could not restore the previous mesh."));
        Actor->SetActorTransform(Last->Initial);
        Actor->SetActorEnableCollision(Last->bInitiallyCollides);
        Actor->MarkPackageDirty();
        if (!Actor->GetActorTransform().Equals(Last->Initial) ||
            Actor->GetActorEnableCollision() != Last->bInitiallyCollides || Component->GetStaticMesh() != Last->OriginalMesh.Get())
            return Fail(OutError, TEXT("The original actor could only be partially restored. Inspect the level."));
    }
    else if (!Actor->GetWorld()->EditorDestroyActor(Actor, true))
        return Fail(OutError, TEXT("Could not remove the new actor."));
    Last.Reset();
    return true;
}

bool ApplyStudioPlan(const FJsonObject& Plan, const TArray<UObject*>& Assets, AActor* Selected,
                     TArray<UObject*>& OutAdditionalAssets, FString& OutReport, FString& OutError)
{
    using namespace Operations;
    check(IsInGameThread());
    Last.Reset();
    UStaticMesh* Mesh = nullptr;
    const FString Root = TEXT("/Game/Nexus/Imports/");
    const FString JobId = Plan.GetStringField(TEXT("id"));
    const FString JobDigits = JobId.Replace(TEXT("-"), TEXT(""));
    for (UObject* Object : Assets)
    {
        if (!IsValid(Object)) return Fail(OutError, TEXT("Import returned an unavailable object."));
        const FString Path = Object->GetOutermost()->GetName();
        if (!Path.StartsWith(Root + JobDigits + TEXT("/"), ESearchCase::CaseSensitive))
            return Fail(OutError, TEXT("An object is outside this job's new folder. Inspect it in the editor."));
        if (UStaticMesh* Candidate = Cast<UStaticMesh>(Object))
        {
            if (Mesh) return Fail(OutError, TEXT("Multiple meshes returned. Inspect them without automatic placement."));
            Mesh = Candidate;
        }
    }
    auto* Tools = GEditor ? GEditor->GetEditorSubsystem<UStaticMeshEditorSubsystem>() : nullptr;
    UWorld* World = GEditor ? GEditor->GetEditorWorldContext().World() : nullptr;
    ULevel* Level = World ? World->GetCurrentLevel() : nullptr;
    const FString Placement = Plan.GetStringField(TEXT("placement"));
    if (!Mesh || !Tools || !IsValid(Level) || GEditor->PlayWorld ||
        (Placement != TEXT("none") && !CanEdit(Level)))
        return Fail(OutError, TEXT("The current level or static mesh is unavailable."));
    const FString Folder = FPackageName::GetLongPackagePath(Mesh->GetOutermost()->GetName());
    const FString Target = Plan.GetStringField(TEXT("target"));
    const FString Shot = Plan.GetStringField(TEXT("shot"));
    const bool bReplace = Placement == TEXT("replace");
    const bool bSurface = Placement == TEXT("surface");
    if ((bReplace || bSurface) && (!IsValid(Selected) || Selected->GetLevel() != Level))
        return Fail(OutError, TEXT("The selected surface or subject has changed."));
    TWeakObjectPtr<AActor> Context = Selected;
    const FTransform Original = IsValid(Selected) ? Selected->GetActorTransform() : FTransform::Identity;

    const Recipe::Profile Profile = Target == TEXT("vr") ? Recipe::Profile::VR :
        Target == TEXT("mobile") ? Recipe::Profile::Mobile : Recipe::Profile::Desktop;
    bool bEligible = DoesPlatformSupportNanite(GMaxRHIShaderPlatform, true) &&
        !IsForwardShadingEnabled(GMaxRHIShaderPlatform) && Mesh->GetStaticMaterials().Num() > 0;
    for (const FStaticMaterial& Slot : Mesh->GetStaticMaterials())
    {
        UMaterialInterface* Material = Slot.MaterialInterface;
        bEligible &= Material && (Material->GetBlendMode() == BLEND_Opaque || Material->GetBlendMode() == BLEND_Masked);
    }
    const Recipe::Budget Budget = Recipe::Limits(Profile, bEligible);
    if (Profile == Recipe::Profile::Desktop && !bEligible)
        OutReport += TEXT("Nanite unavailable for this renderer or material. Using three conventional LODs.\n");
    if (!ConfigureMaterials(Mesh, Plan, Folder, OutAdditionalAssets, OutReport, OutError) ||
        !PrepareGeometry(Mesh, Tools, Budget, Plan, OutReport, OutError)) return false;
    ProfileAssets(Mesh, Assets, Budget, OutReport);
    if (Placement == TEXT("none"))
    {
        OutReport += TEXT("Content Browser only. No level edits.");
        return true;
    }
    if (!CanEdit(Level) || ((bReplace || bSurface) && (!Context.IsValid() || Context->GetLevel() != Level ||
        !Context->GetActorTransform().Equals(Original))))
        return Fail(OutError, TEXT("The placement target changed during mesh preparation."));

    AStaticMeshActor* Subject = nullptr;
    const double Yaw = Plan.GetIntegerField(TEXT("yaw"));
    const FRotator Facing(0, Yaw, 0);
    FVector Position = FVector::ZeroVector;
    if (bSurface)
    {
        const FBox Box = Selected->GetComponentsBoundingBox(true);
        if (!Box.IsValid) return Fail(OutError, TEXT("The selected surface has no visible bounds."));
        const FVector Vertical(0, 0, Box.GetExtent().Z + 100.);
        FHitResult Hit;
        // Never use a hit on an occluder as a substitute for the selected actor.
        if (!World->LineTraceSingleByChannel(Hit, Box.GetCenter() + Vertical, Box.GetCenter() - Vertical,
            ECC_Visibility, FCollisionQueryParams(SCENE_QUERY_STAT(NexusSurface), true)) ||
            Hit.GetActor() != Selected || Hit.ImpactNormal.Z < .6)
            return Fail(OutError, TEXT("Select an unobstructed, gently sloping surface with visibility collision."));
        const FBox Local = Mesh->GetBoundingBox();
        const FVector Foot(Local.GetCenter().X, Local.GetCenter().Y, Local.Min.Z);
        Position = Hit.ImpactPoint - Facing.RotateVector(Foot);
    }
    if (bReplace)
    {
        Subject = Cast<AStaticMeshActor>(Selected);
        if (!Subject || Subject->GetClass() != AStaticMeshActor::StaticClass() || Subject->IsLockLocation() ||
            Subject->GetAttachParentActor() || !Subject->GetStaticMeshComponent() ||
            !Subject->GetStaticMeshComponent()->GetStaticMesh())
            return Fail(OutError, TEXT("Select one unlocked, unparented StaticMeshActor to replace."));
        TArray<AActor*> Attached;
        Subject->GetAttachedActors(Attached);
        if (Attached.Num()) return Fail(OutError, TEXT("A replacement cannot move attached actors."));
        auto* Component = Subject->GetStaticMeshComponent();
        UStaticMesh* Old = Component->GetStaticMesh();
        // Explicit overrides can be identical to the old default, yet still mask a new material.
        // Check every populated override, including any stale slot outside the visible range.
        for (int32 I = 0; I < Component->OverrideMaterials.Num(); ++I)
        {
            if (!Component->OverrideMaterials[I]) continue;
            if (!Old->GetStaticMaterials().IsValidIndex(I) || !Mesh->GetStaticMaterials().IsValidIndex(I) ||
                Old->GetStaticMaterials()[I].MaterialSlotName.IsNone() ||
                Old->GetStaticMaterials()[I].MaterialSlotName != Mesh->GetStaticMaterials()[I].MaterialSlotName)
                return Fail(OutError, TEXT("An existing material override has no matching slot. Review it manually."));
            const int32 Slot = Plan.GetIntegerField(TEXT("slot"));
            if (Plan.GetIntegerField(TEXT("roughness")) >= 0 && (Slot == -1 || Slot == I))
                return Fail(OutError, TEXT("An actor override would mask the approved material edit."));
        }
        if (Old->IsCompiling())
            return Fail(OutError, TEXT("The selected mesh is still compiling. Wait for it to finish and review again."));
    }
    FScopedTransaction Change(NSLOCTEXT("NexusLink", "StudioPlacement", "Apply Nexus Link placement"));
    Level->Modify();
    auto Record = MakeUnique<FPlacement>();
    Record->bReplacement = bReplace;
    if (!bReplace)
    {
        FActorSpawnParameters Spawn;
        Spawn.OverrideLevel = Level;
        Spawn.ObjectFlags |= RF_Transactional;
        Spawn.SpawnCollisionHandlingOverride = ESpawnActorCollisionHandlingMethod::AlwaysSpawn;
        Subject = World->SpawnActor<AStaticMeshActor>(Position, Facing, Spawn);
        if (!IsValid(Subject)) return Fail(OutError, TEXT("The level rejected the new actor."));
        Subject->SetActorLabel(Plan.GetStringField(TEXT("name")));
    }
    Subject->Modify();
    auto* Component = Subject->GetStaticMeshComponent();
    Component->Modify();
    Record->Initial = Subject->GetActorTransform();
    Record->bInitiallyCollides = Subject->GetActorEnableCollision();
    if (bReplace) Record->OriginalMesh.Reset(Component->GetStaticMesh());
    if (!Component->SetStaticMesh(Mesh) || Component->GetStaticMesh() != Mesh)
    {
        if (!bReplace) World->EditorDestroyActor(Subject, true);
        return Fail(OutError, TEXT("The actor did not accept the mesh."));
    }
    if (bReplace && Yaw != 0.0)
    {
        Subject->AddActorWorldRotation(Facing);
        if (!Subject->GetActorQuat().Equals(Facing.Quaternion() * Record->Initial.GetRotation(), 0.0001))
        {
            Component->SetStaticMesh(Record->OriginalMesh.Get());
            Subject->SetActorTransform(Record->Initial);
            return Fail(OutError, TEXT("Rotation was rejected. Inspect the original actor."));
        }
    }
    if (Plan.GetStringField(TEXT("collision")) == TEXT("none")) Subject->SetActorEnableCollision(false);
    Subject->MarkPackageDirty();
    if (bReplace)
    {
        UStaticMesh* Previous = Record->OriginalMesh.Get();
        const int32 OldTris = Previous->GetNumTriangles(0);
        const int32 NewTris = Mesh->GetNumTriangles(0);
        OutReport += FString::Printf(TEXT("Replacement LOD0 triangles %d to %d, slots %d to %d, mesh resources %.2f to %.2f MiB.\n"),
            OldTris, NewTris, Previous->GetStaticMaterials().Num(), Mesh->GetStaticMaterials().Num(),
            Previous->GetResourceSizeBytes(EResourceSizeMode::Exclusive) / 1048576.,
            Mesh->GetResourceSizeBytes(EResourceSizeMode::Exclusive) / 1048576.);
        if (Plan.GetStringField(TEXT("collision")) != TEXT("none") && !Subject->GetActorEnableCollision())
            OutReport += TEXT("Collision geometry built. The selected actor still has collision disabled.\n");
    }
    Record->Tags = Subject->Tags;
    Record->bHidden = Subject->IsHidden();
    for (auto* Part : Subject->GetComponents()) Record->Components.Add(Part);
    for (const auto& Override : Component->OverrideMaterials) Record->Overrides.Add(Override.Get());
    Record->Actor = Subject;
    Record->Guid = Subject->GetActorGuid();
    Record->Label = Subject->GetActorLabel();
    Record->Applied = Subject->GetActorTransform();
    Record->AppliedMesh = Mesh;
    Record->bAppliedCollision = Subject->GetActorEnableCollision();
    for (int32 I = 0; I < Component->GetNumMaterials(); ++I) Record->Materials.Add(Component->GetMaterial(I));
    Last = MoveTemp(Record);
    OutAdditionalAssets.Add(Subject);
    OutReport += FString::Printf(TEXT("%s | yaw %.1f deg | actor %s\n"),
        *Placement, Subject->GetActorRotation().Yaw, *Subject->GetActorGuid().ToString(EGuidFormats::Digits));
    if (Shot != TEXT("none"))
    {
        if (!CreateReviewShot(Subject, Folder, Shot == TEXT("turntable"), OutAdditionalAssets, OutError))
        {
            OutReport += TEXT("Placement completed. The sequence failed. Inspect the level before saving.");
            return false;
        }
        OutReport += FString::Printf(TEXT("%s: 6 s at 24 fps, 35 mm camera. Undo placement leaves the review shot."), *Shot);
    }
    return true;
}
}
