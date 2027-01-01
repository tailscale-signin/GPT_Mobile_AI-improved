using System.Text.Json.Nodes;

namespace Gateway.Desktop.Core;

/// <summary>Preserve explicit PC selections across the legacy single and multiple model settings.</summary>
internal static class ImageModelSelection
{
    private static string Singular(bool pipelines) => pipelines ? "pipeline" : "model";
    private static string Plural(bool pipelines) => pipelines ? "pipelines" : "models";

    internal static string Read(JsonObject tools, bool pipelines = false)
    {
        string single = Singular(pipelines), many = Plural(pipelines);
        if (tools.ContainsKey(single) && tools.ContainsKey(many)) return "";
        JsonNode? source = tools.ContainsKey(many) ? tools[many] : tools[single];
        if (tools.ContainsKey(many) ? source is not JsonArray : source is not JsonValue) return "";
        JsonNode?[] values = source is JsonArray array ? array.ToArray() : [source];
        var selected = new List<string>();
        foreach (var node in values)
        {
            if (node is not JsonValue value || !value.TryGetValue<string>(out var id)) return "";
            selected.Add(id);
        }
        return Valid(selected, pipelines) ? string.Join(", ", selected) : "";
    }

    internal static void Write(JsonObject tools, string text, bool pipelines = false)
    {
        string[] selected = text.Split([',', '\r', '\n'], StringSplitOptions.TrimEntries | StringSplitOptions.RemoveEmptyEntries);
        if (!Valid(selected, pipelines))
            throw new InvalidOperationException(pipelines
                ? "Enter up to 16 different local Diffusers pipeline IDs, such as owner/model, separated by commas."
                : "Enter up to 16 different local image model IDs without paths or addresses, separated by commas.");
        string single = Singular(pipelines), many = Plural(pipelines);
        tools.Remove(single);
        tools.Remove(many);
        if (selected.Length == 1) tools[single] = selected[0];
        else tools[many] = new JsonArray(selected.Select(id => (JsonNode?)JsonValue.Create(id)).ToArray());
    }

    private static bool Valid(IReadOnlyCollection<string> selected, bool pipelines) =>
        selected.Count is >= 1 and <= 16 && selected.Distinct(StringComparer.Ordinal).Count() == selected.Count &&
        selected.All(id => id.Length is >= 1 and <= 128 && !id.Contains("..", StringComparison.Ordinal) &&
            (pipelines ? id.Split('/').Length is >= 1 and <= 2 && id.Split('/').All(Segment)
                : Segment(id) && !id.EndsWith("-cloud", StringComparison.OrdinalIgnoreCase)));

    private static bool Segment(string id) => id.Length > 0 && char.IsAsciiLetterOrDigit(id[0]) &&
        id.All(c => char.IsAsciiLetterOrDigit(c) || c is '_' or '.' or '-');
}
