using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace Gateway.Desktop.Core;

/// <summary>Only a validated local listing determines controls and current installation state.</summary>
public sealed class PluginCatalog
{
    public JsonObject[] Plugins { get; }
    public JsonObject[] Packs { get; }
    private readonly Dictionary<string, JsonObject> byId;
    public int Installed => Plugins.Count(plugin => plugin.Text("state") != "available");

    public PluginCatalog(JsonObject listing)
    {
        const string invalid = "This plugin list is incomplete or incompatible. Refresh it or update Gateway.";
        if (listing.Number("version") != 1 || listing["plugins"] is not JsonArray plugins || plugins.Count == 0 ||
            listing["packs"] is not JsonArray packs) throw new InvalidOperationException(invalid);
        byId = new(StringComparer.Ordinal);
        foreach (var plugin in plugins)
        {
            if (plugin is not JsonObject entry || string.IsNullOrWhiteSpace(entry.Text("id", "")) ||
                string.IsNullOrWhiteSpace(entry.Text("title", "")) || string.IsNullOrWhiteSpace(entry.Text("category", "")) ||
                entry.Text("state") is not ("available" or "enabled" or "disabled") || !byId.TryAdd(entry.Text("id"), entry) ||
                entry.Flag("skip_auto_install") && (!entry.Text("id").StartsWith("paired.", StringComparison.Ordinal) ||
                    entry.Text("state") != "available" || entry.Flag("can_link") || entry["managed_by"] != null))
                throw new InvalidOperationException(invalid);
        }
        var packIds = new HashSet<string>();
        foreach (var pack in packs)
        {
            if (pack is not JsonObject item || string.IsNullOrWhiteSpace(item.Text("id", "")) ||
                string.IsNullOrWhiteSpace(item.Text("title", "")) || !packIds.Add(item.Text("id")) ||
                item["plugins"] is not JsonArray members || members.Count == 0 ||
                members.Any(id => id is null || !byId.ContainsKey(id.ToString())))
                throw new InvalidOperationException(invalid);
        }
        Plugins = byId.Values.OrderBy(entry => entry.Text("title"), StringComparer.CurrentCultureIgnoreCase).ToArray();
        Packs = packs.OfType<JsonObject>().ToArray();
    }

    public int Enabled => Plugins.Count(plugin => plugin.Text("state") == "enabled");

    // Lookup only returns navigation destinations. Never infer a command from search text.
    public IEnumerable<(string Label, string Route, string Id, string Status)> Destinations(string query)
    {
        string key = query.Trim();
        if (key.Length == 0) yield break;
        foreach (var entry in Filter(false, false, "", key)
            .OrderByDescending(item => item.Text("id").Equals(key, StringComparison.OrdinalIgnoreCase) ||
                item.Text("title").Equals(key, StringComparison.OrdinalIgnoreCase))
            .ThenByDescending(item => item.Text("title").Contains(key, StringComparison.OrdinalIgnoreCase))
            .ThenByDescending(item => item.Text("state") == "enabled"))
        {
            string status = entry.Text("state") switch
            {
                "enabled" => "Enabled", "disabled" => "Off",
                _ when entry.Flag("skip_auto_install") => "Removed",
                _ => "Available"
            };
            yield return (entry.Text("title"), "Marketplace/Plugins", entry.Text("id"),
                entry.Text("category") + "  ·  " + status);
        }
        foreach (var pack in Filter(true, false, "", key))
            yield return (pack.Text("title"), "Marketplace/Starter packs", pack.Text("id"), "Starter pack");
    }

    public static string ForDraft(JsonObject plugin, string output)
    {
        if (plugin.Text("state") != "enabled" || string.IsNullOrWhiteSpace(output) || output.Contains('\0'))
            throw new InvalidOperationException("Run an enabled plugin first.");
        string value = "Gateway result · " + plugin.Text("title") + "\n" + output;
        if (value.Length > 32000) throw new InvalidOperationException("Copy a shorter selection to your chat.");
        return value;
    }

    // A locally generated list may suggest an editable next step. Never interpret
    // data returned by a live lookup as another command.
    public static (string Label, string Input, string Hint)? LookupExample(string input, JsonObject listing)
    {
        if (JsonNode.Parse(input) is not JsonObject request || request.Count != 1 || request.Text("action") != "list" ||
            listing["example"] is not JsonObject example || example["name"] is not JsonValue name ||
            !name.TryGetValue<string>(out var operation) || string.IsNullOrWhiteSpace(operation) ||
            !listing.Array("operations").Any(op => JsonNode.DeepEquals(op, name)) ||
            example.Any(pair => pair.Key is not ("name" or "arguments"))) return null;
        bool lookup = example.ContainsKey("arguments");
        if (lookup && example["arguments"] is not JsonObject) return null;
        string text = example.ToJsonString(new JsonSerializerOptions { WriteIndented = true });
        if (Encoding.UTF8.GetByteCount(text) > 16384) return null;
        return lookup
            ? ("Edit sample lookup", text, "Review the public input. Run sends it to the provider through this PC.")
            : ("Inspect fields", text, "Run contacts the provider to inspect the fields for this operation.");
    }

    public static string InstallAction(JsonObject entry) =>
        entry.Text("id").StartsWith("paired.", StringComparison.Ordinal) ? "install_enable" : "install";

    public bool Confirms(string action, string id, PluginCatalog previous)
    {
        if (action == "install_pack")
        {
            var pack = previous.Packs.FirstOrDefault(p => p.Text("id") == id);
            return pack is not null && previous.Members(pack).All(member =>
                byId.TryGetValue(member.Text("id"), out var current) &&
                current.Text("state") == (member.Text("state") == "disabled" ? "disabled" : "enabled"));
        }
        if (!byId.TryGetValue(id, out var entry) || !previous.byId.ContainsKey(id)) return false;
        return action switch
        {
            "install" => entry.Text("state") == (id.StartsWith("paired.", StringComparison.Ordinal) ? "disabled" : "enabled"),
            "install_enable" => entry.Text("state") == "enabled" && entry.Flag("can_link") && entry["managed_by"] is null,
            "enable" => entry.Text("state") == "enabled",
            "disable" => entry.Text("state") == "disabled",
            "remove" => entry.Text("state") == "available",
            _ => false
        };
    }

    public JsonObject[] Members(JsonObject pack) =>
        pack.Array("plugins").Select(id => byId[id!.ToString()]).ToArray();

    public JsonObject[] Filter(bool packs, bool installedOnly, string category, string query)
    {
        var words = query.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries);
        return (packs ? Packs : Plugins).Where(entry =>
        {
            if (!packs && (installedOnly && entry.Text("state") == "available" ||
                category.Length > 0 && category != entry.Text("category"))) return false;
            var search = string.Join(" ", entry.Text("title"), entry.Text("description"), entry.Text("category", ""), entry.Text("id"));
            if (packs) search += " " + string.Join(" ", Members(entry).Select(member => member.Text("title")));
            return words.All(word => search.Contains(word, StringComparison.OrdinalIgnoreCase));
        }).ToArray();
    }

    public static JsonObject RunRequest(JsonObject plugin, string input)
    {
        if (plugin.Text("state") != "enabled") throw new InvalidOperationException("Enable this plugin to run it.");
        if (string.IsNullOrWhiteSpace(input)) throw new InvalidOperationException("Enter text or use the example.");
        if (Encoding.UTF8.GetByteCount(input) > 16384) throw new InvalidOperationException("Shorten the input to 16 KiB or less.");
        return new JsonObject { ["action"] = "run", ["id"] = plugin.Text("id"), ["input"] = input };
    }

    public static string ReadOutput(JsonObject result, string expectedId)
    {
        if (result.Number("version") != 1 || result.Text("id") != expectedId ||
            result["output"] is not JsonValue value || !value.TryGetValue<string>(out var output) ||
            output is null || Encoding.UTF8.GetByteCount(output) > 65536)
            throw new InvalidOperationException("Gateway could not confirm this plugin’s result. Refresh the catalog.");
        return output;
    }
}

// Scoped to one open Marketplace page. Neither plugin inputs nor results go into preferences.
internal sealed class PluginWorkspace
{
    private readonly Dictionary<string, (JsonObject Plugin, string Input, string? Output)> entries = new();

    public void Remember(JsonObject plugin, string input, string? output = null) =>
        entries[plugin.Text("id")] = (plugin, input, output);

    public (string Input, string? Output) Restore(JsonObject plugin)
    {
        if (entries.TryGetValue(plugin.Text("id"), out var entry) && JsonNode.DeepEquals(entry.Plugin, plugin))
            return (entry.Input, entry.Output);
        return (plugin.Text("example", ""), null);
    }

    public void Reconcile(PluginCatalog catalog)
    {
        var enabled = catalog.Plugins.Where(item => item.Text("state") == "enabled").ToDictionary(item => item.Text("id"));
        foreach (var (id, saved) in entries.ToArray())
            if (!enabled.TryGetValue(id, out var current) || !JsonNode.DeepEquals(current, saved.Plugin))
                entries.Remove(id);
    }
}
