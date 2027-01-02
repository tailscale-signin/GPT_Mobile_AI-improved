using Gateway.Desktop.Core;
using System.Buffers.Binary;
using System.IO.Compression;
using System.Security.Cryptography;
using System.Text.Json.Nodes;

internal static class RenderStudioTests
{
    internal static void Run(Action<bool, string> check)
    {
        var observation = JsonNode.Parse("""
            {"schemaVersion":1,"comfyui":true,"blender":true,"qualified":false,
             "operations":["smoke","generate","render","turntable","lod","remesh","bake","obj","fbx","blend","stl","3mf","usdz","unknown"]}
            """)!.AsObject();
        var untested = RenderStudio.Available(observation);
        check(untested.Length == 12 && untested.All(t => t.Id != "generate"), "Untested engine cannot upload a photo");
        observation["qualified"] = true;
        var tools = RenderStudio.Available(observation);
        check(tools.Length == 13, "All supported local operations remain reachable");
        CheckOutputSettings(tools, check);
        CheckSavedModel(check);
        CheckImageModelSelection(check);
        var market = JsonNode.Parse("""
            {"fluxCatalog":[{"id":"flux3-klein-int8","family":"flux3","name":"FLUX 3 Image Klein INT8","state":"available","downloadGB":20.8},
             {"id":"flux3-klein-base-bf16","family":"flux3","name":"Base BF16","state":"installed","verified":true,"downloadGB":30.0},
             {"id":"flux3-klein-nvfp4","family":"flux3","name":"NVFP4","state":"paused","downloadGB":20.2},
             {"id":"other","family":"other","name":"Other","downloadGB":2}]}
            """)!.AsObject();
        var offers = RenderStudio.FluxOffers(market);
        check(offers.Length == 3 && offers[0].Id == "flux3-klein-int8" && offers[0].CanInstall &&
              offers[0].ToString().Contains("20.8 GB"), "Show the download size and retain the exact FLUX catalog ID");
        check(!offers[1].CanInstall && offers[2].Action == "Resume download", "Distinguish verified and interrupted installations");
        check(RenderStudio.FluxOffers(new JsonObject()).Length == 0, "Do not invent FLUX downloads on older Gateways");
        var packages = JsonNode.Parse("""
            {"schemaVersion":1,"catalog":[{"id":"kandinsky3d-geo","state":"available","downloadGB":14.67},
             {"id":"hi3d-v1-fp16","state":"available","downloadGB":19.61},
             {"id":"trellis_2_int8_convrot.safetensors","state":"installing","downloadGB":8.95},
             {"id":"all","state":"available","downloadGB":1},
             {"id":"direct3d-v3-1.1-int8","state":"paused","downloadGB":3.43},{"id":"unknown","state":"available","downloadGB":1}]}
            """)!.AsObject();
        check(RenderStudio.MeshDownloads(packages).Length == 4 && RenderStudio.MeshDownloads(new()).Length == 0,
              "3D Studio shows only known packages from a compatible PC");
        var downloads = new RenderStudio.MeshDownloadWatch();
        downloads.Expect(RenderStudio.Trellis);
        var active = downloads.Receive(packages).Single(item => item.Text("id") == RenderStudio.Trellis);
        check(downloads.Active && !downloads.RefreshEngines, "Track setup until the PC reports completion");
        active["progress"] = JsonNode.Parse("""{"phase":"downloading","downloadedBytes":3000000000,"totalBytes":6000000000}""");
        check(RenderStudio.MeshFilePercent(active) == 50, "File progress supports multi-GB weights");
        active["progress"]!["totalBytes"] = 0;
        check(RenderStudio.MeshFilePercent(active) == null, "Unknown file length never reports a fake percentage");
        check(downloads.Missed() == 3 && downloads.Missed() == 6 && downloads.Missed() == null, "Bounded receipt checks");
        active["state"] = "installed";
        active["verified"] = true;
        downloads.Receive(packages);
        check(!downloads.Active && !RenderStudio.MeshTested(active), "Installed bytes alone never qualify a model");
        active["generationVerified"] = true;
        downloads.Expect(RenderStudio.Trellis);
        downloads.Receive(packages);
        check(downloads.RefreshEngines && RenderStudio.MeshTested(active), "A confirmed test refreshes model choices");
        bool missing = false;
        downloads.Expect(RenderStudio.Hi3D);
        downloads.Missed();
        try { downloads.Receive(packages); } catch (InvalidOperationException) { missing = true; }
        check(missing, "An unchanged available model cannot confirm an install");
        var multiple = observation.DeepClone().AsObject();
        multiple["models"] = JsonNode.Parse("""
            [{"id":"trellis_2_a.safetensors","available":true,"ready":true},
             {"id":"kandinsky3d-geo","available":true,"ready":false},
             {"id":"direct3d-v3-1.1-int8","available":true,"ready":true},
             {"id":"trellis_2_b.safetensors","available":true,"ready":false}]
            """);
        check(RenderStudio.Available(multiple, "trellis_2_a.safetensors").Any(t => t.Id == "generate"), "Verified model allows generation");
        check(RenderStudio.Available(multiple, RenderStudio.Refinement).Any(t => t.Id == "generate") &&
              RenderStudio.Available(multiple, RenderStudio.Geometry).All(t => t.Id != "generate"), "Independent 3D package GPU tests");
        var unverified = RenderStudio.Available(multiple, "trellis_2_b.safetensors");
        check(unverified.Any(t => t.Id == "smoke") && unverified.All(t => t.Id != "generate"), "Each model needs its own test");
        check(RenderStudio.Available(multiple, "missing.safetensors").All(t => t.Group != "Create"), "Missing weight never falls back");
        observation["blender"] = false;
        check(RenderStudio.Available(observation).Length == 2, "Missing Blender disables its render, editing and conversion tools");
        observation["comfyui"] = false;
        check(RenderStudio.Available(observation).Length == 0, "Stale qualification alone cannot authorize an operation");
        observation["schemaVersion"] = 2;
        bool rejected = false;
        try { RenderStudio.Available(observation); }
        catch (InvalidOperationException) { rejected = true; }
        check(rejected, "Unknown engine contract requires an update");
        foreach (var tool in tools)
        {
            var request = tool.Request(tool.Id == "generate" ? "input.png" : "input.glb", 10000, 1024, "gpu", 24, 8);
            check(request.Text("operation") == tool.Id && request.Text("action") == "submit"
                && Guid.TryParseExact(request.Text("id"), "D", out _), "Every render is bound to its own operation and identity");
            var options = request.Object("options");
            bool valid = tool.Id switch
            {
                "smoke" => request.Count == 3 && !request.ContainsKey("path"),
                "generate" => request.Number("faces") == 10000 && request.Number("texture_size") == 1024
                    && request.Number("seed") == 42 && options.Count == 0,
                "render" or "turntable" => options.Number("size") == 1024 && options.Number("samples") == 8
                    && options.Text("device") == "gpu" && (tool.Id == "render" ? options.Count == 3 : options.Number("frames") == 24),
                "bake" => options.Count == 1 && options.Number("size") == 1024,
                "lod" or "remesh" => options.Count == 1 && options.Number("targetTriangles") == 10000,
                _ => options.Count == 0
            };
            check(valid, "Only applicable settings cross the bridge for " + tool.Id);
        }
        rejected = false;
        try { tools.Single(t => t.Id == "turntable").Request("input.glb", 10000, 2048, "cpu", 24, 16); }
        catch (InvalidOperationException) { rejected = true; }
        check(rejected, "Never silently lower a turntable resolution");
        var job = new JsonObject { ["status"] = "running", ["progress"] = 100 };
        check(RenderStudio.Pending(job) && RenderStudio.Progress(job) == null && !RenderStudio.CanSave(job)
            && !RenderStudio.CanForget(job), "Progress cannot claim completion before a terminal receipt");
        job["progress"] = 47;
        check(RenderStudio.Progress(job) == 47, "Show reported progress");
        job["status"] = "failed";
        check(!RenderStudio.Pending(job) && !RenderStudio.CanSave(job) && RenderStudio.CanForget(job), "Failed job cannot be saved");
        job["status"] = "completed";
        check(!RenderStudio.CanSave(job), "Missing artifact prevents save");
        job["operation"] = "render";
        job["id"] = Guid.NewGuid().ToString("D");
        job["expires"] = DateTimeOffset.UtcNow.AddHours(1).ToUnixTimeSeconds();
        job["artifacts"] = new JsonArray((JsonNode?)null);
        check(!RenderStudio.CanSave(job), "A null artifact is not a result");
        byte[] png = Convert.FromBase64String("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=");
        var receipt = new JsonObject { ["name"] = "preview.png", ["mime"] = "image/png", ["bytes"] = png.Length,
            ["sha256"] = Convert.ToHexString(System.Security.Cryptography.SHA256.HashData(png)).ToLowerInvariant() };
        job["artifacts"] = new JsonArray(receipt);
        check(RenderStudio.CanSave(job), "Completed result is available to the verified save operation");
        check(RenderStudio.MatchesPreview(job, png), "Saved preview must match the selected job receipt");
        receipt["sha256"] = new string('0', 64);
        check(!RenderStudio.MatchesPreview(job, png), "Never display a changed or swapped saved file");
        png[16] = 1;
        receipt["sha256"] = Convert.ToHexString(System.Security.Cryptography.SHA256.HashData(png));
        check(!RenderStudio.MatchesPreview(job, png), "Reject out-of-range PNG dimensions even when the receipt matches");
        receipt["bytes"] = 0;
        check(!RenderStudio.CanSave(job), "A zero length artifact is not a result");
        receipt["bytes"] = png.Length;
        job["expires"] = DateTimeOffset.UtcNow.AddSeconds(-1).ToUnixTimeSeconds();
        check(!RenderStudio.CanSave(job), "Expired receipts do not enable Save while the page is idle");
        job["expires"] = double.PositiveInfinity;
        check(!RenderStudio.CanSave(job), "Malformed expiry cannot enable a stale action");
        job["expires"] = DateTimeOffset.UtcNow.AddHours(1).ToUnixTimeSeconds();
        var list = new JsonObject { ["jobs"] = new JsonArray(job) };
        var rows = RenderStudio.ReadJobs(list);
        check(RenderStudio.Selection(rows, null, initial: true) == job.Text("id"), "First open selects the newest job");
        check(RenderStudio.Selection(rows, Guid.NewGuid().ToString("D"), initial: false) == null,
            "A missing submit receipt never selects another job");
        check(RenderStudio.Selection(rows, null, initial: false) == null, "A later poll preserves a cleared selection");
        var watch = new RenderStudio.QueueWatch { Submitted = job.Text("id") };
        check(watch.Missed() == 4 && watch.Missed() == 8 && watch.Missed() == 16 && watch.Missed() == null,
            "Three delayed reads before manual refresh. No command replay.");
        check(watch.Received(rows, null, false) == job.Text("id") && watch.Submitted == null,
            "Recover the exact submitted job after a lost response");
        check(watch.Missed() == 4 && watch.Received(rows, null, false) == null,
            "Recovery resets the delay and does not keep selecting an old job");
        watch.Submitted = Guid.NewGuid().ToString("D");
        check(watch.Received(rows, job.Text("id"), true) == null, "Never fall back to another render on reconnect");
        CheckTurntable(check);
        check(RenderStudio.ReadJobs(new JsonObject { ["jobs"] = new JsonArray() }).Length == 0, "Empty lists are valid");
        list.Array("jobs").Add(job.DeepClone());
        rejected = false;
        try { RenderStudio.ReadJobs(list); }
        catch (InvalidOperationException) { rejected = true; }
        check(rejected, "Duplicate identities must not replace the current list");
        var image = new JsonObject { ["state"] = "waiting", ["mode"] = "managed", ["models"] = new JsonArray("FLUX", "FLUX", "", 42) };
        check(RenderStudio.ImageModels(image).Length == 0, "A waiting renderer does not advertise stale models");
        check(RenderStudio.WatchRenderer(image), "Reopening Image Studio continues watching a managed startup");
        image["mode"] = "external";
        check(RenderStudio.WatchRenderer(image), "External ComfyUI can be started after the dashboard opens");
        image["state"] = "ready";
        check(!RenderStudio.WatchRenderer(image), "A ready engine needs no startup checks");
        check(RenderStudio.ImageModels(image).SequenceEqual(["FLUX"]), "List only distinct, named models");
        image["mode"] = "tools";
        image["models"] = new JsonArray("rembg", "withoutBG", "stable-diffusion.cpp", "Diffusers · lab/demo");
        check(RenderStudio.ImageModels(image).SequenceEqual(["rembg", "withoutBG", "stable-diffusion.cpp", "Diffusers · lab/demo"]),
            "List available local image tools");
        image["mode"] = "other";
        check(RenderStudio.ImageModels(image).Length == 0, "Do not list models from unknown renderers");
        check(RenderStudio.Hardware(image) == "", "No guessed GPU or memory details");
        image["freeVramMiB"] = 0;
        check(RenderStudio.Hardware(image).Contains("VRAM"), "Zero memory and unmeasured memory stay distinct");
    }

    private static void CheckOutputSettings(RenderStudio.Tool[] tools, Action<bool, string> check)
    {
        var edited = new RenderStudio.Output(50000, 512, 16, 8, "cpu");
        foreach (var tool in tools)
        {
            if (tool.Id is not ("generate" or "render" or "turntable" or "lod" or "remesh" or "bake"))
            {
                check(!tool.HasPresets && tool.Describe(edited) == "", "No irrelevant quality controls for " + tool.Id);
                continue;
            }
            check(tool.HasPresets, "Quality presets available for " + tool.Id);
            foreach (var (level, faces, size, frames, samples) in new[]
            {
                (RenderStudio.Quality.Quick, 3000, 512, 8, 4),
                (RenderStudio.Quality.Balanced, 20000, 1024, 24, 16),
                (RenderStudio.Quality.Detail, 100000, 2048, 48, 32)
            })
            {
                var chosen = tool.Apply(level, edited);
                var request = tool.Request(tool.Id == "generate" ? "photo.png" : "model.glb", chosen);
                var opts = request.Object("options");
                int resolution = tool.Id == "turntable" ? Math.Min(size, 1024) : size;
                check(chosen.Device == "cpu" && tool.Apply(level, chosen) == chosen, "Presets preserve device and are idempotent");
                check(tool.Describe(chosen).Length > 0, "Preset selection has a visible summary");
                check(tool.Id switch
                {
                    "generate" => request.Number("texture_size") == size && request.Number("faces") == faces && opts.Count == 0,
                    "render" or "turntable" => opts.Number("size") == resolution && opts.Text("device") == "cpu" &&
                        opts.Number("samples") == samples && (tool.Id == "render" ? !opts.ContainsKey("frames") : opts.Number("frames") == frames),
                    "bake" => opts.Number("size") == size && opts.Count == 1,
                    _ => opts.Number("targetTriangles") == faces && opts.Count == 1
                }, $"{level} settings reach the {tool.Id} request");
            }
        }
        var orbit = tools.Single(t => t.Id == "turntable");
        check(Enum.GetValues<RenderStudio.Quality>().All(level => orbit.Apply(level, edited) != edited), "Manual orbit is custom");
        check(orbit.Describe(edited).Contains("16 frames") && orbit.Describe(edited).Contains("8 samples")
            && orbit.Describe(edited).Contains("CPU"), "Summary describes the selected values");
    }

    private static void CheckSavedModel(Action<bool, string> check)
    {
        var id = Guid.NewGuid().ToString("D");
        var file = new JsonObject { ["name"] = "model.glb", ["mime"] = "model/gltf-binary", ["bytes"] = 2048,
            ["sha256"] = new string('a', 64) };
        var job = new JsonObject { ["operation"] = "generate", ["status"] = "completed", ["id"] = id,
            ["expires"] = DateTimeOffset.UtcNow.AddHours(1).ToUnixTimeSeconds(), ["artifacts"] = new JsonArray(file) };
        string Local(string name) => Path.Combine(RenderStudio.SavedFolder, $"{id[..8]}-aabbccdd-{name}");
        var path = Local("model.glb");
        check(RenderStudio.CanSuggestModel(job, path), "Saved model can prefill the Blender file picker");
        check(RenderStudio.MatchesSavedPath(job, Local("preview.png"), "preview.png") &&
            RenderStudio.MatchesSavedPath(job, Local("turntable.zip"), "turntable.zip") &&
            !RenderStudio.MatchesSavedPath(job, Local("other.zip"), "turntable.zip"), "Only expected preview paths are accepted");
        job["status"] = "running";
        check(!RenderStudio.CanSuggestModel(job, path), "Pending jobs cannot prefill a saved file");
        job["status"] = "completed";
        job["expires"] = DateTimeOffset.UtcNow.AddMinutes(-1).ToUnixTimeSeconds();
        check(!RenderStudio.CanSuggestModel(job, path), "An expired receipt cannot suggest an input");
        job["expires"] = DateTimeOffset.UtcNow.AddHours(1).ToUnixTimeSeconds();
        check(!RenderStudio.CanSuggestModel(job, Local("lod.glb")) && !RenderStudio.CanSuggestModel(job, Path.GetFileName(path)),
            "Reject unrelated names and paths");
        check(!RenderStudio.CanSuggestModel(job, path.Replace("aabbccdd", "zzzzzzzz")), "Invalid transfer prefix");
        file["bytes"] = 32 * 1048576 + 1;
        check(!RenderStudio.CanSuggestModel(job, path), "Results larger than the input cap cannot become Blender inputs");
        file["bytes"] = 2048;
        file["mime"] = "application/zip";
        check(!RenderStudio.CanSuggestModel(job, path), "Archive cannot prefill a model picker");
        file["mime"] = "model/gltf-binary";
        job["operation"] = "obj";
        check(!RenderStudio.CanSuggestModel(job, path), "Only compatible operations can supply GLB inputs");
        foreach (var edit in new[] { "lod", "bake", "remesh" })
        {
            job["operation"] = edit;
            file["name"] = edit + ".glb";
            check(RenderStudio.CanSuggestModel(job, Local(edit + ".glb")), "Saved edits can continue to Blender");
        }
    }

    private static void CheckImageModelSelection(Action<bool, string> check)
    {
        var tools = JsonNode.Parse("""{"localai":8081,"model":"sd-cpp-local","diffusers":8000,"pipeline":"owner/first"}""")!.AsObject();
        check(ImageModelSelection.Read(tools) == "sd-cpp-local" && ImageModelSelection.Read(tools, true) == "owner/first",
            "Legacy single image model and pipeline selections remain readable");
        ImageModelSelection.Write(tools, " owner/first, owner/second\nowner/third ", true);
        check(!tools.ContainsKey("pipeline") && tools["pipelines"] is JsonArray { Count: 3 } &&
            ImageModelSelection.Read(tools, true) == "owner/first, owner/second, owner/third" && tools.Text("model") == "sd-cpp-local",
            "Multiple Diffusers selections round trip without changing the selected local API model");
        ImageModelSelection.Write(tools, "image-one, image-two");
        check(!tools.ContainsKey("model") && tools["models"] is JsonArray { Count: 2 }, "Multiple local models replace the single setting");
        ImageModelSelection.Write(tools, "owner/second", true);
        check(!tools.ContainsKey("pipelines") && tools.Text("pipeline") == "owner/second" && tools["models"] is JsonArray { Count: 2 },
            "Returning to one pipeline removes the stale list without affecting local models");
        foreach (bool pipelines in new[] { false, true })
        {
            foreach (string invalid in new[] { "", "same,same", "../model", "https://example.test/model", "owner/model/extra", "model?key=x",
                "model#fragment", "unicode-图像", new string('a', 129), string.Join(',', Enumerable.Range(0, 17).Select(i => "m" + i)) })
            {
                string before = tools.ToJsonString();
                bool rejected = false;
                try { ImageModelSelection.Write(tools, invalid, pipelines); }
                catch (InvalidOperationException) { rejected = true; }
                check(rejected && tools.ToJsonString() == before, "Invalid image selections cannot replace saved settings");
            }
            string maximum = string.Join(',', Enumerable.Range(0, 16).Select(i => (pipelines ? "owner/" : "") + "m" + i + new string('a', 110)));
            ImageModelSelection.Write(tools, maximum, pipelines);
            check(ImageModelSelection.Read(tools, pipelines).Split(", ").Length == 16, "All 16 configured image choices survive a round trip");
        }
        foreach (string invalid in new[] { "owner/model", "online-CLOUD" })
        {
            bool rejected = false;
            try { ImageModelSelection.Write(tools, invalid); }
            catch (InvalidOperationException) { rejected = true; }
            check(rejected, "Local API IDs cannot add paths or cloud fallbacks");
        }
        check(ImageModelSelection.Read(JsonNode.Parse("""{"models":["a",null]}""")!.AsObject()) == "" &&
            ImageModelSelection.Read(JsonNode.Parse("""{"models":"one"}""")!.AsObject()) == "" &&
            ImageModelSelection.Read(JsonNode.Parse("""{"pipeline":"one","pipelines":["two"]}""")!.AsObject(), true) == "",
            "Malformed or ambiguous saved selections require a new explicit choice");
    }

    private static void CheckTurntable(Action<bool, string> check)
    {
        // Exercise the archive reader independently of the WPF pixel decoder.
        static byte[] Pack(int count = 8, string? first = null, int size = 512)
        {
            using var output = new MemoryStream();
            using (var zip = new ZipArchive(output, ZipArchiveMode.Create, true))
                for (int i = 0; i < count; i++)
                {
                    using var entry = zip.CreateEntry(i == 0 && first != null ? first : $"frame-{i:000}.png",
                        CompressionLevel.NoCompression).Open();
                    byte[] header = Convert.FromHexString("89504E470D0A1A0A0000000D494844520000000000000000");
                    BinaryPrimitives.WriteInt32BigEndian(header.AsSpan(16), size);
                    BinaryPrimitives.WriteInt32BigEndian(header.AsSpan(20), size);
                    entry.Write(header);
                    entry.WriteByte((byte)i);
                }
            return output.ToArray();
        }
        var file = new JsonObject { ["name"] = "turntable.zip", ["mime"] = "application/zip" };
        var job = new JsonObject { ["operation"] = "turntable", ["status"] = "completed",
            ["metadata"] = new JsonObject { ["frames"] = 8, ["size"] = 512 },
            ["expires"] = DateTimeOffset.UtcNow.AddHours(1).ToUnixTimeSeconds(), ["artifacts"] = new JsonArray(file) };
        int[] Read(byte[] bytes, bool correctDigest = true, CancellationToken cancellation = default)
        {
            file["bytes"] = bytes.Length;
            file["sha256"] = correctDigest ? Convert.ToHexString(SHA256.HashData(bytes)) : new string('0', 64);
            using var input = new MemoryStream(bytes);
            return RenderStudio.ReadTurntable(job, input, (data, width) =>
            {
                if (width != 384) throw new Exception("Unbounded preview");
                data.Position = 24;
                return data.ReadByte();
            }, cancellation);
        }
        bool Refused(byte[] bytes, bool correctDigest = true)
        {
            try { Read(bytes, correctDigest); return false; }
            catch (InvalidDataException) { return true; }
        }
        var valid = Pack();
        check(Read(valid).SequenceEqual(Enumerable.Range(0, 8)), "Scrub every frame in render order");
        check(Refused(valid, false), "A replaced ZIP cannot be previewed");
        check(Refused(Pack(7)) && Refused(Pack(9)), "All and only the requested frames are required");
        check(Refused(Pack(first: "frame-001.png")) && Refused(Pack(first: "folder/frame-000.png")),
            "Reject duplicates and nested files");
        check(Refused(Pack(size: 1024)), "Dimensions must match the job");
        check(Refused(valid[..^16]), "Reject a truncated archive");
        bool stopped = false;
        try { Read(valid, cancellation: new CancellationToken(true)); }
        catch (OperationCanceledException) { stopped = true; }
        check(stopped, "Leaving Studio cancels local decoding");
        job["operation"] = "obj";
        check(Refused(valid), "Other archive exports are never interpreted as movies");
    }
}
