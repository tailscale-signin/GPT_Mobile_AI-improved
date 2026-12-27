using System.Buffers.Binary;
using System.Security.Cryptography;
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

    internal static bool WatchRenderer(JsonObject status) =>
        status.Text("state") == "waiting" && status.Text("mode") is "managed" or "external";

    internal static DateTimeOffset? Expiry(JsonObject? job) =>
        job.Number("expires") is >= 0 and < 253402300800 and double seconds
            ? DateTimeOffset.FromUnixTimeSeconds((long)seconds) : null;

    internal static JsonObject[] ReadJobs(JsonObject response)
    {
        if (response["jobs"] is not JsonArray list)
            throw new InvalidOperationException("Job status unavailable. Check engines and jobs to reconnect.");
        var ids = new HashSet<string>();
        var rows = new List<JsonObject>();
        foreach (var item in list)
        {
            if (item is not JsonObject row || !Guid.TryParseExact(row.Text("id"), "D", out _) ||
                !ids.Add(row.Text("id")) || (!Pending(row) && !CanForget(row)))
                throw new InvalidOperationException("Incomplete job list. Check engines and jobs to reconnect.");
            rows.Add(row);
        }
        return rows.ToArray();
    }

    internal static string? Selection(JsonObject[] rows, string? focus, bool initial)
    {
        if (focus == null && initial) return rows.FirstOrDefault()?.Text("id");
        return rows.Any(row => row.Text("id") == focus) ? focus : null;
    }

    // Preview only an explicitly saved PNG from the selected job. A second read
    // of a replaced file must not change the pixels displayed for that receipt.
    internal static bool MatchesPreview(JsonObject? job, byte[] data)
    {
        if (!CanSave(job) || job.Text("operation") != "render") return false;
        var file = job.Array("artifacts")[0];
        return file.Text("name") == "preview.png" && file.Text("mime") == "image/png" &&
            file.Number("bytes") == data.Length && data.Length >= 24 &&
            data.AsSpan().StartsWith(new byte[] { 137, 80, 78, 71, 13, 10, 26, 10, 0, 0, 0, 13, 73, 72, 68, 82 }) &&
            BinaryPrimitives.ReadUInt32BigEndian(data.AsSpan(16)) is > 0 and <= 2048 &&
            BinaryPrimitives.ReadUInt32BigEndian(data.AsSpan(20)) is > 0 and <= 2048 &&
            string.Equals(Convert.ToHexString(SHA256.HashData(data)), file.Text("sha256"), StringComparison.OrdinalIgnoreCase);
    }

    internal static bool Pending(JsonObject? job) => job.Text("status") is "queued" or "running";
    internal static bool CanSave(JsonObject? job) => job.Text("status") == "completed" &&
        job.Array("artifacts") is [JsonObject file] && file.Text("name", "").Length > 0 &&
        file.Number("bytes") is > 0 and <= 96 * 1048576 && file.Text("sha256") is { Length: 64 } hash &&
        hash.All(char.IsAsciiHexDigit) && Expiry(job) > DateTimeOffset.UtcNow;
    internal static bool CanForget(JsonObject? job) => job.Text("status") is "completed" or "cancelled" or "failed";
    internal static double? Progress(JsonObject? job) => job.Number("progress") is >= 0 and <= 100 and double value
        && (value < 100 || job.Text("status") == "completed") ? value : null;
}
