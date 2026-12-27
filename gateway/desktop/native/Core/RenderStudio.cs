using System.Text.Json.Nodes;

namespace Gateway.Desktop.Core;

/// <summary>Local engine receipts determine which tools and results can be used.</summary>
internal static class RenderStudio
{
    internal sealed record Tool(string Id, string Group, string Title)
    {
        public override string ToString() => Title;
        public bool UsesFaces => Id is "generate" or "lod" or "remesh";
        public bool UsesCycles => Id is "render" or "turntable";
        public bool UsesSize => UsesCycles || Id is "generate" or "bake";
        public string[] Sizes => Id == "turntable" ? ["512", "1024"] : ["512", "1024", "2048"];

        public JsonObject Request(string? path, int faces, int size, string device, int frames, int samples)
        {
            var request = new JsonObject
            {
                ["action"] = "submit", ["operation"] = Id, ["id"] = Guid.NewGuid().ToString("D")
            };
            if (Id == "smoke") return request;
            if (string.IsNullOrWhiteSpace(path) || !path.EndsWith(Id == "generate" ? ".png" : ".glb", StringComparison.OrdinalIgnoreCase))
                throw new InvalidOperationException("Select a compatible file on this PC.");
            var options = new JsonObject();
            request["path"] = path;
            request["options"] = options;
            if (UsesSize && !Sizes.Contains(size.ToString()))
                throw new InvalidOperationException("Choose a supported output size.");
            if (Id == "generate")
            {
                request["faces"] = faces;
                request["texture_size"] = size;
                request["seed"] = 42;
            }
            if (Id is "lod" or "remesh") options["targetTriangles"] = faces;
            if (UsesCycles || Id == "bake") options["size"] = size;
            if (UsesCycles)
            {
                options["device"] = device;
                options["samples"] = samples;
                if (Id == "turntable") options["frames"] = frames;
            }
            return request;
        }
    }

    internal static readonly Tool[] Tools =
    [
        new("generate", "Create", "PNG to textured GLB"), new("smoke", "Create", "GPU test · sample mug"),
        new("render", "Render", "Still image · PNG"), new("turntable", "Render", "Turntable · PNG frames in ZIP"),
        new("lod", "Edit", "Reduce triangles"), new("remesh", "Edit", "Retopologize"), new("bake", "Edit", "UV unwrap and bake"),
        new("obj", "Export", "OBJ + materials in ZIP"), new("fbx", "Export", "FBX"), new("blend", "Export", "Blender project"),
        new("stl", "Export", "STL"), new("3mf", "Export", "3MF"), new("usdz", "Export", "USDZ")
    ];

    internal static Tool[] Available(JsonObject engines)
    {
        if (engines.Number("schemaVersion") != 1 || engines["operations"] is not JsonArray operations)
            throw new InvalidOperationException("Update Gateway and check the 3D engines again.");
        var supported = operations.Select(item => item?.ToString()).ToHashSet();
        return Tools.Where(tool => supported.Contains(tool.Id) && (tool.Id switch
        {
            "generate" => engines.Flag("comfyui") && engines.Flag("qualified"),
            "smoke" => engines.Flag("comfyui"),
            _ => engines.Flag("blender")
        })).ToArray();
    }

    internal static string[] ImageModels(JsonObject status)
    {
        if (status.Text("state") != "ready" || status.Text("mode") is not ("managed" or "external")) return [];
        return status.Array("models").OfType<JsonValue>().Select(value => value.TryGetValue<string>(out var model)
            ? model.Trim() : "").Where(model => model.Length > 0).Distinct().ToArray();
    }

    internal static string Hardware(JsonObject engine)
    {
        var details = new List<string>();
        if (engine.Text("device", "") is { Length: > 0 } device) details.Add(device);
        if (engine.Number("freeVramMiB") is >= 0 and double free && double.IsFinite(free))
            details.Add($"{free / 1024:N1} GiB VRAM free");
        return string.Join("  ·  ", details);
    }

    internal static bool Pending(JsonObject? job) => job.Text("status") is "queued" or "running";
    internal static bool CanSave(JsonObject? job) => job.Text("status") == "completed" && job.Array("artifacts").Count == 1;
    internal static bool CanForget(JsonObject? job) => job.Text("status") is "completed" or "cancelled" or "failed";
    internal static double? Progress(JsonObject? job) => job.Number("progress") is >= 0 and <= 100 and double value
        && (value < 100 || job.Text("status") == "completed") ? value : null;
}
