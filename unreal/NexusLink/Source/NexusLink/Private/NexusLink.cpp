#include "CoreMinimal.h"

#include "NexusGlb.h"
#include "NexusPolicy.h"
#include "NexusStudio.h"
#include "NexusStudioToolset.h"
#include "ToolsetRegistry/UToolsetRegistry.h"
#include "AssetRegistry/AssetData.h"
#include "Containers/Ticker.h"
#include "ContentBrowserModule.h"
#include "DesktopPlatformModule.h"
#include "Editor.h"
#include "Editor/EditorEngine.h"
#include "Engine/Level.h"
#include "Engine/StaticMesh.h"
#include "Engine/World.h"
#include "Framework/Application/SlateApplication.h"
#include "Framework/Commands/UIAction.h"
#include "Framework/Notifications/NotificationManager.h"
#include "GameFramework/Actor.h"
#include "HAL/FileManager.h"
#include "IContentBrowserSingleton.h"
#include "IDesktopPlatform.h"
#include "InterchangeManager.h"
#include "LevelUtils.h"
#include "Misc/FileHelper.h"
#include "Misc/MessageDialog.h"
#include "Misc/Paths.h"
#include "Modules/ModuleManager.h"
#include "ScopedTransaction.h"
#include "Serialization/Archive.h"
#include "Subsystems/EditorActorSubsystem.h"
#include "Textures/SlateIcon.h"
#include "ToolMenus.h"
#include "ToolMenuSection.h"
#include "Widgets/Notifications/SNotificationList.h"

#define LOCTEXT_NAMESPACE "NexusLink"
DEFINE_LOG_CATEGORY_STATIC(LogNexusLink, Log, All);

namespace NexusLink
{
static FNexusImportSummary LastImport;
}

FNexusImportSummary UNexusStudioToolset::GetLastImportSummary()
{
    check(IsInGameThread());
    return NexusLink::LastImport;
}

namespace NexusLink
{
static const TCHAR* ImportRoot = TEXT("/Game/Nexus/Imports/");

static void Alert(const FString& Text)
{
    FMessageDialog::Open(EAppMsgType::Ok, FText::FromString(Text), LOCTEXT("Title", "Nexus Link"));
}

static bool Approve(const FString& Text)
{
    return FMessageDialog::Open(EAppMsgType::YesNo, EAppReturnType::No, FText::FromString(Text)) == EAppReturnType::Yes;
}

static void Notify(const FString& Text)
{
    UE_LOG(LogNexusLink, Display, TEXT("%s"), *Text);
    FNotificationInfo Info(FText::FromString(Text));
    Info.ExpireDuration = 8.0f;
    FSlateNotificationManager::Get().AddNotification(Info);
}

static ULevel* CurrentLevel()
{
    if (!GEditor || GEditor->PlayWorld)
    {
        return nullptr;
    }
    UWorld* World = GEditor->GetEditorWorldContext().World();
    return IsValid(World) && World->WorldType == EWorldType::Editor ? World->GetCurrentLevel() : nullptr;
}

static UStaticMesh* SelectedMesh()
{
    TArray<FAssetData> Selection;
    FModuleManager::LoadModuleChecked<FContentBrowserModule>(TEXT("ContentBrowser")).Get().GetSelectedAssets(Selection);
    if (Selection.Num() != 1 || !Selection[0].PackageName.ToString().StartsWith(ImportRoot))
    {
        return nullptr;
    }
    return Cast<UStaticMesh>(Selection[0].GetAsset());
}

static void PlaceMesh()
{
    if (Studio::IsBusy() || LastImport.State == TEXT("importing"))
    {
        Alert(TEXT("Complete and close the current review or import before placing another mesh."));
        return;
    }
    TWeakObjectPtr<UStaticMesh> Mesh = SelectedMesh();
    TWeakObjectPtr<ULevel> Level = CurrentLevel();
    if (!Mesh.IsValid() || !Level.IsValid() || FLevelUtils::IsLevelLocked(Level.Get()) || !FLevelUtils::IsLevelVisible(Level.Get()))
    {
        Alert(TEXT("Select one static mesh under /Game/Nexus/Imports in the Content Browser. Use a visible, unlocked editor level outside Play mode."));
        return;
    }
    const FString MeshPath = Mesh->GetPathName();
    const FString LevelPath = Level->GetPathName();
    if (!Approve(FString::Printf(TEXT("Place one actor at world origin (0, 0, 0) with zero rotation?\n\n%s\nLevel: %s\n\nNo ground snap or overlap test. The level will remain unsaved."), *MeshPath, *LevelPath)))
    {
        return;
    }

    // Re-read the selection and destination after the modal dialog.
    UEditorActorSubsystem* Actors = GEditor ? GEditor->GetEditorSubsystem<UEditorActorSubsystem>() : nullptr;
    if (!Actors || Studio::IsBusy() || SelectedMesh() != Mesh.Get() || !Mesh.IsValid() || Mesh->GetPathName() != MeshPath ||
        !Level.IsValid() || CurrentLevel() != Level.Get() || Level->GetPathName() != LevelPath ||
        FLevelUtils::IsLevelLocked(Level.Get()) || !FLevelUtils::IsLevelVisible(Level.Get()))
    {
        Alert(TEXT("The selection or level changed. Review placement again."));
        return;
    }

    AActor* Created = nullptr;
    {
        FScopedTransaction Transaction(LOCTEXT("PlaceTx", "Place Nexus Link mesh"));
        Level->Modify();
        Created = Actors->SpawnActorFromObject(Mesh.Get(), FVector::ZeroVector, FRotator::ZeroRotator, false);
        if (!Created)
        {
            Transaction.Cancel();
        }
    }
    if (Created)
    {
        UE_LOG(LogNexusLink, Display, TEXT("Placed %s"), *Created->GetPathName());
        Notify(TEXT("Actor placed. Use Edit > Undo to undo placement. The import is separate."));
    }
    else
    {
        Alert(TEXT("Unreal could not place an actor. Check the Output Log."));
    }
}
}

class FNexusLinkModule final : public IModuleInterface
{
    FDelegateHandle StartupHandle;
    FTSTicker::FDelegateHandle CompletionHandle;

public:
    void StartupModule() override
    {
        NexusLink::Studio::Start();
        UToolsetRegistry::RegisterToolsetClass(UNexusStudioToolset::StaticClass());
        StartupHandle = UToolMenus::RegisterStartupCallback(
            FSimpleMulticastDelegate::FDelegate::CreateRaw(this, &FNexusLinkModule::RegisterMenus));
    }

    void ShutdownModule() override
    {
        NexusLink::Studio::Stop();
        if (CompletionHandle.IsValid())
        {
            FTSTicker::RemoveTicker(CompletionHandle);
        }
        if (UToolsetRegistry::IsAvailable())
        {
            UToolsetRegistry::UnregisterToolsetClass(UNexusStudioToolset::StaticClass());
        }
        UToolMenus::UnRegisterStartupCallback(StartupHandle);
        UToolMenus::UnregisterOwner(this);
    }

private:
    void RegisterMenus()
    {
        FToolMenuOwnerScoped Owner(this);
        UToolMenu* Menu = UToolMenus::Get()->ExtendMenu(TEXT("LevelEditor.MainMenu.Tools"));
        FToolMenuSection& Section = Menu->AddSection(TEXT("NexusLink"), LOCTEXT("Section", "Nexus Link"));
        Section.AddMenuEntry(TEXT("NexusLinkStudio"), LOCTEXT("Studio", "3D Studio review..."),
            LOCTEXT("StudioTip", "Open the current request, comparison or save receipt."),
            FSlateIcon(), FUIAction(FExecuteAction::CreateStatic(&NexusLink::Studio::Open)));
        Section.AddMenuEntry(TEXT("NexusLinkImport"), LOCTEXT("Import", "Import 3D Studio GLB..."),
            LOCTEXT("ImportTip", "Review and import a saved GLB into a new Content Browser folder."),
            FSlateIcon(), FUIAction(FExecuteAction::CreateRaw(this, &FNexusLinkModule::Import)));
        Section.AddMenuEntry(TEXT("NexusLinkPlace"), LOCTEXT("Place", "Place selected mesh at origin..."),
            LOCTEXT("PlaceTip", "Review the selected imported static mesh and current level before placement."),
            FSlateIcon(), FUIAction(FExecuteAction::CreateStatic(&NexusLink::PlaceMesh)));
    }

    void Import()
    {
        using namespace NexusLink;
        if (CompletionHandle.IsValid() || Studio::IsBusy() || !CurrentLevel())
        {
            Alert(TEXT("Wait for any Nexus import to finish and open a level outside Play mode."));
            return;
        }
        IDesktopPlatform* Desktop = FDesktopPlatformModule::Get();
        if (!Desktop)
        {
            Alert(TEXT("The desktop file chooser is unavailable."));
            return;
        }
        TArray<FString> Paths;
        if (!Desktop->OpenFileDialog(FSlateApplication::Get().FindBestParentWindowHandleForDialogs(nullptr),
            TEXT("Choose a saved 3D Studio GLB"), FPaths::ProjectDir(), TEXT(""), TEXT("Binary glTF (*.glb)|*.glb"), 0, Paths) ||
            Paths.Num() != 1)
        {
            return;
        }
        const FString Source = FPaths::ConvertRelativePathToFull(Paths[0]);
        if (!FPaths::GetExtension(Source).Equals(TEXT("glb"), ESearchCase::IgnoreCase) || Source.StartsWith(TEXT("//")))
        {
            Alert(TEXT("Choose a local .glb file."));
            return;
        }
        IFileManager& Files = IFileManager::Get();
        TArray<uint8> Bytes;
        {
            TUniquePtr<FArchive> Reader(Files.CreateFileReader(*Source));
            const int64 Size = Reader ? Reader->TotalSize() : 0;
            if (Size < 32 || Size > MaxBytes)
            {
                Alert(TEXT("Choose a readable GLB between 32 bytes and 64 MiB."));
                return;
            }
            Bytes.SetNumUninitialized(static_cast<int32>(Size));
            Reader->Serialize(Bytes.GetData(), Size);
            if (Reader->IsError())
            {
                Alert(TEXT("Failed to read the selected file."));
                return;
            }
        }

        FReview Review;
        const FString Problem = CheckGlb(Bytes, Review);
        if (!Problem.IsEmpty())
        {
            Alert(Problem);
            return;
        }
        const FString Id = FGuid::NewGuid().ToString(EGuidFormats::Digits);
        const FString Destination = FString(ImportRoot) + Id;
        const FString Folder = FPaths::ConvertRelativePathToFull(FPaths::Combine(FPaths::ProjectSavedDir(), TEXT("NexusLink/Sources"), Id));
        const FString Snapshot = FPaths::Combine(Folder, TEXT("Source.glb"));
        const FString Prompt = FString::Printf(
            TEXT("Import this trusted GLB with the project's Interchange defaults?\n\n%s\n%d bytes, %d source meshes, %d embedded images\n\nContent folder\n%s\n\nKeep a local source copy for Unreal\n%s\n\nThis will not place actors, replace assets or save packages."),
            *Source, Bytes.Num(), Review.Meshes, Review.Images, *Destination, *Snapshot);
        if (!Approve(Prompt))
        {
            return;
        }
        if (!CurrentLevel() || CompletionHandle.IsValid() || Studio::IsBusy())
        {
            Alert(TEXT("The Editor state changed. Review the import again."));
            return;
        }
        if (Files.DirectoryExists(*Folder) || !Files.MakeDirectory(*Folder, true) ||
            !FFileHelper::SaveArrayToFile(TArrayView64<const uint8>(Bytes.GetData(), Bytes.Num()), *Snapshot, &Files, FILEWRITE_NoReplaceExisting))
        {
            Alert(TEXT("Could not create the reviewed source copy. Import stopped."));
            return;
        }
        LastImport = FNexusImportSummary();
        LastImport.State = TEXT("importing");
        UInterchangeManager& Manager = UInterchangeManager::GetInterchangeManager();
        UInterchangeSourceData* Input = UInterchangeManager::CreateSourceData(Snapshot);
        if (!Input || !Manager.CanTranslateSourceData(Input, false))
        {
            LastImport.State = TEXT("translator_unavailable");
            Alert(TEXT("No compatible translator was found. Check the Interchange plugins. The reviewed source copy was retained."));
            return;
        }

        FImportAssetParameters Options;
        Options.bIsAutomated = true;
        Options.bFollowRedirectors = false;
        Options.bReplaceExisting = false;
        Options.bRunSynchronous = false;
        const double Deadline = FPlatformTime::Seconds() + 600;
        const auto Result = Manager.ImportAssetAsync(Destination, Input, Options);
        UE_LOG(LogNexusLink, Display, TEXT("Import requested for %s"), *Destination);

        // A removable game-thread callback keeps the result alive, handles immediate completion
        // and prevents a late UI callback after module shutdown. Never block the editor on Wait.
        CompletionHandle = FTSTicker::GetCoreTicker().AddTicker(TEXT("NexusLinkImport"), 0.2f,
            [this, Result, Destination, Deadline](float)
            {
                if (!NexusLink::Policy::WithinWindow(FPlatformTime::Seconds(), Deadline))
                {
                    CompletionHandle.Reset();
                    NexusLink::LastImport.State = TEXT("unknown");
                    NexusLink::Notify(TEXT("Import timed out. Inspect the Content Browser and Interchange log before trying again."));
                    return false;
                }
                using EStatus = decltype(Result->GetStatus());
                const auto Status = Result->GetStatus();
                if (Status == EStatus::InProgress)
                {
                    return true;
                }
                CompletionHandle.Reset();
                if (Status != EStatus::Done)
                {
                    NexusLink::LastImport.State = TEXT("failed_to_start");
                    NexusLink::Notify(TEXT("Import did not start. Check the Interchange log."));
                    return false;
                }
                TArray<UObject*> Assets;
                for (UObject* Object : Result->GetImportedObjects())
                {
                    if (IsValid(Object))
                    {
                        UE_LOG(LogNexusLink, Display, TEXT("%s returned %s (%s)"), *Destination, *Object->GetPathName(), *Object->GetClass()->GetName());
                        if (Object->IsAsset())
                        {
                            Assets.Add(Object);
                            if (Object->IsA<UStaticMesh>())
                            {
                                ++NexusLink::LastImport.StaticMeshCount;
                            }
                        }
                    }
                }
                NexusLink::LastImport.AssetCount = Assets.Num();
                NexusLink::LastImport.State = Assets.Num() ? TEXT("review_required") : TEXT("empty");
                if (GEditor && !GEditor->PlayWorld && Assets.Num())
                {
                    GEditor->SyncBrowserToObjects(Assets, true);
                }
                NexusLink::Notify(FString::Printf(TEXT("Interchange returned %d assets. Review LogNexusLink and Interchange messages before saving."), Assets.Num()));
                return false;
            });
    }
};

IMPLEMENT_MODULE(FNexusLinkModule, NexusLink)
#undef LOCTEXT_NAMESPACE
