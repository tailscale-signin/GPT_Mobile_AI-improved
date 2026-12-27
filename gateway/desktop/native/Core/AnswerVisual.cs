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
        "graph" or "visual" or "nexus-visual" or "diagram" or "mermaid" or "chart-json" or "graph-json" or "gptmobile-chart";

    private static readonly Regex ChartType = new(
        @"""type""\s*:\s*""(line|bar|pie|doughnut|grouped-bar|diagram|timeline)""", RegexOptions.NonBacktracking);

    private static bool ChartPrefix(string text, int start)
    {
        if (start >= text.Length) return false;
        string sample = text.Substring(start, Math.Min(768, text.Length - start)).TrimStart();
        return sample.StartsWith('{') && ChartType.IsMatch(sample) &&
            (sample.Contains("\"labels\"") || sample.Contains("\"columns\""));
    }

    public static string Preview(string text, string? demoLabel = null)
    {
        if (demoLabel == null && text.Length <= 32768 && ChartPrefix(text, 0)) return "Preparing visual…";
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
                string language = line[marker.Length..].Trim().ToLowerInvariant();
                visual = language == "nexus-ui" || demoLabel == null &&
                    (Named(language) || (language is "json" or "") && ChartPrefix(text, end + 1));
                if (visual) projected.Append(text, copy, start - copy).Append(language == "nexus-ui" ? demoLabel ?? "Preparing preview…" : "Preparing visual…");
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
        if (!raw.TrimStart().StartsWith('{')) return language == "json" ? null : Diagram(raw);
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
                bool compact = root.TryGetProperty("labels", out _);
                var names = root.EnumerateObject().Select(p => p.Name).ToArray();
                if (names.Distinct().Count() != names.Length) return null;
                if (compact)
                {
                    if (names.Any(n => n is not ("title" or "type" or "data" or "values" or "labels" or "label" or "datasets"))
                        || names.Count(n => n is "data" or "values" or "datasets") != 1) return null;
                }
                else if (names.Any(n => n is not ("title" or "type" or "data" or "options"))) return null;
                kind = kind switch
                {
                    "line" => "line", "bar" => "grouped-bar", "pie" or "doughnut" => "distribution", _ => ""
                };
                if (kind.Length == 0) return null;
                var chart = compact ? root : root.GetProperty("data");
                var categories = chart.GetProperty("labels");
                if (categories.GetArrayLength() is < 1 or > 64) return null;
                var labels = categories.EnumerateArray().Select(Cell).ToArray();
                var dataColumns = new List<JsonElement>();
                var headings = new List<string> { "Category" };
                if (compact && !chart.TryGetProperty("datasets", out _))
                {
                    dataColumns.Add(chart.TryGetProperty("values", out var values) ? values : chart.GetProperty("data"));
                    headings.Add(chart.TryGetProperty("label", out var label) ? Cell(label) : "Value");
                }
                else
                {
                    var series = chart.GetProperty("datasets");
                    if (series.GetArrayLength() is < 1 or > 7) return null;
                    foreach (var dataset in series.EnumerateArray())
                    {
                        if (dataset.TryGetProperty("type", out _) || dataset.TryGetProperty("yAxisID", out _) ||
                            dataset.TryGetProperty("stack", out _)) return null;
                        headings.Add(Field(dataset, "label") is { Length: > 0 } label ? label : $"Series {headings.Count}");
                        dataColumns.Add(dataset.GetProperty("data"));
                    }
                }
                if (dataColumns.Any(d => d.GetArrayLength() != labels.Length)) return null;
                columns = headings.ToArray();
                rows = labels.Select((name, i) => new[] { name }.Concat(dataColumns.Select(d => Cell(d[i]))).ToArray()).ToArray();
                return Series(kind, title.Length == 0 ? string.Join(" · ", columns.Skip(1)) : title, columns, rows);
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

    private static bool Label(string value, int limit) =>
        !string.IsNullOrWhiteSpace(value) && value.Length <= limit && !value.Any(char.IsControl);

    private static readonly Regex DecimalValue = new(@"^-?[0-9]{1,24}(?:\.[0-9]{1,12})?\z", RegexOptions.NonBacktracking);

    private static AnswerVisual? Series(string kind, string title, string[] columns, string[][] rows)
    {
        bool shares = kind == "distribution";
        if (!Label(title, 120) || columns.Length is < 2 or > 8 || columns.Any(c => !Label(c, 80))
            || columns.Distinct().Count() != columns.Length || rows.Length is < 1 or > 64
            || shares && (columns.Length != 2 || rows.Length > 12)
            || rows.Select(r => r[0]).Distinct().Count() != rows.Length) return null;
        foreach (var row in rows)
        {
            if (!Label(row[0], shares ? 80 : 256) || row.Length != columns.Length) return null;
            foreach (string cell in row.Skip(1))
            {
                if (cell.Length == 0 && !shares) continue;
                if (!DecimalValue.IsMatch(cell) || Number(cell) is not double n || shares && n < 0) return null;
            }
        }
        for (int i = 1; i < columns.Length; i++)
            if (!rows.Any(row => row[i].Length != 0)) return null;
        return new AnswerVisual(kind, title, columns, rows);
    }

    private static readonly Regex Node = new(
        @"^([\w-]+)(?:\[([^\[\]<>]+)\]|\(([^()<>]+)\)|\{([^{}<>]+)\})?$", RegexOptions.NonBacktracking);
    private static readonly Regex Pie = new(@"^pie(?:\s+showData)?(?:\s+title\s+(.+))?$", RegexOptions.NonBacktracking);
    private static readonly Regex Slice = new(@"^""([^""<>]+)""\s*:\s*([0-9]+(?:\.[0-9]+)?)$", RegexOptions.NonBacktracking);
    private static readonly Regex Axis = new(
        @"^""([^""]+)""(?:\s+-?[0-9]+(?:\.[0-9]+)?\s*-->\s*-?[0-9]+(?:\.[0-9]+)?)?$", RegexOptions.NonBacktracking);

    private static string Unquote(string value) =>
        value.Length >= 2 && value[0] == '"' && value[^1] == '"' ? value[1..^1] : value;

    private static AnswerVisual? Diagram(string text)
    {
        if (text.Contains('<') || text.Contains("%%")) return null;
        string[] lines = text.Split('\n').Select(line => line.Trim().TrimEnd(';'))
            .Where(line => line.Length > 0).Take(67).ToArray();
        if (lines.Length is < 2 or > 66) return null;
        var body = lines.Skip(1);
        if (lines[0] is "xychart" or "xychart-beta") return XY(body);
        var pie = Pie.Match(lines[0]);
        if (pie.Success)
        {
            var slices = new List<string[]>();
            foreach (var line in body)
            {
                var m = Slice.Match(line);
                if (!m.Success) return null;
                slices.Add([m.Groups[1].Value, m.Groups[2].Value]);
            }
            return Series("distribution", pie.Groups[1].Success ? pie.Groups[1].Value : "Distribution",
                ["Category", "Value"], slices.ToArray());
        }
        if (!Regex.IsMatch(lines[0], @"^(graph|flowchart)\s+(TD|TB|LR|RL|BT)$")) return null;
        var nodes = new Dictionary<string, string>();
        var links = new List<(string From, string To)>();
        foreach (var line in body)
        {
            var chain = line.Split("-->", 34, StringSplitOptions.TrimEntries);
            if (chain.Length is < 2 or > 33 || links.Count + chain.Length - 1 > 32) return null;
            string? prior = null;
            foreach (var expression in chain)
            {
                var m = Node.Match(expression);
                if (!m.Success) return null;
                string id = m.Groups[1].Value;
                if (id.Length > 64) return null;
                string name = Unquote(m.Groups[2].Value + m.Groups[3].Value + m.Groups[4].Value);
                nodes.TryAdd(id, "");
                if (name.Length > 0)
                {
                    if (!Label(name, 64) || nodes[id].Length > 0 && nodes[id] != name) return null;
                    nodes[id] = name;
                }
                if (prior != null) links.Add((prior, id));
                prior = id;
            }
        }
        string Name(string id) => nodes[id].Length == 0 ? id : nodes[id];
        if (nodes.Count > 16 || nodes.Keys.Select(Name).Distinct().Count() != nodes.Count
            || links.Distinct().Count() != links.Count) return null;
        return new AnswerVisual("diagram", "Flow", ["From", "To"],
            links.Select(edge => new[] { Name(edge.From), Name(edge.To) }).ToArray());
    }

    private static AnswerVisual? XY(IEnumerable<string> lines)
    {
        string? title = null, axis = null, kind = null;
        string[]? labels = null, values = null;
        foreach (var line in lines)
        {
            int space = line.IndexOf(' ');
            if (space < 1) return null;
            string key = line[..space], body = line[(space + 1)..].Trim();
            if (key == "title" && title == null) title = Unquote(body);
            else if (key == "y-axis" && axis == null)
            {
                var match = Axis.Match(body);
                if (!match.Success) return null;
                axis = match.Groups[1].Value;
            }
            else if (body.StartsWith('[') && body.EndsWith(']'))
            {
                var parts = body[1..^1].Split(',', 65, StringSplitOptions.TrimEntries).Select(Unquote).ToArray();
                if (parts.Length > 64 || parts.Any(v => string.IsNullOrWhiteSpace(v) || v.Contains('"'))) return null;
                if (key == "x-axis" && labels == null) labels = parts;
                else if ((key is "bar" or "line") && values == null)
                {
                    kind = key == "bar" ? "grouped-bar" : "line";
                    values = parts;
                }
                else return null;
            }
            else return null;
        }
        if (labels == null || values == null || kind == null || labels.Length != values.Length) return null;
        return Series(kind, title ?? axis ?? "Chart", ["Category", axis ?? "Value"],
            labels.Zip(values, (x, y) => new[] { x, y }).ToArray());
    }
}
