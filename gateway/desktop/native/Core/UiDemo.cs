using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace Gateway.Desktop.Core;

// The installed bridge replaces any wire-supplied ui_demo after verifying the turn,
// intent, UTF-8 digest, component vocabulary and references. A fence by itself grants nothing.
internal sealed record UiDemo(int Number, int Parent, int First, int Last, JsonObject Spec, string Source)
{
    [System.Text.Json.Serialization.JsonIgnore]
    public UiDemoState State { get; } = new();

    public static UiDemo? Read(JsonObject message)
    {
        if (message.Text("role") != "assistant" || message.Text("status") is not ("completed" or "COMPLETED") ||
            message["ui_demo"] is not JsonObject meta || meta.Number("number") is not double number || number < 1 ||
            meta.Number("line") is not double start || start < 0 || start > int.MaxValue || start != Math.Floor(start))
            return null;
        var lines = message.Text("content", "").Replace("\r\n", "\n").Split('\n');
        int first = (int)start;
        if (first >= lines.Length) return null;
        var opener = lines[first].Trim();
        if (opener.Length < 3 || opener[0] is not ('`' or '~')) return null;
        int size = opener.TakeWhile(c => c == opener[0]).Count();
        if (size < 3 || !opener[size..].Trim().Equals("nexus-ui", StringComparison.OrdinalIgnoreCase)) return null;
        int last = first + 1;
        for (; last < lines.Length; last++)
        {
            var line = lines[last].Trim();
            if (line.Length >= size && line.All(c => c == opener[0])) break;
        }
        if (last == lines.Length || last == first + 1) return null;
        var source = string.Join("\n", lines, first + 1, last - first - 1);
        if (Encoding.UTF8.GetByteCount(source) > 16384) return null;
        try
        {
            var options = new JsonDocumentOptions { MaxDepth = 16, AllowDuplicateProperties = false };
            if (JsonNode.Parse(source, documentOptions: options) is not JsonObject spec || spec.Text("type") != "nexus-ui" ||
                spec.Number("version") != 1 || spec.Text("summary") != meta.Text("summary") ||
                spec["elements"] is not JsonArray elements || elements.Count is < 1 or > 16 ||
                spec["dialogs"] is not JsonArray dialogs || dialogs.Count > 4) return null;
            var ids = new HashSet<string>();
            foreach (var item in elements.Concat(dialogs))
                if (item is not JsonObject || !ids.Add(item.Text("id", "")) || item.Text("id", "").Length is < 1 or > 32)
                    return null;
            if (elements.Any(e => e.Text("type") is not ("switch" or "checkbox" or "slider" or "field" or "menu" or "tabs"
                or "section" or "hero" or "waveform" or "button" or "sheet" or "divider" or "text"))) return null;
            return new UiDemo((int)number, (int)(meta.Number("parent") ?? 0), first, last, spec, source);
        }
        catch (Exception error) when (error is JsonException or InvalidOperationException or ArgumentException)
        {
            return null;
        }
    }

    public string Summary(string content)
    {
        var lines = content.Replace("\r\n", "\n").Split('\n');
        return string.Join("\n", lines.Take(First).Append(Spec.Text("summary")).Concat(lines.Skip(Last + 1)));
    }
}

internal sealed class UiDemoState
{
    // Values belong to this preview instance only. They never enter history, export or a tool callback.
    private readonly Dictionary<string, string> values = new();
    public string Result { get; set; } = "";
    public string Value(JsonNode item) => values.GetValueOrDefault(item.Text("id"), item.Text("initial", ""));
    public void Set(JsonNode item, string value)
    {
        values[item.Text("id")] = value;
        Result = "";
    }
    public bool Visible(JsonNode item, Dictionary<string, JsonObject> nodes) =>
        item["when"] is not JsonObject rule ||
        nodes.TryGetValue(rule.Text("source"), out var source) && Value(source) == rule.Text("equals");
    public void Reset() { values.Clear(); Result = ""; }
}

// Snapshot at send time. This type never captures text fields, results, or any UI references.
internal sealed class UiDemoChoices
{
    private readonly Dictionary<(string Id, string Type), string> choices = new();

    public UiDemoChoices(UiDemo source)
    {
        foreach (var item in source.Spec.Array("elements").OfType<JsonObject>())
        {
            var type = item.Text("type");
            if (type is "switch" or "checkbox" or "slider" or "menu" or "tabs")
                choices[(item.Text("id"), type)] = source.State.Value(item);
        }
    }

    public void Apply(UiDemo revision)
    {
        foreach (var item in revision.Spec.Array("elements").OfType<JsonObject>())
        {
            var type = item.Text("type");
            if (!choices.TryGetValue((item.Text("id"), type), out string? value)) continue;
            bool valid = type switch
            {
                "switch" or "checkbox" => bool.TryParse(value, out _),
                "slider" => int.TryParse(value, out var level) && level is >= 0 and <= 100,
                "menu" or "tabs" => item.Array("options").Any(option => option?.ToString() == value),
                _ => false
            };
            if (valid) revision.State.Set(item, value);
        }
    }
}
