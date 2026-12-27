#pragma once

#include "CoreMinimal.h"
#include "ToolsetRegistry/ToolsetDefinition.h"
#include "NexusStudioToolset.generated.h"

/** Session-local summary. Contains no project, actor, file or package names. */
USTRUCT()
struct FNexusImportSummary
{
    GENERATED_BODY()

    /** idle, importing, translator_unavailable, failed_to_start, empty, unknown or review_required. */
    UPROPERTY()
    FString State = TEXT("idle");

    /** Number of returned asset objects. Partial results may need attention. */
    UPROPERTY()
    int32 AssetCount = 0;

    /** Number of returned static meshes. Does not attest to mesh quality. */
    UPROPERTY()
    int32 StaticMeshCount = 0;
};

/** Review proposals and local studio status. Project writes require artist input. */
UCLASS(BlueprintType, Hidden)
class UNexusStudioToolset final : public UToolsetDefinition
{
    GENERATED_BODY()
public:
    /** Return a JSON snapshot of the connected editor, its level, selection and session token. */
    UFUNCTION(meta=(AICallable, AIAccessMode="Read"), Category="Nexus Link")
    static FString GetStudioStatus();

    /** Queue a validated local Gateway job for artist review. Acceptance is not permission to apply.
     * @param JobId Lowercase UUID of an existing Gateway handoff. File paths are never accepted.
     */
    UFUNCTION(meta=(AICallable, AIAccessMode="Write"), Category="Nexus Link")
    static FString SubmitStudioJob(const FString& JobId);

    /** Report the most recent local import state and counts. Never use these as a save receipt. */
    UFUNCTION(meta=(AICallable, AIAccessMode="Read"), Category="Nexus Link")
    static FNexusImportSummary GetLastImportSummary();
};
