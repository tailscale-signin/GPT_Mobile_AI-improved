using System.Buffers.Binary;
using System.IO;
using System.IO.Compression;
using System.Security.Cryptography;
using System.Text.Json.Nodes;

namespace Gateway.Desktop.Core;

/// <summary>Local engine receipts determine which tools and results can be used.</summary>
internal static class RenderStudio
{
    internal enum Quality { Quick, Balanced, Detail }
    internal sealed record Output(int Faces = 20000, int Size = 1024, int Frames = 24, int Samples = 16, string Device = "auto");

    internal sealed record Tool(string Id, string Group, string Title)
    {
        public override string ToString() => Title;
        public bool UsesFaces => Id is "generate" or "lod" or "remesh";
        public bool UsesCycles => Id is "render" or "turntable";
        public bool UsesSize => UsesCycles || Id is "generate" or "bake";
        public string[] Sizes => Id == "turntable" ? ["512", "1024"] : ["512", "1024", "2048"];
        public bool HasPresets => UsesFaces || UsesSize;

        // A preset changes only this operation's quality settings. It never chooses a device.
        public Output Apply(Quality level, Output current)
        {
            var preset = level switch
            {
                Quality.Quick => new Output(3000, 512, 8, 4),
                Quality.Balanced => new Output(),
                Quality.Detail => new Output(100000, Id == "turntable" ? 1024 : 2048, 48, 32),
                _ => throw new ArgumentOutOfRangeException(nameof(level))
            };
            return current with
            {
                Faces = UsesFaces ? preset.Faces : current.Faces,
                Size = UsesSize ? preset.Size : current.Size,
                Frames = Id == "turntable" ? preset.Frames : current.Frames,
                Samples = UsesCycles ? preset.Samples : current.Samples
            };
        }

        public string Describe(Output output)
        {
            var details = new List<string>();
            if (UsesFaces) details.Add($"{output.Faces:N0} target " + (Id == "generate" ? "faces" : "triangles"));
            if (UsesSize) details.Add($"{output.Size} px" + (UsesCycles ? "" : " texture"));
            if (Id == "turntable") details.Add($"{output.Frames} frames");
            if (UsesCycles)
            {
                details.Add($"{output.Samples} samples");
                details.Add("Cycles " + (output.Device == "auto" ? "auto" : output.Device.ToUpperInvariant()));
            }
            return string.Join("   ·   ", details);
        }

        public JsonObject Request(string? path, Output output) =>
            Request(path, output.Faces, output.Size, output.Device, output.Frames, output.Samples);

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
        new("generate", "Create", "PNG to GLB"), new("smoke", "Create", "GPU test · sample mug"),
        new("render", "Render", "Still image · PNG"), new("turntable", "Render", "Turntable · PNG frames in ZIP"),
        new("lod", "Edit", "Reduce triangles"), new("remesh", "Edit", "Retopologize"), new("bake", "Edit", "UV unwrap and bake"),
        new("obj", "Export", "OBJ + materials in ZIP"), new("fbx", "Export", "FBX"), new("blend", "Export", "Blender project"),
        new("stl", "Export", "STL"), new("3mf", "Export", "3MF"), new("usdz", "Export", "USDZ")
    ];

    internal const string Trellis = "trellis_2_int8_convrot.safetensors";
    internal const string Hi3D = "hi3d-v1-fp16";
    internal const string Geometry = "kandinsky3d-geo";
    internal const string Refinement = "direct3d-v3-1.1-int8";

    internal static JsonObject[] MeshDownloads(JsonObject response) =>
        response.Number("schemaVersion") == 1 ? response.Array("catalog").OfType<JsonObject>()
            .Where(row => (row.Text("id") is Geometry or Refinement or Hi3D or Trellis) && row.Number("downloadGB") is > 0 and <= 100 &&
                           row.Text("state") is "available" or "paused" or "failed" or "installed" or "installing" or "pausing")
            .GroupBy(row => row.Text("id")).Where(g => g.Count() == 1).Select(g => g.Single()).ToArray() : [];

    internal sealed class MeshDownloadWatch
    {
        private int failures;
        private string? awaiting;
        public bool Active { get; private set; }
        public bool RefreshEngines { get; private set; }
        public int? Missed() => ++failures switch { 1 => 3, 2 => 6, _ => null };

        public void Expect(string id) => awaiting = id;
        public void StopWaiting() => awaiting = null;

        public JsonObject[] Receive(JsonObject data)
        {
            var rows = MeshDownloads(data);
            var requested = awaiting;
            if (rows.Length == 0 || requested == "all" && (rows.Length != 4 || rows.All(r => r.Text("state") == "available")) ||
                requested is not (null or "all") && !rows.Any(row => row.Text("id") == requested && row.Text("state") != "available"))
                throw new InvalidOperationException("Gateway could not confirm the download. Check the PC and refresh downloads.");
            awaiting = null;
            failures = 0;
            bool running = rows.Any(row => row.Text("state") is "installing" or "pausing");
            RefreshEngines = (Active || requested != null) && !running && rows.Any(MeshTested);
            Active = running;
            return rows;
        }
    }

    internal static bool MeshTested(JsonObject row) =>
        row.Text("state") == "installed" && row.Flag("verified") && row.Flag("generationVerified");

    internal static double? MeshFilePercent(JsonObject row)
    {
        var progress = row.Object("progress");
        return row.Text("state") == "installing" && progress.Text("phase") == "downloading" &&
            progress.Number("totalBytes") is > 0 and double total &&
            progress.Number("downloadedBytes") is >= 0 and double bytes && bytes <= total
            ? bytes / total * 100 : null;
    }

    internal static JsonObject[] MeshModels(JsonObject engines) =>
        engines.Array("models").OfType<JsonObject>().Where(row =>
            row.Text("id") is Geometry or Refinement or Hi3D || row.Text("id").EndsWith(".safetensors", StringComparison.OrdinalIgnoreCase)).ToArray();

    internal static Tool[] Available(JsonObject engines, string? model = null)
    {
        if (engines.Number("schemaVersion") != 1 || engines["operations"] is not JsonArray operations)
            throw new InvalidOperationException("Update Gateway and check the 3D engines again.");
        var supported = operations.Select(item => item?.ToString()).ToHashSet();
        var models = MeshModels(engines);
        var selected = models.FirstOrDefault(row => row.Text("id") == model);
        bool legacy = models.Length == 0 && model == null;
        bool testable = engines.Flag("comfyui") && (legacy || selected?.Flag("available") == true);
        return Tools.Where(tool => supported.Contains(tool.Id) && (tool.Id switch
        {
            "generate" => testable && engines.Flag("qualified") && (legacy || selected?.Flag("ready") == true),
            "smoke" => testable,
            _ => engines.Flag("blender")
        })).ToArray();
    }

    internal sealed record FluxOffer(string Id, string Name, string Size, string Memory, string State, bool Verified)
    {
        public override string ToString() => $"{Name} · {Size} GB";
        public string Action => State switch
        {
            "installed" when Verified => "Verified",
            "installed" => "Verify files",
            "installing" or "pausing" => "In progress",
            "failed" or "paused" => "Resume download",
            _ => "Download"
        };

        public bool CanInstall => State is "available" or "failed" or "paused" || State == "installed" && !Verified;
    }

    internal static FluxOffer[] FluxOffers(JsonObject status) =>
        status.Array("fluxCatalog").OfType<JsonObject>()
            .Where(row => row.Text("family") == "flux3" && row.Text("id").StartsWith("flux3-klein-", StringComparison.Ordinal)
                && row.Number("downloadGB") is > 0 and <= 1000 && row.Text("name", "").Length > 0)
            .Select(row => new FluxOffer(row.Text("id"), row.Text("name"), row.Text("downloadGB"),
                row.Text("memory"), row.Text("state"), row.Flag("verified")))
            .GroupBy(offer => offer.Id).Where(group => group.Count() == 1).Select(group => group.Single()).ToArray();

    internal static string[] ImageModels(JsonObject status)
    {
        if (status.Text("state") != "ready" || status.Text("mode") is not ("managed" or "external" or "tools")) return [];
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

    internal static string SavedFolder => Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile),
        "Documents", "NexusAI-3D");

    internal static bool MatchesSavedPath(JsonObject job, string path, string artifact)
    {
        var id = job.Text("id");
        var name = Path.GetFileName(path);
        return Guid.TryParseExact(id, "D", out _) && Path.IsPathFullyQualified(path) &&
            !path.StartsWith(@"\\", StringComparison.Ordinal) && !path.StartsWith("//", StringComparison.Ordinal) &&
            string.Equals(Path.GetDirectoryName(path), SavedFolder, StringComparison.OrdinalIgnoreCase) &&
            name.Length == 18 + artifact.Length && name.StartsWith(id[..8] + "-", StringComparison.OrdinalIgnoreCase) &&
            name.EndsWith("-" + artifact, StringComparison.OrdinalIgnoreCase) && name.Substring(9, 8).All(char.IsAsciiHexDigit);
    }

    // Prefill only. The user must still confirm a file in the picker, and the bridge checks it anew.
    internal static bool CanSuggestModel(JsonObject job, string path)
    {
        string? expected = job.Text("operation") switch
        {
            "generate" or "smoke" => "model.glb",
            "lod" or "remesh" or "bake" => job.Text("operation") + ".glb",
            _ => null
        };
        if (expected == null || !CanSave(job) || !MatchesSavedPath(job, path, expected)) return false;
        var file = job.Array("artifacts")[0];
        return file.Text("name") == expected && file.Text("mime") == "model/gltf-binary" && file.Number("bytes") <= 32 * 1048576;
    }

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

    // A missed status response can follow a successful submission. Only repeat the read,
    // retaining the intended selection until the first authoritative job list arrives.
    internal sealed class QueueWatch
    {
        public string? Submitted { get; set; }
        private int failures;
        public int? Missed() => ++failures switch { 1 => 4, 2 => 8, 3 => 16, _ => null };
        public void Restart() => failures = 0;
        public string? Received(JsonObject[] jobs, string? selected, bool initial)
        {
            var next = Selection(jobs, Submitted ?? selected, initial);
            Submitted = null;
            Restart();
            return next;
        }
    }

    // The desktop only plays frames from the exact archive saved for this job.
    // Keep the file open while checking and decoding it. Never unpack entries to disk.
    internal static T[] ReadTurntable<T>(JsonObject job, Stream input, Func<Stream, int, T> decode,
        CancellationToken cancellation = default)
    {
        const string unavailable = "The saved turntable could not be verified.";
        var metadata = job.Object("metadata");
        if (!CanSave(job) || job.Text("operation") != "turntable" ||
            metadata.Number("frames") is not (>= 8 and <= 48 and double frames) || frames != Math.Truncate(frames) ||
            metadata.Number("size") is not (>= 128 and <= 1024 and double size) || size != Math.Truncate(size))
            throw new InvalidDataException(unavailable);
        var file = job.Array("artifacts")[0];
        if (file.Text("name") != "turntable.zip" || file.Text("mime") != "application/zip" ||
            input.Length != file.Number("bytes") || input.Position != 0 ||
            !string.Equals(Convert.ToHexString(SHA256.HashData(input)), file.Text("sha256"), StringComparison.OrdinalIgnoreCase))
            throw new InvalidDataException(unavailable);
        input.Position = 0;
        using var archive = new ZipArchive(input, ZipArchiveMode.Read, leaveOpen: true);
        if (archive.Entries.Count != frames) throw new InvalidDataException(unavailable);
        var result = new T[(int)frames];
        var buffer = new byte[(int)(size * size * 4) + 1048576];
        for (int i = 0; i < result.Length; i++)
        {
            cancellation.ThrowIfCancellationRequested();
            var entry = archive.Entries[i];
            if (entry.FullName != $"frame-{i:000}.png" || entry.Length < 24 || entry.Length > buffer.Length ||
                entry.CompressedLength != entry.Length) throw new InvalidDataException(unavailable);
            using var stream = entry.Open();
            int length = (int)entry.Length;
            stream.ReadExactly(buffer.AsSpan(0, length));
            if (stream.ReadByte() != -1 || !PngHeader(buffer) ||
                BinaryPrimitives.ReadUInt32BigEndian(buffer.AsSpan(16)) != size ||
                BinaryPrimitives.ReadUInt32BigEndian(buffer.AsSpan(20)) != size)
                throw new InvalidDataException(unavailable);
            using var source = new MemoryStream(buffer, 0, length, writable: false);
            result[i] = decode(source, Math.Min((int)size, 384));
        }
        return result;
    }

    private static bool PngHeader(byte[] data) =>
        data.AsSpan().StartsWith(new byte[] { 137, 80, 78, 71, 13, 10, 26, 10, 0, 0, 0, 13, 73, 72, 68, 82 });

    // Preview only an explicitly saved PNG from the selected job. A second read
    // of a replaced file must not change the pixels displayed for that receipt.
    internal static bool MatchesPreview(JsonObject? job, byte[] data)
    {
        if (!CanSave(job) || job.Text("operation") != "render") return false;
        var file = job.Array("artifacts")[0];
        return file.Text("name") == "preview.png" && file.Text("mime") == "image/png" &&
            file.Number("bytes") == data.Length && data.Length >= 24 &&
            PngHeader(data) &&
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
