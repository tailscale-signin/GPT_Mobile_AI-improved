using System.Net;
using System.Text.Json.Nodes;
using Gateway.Desktop.Core;

internal static class RouterMeshTests
{
    private const string Catalog = """
        {"data":[{"id":"tencent/hy-3d-3.6","max_prompt_characters":1024,
          "pricing":{"request":"1.4","image_request":"1.3"},
          "input_modalities":[{"type":"text"},{"type":"image","supported_inputs":{
            "formats":{"values":["image/png"]},"side_length":{"min":128,"max":5000},
            "max_content_size_bytes":{"value":4194304},"max_total_content_size_bytes":{"value":18874368}}}],
          "supported_parameters":{"output_format":{"values":["glb"]},"face_count":{"min":3000,"max":1500000},
                                  "enable_pbr":{"type":"boolean"},"images":{"type":"boolean"}}},
          {"id":"example/obj","input_modalities":[{"type":"text"}],"pricing":{"request":"0.01"},
           "supported_parameters":{"output_format":{"values":["obj"]}}}]}
        """;

    private static byte[] Triangle()
    {
        string metadata = """
            {"asset":{"version":"2.0"},"buffers":[{"byteLength":36}],"bufferViews":[{"buffer":0,"byteLength":36}],
            "accessors":[{"bufferView":0,"componentType":5126,"count":3,"type":"VEC3","min":[0,0,0],"max":[1,1,0]}],
            "meshes":[{"primitives":[{"attributes":{"POSITION":0}}]}],"nodes":[{"mesh":0}],"scenes":[{"nodes":[0]}],"scene":0}
            """;
        byte[] json = System.Text.Encoding.UTF8.GetBytes(metadata.PadRight((metadata.Length + 3) & ~3));
        using var bytes = new MemoryStream();
        using var writer = new BinaryWriter(bytes);
        writer.Write(0x46546C67);
        writer.Write(2);
        writer.Write(28 + json.Length + 36);
        writer.Write(json.Length);
        writer.Write(0x4E4F534A);
        writer.Write(json);
        writer.Write(36);
        writer.Write(0x004E4942);
        foreach (float value in new float[] { 0, 0, 0, 1, 0, 0, 0, 1, 0 }) writer.Write(value);
        writer.Flush();
        return bytes.ToArray();
    }

    private sealed class Wire(Action<bool, string> check) : HttpMessageHandler
    {
        internal int Posts;
        internal bool Changed, BadLink, Corrupt, LoseResponse, NoCredits, InvalidJson;
        private int polls;

        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token)
        {
            static HttpResponseMessage Json(string value, HttpStatusCode code = HttpStatusCode.OK) =>
                new(code) { Content = new StringContent(value) };
            var uri = request.RequestUri!;
            if (uri.Host == "cdn.example.org")
            {
                check(request.Headers.Authorization == null, "No API key on signed storage requests");
                byte[] glb = Triangle();
                if (Corrupt) glb[8] ^= 4;
                if (InvalidJson) glb[20] = (byte)'!';
                return new(HttpStatusCode.OK) { Content = new ByteArrayContent(glb) };
            }
            check(uri.Host == "openrouter.ai" && request.Headers.Authorization?.Parameter == "sample", "API credentials scoped to OpenRouter");
            switch (uri.AbsolutePath)
            {
                case "/api/alpha/3d/models":
                    return Json(Changed ? Catalog.Replace("1.4", "3.5") : Catalog);
                case "/api/alpha/3d":
                    Posts++;
                    var body = JsonNode.Parse(await request.Content!.ReadAsStringAsync(token))!;
                    check(request.Method == HttpMethod.Post && body["prompt"]?.ToString() == "Cup" && body["image_url"] == null
                        && body["face_count"]?.ToString() == "20000" && body["enable_pbr"]?.GetValue<bool>() == true,
                        "Only the reviewed text and supported parameters are sent");
                    if (LoseResponse) throw new HttpRequestException("Interrupted");
                    if (NoCredits) return Json("{}", HttpStatusCode.PaymentRequired);
                    return Json("""{"id":"3d-abc","polling_url":"https://untrusted.example.org/"}""", HttpStatusCode.Accepted);
                case "/api/alpha/3d/3d-abc":
                    return Json(++polls == 1 ? """{"id":"3d-abc","status":"queued"}""" :
                        """{"id":"3d-abc","model":"tencent/hy-3d-3.6","status":"completed","usage":{"cost":1.4},"unsigned_urls":["https://openrouter.ai/api/alpha/3d/3d-abc/content"]}""");
                case "/api/alpha/3d/3d-abc/content":
                    var redirect = new HttpResponseMessage(HttpStatusCode.Found);
                    redirect.Headers.Location = new Uri(BadLink ? "http://127.0.0.1/" : "https://cdn.example.org/model.glb");
                    return redirect;
                default: throw new Exception("Unexpected OpenRouter request");
            }
        }
    }

    internal static async Task Run(Action<bool, string> check)
    {
        static async Task Reject(Func<Task> action)
        {
            try { await action(); }
            catch (RouterMesh.Problem) { return; }
            throw new Exception("Unsafe 3D request accepted.");
        }
        var wire = new Wire(check);
        using var client = new HttpClient(wire);
        var api = new RouterMesh("sample", client);
        var offers = await api.Discover(default);
        check(offers.Length == 2 && offers[0].Price == 1.4m && offers[1].Price == 1.3m, "Separate GLB route prices, no OBJ-only models");
        var catalog = JsonNode.Parse(Catalog)!.AsObject();
        var models = catalog["data"]!.AsArray();
        models.Add(models[0]!.DeepClone());
        check(!RouterMesh.Offers(catalog).Any(), "Duplicate offer IDs cannot be approved");
        models.Add(JsonNode.Parse("""
            {"id":"demo/fixed","input_modalities":[{"type":"text"}],"pricing":{"request":"0.75"},
             "output_modalities":[{"type":"3d","format":"glb"}]}
            """));
        models.Add(JsonNode.Parse("""
            {"id":"demo/malformed","input_modalities":[{"type":"text"}],"pricing":{"request":"0.75"},
             "supported_parameters":{"face_count":true,"output_format":{"values":["glb"]}}}
            """));
        var fixedModel = RouterMesh.Offers(catalog).Single().Request("Cup", [], 0, false);
        check(fixedModel.Count == 2 && fixedModel["model"]?.ToString() == "demo/fixed",
            "GLB-only model omits unsupported options even beside invalid entries");
        var image = new RouterMesh.Photo([1, 2, 3], 128, 512);
        var multi = offers[1].Request("", [image, image, image, image], 50000, true);
        check(multi["prompt"] == null && multi["image_url"]!.ToString().StartsWith("data:image/png;base64,")
            && multi["images"]![2]!["role"]!.ToString() == "right_view", "Four labelled views, no prompt or paths");
        int reservations = 0;
        MemoryStream? receipt = null;
        Stream Reserve() { reservations++; return receipt = new MemoryStream(); }
        Task<string> Submit() => api.Submit(offers[0], "Cup", [], 20000, true, Reserve, default);
        await Reject(() => api.Submit(offers[1], "Cup", [image], 20000, true, Reserve, default));
        await Reject(() => api.Submit(offers[0], "Cup", [], 2999, true, Reserve, default));
        wire.Changed = true;
        await Reject(Submit);
        check(reservations == 0 && wire.Posts == 0, "No paid request for changed offers or invalid inputs");
        wire.Changed = false;
        string id = await Submit();
        check(System.Text.Encoding.ASCII.GetString(receipt!.ToArray()) == id, "Only the provider job ID is persisted");
        check((await api.Poll(id, default)).State == "queued" && (await api.Poll(id, default)).Cost == 1.4m,
            "Poll known ID and read committed cost");
        await Reject(() => api.Poll("../models", default));
        await Reject(() => api.Poll(id, default, "example/other"));
        string folder = Directory.CreateTempSubdirectory().FullName;
        try
        {
            wire.BadLink = true;
            await Reject(() => api.Download(id, folder, default));
            wire.BadLink = false;
            wire.Corrupt = true;
            await Reject(() => api.Download(id, folder, default));
            check(!Directory.EnumerateFiles(folder).Any(), "No partial result published");
            wire.Corrupt = false;
            wire.InvalidJson = true;
            await Reject(() => api.Download(id, folder, default));
            check(!Directory.EnumerateFiles(folder).Any(), "Corrupt JSON is never published");
            wire.InvalidJson = false;
            string path = await api.Download(id, folder, default);
            check(File.Exists(path) && path.EndsWith(".glb") && wire.Posts == 1, "Resume saves without charging again");
        }
        finally { Directory.Delete(folder, true); }
        var rejection = new Wire(check) { NoCredits = true };
        using var denied = new HttpClient(rejection);
        var marker = Path.Combine(Path.GetTempPath(), Guid.NewGuid().ToString("N"));
        try
        {
            await Reject(() => new RouterMesh("sample", denied).Submit(offers[0], "Cup", [], 20000, true,
                () => new FileStream(marker, FileMode.CreateNew, FileAccess.Write, FileShare.Delete), default));
            check(rejection.Posts == 1 && !File.Exists(marker), "Definite rejection releases only its own reservation");
        }
        finally { File.Delete(marker); }
        wire.LoseResponse = true;
        try { await Submit(); throw new Exception("Lost submission reported as success"); }
        catch (HttpRequestException) { check(reservations == 2 && wire.Posts == 2 && receipt!.ToArray().Length == 0, "Lost receipt never triggers a second POST"); }
    }
}
