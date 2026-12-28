using System.Buffers.Binary;
using System.Globalization;
using System.IO;
using System.Net;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace Gateway.Desktop.Core;

// PC-only, explicitly paid route. Never exposed through the local GPU queue or device API.
internal sealed class RouterMesh(string key, HttpClient? transport = null)
{
    internal sealed class Problem(string message, bool rejected = false) : Exception(message)
    {
        internal bool Rejected { get; } = rejected;
    }
    internal sealed record Photo(byte[] Png, int Width, int Height);
    internal sealed record Offer(string Id, bool Image, decimal Price, int PromptLimit, int MinFaces,
        int MaxFaces, bool Pbr, bool ExtraViews, int MinSide, int MaxSide, int MaxBytes, int TotalBytes, bool ExplicitGlb)
    {
        public override string ToString() => $"{Id}   ·   {(Image ? "Image" : "Text")}   ·   USD {Price} base";

        internal JsonObject Request(string prompt, IReadOnlyList<Photo> photos, int faces, bool pbr)
        {
            var body = new JsonObject { ["model"] = Id };
            if (ExplicitGlb) body["output_format"] = "glb";
            if (MinFaces > 0)
            {
                if (faces < MinFaces || faces > MaxFaces) throw new Problem($"Enter {MinFaces} to {MaxFaces} faces.");
                body["face_count"] = faces;
            }
            if (Pbr) body["enable_pbr"] = pbr;
            if (!Image)
            {
                if (photos.Count != 0 || string.IsNullOrWhiteSpace(prompt) || prompt.Length > PromptLimit)
                    throw new Problem($"Enter a description of up to {PromptLimit} characters.");
                body["prompt"] = prompt.Trim();
                return body;
            }
            if (prompt.Length != 0 || photos.Count < 1 || photos.Count > (ExtraViews ? 4 : 1))
                throw new Problem("Select a front image and only supported views.");
            if (photos.Any(p => p.Width < MinSide || p.Height < MinSide || p.Width > MaxSide || p.Height > MaxSide ||
                    p.Png.Length == 0 || p.Png.Length > MaxBytes) || photos.Sum(p => p.Png.Length) > TotalBytes)
                throw new Problem($"Use {MinSide}–{MaxSide} px sides and at most {MaxBytes} PNG bytes per view, {TotalBytes} total.");
            static string Data(Photo p) => "data:image/png;base64," + Convert.ToBase64String(p.Png);
            body["image_url"] = Data(photos[0]);
            if (photos.Count > 1)
            {
                string[] roles = ["back_view", "left_view", "right_view"];
                var extra = new JsonArray();
                for (int i = 1; i < photos.Count; i++)
                    extra.Add(new JsonObject { ["role"] = roles[i - 1], ["url"] = Data(photos[i]) });
                body["images"] = extra;
            }
            return body;
        }
    }

    private const string Api = "https://openrouter.ai/api/alpha/3d";
    private static readonly HttpClient Shared = new(new HttpClientHandler { AllowAutoRedirect = false, UseCookies = false });
    private readonly HttpClient http = transport ?? Shared;
    private static decimal? Price(JsonNode? value) => decimal.TryParse(value?.ToString(), NumberStyles.AllowDecimalPoint,
        CultureInfo.InvariantCulture, out decimal cost) && cost >= 0 ? cost : null;
    internal static bool ValidId(string id) => Regex.IsMatch(id, @"\A3d-[a-zA-Z0-9_-]{1,100}\z");

    internal static IEnumerable<Offer> Offers(JsonObject catalog)
    {
        static int Limit(JsonNode? descriptor, string field, int fallback)
        {
            if (descriptor == null) return fallback;
            return descriptor is JsonObject bounds && bounds[field] is JsonValue value &&
                value.TryGetValue<int>(out int amount) && amount > 0 ? amount : -1;
        }
        static bool Flag(JsonNode? option) => option is JsonObject spec && spec["type"]?.ToString() == "boolean";
        static bool Supports(JsonNode? option, string format) => option is JsonObject spec &&
            spec["values"] is JsonArray values && values.Any(v => v?.ToString() == format);

        if (catalog["data"] is not JsonArray rows) yield break;
        foreach (var group in rows.OfType<JsonObject>().GroupBy(x => x["id"]?.ToString() ?? ""))
        {
            var id = group.Key;
            if (group.Count() != 1 || !Regex.IsMatch(id, @"\A[A-Za-z0-9][A-Za-z0-9._-]{0,63}/[A-Za-z0-9][A-Za-z0-9._:-]{0,126}\z")) continue;
            var model = group.First();
            if (model["input_modalities"] is not JsonArray inputs || model["pricing"] is not JsonObject prices ||
                (model.ContainsKey("supported_parameters") && model["supported_parameters"] is not JsonObject)) continue;
            var controls = model["supported_parameters"] as JsonObject ?? new JsonObject();
            bool explicitGlb = controls.ContainsKey("output_format");
            if (explicitGlb && !Supports(controls["output_format"], "glb")) continue;
            if (model.ContainsKey("output_modalities") || !explicitGlb)
            {
                if (model["output_modalities"] is not JsonArray output) continue;
                var formats = output.OfType<JsonObject>().Where(x => x["type"]?.ToString() == "3d")
                    .Select(x => x["format"]?.ToString()).Distinct().ToArray();
                if (!formats.Contains("glb") || (!explicitGlb && formats.Length != 1)) continue;
            }
            int min = Limit(controls["face_count"], "min", 0);
            int max = Limit(controls["face_count"], "max", 0);
            if (min < 0 || max < min || (min == 0 && controls.ContainsKey("face_count"))) continue;
            bool pbr = Flag(controls["enable_pbr"]);
            bool text = inputs.OfType<JsonObject>().Any(x => x["type"]?.ToString() == "text");
            int chars = model.ContainsKey("max_prompt_characters") ? Limit(model, "max_prompt_characters", 0) : 1024;
            if (text && chars > 0 && Price(prices["request"]) is { } cost)
                yield return new(id, false, cost, Math.Min(chars, 4096), min, max, pbr, false, 0, 0, 0, 0, explicitGlb);
            var images = inputs.OfType<JsonObject>().Where(x => x["type"]?.ToString() == "image").ToArray();
            if (images.Length != 1 || Price(prices["image_request"] ?? (text ? null : prices["request"])) is not { } imagePrice)
                continue;
            var image = images[0];
            if (image.ContainsKey("supported_inputs") && image["supported_inputs"] is not JsonObject) continue;
            var limits = image["supported_inputs"] as JsonObject ?? new JsonObject();
            if (limits.ContainsKey("formats") && !Supports(limits["formats"], "image/png")) continue;
            int side = Limit(limits["side_length"], "min", 128);
            int maxSide = Math.Min(1024, Limit(limits["side_length"], "max", 1024));
            int bytes = Math.Min(4 << 20, Limit(limits["max_content_size_bytes"], "value", 4 << 20));
            int total = Math.Min(16 << 20, Limit(limits["max_total_content_size_bytes"], "value", 16 << 20));
            if (side > 0 && side <= maxSide && bytes > 0 && total > 0)
                yield return new(id, true, imagePrice, 0, min, max, pbr, Flag(controls["images"]),
                    side, maxSide, bytes, total, explicitGlb);
        }
    }

    private async Task<HttpResponseMessage> ApiRequest(string path, JsonObject? payload, CancellationToken token)
    {
        using var request = new HttpRequestMessage(payload == null ? HttpMethod.Get : HttpMethod.Post, Api + path);
        request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", key);
        if (payload != null) request.Content = new StringContent(payload.ToJsonString(), Encoding.UTF8, "application/json");
        var result = await http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, token);
        if ((int)result.StatusCode == (payload != null ? 202 : path.EndsWith("/content") ? 302 : 200)) return result;
        int code = (int)result.StatusCode;
        result.Dispose();
        throw new Problem(code switch
        {
            401 => "Check the OpenRouter inference key.",
            402 => "Check OpenRouter credits and spending limits.",
            403 => "Check Global region access, model permissions and workspace policy.",
            404 or 410 => "The job or file is unavailable to this key or has expired.",
            429 => "OpenRouter is busy. Wait before checking again.",
            400 or 413 => "Review model settings, prompt and image limits.",
            _ => "Unexpected OpenRouter response."
        }, rejected: payload != null && code is 400 or 401 or 402 or 403 or 413 or 422 or 429);
    }

    private async Task<JsonObject> Json(string path, JsonObject? payload, CancellationToken token)
    {
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(token);
        timeout.CancelAfter(TimeSpan.FromSeconds(90));
        using var result = await ApiRequest(path, payload, timeout.Token);
        await result.Content.LoadIntoBufferAsync(2 << 20, timeout.Token);
        return JsonNode.Parse(await result.Content.ReadAsByteArrayAsync(timeout.Token))!.AsObject();
    }

    internal async Task<Offer[]> Discover(CancellationToken token) => Offers(await Json("/models", null, token)).ToArray();

    internal async Task<string> Submit(Offer reviewed, string prompt, Photo[] photos, int faces, bool pbr,
        Func<Stream> reserve, CancellationToken token)
    {
        var body = reviewed.Request(prompt, photos, faces, pbr);
        if (!(await Discover(token)).Contains(reviewed)) throw new Problem("Offer changed. Refresh models and review the new price.");
        token.ThrowIfCancellationRequested();
        using var marker = reserve(); // Durable unknown-dispatch marker before the sole paid request.
        JsonObject response;
        try { response = await Json("", body, CancellationToken.None); }
        catch (Problem failure) when (failure.Rejected)
        {
            // Only an explicit refusal releases our own reservation. Keep an unknown POST blocked.
            if (marker is FileStream file) File.Delete(file.Name);
            throw;
        }
        var id = response["id"]?.ToString() ?? "";
        if (!ValidId(id)) throw new Problem("No usable job ID returned.");
        marker.Write(Encoding.ASCII.GetBytes(id));
        marker.Flush();
        return id;
    }

    internal sealed record Status(string State, decimal? Cost);

    internal async Task<Status> Poll(string id, CancellationToken token, string? expectedModel = null)
    {
        if (!ValidId(id)) throw new Problem("Invalid job ID.");
        var job = await Json("/" + id, null, token);
        if (job["id"]?.ToString() != id) throw new Problem("Job ID mismatch.");
        if (expectedModel != null && job["model"] is { } actual && actual.ToString() != expectedModel)
            throw new Problem("OpenRouter returned a different model. Check the job before downloading.");
        var state = job["status"]?.ToString();
        if (state is not ("queued" or "in_progress" or "completed" or "failed" or "expired"))
            throw new Problem("Unrecognized job status.");
        if (state == "completed" && (job["unsigned_urls"] is not JsonArray urls ||
                !urls.Any(x => x?.ToString() == $"{Api}/{id}/content")))
            throw new Problem("Completed, but this key cannot download the GLB.");
        return new(state, Price(job["usage"]?["cost"]));
    }

    private static void CheckMesh(byte[] metadata, int binaryBytes)
    {
        // Check the glTF envelope and embedded geometry before publishing a file to Documents.
        try
        {
            using var document = JsonDocument.Parse(metadata);
            var root = document.RootElement;
            var buffers = root.GetProperty("buffers");
            var buffer = buffers[0];
            int declared = buffer.GetProperty("byteLength").GetInt32();
            int count = root.GetProperty("accessors").GetArrayLength();
            if (root.GetProperty("asset").GetProperty("version").GetString() != "2.0" ||
                buffers.GetArrayLength() != 1 || buffer.TryGetProperty("uri", out _) || declared <= 0 ||
                declared > binaryBytes || binaryBytes - declared > 3 ||
                (root.TryGetProperty("images", out var images) && images.EnumerateArray().Any(i => i.TryGetProperty("uri", out _))))
                throw new Problem("Expected a self-contained GLB 2.0 model.");
            foreach (var mesh in root.GetProperty("meshes").EnumerateArray())
            foreach (var primitive in mesh.GetProperty("primitives").EnumerateArray())
            {
                var attributes = primitive.GetProperty("attributes");
                if (attributes.TryGetProperty("POSITION", out var position) && position.TryGetInt32(out int index)
                    && index >= 0 && index < count) return;
            }
        }
        catch (Exception error) when (error is JsonException or InvalidOperationException or KeyNotFoundException
            or IndexOutOfRangeException or FormatException)
        {
            throw new Problem("The GLB contains invalid model information.");
        }
        throw new Problem("The GLB contains no mesh positions.");
    }

    internal async Task<string> Download(string id, string folder, CancellationToken token)
    {
        if (!ValidId(id)) throw new Problem("Invalid job ID.");
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(token);
        timeout.CancelAfter(TimeSpan.FromMinutes(3));
        using var redirect = await ApiRequest("/" + id + "/content", null, timeout.Token);
        var url = redirect.Headers.Location;
        if (url == null || !url.IsAbsoluteUri || url.Scheme != "https" || !url.IsDefaultPort || url.IsLoopback ||
            url.UserInfo != "" || url.HostNameType != UriHostNameType.Dns || !url.Host.Contains('.') ||
            url.Host.EndsWith(".local", StringComparison.OrdinalIgnoreCase))
            throw new Problem("Invalid signed file address.");
        // New request with no credential. Never follow a second redirect or log a signed link.
        using var response = await http.GetAsync(url, HttpCompletionOption.ResponseHeadersRead, timeout.Token);
        const int limit = 96 << 20;
        if (response.StatusCode != HttpStatusCode.OK || response.Content.Headers.ContentLength > limit)
            throw new Problem("GLB unavailable or over 96 MiB.");
        await using var input = await response.Content.ReadAsStreamAsync(timeout.Token);
        byte[] header = new byte[20];
        await input.ReadExactlyAsync(header, timeout.Token);
        int size = BinaryPrimitives.ReadInt32LittleEndian(header.AsSpan(8));
        int json = BinaryPrimitives.ReadInt32LittleEndian(header.AsSpan(12));
        if (!header.AsSpan(0, 4).SequenceEqual("glTF"u8) || BinaryPrimitives.ReadInt32LittleEndian(header.AsSpan(4)) != 2 ||
            size is < 24 or > limit || size % 4 != 0 || json < 4 || json % 4 != 0 || json > 8 * 1024 * 1024 || json > size - header.Length - 8 ||
            !header.AsSpan(16).SequenceEqual("JSON"u8) || (response.Content.Headers.ContentLength is long count && count != size))
            throw new Problem("Expected a GLB 2.0 file within 96 MiB.");
        byte[] metadata = new byte[json];
        byte[] bin = new byte[8];
        await input.ReadExactlyAsync(metadata, timeout.Token);
        await input.ReadExactlyAsync(bin, timeout.Token);
        int remaining = size - header.Length - json - bin.Length;
        if (BinaryPrimitives.ReadInt32LittleEndian(bin) != remaining || !bin.AsSpan(4).SequenceEqual("BIN\0"u8))
            throw new Problem("Invalid embedded GLB buffer.");
        CheckMesh(metadata, remaining);
        if (Directory.CreateDirectory(folder).Attributes.HasFlag(FileAttributes.ReparsePoint))
            throw new Problem("Use a regular NexusAI-3D folder in Documents.");
        string path = Path.Combine(folder, $"OpenRouter-{Guid.NewGuid():N}.glb");
        string temp = path + ".part";
        var file = new FileStream(temp, FileMode.CreateNew, FileAccess.Write, FileShare.None, 65536, true);
        try
        {
            await using (file)
            {
                await file.WriteAsync(header, timeout.Token);
                await file.WriteAsync(metadata, timeout.Token);
                await file.WriteAsync(bin, timeout.Token);
                byte[] block = new byte[65536];
                while (remaining > 0)
                {
                    int n = Math.Min(remaining, block.Length);
                    await input.ReadExactlyAsync(block.AsMemory(0, n), timeout.Token);
                    await file.WriteAsync(block.AsMemory(0, n), timeout.Token);
                    remaining -= n;
                }
                if (await input.ReadAsync(block.AsMemory(0, 1), timeout.Token) != 0)
                    throw new Problem("GLB length mismatch.");
            }
            File.Move(temp, path);
            return path;
        }
        finally { File.Delete(temp); }
    }
}
