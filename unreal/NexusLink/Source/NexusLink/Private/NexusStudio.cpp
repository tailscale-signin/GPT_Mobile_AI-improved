#include "NexusStudio.h"

#include "NexusInbox.h"
#include "NexusOperations.h"
#include "NexusPolicy.h"
#include "NexusReview.h"
#include "NexusStudioToolset.h"
#include "AssetRegistry/AssetData.h"
#include "AssetRegistry/AssetRegistryModule.h"
#include "AssetRegistry/IAssetRegistry.h"
#include "Async/Async.h"
#include "Async/Future.h"
#include "Components/StaticMeshComponent.h"
#include "Containers/Ticker.h"
#include "Editor.h"
#include "Editor/EditorEngine.h"
#include "Engine/Level.h"
#include "Engine/StaticMesh.h"
#include "Engine/StaticMeshActor.h"
#include "Engine/World.h"
#include "FileHelpers.h"
#include "HAL/FileManager.h"
#include "InterchangeManager.h"
#include "InterchangeResult.h"
#include "InterchangeResultsContainer.h"
#include "LevelUtils.h"
#include "Misc/App.h"
#include "Misc/EngineVersion.h"
#include "Misc/FileHelper.h"
#include "Misc/MessageDialog.h"
#include "Modules/ModuleManager.h"
#include "Misc/PackageName.h"
#include "Misc/Paths.h"
#include "Selection.h"
#include "Subsystems/EditorActorSubsystem.h"
#include "UObject/Package.h"

DEFINE_LOG_CATEGORY_STATIC(LogNexusStudio, Log, All);

namespace NexusLink::Studio
{
static FString PublicName(FString Name)
{
    Name = Name.Left(128);
    for (int32 I = 0; I < Name.Len(); ++I)
    {
        if (Name[I] < 32 || Name[I] == '/' || Name[I] == '\\' || Name[I] == ':') Name[I] = '_';
    }
    return Name;
}

struct FBinding
{
    TWeakObjectPtr<ULevel> Level;
    TWeakObjectPtr<AActor> Actor;
    FString Project;
    FString Map;
    FString Selection;
    FString Token;
    FString Fingerprint;

    void Refresh()
    {
        UEditorActorSubsystem* Subsystem = GEditor ? GEditor->GetEditorSubsystem<UEditorActorSubsystem>() : nullptr;
        UWorld* World = Subsystem && !GEditor->PlayWorld ? GEditor->GetEditorWorldContext().World() : nullptr;
        ULevel* Current = IsValid(World) && World->WorldType == EWorldType::Editor ? World->GetCurrentLevel() : nullptr;
        if (!IsValid(Current))
        {
            *this = FBinding();
            return;
        }
        TArray<AActor*> Selected = Subsystem->GetSelectedLevelActors();
        AActor* Single = Selected.Num() == 1 && IsValid(Selected[0]) ? Selected[0] : nullptr;
        TArray<FString> Identities;
        for (AActor* Candidate : Selected)
        {
            if (!IsValid(Candidate)) continue;
            FString Identity = Candidate->GetActorGuid().ToString() + Candidate->GetPathName() +
                Candidate->GetActorTransform().ToString() + Candidate->GetActorLabel(false);
            if (const auto* Static = Cast<AStaticMeshActor>(Candidate); Static && Static->GetStaticMeshComponent())
            {
                Identity += GetPathNameSafe(Static->GetStaticMeshComponent()->GetStaticMesh());
                Identity += Static->GetStaticMeshComponent()->GetComponentTransform().ToString();
            }
            Identities.Add(MoveTemp(Identity));
        }
        Identities.Sort();
        const FString Key = FPaths::GetProjectFilePath() + Current->GetPathName() + FString::Join(Identities, TEXT("|"));
        if (Token.IsEmpty() || Level.Get() != Current || Actor.Get() != Single || !Fingerprint.Equals(Key, ESearchCase::CaseSensitive))
        {
            Token = FGuid::NewGuid().ToString(EGuidFormats::DigitsLower);
            Fingerprint = Key;
        }
        Level = Current;
        Actor = Single;
        Project = PublicName(FApp::GetProjectName());
        Map = PublicName(FPackageName::GetShortName(Current->GetPackage()->GetName()));
        Selection = Single ? PublicName(Single->GetActorLabel(false)) : FString();
        if (Single && Selection.IsEmpty()) Selection = PublicName(Single->GetName());
    }

    bool Allows(const FJsonObject& Plan) const
    {
        if (!Level.IsValid() || !Token.Equals(Plan.GetStringField(TEXT("session")), ESearchCase::CaseSensitive)) return false;
        const FString Placement = Plan.GetStringField(TEXT("placement"));
        if (Placement == TEXT("none")) return Plan.GetStringField(TEXT("shot")) == TEXT("none");
        if (!FLevelUtils::IsLevelVisible(Level.Get()) || FLevelUtils::IsLevelLocked(Level.Get())) return false;
        if (Placement == TEXT("origin")) return true;
        if (!Actor.IsValid() || Actor->GetLevel() != Level.Get() || FLevelUtils::IsLevelLocked(Actor.Get())) return false;
        return Placement != TEXT("replace") || Actor->IsA<AStaticMeshActor>();
    }
};

enum class EPhase : uint8 { Reading, Pending, Importing, Rendering, Finished };

struct FJob
{
    FString Id;
    TSharedPtr<FJsonObject> Plan;
    TArray<uint8> Original;
    uint64 ReviewSerial = 0;
    FBinding Scope;
    FString Destination;
    TFuture<Inbox::FPayload> Read;
    Inbox::FPayload Source;
    TFunction<bool()> Poll;
    EPhase Phase = EPhase::Reading;
    double Deadline = 0;
    TSharedPtr<FStudioFrames> Frames;
    bool bBefore = false;
    bool bAfter = false;
    bool bSaved = false;
    bool bCanUndo = false;
    bool bCanSave = false;
    bool bApplying = false;
    FString State;
    FString Message;
    FString Report;
    FString PendingReceipt;
    int32 Retries = 0;
    TMap<FString, TWeakObjectPtr<UPackage>> Packages;
    struct FOutput
    {
        TWeakObjectPtr<UObject> Object;
        TWeakObjectPtr<UPackage> Package;
        FString Path;
    };
    TArray<FOutput> Outputs;

    bool WantsFrames() const { return Plan->GetBoolField(TEXT("capture")); }
    bool ChangesScene() const { return Plan->GetStringField(TEXT("placement")) != TEXT("none"); }

    void WriteReceipt()
    {
        if (PendingReceipt.IsEmpty()) return;
        if (Inbox::Publish(Id, PendingReceipt))
        {
            PendingReceipt.Reset();
            return;
        }
        if (++Retries >= 5)
        {
            UE_LOG(LogNexusStudio, Warning, TEXT("Gateway receipt unavailable for %s. Do not replay this job."), *Id);
            PendingReceipt.Reset();
        }
    }

    void Record(const FString& Next, const FString& Text)
    {
        State = Next;
        Message = Text;
        const auto Output = MakeShared<FJsonObject>();
        Output->SetStringField(TEXT("id"), Id);
        Output->SetStringField(TEXT("state"), State);
        Output->SetNumberField(TEXT("offset"), Plan->GetIntegerField(TEXT("bytes")));
        Output->SetStringField(TEXT("message"), Message.Left(400));
        Output->SetStringField(TEXT("report"), Report.Left(1800));
        Output->SetBoolField(TEXT("before"), bBefore);
        Output->SetBoolField(TEXT("after"), bAfter);
        Output->SetBoolField(TEXT("saved"), bSaved);
        PendingReceipt = Inbox::Encode(Output);
        Retries = 0;
        WriteReceipt();
    }

    bool Track(UObject* Object)
    {
        if (!IsValid(Object)) return false;
        UPackage* Package = Object->GetPackage();
        if (!IsValid(Package)) return false;
        const FString Name = Package->GetName();
        if (AActor* Changed = Cast<AActor>(Object))
        {
            if (Changed->GetLevel() != Scope.Level.Get() || !Name.StartsWith(TEXT("/Game/"))) return false;
        }
        else if (!Object->IsAsset() || !Name.StartsWith(Destination + TEXT("/"))) return false;
        Packages.Add(Name, Package);
        FOutput& Entry = Outputs.AddDefaulted_GetRef();
        Entry.Object = Object;
        Entry.Package = Package;
        Entry.Path = Object->GetPathName();
        UE_LOG(LogNexusStudio, Display, TEXT("Job %s returned %s (%s)"), *Id, *Object->GetPathName(), *Object->GetClass()->GetName());
        return true;
    }

    bool ResolvePackages(TArray<UPackage*>& List) const
    {
        if (Packages.IsEmpty() || !Scope.Level.IsValid() || !GEditor || GEditor->PlayWorld ||
            !Scope.Level->GetWorld() || Scope.Level->GetWorld() != GEditor->GetEditorWorldContext().World()) return false;
        if (ChangesScene() && (Scope.Level->GetWorld()->GetCurrentLevel() != Scope.Level.Get() ||
            FLevelUtils::IsLevelLocked(Scope.Level.Get()) || !FLevelUtils::IsLevelVisible(Scope.Level.Get()))) return false;
        for (const auto& Pair : Packages)
        {
            UPackage* Package = Pair.Value.Get();
            if (!Package || !Package->GetName().Equals(Pair.Key, ESearchCase::CaseSensitive) || !FPackageName::IsValidLongPackageName(Pair.Key)) return false;
            List.Add(Package);
        }
        for (const auto& Entry : Outputs)
        {
            UObject* Object = Entry.Object.Get();
            if (!Object || !Entry.Package.IsValid() || Entry.Package.Get() != Object->GetPackage() ||
                !List.Contains(Entry.Package.Get()) || !Object->GetPathName().Equals(Entry.Path, ESearchCase::CaseSensitive)) return false;
        }
        if (ChangesScene() && !StudioPlacementUnchanged()) return false;
        return true;
    }
};

static FBinding Active;
static TUniquePtr<FJob> Job;
static FReviewWindow ReviewWindow;
static FTSTicker::FDelegateHandle TickHandle;
static FDelegateHandle SelectionHandle;
static TOptional<EReviewAction> Action;
static bool bRunning = false;

static void Draw()
{
    if (!Job) return;
    const FJsonObject& Plan = *Job->Plan;
    FReviewState UI;
    UI.bPending = Job->Phase == EPhase::Pending;
    UI.Deadline = Job->Deadline;
    UI.bBusy = Job->Phase == EPhase::Importing || Job->Phase == EPhase::Rendering;
    UI.bUndo = Job->bCanUndo && !UI.bBusy;
    UI.bSave = Job->bCanSave && !UI.bBusy;
    UI.bError = Job->State == TEXT("failed") || Job->State == TEXT("unknown") || Job->State == TEXT("declined");
    UI.Frames = Job->Frames;
    if (UI.bPending) UI.Preview = Job->Source.Review.Preview;
    UI.Project = Job->Scope.Project + TEXT("    /    ") + Job->Scope.Map;
    UI.Status = Job->State.ToUpper() + TEXT("    /    ") + Job->Id.Left(8).ToUpper();
    UI.Heading = UI.bPending ? TEXT("Allow this import once?") : Job->Message;
    UI.Report = Job->Report;
    const FString Name = Plan.GetStringField(TEXT("name"));
    const FString Placement = Plan.GetStringField(TEXT("placement"));
    const FString Shot = Plan.GetStringField(TEXT("shot"));
    const FString Target = Plan.GetStringField(TEXT("target"));
    const int32 Slot = Plan.GetIntegerField(TEXT("slot"));
    const int32 Roughness = Plan.GetIntegerField(TEXT("roughness"));
    auto Row = [&UI](const FString& Title, const FString& Value) { UI.Rows.Emplace(Title, Value); };
    Row(TEXT("3D Studio"), FString::Printf(TEXT("%s.glb   /   %.2f MiB   /   %d meshes   /   %d images"),
        *Name, Plan.GetNumberField(TEXT("bytes")) / 1048576.0, Job->Source.Review.Meshes, Job->Source.Review.Images));
    Row(TEXT("Source mesh"), FString::Printf(TEXT("%d triangles   /   %d vertices"),
        Job->Source.Review.Triangles, Job->Source.Review.Vertices));
    Row(TEXT("Destination"), Job->Destination);
    Row(TEXT("Geometry"), Target == TEXT("desktop") ? TEXT("Desktop   /   Nanite if eligible, otherwise 3 LODs") :
        Target == TEXT("mobile") ? TEXT("Mobile   /   4 LODs, 1K texture cap") : TEXT("VR   /   3 LODs, 2K texture cap"));
    Row(TEXT("Scale & collision"), FString::Printf(TEXT("%d cm   /   %s"), Plan.GetIntegerField(TEXT("heightCm")), *Plan.GetStringField(TEXT("collision"))));
    Row(TEXT("Materials"), Roughness < 0 ? FString(TEXT("Preserve source roughness")) :
        FString::Printf(TEXT("Roughness %d%%   /   %s"), Roughness, Slot < 0 ? TEXT("all slots") : *FString::Printf(TEXT("slot %d"), Slot)));
    FString PlacementText = Placement == TEXT("replace") ? TEXT("Swap mesh on ") + Job->Scope.Selection :
        Placement == TEXT("surface") ? TEXT("Place on ") + Job->Scope.Selection :
        Placement == TEXT("origin") ? FString(TEXT("Place at world origin")) : FString(TEXT("Content Browser only"));
    if (Job->ChangesScene()) PlacementText += FString::Printf(TEXT("   /   yaw %d°"), Plan.GetIntegerField(TEXT("yaw")));
    Row(TEXT("Placement"), PlacementText);
    Row(TEXT("Cinema"), Shot == TEXT("none") ? FString(TEXT("No shot")) : Shot + TEXT("   /   6 s at 24 fps, new camera and sequence"));
    Row(TEXT("Send to Studio"), Job->WantsFrames() ?
        TEXT("Two scene images from this viewport pose, fixed 35 mm lens and exposure. The paired device can retrieve both.") :
        TEXT("Receipt only. Frame capture is off."));
    Row(TEXT("SHA-256"), Plan.GetStringField(TEXT("sha256")));
    UI.Details = UI.bPending ?
        TEXT("Only approve a file you trust. Interchange uses a retained source copy under Saved/NexusLink/Sources. No automatic save or asset overwrite. Changing the level or selection expires this request.") :
        UI.bBusy ? TEXT("Interchange and editor processing continue if this window is hidden.") :
        TEXT("Check the Output Log and Content Browser for individual assets. A save always requires a separate review.");
    if (Job->Retries >= 5) UI.Details += TEXT(" Gateway receipt delivery failed. Do not send this job again.");
    const FString Id = Job->Id;
    const uint64 Serial = ++Job->ReviewSerial;
    ReviewWindow.Show(UI, [Id, Serial](EReviewAction Selected)
    {
        if (!bRunning || !Job || Job->Id != Id || Job->ReviewSerial != Serial || Job->bApplying) return;
        // A dismissal or decline in the same tick can withdraw a queued approval.
        if (!Action.IsSet() || Selected == EReviewAction::Close || Selected == EReviewAction::Decline) Action = Selected;
    });
}

static void Finish(const FString& State, const FString& Message, bool bShow = true)
{
    Job->Source.Bytes.Empty();
    Job->Original.Empty();
    Job->Phase = EPhase::Finished;
    Job->Record(State, Message);
    if (bShow) Draw();
    else ReviewWindow.Close();
}

static void SaveReviewed()
{
    TArray<UPackage*> Packages;
    if (!Job->bCanSave || !Job->ResolvePackages(Packages))
    {
        Job->bCanSave = false;
        Job->Message = TEXT("The reviewed packages changed. Inspect and save them in Unreal.");
        Draw();
        return;
    }
    TArray<FString> Names;
    Job->Packages.GetKeys(Names);
    Names.Sort();
    const FString Prompt = TEXT("Save these packages only?\n\n") + FString::Join(Names, TEXT("\n")) +
        TEXT("\n\nUnreal saves entire packages, including other edits in any listed map. Check the names before continuing.");
    if (FMessageDialog::Open(EAppMsgType::YesNo, EAppReturnType::No, FText::FromString(Prompt)) != EAppReturnType::Yes) return;
    Packages.Reset();
    if (!Job->ResolvePackages(Packages))
    {
        Job->bCanSave = false;
        Job->Message = TEXT("The result changed during confirmation. No packages were saved.");
        Draw();
        return;
    }
    Job->bCanUndo = false; // A partial disk write cannot be undone through a world transaction.
    bool bSaved = UEditorLoadingAndSavingUtils::SavePackages(Packages, true);
    for (const auto& Entry : Job->Packages)
    {
        bSaved &= Entry.Value.IsValid() && !Entry.Value->IsDirty() &&
            Entry.Value->GetName() == Entry.Key && FPackageName::DoesPackageExist(Entry.Key);
    }
    Job->bSaved = bSaved;
    Job->bCanSave = !bSaved;
    Finish(bSaved ? TEXT("saved") : TEXT("review"), bSaved ? TEXT("Reviewed packages saved.") :
        TEXT("Save incomplete. Inspect the affected packages before trying again."));
}

static void UndoReviewed()
{
    if (!Job->bCanUndo) return;
    FString Error;
    TArray<UPackage*> Packages;
    if (!Job->ResolvePackages(Packages) || !UndoStudioPlacement(Error))
    {
        Job->Message = Error.IsEmpty() ? TEXT("The reviewed placement has changed. Check the level.") : Error;
        Draw();
        return;
    }
    Job->bCanUndo = false;
    Job->bCanSave = false;
    Job->bSaved = false;
    Finish(TEXT("undone"), TEXT("Placement undone. Imported assets remain in the Content Browser."));
}

static void Returned(const TArray<UObject*>& Objects, UInterchangeResultsContainer* Results)
{
    TArray<UObject*> Assets;
    bool bOutside = false;
    for (UObject* Object : Objects)
    {
        if (!IsValid(Object) || !Object->IsAsset()) continue;
        if (Object->GetPackage()->GetName().StartsWith(Job->Destination + TEXT("/")) && Job->Track(Object))
            Assets.Add(Object);
        else bOutside = true;
    }
    bool bError = false;
    int32 Warnings = 0;
    if (Results)
    {
        for (UInterchangeResult* Item : Results->GetResults())
        {
            if (!Item) continue;
            bError |= Item->GetResultType() == EInterchangeResultType::Error;
            if (Item->GetResultType() == EInterchangeResultType::Warning) ++Warnings;
        }
    }
    Job->Report = FString::Printf(TEXT("%d imported assets, %d Interchange warnings.\n"), Assets.Num(), Warnings);
    if (bOutside || bError || Assets.IsEmpty())
    {
        Finish(TEXT("failed"), TEXT("Import incomplete. Inspect Interchange and any partial assets. No placement attempted."));
        return;
    }
    // Import may outlive the map, actor or selection. Never retarget a plan to a different level.
    Active.Refresh();
    if (!Active.Allows(*Job->Plan) || !Policy::WithinWindow(FPlatformTime::Seconds(), Job->Deadline) ||
        !Inbox::Approved(Job->Id))
    {
        Finish(TEXT("failed"), TEXT("Target or approval changed during import. Assets remain unsaved. No placement attempted."));
        return;
    }

    FString Error;
    TArray<UObject*> Additional;
    const bool bApplied = ApplyStudioPlan(*Job->Plan, Assets, Job->Scope.Actor.Get(), Additional, Job->Report, Error);
    bool bScoped = true;
    for (UObject* Output : Additional) bScoped &= Job->Track(Output);
    if (GEditor && !GEditor->PlayWorld) GEditor->SyncBrowserToObjects(Assets, true);
    if (!bApplied)
    {
        Job->bCanUndo = Additional.ContainsByPredicate([](UObject* Output)
        {
            return IsValid(Output) && Output->IsA<AStaticMeshActor>();
        });
        Finish(TEXT("failed"), Error.IsEmpty() ? FString(TEXT("Plan failed. Inspect partial outputs in the Editor.")) : Error);
        return;
    }
    Job->bCanSave = bScoped;
    Job->bCanUndo = Job->ChangesScene();
    if (!bScoped) Job->Report += TEXT("Save manually in Unreal. One or more outputs lack a persistent project package.\n");
    if (Job->WantsFrames() && Job->bBefore)
    {
        // Allow components and render state to update over intervening editor frames.
        Job->Phase = EPhase::Rendering;
        Job->Deadline = FPlatformTime::Seconds() + 0.65;
        Job->Record(TEXT("importing"), TEXT("Preparing the matching scene view."));
        return;
    }
    Finish(TEXT("review"), TEXT("Review the unsaved result."));
}

static void ApproveJob()
{
    Active.Refresh();
    if (!Active.Allows(*Job->Plan))
    {
        Finish(TEXT("declined"), TEXT("The editor target changed. Refresh the selection in 3D Studio."));
        return;
    }
    auto& Registry = FModuleManager::LoadModuleChecked<FAssetRegistryModule>(TEXT("AssetRegistry")).Get();
    TArray<FAssetData> Existing;
    Registry.GetAssetsByPath(FName(*Job->Destination), Existing, true, false);
    if (!Existing.IsEmpty() ||
        IFileManager::Get().DirectoryExists(*FPackageName::LongPackageNameToFilename(Job->Destination)))
    {
        Finish(TEXT("failed"), TEXT("The import folder already exists. Send a new revision."));
        return;
    }
    if (!Policy::WithinWindow(FPlatformTime::Seconds(), Job->Deadline))
    {
        Finish(TEXT("declined"), TEXT("Review expired before approval. Send a new plan."));
        return;
    }
    if (!Inbox::Claim(Job->Id, Job->Original))
    {
        if (Inbox::Cancelled(Job->Id)) Finish(TEXT("cancelled"), TEXT("Request cancelled."), false);
        else Finish(TEXT("unknown"), TEXT("Approval could not be recorded. Inspect this job before retrying."));
        return;
    }
    Job->Phase = EPhase::Importing;
    Job->Record(TEXT("importing"), TEXT("Preparing the approved revision."));
    Draw();

    // Import the exact bytes verified by the worker. Never reopen the Gateway input after approval.
    const FString Folder = FPaths::ConvertRelativePathToFull(FPaths::Combine(FPaths::ProjectSavedDir(), TEXT("NexusLink/Sources"), Job->Id));
    const FString Source = Folder / (TEXT("SM_") + Job->Plan->GetStringField(TEXT("name")) + TEXT(".glb"));
    IFileManager& Files = IFileManager::Get();
    if (Files.DirectoryExists(*Folder) || !Files.MakeDirectory(*Folder, true) ||
        !FFileHelper::SaveArrayToFile(TArrayView64<const uint8>(Job->Source.Bytes.GetData(), Job->Source.Bytes.Num()),
            *Source, &Files, FILEWRITE_NoReplaceExisting))
    {
        Finish(TEXT("failed"), TEXT("The reviewed source copy could not be created."));
        return;
    }
    Job->Source.Bytes.Empty();
    UInterchangeManager& Manager = UInterchangeManager::GetInterchangeManager();
    UInterchangeSourceData* Input = UInterchangeManager::CreateSourceData(Source);
    if (!Input || !Manager.CanTranslateSourceData(Input, false))
    {
        Finish(TEXT("failed"), TEXT("Check the Interchange glTF translator and project settings."));
        return;
    }

    Active.Refresh();
    if (!Active.Allows(*Job->Plan) || !Inbox::Approved(Job->Id))
    {
        Finish(TEXT("failed"), TEXT("The target or approved handoff changed. No capture or import attempted."));
        return;
    }
    if (Job->WantsFrames())
    {
        Job->Frames = MakeShared<FStudioFrames>();
        Job->bBefore = Job->Frames->Lock() && Job->Frames->Capture(Job->Scope.Level->GetWorld(), Job->Id, true);
        if (!Job->bBefore)
        {
            Finish(TEXT("failed"), TEXT("Could not capture the original scene. Focus a level viewport or turn off frame return."));
            return;
        }
    }

    Active.Refresh();
    if (!Active.Allows(*Job->Plan) || !Inbox::Approved(Job->Id))
    {
        Finish(TEXT("failed"), TEXT("The editor target or approved handoff changed before import."));
        return;
    }
    FImportAssetParameters Options;
    Options.bIsAutomated = true;
    Options.bFollowRedirectors = false;
    Options.bReplaceExisting = false;
    Options.bRunSynchronous = false;
    Job->Deadline = FPlatformTime::Seconds() + 600;
    const auto Result = Manager.ImportAssetAsync(Job->Destination, Input, Options);
    Job->Record(TEXT("importing"), TEXT("Interchange is importing the reviewed file."));
    Job->Poll = [Result]()
    {
        using EStatus = decltype(Result->GetStatus());
        const auto Status = Result->GetStatus();
        if (Status == EStatus::InProgress) return false;
        if (Status == EStatus::Done)
            Returned(Result->GetImportedObjects(), Result->GetResults());
        else
            Finish(TEXT("failed"), TEXT("Interchange could not start. Inspect the Editor log."));
        return true;
    };
}

static bool Tick(float)
{
    if (!bRunning || !Job || Job->bApplying) return true;
    TGuardValue<bool> Guard(Job->bApplying, true);
    Job->WriteReceipt();
    const double Now = FPlatformTime::Seconds();
    const auto Requested = Action.Get(EReviewAction::None);
    Action.Reset();
    if (Requested == EReviewAction::Close)
    {
        ReviewWindow.Close();
        if (Job->Phase == EPhase::Pending) Finish(TEXT("declined"), TEXT("The artist closed this request."), false);
        return true;
    }
    if (Job->Phase == EPhase::Finished)
    {
        if (Requested == EReviewAction::Save) SaveReviewed();
        if (Requested == EReviewAction::Undo) UndoReviewed();
        return true;
    }
    if (Job->Phase == EPhase::Reading)
    {
        if (!Job->Read.IsReady()) return true;
        Job->Source = Job->Read.Consume();
        if (Inbox::Cancelled(Job->Id))
        {
            Finish(TEXT("cancelled"), TEXT("The transfer was cancelled or removed during file verification."), false);
            return true;
        }
        if (!Job->Source.Error.IsEmpty())
        {
            Finish(TEXT("failed"), Job->Source.Error, false);
            return true;
        }
        Job->Phase = EPhase::Pending;
    }
    if (Job->Phase == EPhase::Pending)
    {
        Active.Refresh();
        const auto Decision = Policy::Review(Inbox::Cancelled(Job->Id), Requested == EReviewAction::Decline,
            !Policy::WithinWindow(Now, Job->Deadline), Active.Allows(*Job->Plan), Requested == EReviewAction::Approve);
        switch (Decision)
        {
        case Policy::Decision::Cancel: Finish(TEXT("cancelled"), TEXT("Cancelled by 3D Studio."), false); break;
        case Policy::Decision::Decline: Finish(TEXT("declined"), TEXT("The artist declined the request."), false); break;
        case Policy::Decision::Expire: Finish(TEXT("declined"), TEXT("Review expired. Refresh the level and selection in 3D Studio.")); break;
        case Policy::Decision::Approve: ApproveJob(); break;
        case Policy::Decision::Wait: if (!ReviewWindow.IsOpen()) Draw(); break;
        }
        return true;
    }
    if (Job->Phase == EPhase::Importing)
    {
        if (!Policy::WithinWindow(Now, Job->Deadline))
        {
            // Leave Interchange's operation alone. Drop continuation so late completion
            // cannot trigger a scene change after the artist sees an uncertain result.
            Job->Poll = nullptr;
            Finish(TEXT("unknown"), TEXT("Import timed out. Check the Content Browser before submitting another job."));
        }
        else if (Job->Poll && Job->Poll()) Job->Poll = nullptr;
        return true;
    }
    if (Job->Phase == EPhase::Rendering && Now >= Job->Deadline)
    {
        const auto* Level = Job->Scope.Level.Get();
        const bool bSameLevel = Level && Level->GetWorld() && GEditor && !GEditor->PlayWorld &&
            Level->GetWorld() == GEditor->GetEditorWorldContext().World() && Level->GetWorld()->GetCurrentLevel() == Level;
        if (Policy::CanCapture(Now, Job->Deadline, Inbox::Approved(Job->Id), bSameLevel,
            !Job->ChangesScene() || StudioPlacementUnchanged()))
            Job->bAfter = Job->Frames->Capture(Level->GetWorld(), Job->Id, false);
        if (!Job->bAfter) Job->Report += TEXT("The matching second frame was unavailable. Check the result in Unreal.\n");
        Finish(TEXT("review"), TEXT("Review the unsaved result."));
    }
    return true;
}

bool IsBusy()
{
    return Job && (Job->Phase != EPhase::Finished || Job->bApplying || ReviewWindow.IsOpen() || !Job->PendingReceipt.IsEmpty());
}

void Open()
{
    if (!Job || Job->Phase == EPhase::Reading)
    {
        FMessageDialog::Open(EAppMsgType::Ok, FText::FromString(Job ?
            TEXT("Checking the incoming 3D Studio file.") :
            TEXT("Start Unreal MCP on this PC and connect to the signed Windows Gateway from 3D Studio. Incoming jobs require approval here.")));
        return;
    }
    Draw();
}

void Start()
{
    bRunning = true;
    SelectionHandle = USelection::SelectionChangedEvent.AddLambda([](UObject* Selection)
    {
        if (GEditor && Selection == GEditor->GetSelectedActors()) Active.Token.Reset();
    });
    TickHandle = FTSTicker::GetCoreTicker().AddTicker(TEXT("NexusStudio"), 0.2f, &Tick);
}

void Stop()
{
    bRunning = false;
    USelection::SelectionChangedEvent.Remove(SelectionHandle);
    FTSTicker::RemoveTicker(TickHandle);
    ReviewWindow.Close();
    if (Job)
    {
        if (Job->Read.IsValid()) Job->Read.Wait();
        if (Job->Phase == EPhase::Reading || Job->Phase == EPhase::Pending)
            Job->Record(TEXT("declined"), TEXT("Editor closed before approval."));
        else if (Job->Phase != EPhase::Finished)
            Job->Record(TEXT("unknown"), TEXT("Editor closed during processing. Inspect project before retrying."));
        Job->WriteReceipt();
    }
    Job.Reset();
    ForgetStudioPlacement();
    Action.Reset();
    Active = FBinding();
}
}

FString UNexusStudioToolset::GetStudioStatus()
{
    using namespace NexusLink::Studio;
    if (!IsInGameThread() || !bRunning) return TEXT("{\"online\":false}");
    Active.Refresh();
    if (Active.Token.IsEmpty()) return TEXT("{\"online\":false}");
    auto Result = MakeShared<FJsonObject>();
    Result->SetBoolField(TEXT("online"), true);
    Result->SetStringField(TEXT("project"), Active.Project);
    Result->SetStringField(TEXT("level"), Active.Map);
    Result->SetStringField(TEXT("selection"), Active.Selection);
    Result->SetStringField(TEXT("session"), Active.Token);
    Result->SetStringField(TEXT("engine"), FEngineVersion::Current().ToString(EVersionComponent::Minor));
    return NexusLink::Inbox::Encode(Result);
}

FString UNexusStudioToolset::SubmitStudioJob(const FString& JobId)
{
    using namespace NexusLink;
    using namespace NexusLink::Studio;
    if (!IsInGameThread() || !bRunning || !Inbox::IsJobId(JobId))
        return TEXT("{\"accepted\":false,\"message\":\"Invalid job or unavailable Editor.\"}");
    if (Job && Job->Id == JobId) return TEXT("{\"accepted\":true}");
    if (IsBusy() || GetLastImportSummary().State == TEXT("importing")) return TEXT("{\"accepted\":false,\"message\":\"Finish the active Nexus Link review first.\"}");
    Active.Refresh();
    TArray<uint8> Original;
    const auto Plan = Inbox::ReadRequest(JobId, Active.Token, Original);
    if (!Plan.IsValid() || !Active.Allows(*Plan) || Inbox::Cancelled(JobId))
        return TEXT("{\"accepted\":false,\"message\":\"Check the handoff, active level and selection. Refresh the plan.\"}");

    Action.Reset();
    ForgetStudioPlacement();
    Job = MakeUnique<FJob>();
    Job->Original = MoveTemp(Original);
    Job->Deadline = FPlatformTime::Seconds() + 600;
    Job->Id = JobId;
    Job->Plan = Plan;
    Job->Scope = Active;
    Job->Destination = TEXT("/Game/Nexus/Imports/") + JobId.Replace(TEXT("-"), TEXT(""));
    Job->Record(TEXT("pending"), TEXT("Review the request in Unreal Editor."));
    const FString Hash = Plan->GetStringField(TEXT("sha256"));
    const int32 Size = Plan->GetIntegerField(TEXT("bytes"));
    Job->Read = Async(EAsyncExecution::ThreadPool, [JobId, Hash, Size]()
    {
        return Inbox::ReadSource(JobId, Hash, Size);
    });
    return TEXT("{\"accepted\":true}");
}
