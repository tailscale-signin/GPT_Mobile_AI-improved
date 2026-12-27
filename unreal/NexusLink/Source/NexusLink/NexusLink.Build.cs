using UnrealBuildTool;

public class NexusLink : ModuleRules
{
    public NexusLink(ReadOnlyTargetRules Target) : base(Target)
    {
        PCHUsage = PCHUsageMode.UseExplicitOrSharedPCHs;
        PublicSystemLibraries.Add("bcrypt.lib");
        PrivateDependencyModuleNames.AddRange(new[]
        {
            "Core", "CoreUObject", "Engine", "Json", "Slate", "SlateCore", "InputCore",
            "UnrealEd", "ToolMenus", "DesktopPlatform", "AssetRegistry", "ContentBrowser",
            "LevelSequence", "MovieScene", "MovieSceneTracks", "CinematicCamera", "AssetTools",
            "StaticMeshEditor", "MeshDescription", "RenderCore", "RHI", "PhysicsCore", "ImageCore",
            "ToolsetRegistry", "ToolsetCore", "InterchangeCore", "InterchangeEngine"
        });
    }
}
