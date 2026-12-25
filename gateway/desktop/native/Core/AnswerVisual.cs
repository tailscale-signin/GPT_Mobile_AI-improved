using System.Globalization;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace Gateway.Desktop.Core;

// A bounded, inert reader shared by the native viewer and the cross-platform contracts.
// Never interpret provider markup, chart callbacks, script, style or network options.
internal sealed record AnswerVisual(string Kind, string Title, string[] Columns, string[][] Rows, string Note = "")
{
    public static bool Named(string language) => language.Trim().ToLowerInvariant() is
        "gpt-ui" or "gptmobile-visual" or "gpt-visual" or "chart" or "chartjs" or "chart.js" or
        "graph" or "visual" or "nexus-visual" or "diagram" or "mermaid";

    public static string Preview(string text)
    {
        if (!text.Contains("```") && !text.Contains("~~~")) return text;
        int start = 0, copy = 0;
        string marker = "";
        bool visual = false;
        var projected = new System.Text.StringBuilder();
        while (start < text.Length)
        {
            int end = text.IndexOf('\n', start);
            if (end < 0) end = text.Length;
            string line = text[start..end].Trim();
            if (marker.Length == 0 && (line.StartsWith("```") || line.StartsWith("~~~")))
            {
                marker = new string(line.TakeWhile(c => c == line[0]).ToArray());
                visual = Named(line[marker.Length..]);
                if (visual) projected.Append(text, copy, start - copy).Append("Preparing visual…");
            }
            else if (marker.Length >= 3 && line.Length >= marker.Length && line.All(c => c == marker[0]))
            {
                if (visual) copy = end;
                marker = "";
                visual = false;
            }
            start = end + 1;
        }
        if (visual) return projected.ToString();
        return copy == 0 ? text : projected.Append(text, copy, text.Length - copy).ToString();
    }

    public static double? Number(string value) =>
        double.TryParse(value, NumberStyles.Float, CultureInfo.InvariantCulture, out var n)
            && double.IsFinite(n) && Math.Abs(n) <= 1e100 ? n : null;

    private static string Cell(JsonElement value) => value.ValueKind switch
    {
        JsonValueKind.Null => "",
        JsonValueKind.String => value.GetString() ?? "",
        JsonValueKind.Number => value.GetRawText(),
        _ => throw new JsonException()
    };

    private static string Field(JsonElement obj, string key) =>
        obj.TryGetProperty(key, out var field) ? Cell(field) : "";

    public static AnswerVisual? Parse(string language, string raw)
    {
        language = language.Trim().ToLowerInvariant();
        if (raw.Length is < 2 or > 32768 || (!Named(language) && language is not ("" or "json"))) return null;
        if (language == "mermaid") return Flow(raw);
        if (!raw.TrimStart().StartsWith('{')) return null;
        try
        {
            using var data = JsonDocument.Parse(raw, new JsonDocumentOptions { MaxDepth = 12 });
            var root = data.RootElement;
            string kind = Field(root, "type"), title = Field(root, "title");
            string[] columns;
            string[][] rows;
            if (root.TryGetProperty("version", out var version))
            {
                if (version.GetRawText() is not ("1" or "2") ||
                    kind is not ("bars" or "grouped-bar" or "line" or "area" or "distribution" or "diagram" or
                        "table" or "metrics" or "overview" or "timeline" or "places" or "sources" or "scatter" or
                        "bubble" or "candlestick" or "box" or "band" or "interval" or "heatmap" or "stacked-bar" or
                        "forest" or "bullet")) return null;
                var names = root.GetProperty("columns");
                var records = root.GetProperty("rows");
                if (names.GetArrayLength() is < 2 or > 8 || records.GetArrayLength() is < 1 or > 64) return null;
                columns = names.EnumerateArray().Select(Cell).ToArray();
                rows = records.EnumerateArray().Select(row => row.EnumerateArray().Select(Cell).ToArray()).ToArray();
            }
            else
            {
                if (root.EnumerateObject().Any(p => p.Name is not ("title" or "type" or "data" or "options"))) return null;
                kind = kind switch
                {
                    "line" => "line", "bar" => "grouped-bar", "pie" or "doughnut" => "distribution", _ => ""
                };
                if (kind.Length == 0) return null;
                var chart = root.GetProperty("data");
                var categories = chart.GetProperty("labels");
                var series = chart.GetProperty("datasets");
                if (categories.GetArrayLength() is < 1 or > 64 || series.GetArrayLength() is < 1 or > 7 ||
                    kind == "distribution" && series.GetArrayLength() != 1) return null;
                var labels = categories.EnumerateArray().Select(Cell).ToArray();
                var datasets = series.EnumerateArray().ToArray();
                if (datasets.Any(d => d.TryGetProperty("type", out _) || d.TryGetProperty("yAxisID", out _) ||
                    d.TryGetProperty("stack", out _) || d.GetProperty("data").GetArrayLength() != labels.Length)) return null;
                columns = ["Category", .. datasets.Select((d, i) =>
                    Field(d, "label") is { Length: > 0 } label ? label : $"Series {i + 1}")];
                rows = labels.Select((label, i) =>
                    new[] { label }.Concat(datasets.Select(d => Cell(d.GetProperty("data")[i]))).ToArray()).ToArray();
            }
            if (title.Length > 200 || columns.Any(c => string.IsNullOrWhiteSpace(c) || c.Length > 120)
                || rows.Any(r => r.Length != columns.Length || string.IsNullOrWhiteSpace(r[0]) ||
                    r.Any(cell => cell.Length > 512))) return null;
            if (kind == "diagram" && (columns.Length != 2 || rows.Any(r => r[1].Length == 0))) return null;
            if (kind is "bars" or "grouped-bar" or "line" or "distribution" or "area")
            {
                var values = rows.SelectMany(row => row.Skip(1)).Where(v => v.Length != 0).ToArray();
                if (values.Length == 0 || values.Any(v => Number(v) == null)) return null;
            }
            string note = string.Join(" · ", new[] { Field(root, "dataStatus"), Field(root, "valueUnit"),
                Field(root, "caption") }.Where(s => s.Length != 0));
            return new AnswerVisual(kind, title.Length == 0 ? string.Join(" · ", columns.Skip(1)) : title, columns, rows, note);
        }
        catch (Exception error) when (error is JsonException or InvalidOperationException or KeyNotFoundException or FormatException)
        {
            return null;
        }
    }

    private static readonly Regex Edge = new(
        @"^([\w-]+)(?:\[([^\[\]<>]{1,80})\])?\s*-->\s*([\w-]+)(?:\[([^\[\]<>]{1,80})\])?$",
        RegexOptions.NonBacktracking);

    private static AnswerVisual? Flow(string text)
    {
        var lines = text.Split('\n', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries);
        if (lines.Length is < 2 or > 33 || !Regex.IsMatch(lines[0].TrimEnd(';'), @"^(graph|flowchart)\s+(TD|TB|LR|RL|BT)$")) return null;
        var nodes = new Dictionary<string, string>();
        var links = new List<string[]>();
        foreach (string line in lines.Skip(1))
        {
            var m = Edge.Match(line.TrimEnd(';'));
            if (!m.Success) return null;
            foreach (int i in new[] { 1, 3 })
            {
                string id = m.Groups[i].Value, name = m.Groups[i + 1].Value;
                if (id.Length > 80) return null;
                if (name.Length == 0) continue;
                if (nodes.TryGetValue(id, out var previous) && name != previous) return null;
                nodes[id] = name;
            }
            links.Add([m.Groups[1].Value, m.Groups[3].Value]);
        }
        return new AnswerVisual("diagram", "Flow", ["From", "To"],
            links.Select(edge => edge.Select(id => nodes.GetValueOrDefault(id, id)).ToArray()).ToArray());
    }
}
