using Gateway.Desktop.Core;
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
        check(RenderStudio.Hardware(image) == "", "No guessed GPU or memory details");
        image["freeVramMiB"] = 0;
        check(RenderStudio.Hardware(image).Contains("VRAM"), "Zero memory and unmeasured memory stay distinct");
    }
}
