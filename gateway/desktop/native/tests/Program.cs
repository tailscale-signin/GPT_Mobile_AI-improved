using Gateway.Desktop.Core;
using Gateway.Desktop;
using System.Text.Json.Nodes;

int count = 0;
void Check(bool result, string name) { if (!result) throw new Exception(name); count++; }
void Reject(string line)
{
    try { BridgeFrame.Parse(line); }
    catch (InvalidOperationException error)
    {
        Check(!error.Message.Contains("PRIVATE_REPLY") && !error.Message.Contains("SECRET_TOKEN"), "Rejected payload remains private");
        count++; return;
    }
    throw new Exception("Malformed bridge frame was accepted");
}
string Frame(string kind, JsonNode? value) => new JsonObject { ["protocol"] = "gptmobile.desktop.v1", ["event"] = kind, ["value"] = value }.ToJsonString();
void CheckPhoneAndMarketplace()
{
    void MustReject(Action action, string description)
    {
        try { action(); }
        catch (InvalidOperationException) { count++; return; }
        throw new Exception(description);
    }
    var pairing = new JsonObject { ["code"] = "6QNA", ["seconds_left"] = 180, ["expires_at"] = 1180 };
    Check(PairingCodePresentation.Remaining(pairing, 1000) == 180 &&
          PairingCodePresentation.Remaining(pairing, 1179) == 1 &&
          PairingCodePresentation.Remaining(pairing, 1180) == 0, "Pairing code expires without reissuing");
    foreach (string invalid in new[] { "", "CODE", "ABC1", "AAAAA", "AAAA\n" })
    {
        pairing["code"] = invalid;
        Check(PairingCodePresentation.Remaining(pairing, 1000) == 0, "Invalid code stays hidden");
    }
    pairing["code"] = "6QNA";
    pairing["seconds_left"] = 181;
    Check(PairingCodePresentation.Remaining(pairing, 1000) == 0, "Overlong code lifetime stays hidden");
    CheckPhoneApprovals();
    void CheckPhoneApprovals()
    {
        var phone = new JsonObject
        {
            ["pairing_id"] = "ask_first_popup", ["device_id"] = "new_grant", ["phone_request"] = true, ["code_claimed"] = false,
            ["device_name"] = "Android 16", ["approval_match"] = "03CD E758 94BF",
            ["expires_at"] = 1180, ["state"] = "awaiting_confirmation", ["role"] = "owner",
            ["key_fingerprint"] = new string('e', 64)
        };
        var queue = new PhoneApprovalQueue();
        JsonObject RequestList(params JsonObject[] requests) => new()
        {
            ["items"] = new JsonArray(requests.Select(request => request.DeepClone()).ToArray())
        };
        var manual = phone.DeepClone().AsObject();
        manual.Remove("phone_request");
        manual["code_claimed"] = true;
        manual["pairing_id"] = "ask_manual";
        queue.Update(RequestList(phone, phone, manual), 1000);
        var request = queue.Next(1000)!;
        Check(request.Name == "Android 16" && request.Match == "03CD E758 94BF" && !request.ByCode &&
              queue.Pending.Length == 2, "Phone request and fallback code claims are both reviewable");
        queue.Update(RequestList(phone, manual), 1001);
        Check(queue.Contains(request, 1001) && queue.Next(1001)?.Id == "ask_manual" &&
              queue.Next(1001) is null, "A dismissed request stays in Devices without spawning duplicate prompts");
        Check(request.Decision(true, 1179).Flag("approved") && !request.Decision(false, 1179).Flag("approved") &&
              request.Decision(false, 1179).Text("pairing_id") == request.Id, "Confirm and decline use the original request ID");
        MustReject(() => request.Decision(true, 1180), "Expired request cannot be approved");
        var receipt = new JsonObject { ["pairing_id"] = request.Id, ["state"] = "approved" };
        Check(request.Confirmed(receipt, true) && !request.Confirmed(receipt, false), "Check the local decision receipt");
        receipt["pairing_id"] = "ask_second_popup";
        Check(!request.Confirmed(receipt, true), "Another phone's receipt cannot confirm approval");
        var result = phone.DeepClone().AsObject();
        foreach (string state in new[] { "approved", "denied", "cancelled", "awaiting_confirmation" })
        {
            result["state"] = state;
            Check(request.Reconcile(RequestList(manual, result), 1002) == state,
                "Recover the exact local decision after a lost receipt: " + state);
        }
        result["state"] = "approved";
        Check(request.Reconcile(RequestList(result), 1180) is null &&
              request.Reconcile(RequestList(result, result), 1002) is null &&
              request.Reconcile(RequestList(manual), 1002) is null, "Expired, ambiguous and absent receipts cannot confirm pairing");
        foreach (string field in new[] { "key_fingerprint", "device_id", "repositories", "approval_match" })
        {
            var changed = result.DeepClone().AsObject();
            changed[field] = "changed";
            Check(request.Reconcile(RequestList(changed), 1002) is null, "Do not accept another grant's " + field);
        }
        var device = new JsonObject { ["device_id"] = "old_grant", ["revoked"] = false, ["key_fingerprint"] = request.Fingerprint };
        Check(!request.Trusted(device), "A pre-existing grant for the same phone cannot confirm a new request");
        device["device_id"] = "new_grant";
        Check(request.Trusted(device), "Only a saved matching grant confirms pairing");
        device["revoked"] = true;
        Check(!request.Trusted(device), "A revoked grant is never reported as paired");
        queue.Update(RequestList(manual), 1010);
        Check(!queue.Contains(request, 1010) && queue.Next(1010) is null, "Phone cancellation retires only that request");
        queue.Update(RequestList(phone, manual), 1180);
        Check(queue.Pending.Length == 0 && queue.Next(1180) is null, "Expiry removes all pending requests");
        foreach (var (key, invalidValue) in new (string, JsonNode?)[]
                 {
                     ("approval_match", "1234 5678"), ("key_fingerprint", "1234"),
                     ("phone_request", false), ("code_claimed", true), ("role", "guest"),
                     ("expires_at", 1181), ("expires_at", 1179.5), ("state", "approved"),
                     ("state", "denied"), ("pairing_id", null)
                 })
        {
            var invalid = phone.DeepClone().AsObject();
            invalid[key] = invalidValue;
            Check(PhoneApproval.Read(invalid, 1000) is null, "Reject invalid pairing field " + key);
        }
        phone["device_name"] = "Android\u202Ehidden";
        Check(PhoneApproval.Read(phone, 1000)?.Name == "Android phone", "Never render formatting controls in phone names");
        var signalRoot = Directory.CreateTempSubdirectory();
        try
        {
            var data = signalRoot.CreateSubdirectory("data");
            long ticks = 0;
            var wake = new PhoneApprovalSignals(signalRoot.FullName, () => ticks);
            string heartbeat = Path.Combine(data.FullName, "phone-approval-listening.json");
            Check(wake.Observe() == "" && File.ReadAllText(heartbeat) == "{}", "Desktop announces availability without phone metadata");
            string wakeFile = Path.Combine(data.FullName, "phone-approval-ready.json");
            File.WriteAllText(wakeFile, """{"signal":"abc"}""");
            string first = wake.Observe()!;
            File.WriteAllText(wakeFile, """{"signal":"def"}""");
            File.SetLastWriteTimeUtc(heartbeat, DateTime.UtcNow.AddMinutes(-1));
            ticks += 6000;
            Check(wake.Observe(bridgeBusy: true) is null && File.GetLastWriteTimeUtc(heartbeat) > DateTime.UtcNow.AddSeconds(-15),
                "A busy supervisor cannot expire the desktop pairing listener");
            Check(first.Length > 0 && wake.Observe() is { Length: > 0 } second && first != second,
                "A request arriving during a slow decision wakes the tray once the bridge is free");
            File.WriteAllText(wakeFile, new string('a', 513));
            Check(wake.Observe() == "", "Ignore oversized signals");
            wake.Stop();
            ticks += 6000;
            Check(wake.Observe() is null && !File.Exists(heartbeat), "Late ticks cannot re-advertise a closed window");
        }
        finally { signalRoot.Delete(recursive: true); }
    }

    var listing = JsonNode.Parse("""
        {"version":1,
         "plugins":[{"id":"word-count","title":"Word counter","description":"Count words","category":"Writing","state":"enabled"},
                    {"id":"contrast","title":"Contrast ratio","description":"Check colour","category":"Colour","state":"disabled"},
                    {"id":"gradient","title":"Gradient","description":"Mix colour","category":"Colour","state":"available"}],
         "packs":[{"id":"starter","title":"Quick start","plugins":["word-count","contrast"]}]}
        """)!.AsObject();
    var plugins = new PluginCatalog(listing);
    Check(plugins.Installed == 2 && plugins.Filter(false, true, "Colour", "").Single().Text("id") == "contrast",
        "Installed list includes disabled tools and honors categories");
    Check(plugins.Filter(false, false, "", "COLOUR mix").Single().Text("id") == "gradient",
        "Plugin search combines multiple terms case-insensitively");
    Check(plugins.Filter(true, false, "", "contrast").Single().Text("id") == "starter",
        "Packs can be found by member name");
    var wordCount = plugins.Filter(false, false, "Writing", "").Single();
    var destination = plugins.Destinations("WORD counter").First();
    Check(destination.Route == "Marketplace/Plugins" && destination.Id == "word-count" && destination.Status.Contains("Enabled"),
        "Find an enabled plugin by name without running it");
    Check(plugins.Destinations("  ").Count() == 0 && plugins.Destinations("contrast").Last().Route == "Marketplace/Starter packs",
        "Global search omits idle catalog and includes packs by member name");
    Check(PluginCatalog.ForDraft(wordCount, "Words: 2") == "Gateway result · Word counter\nWords: 2",
        "Draft contains tool title and output only");
    MustReject(() => PluginCatalog.ForDraft(wordCount, new string('X', 32000)), "Draft should include heading in its limit");
    MustReject(() => PluginCatalog.ForDraft(wordCount, " "), "Empty plugin output offered for drafting");
    var session = new PluginWorkspace();
    session.Remember(wordCount, "one two", "Words: 2");
    var refreshed = listing.DeepClone().AsObject();
    refreshed["plugins"]![1]!["state"] = "enabled";
    var current = new PluginCatalog(refreshed);
    Check(current.UpdateNotice(plugins) == "Contrast ratio · Ready on this PC", "Phone enablement identifies the newly ready tool");
    Check(plugins.UpdateNotice(current) == "Contrast ratio · Disabled on this PC", "Phone disablement identifies the tool to stop using");
    session.Reconcile(current);
    Check(session.Restore(current.Plugins.Single(row => row.Text("id") == "word-count")) == ("one two", "Words: 2"),
        "Unrelated install does not discard a result");
    Check(session.Restore(current.Plugins.Single(row => row.Text("id") == "contrast")).Output == null,
        "An unrelated plugin cannot display the previous result");
    session.Remember(wordCount, "three");
    Check(session.Restore(wordCount) == ("three", null), "Editing input invalidates the previous result");
    session.Remember(wordCount, "three", "Words: 1");
    refreshed["plugins"]![0]!["state"] = "disabled";
    session.Reconcile(new PluginCatalog(refreshed));
    session.Reconcile(plugins);
    Check(session.Restore(wordCount) == ("", null), "Disabling and re-enabling cannot resurrect private data");
    session.Remember(wordCount, "private", "Words: 1");
    refreshed["plugins"]![0]!["state"] = "enabled";
    refreshed["plugins"]![0]!["managed_by"] = "another-owner";
    session.Reconcile(new PluginCatalog(refreshed));
    Check(session.Restore(wordCount) == ("", null), "A management change clears page-local data");
    const string listCommand = """{"action":"list"}""";
    var operations = JsonNode.Parse("""
        {"operations":["search"],"example":{"name":"search","arguments":{"query":"Toronto"}}}
        """)!.AsObject();
    var lookup = PluginCatalog.LookupExample(listCommand, operations);
    Check(lookup is { } sample && JsonNode.DeepEquals(JsonNode.Parse(sample.Input), operations["example"]) &&
        sample.Hint.Contains("provider"), "Example can be reviewed before sending a public query");
    Check(PluginCatalog.LookupExample("""{"name":"search"}""", operations) == null,
        "Never convert a live provider reply into the next command");
    operations["example"]!.AsObject().Remove("arguments");
    Check(PluginCatalog.LookupExample(listCommand, operations)?.Label == "Inspect fields",
        "Name-only sample opens a field inspection");
    operations["example"]!["name"] = "other";
    Check(PluginCatalog.LookupExample(listCommand, operations) == null, "Example requires an advertised operation");
    var lookupRow = JsonNode.Parse("""
        {"id":"paired.polyhaven","state":"enabled","title":"Poly Haven",
         "quick_search":{"operation":"assets","mode":"query","limit":100}}
        """)!.AsObject();
    var search = CatalogSearch.From(lookupRow)!;
    string structured = search.Command("  oak \"floor\"  ");
    Check(JsonNode.Parse(structured)!.Text("name") == "assets" && search.Fields(structured)?.First == "oak \"floor\"",
        "Query is data and cannot select an operation");
    Check(search.Fields(listCommand) == null && search.Fields("") == null &&
        search.Fields("""{"name":"assets","arguments":{"query":"oak"},"dailyLimit":3}""") == null,
        "Custom or incomplete JSON does not silently change to a simple lookup");
    MustReject(() => search.Command(new string('x', 99) + "🌎"), "Over-limit UTF-16 search terms are refused");
    MustReject(() => search.Command("oak\nfloor"), "Reject multiline queries");
    lookupRow["state"] = "disabled";
    Check(CatalogSearch.From(lookupRow) == null, "Disabled provider cannot offer quick search");
    lookupRow["state"] = "enabled";
    lookupRow["id"] = "word-count";
    Check(CatalogSearch.From(lookupRow) == null, "No network search on offline tools");
    lookupRow["id"] = "paired.usgs";
    lookupRow["quick_search"] = JsonNode.Parse("""{"operation":"earthquakes","mode":"coordinates","limit":0}""");
    var location = CatalogSearch.From(lookupRow)!;
    string request = location.Command("43.65", "-79.38");
    Check(location.Fields(request) == ("43.65", "-79.38") && JsonNode.Parse(request)!.Object("arguments").Number("latitude") == 43.65,
        "Coordinates serialize as numbers without a locale-dependent decimal separator");
    MustReject(() => location.Command("90.1", "0"), "Reject invalid latitude");
    MustReject(() => location.Command("0", "-180.1"), "Reject invalid longitude");
    MustReject(() => location.Command("NaN", "1"), "Reject non-finite coordinates");
    var evidence = JsonNode.Parse("""
        {"provider":"Poly Haven","data":{"results":[{"title":"Oak floor","id":"oak_floor","url":"https://polyhaven.com/a/oak_floor"}]},
         "attribution":"Credit the source.","truncated":true,"continuation":"Narrow the search."}
        """)!;
    var block = new JsonObject { ["type"] = "text", ["text"] = evidence.ToJsonString() };
    var envelope = new JsonObject { ["content"] = new JsonArray(block), ["isError"] = false };
    string summary = CatalogSearch.ReadableResult(envelope, "Poly Haven")!;
    Check(summary.Contains("Oak floor") && summary.Contains("https://polyhaven.com/a/oak_floor") &&
        summary.Contains("Credit the source.") && summary.Contains("Narrow the search."), "Keep source, attribution and limits");
    Check(CatalogSearch.ReadableResult(envelope, "Another provider") == null, "Do not mislabel another provider");
    block["text"] = "No connection";
    envelope["isError"] = true;
    Check(CatalogSearch.ReadableResult(envelope, "Poly Haven") == "No connection", "Show a readable lookup error");
    Check(PluginCatalog.RunRequest(wordCount, "Nexus AI").Text("input") == "Nexus AI", "Run preserves text");
    MustReject(() => PluginCatalog.RunRequest(plugins.Filter(false, true, "Colour", "").Single(), "text"),
        "Disabled plugin ran");
    MustReject(() => PluginCatalog.RunRequest(wordCount, new string('é', 8193)), "UTF-8 byte budget ignored");
    var reply = new JsonObject { ["version"] = 1, ["id"] = "word-count", ["output"] = "Words: 2" };
    Check(PluginCatalog.ReadOutput(reply, "word-count") == "Words: 2", "Run result stays bound to the selected tool");
    MustReject(() => PluginCatalog.ReadOutput(reply, "contrast"), "Mismatched run displayed");
    Check(plugins.Enabled == 1 && PluginCatalog.InstallAction(wordCount) == "install", "Offline availability");
    Check(plugins.Confirms("install_pack", "starter", plugins), "Pack keeps previously disabled members off");
    var incomplete = listing.DeepClone().AsObject();
    incomplete.Array("plugins")[0]!["state"] = "available";
    Check(!new PluginCatalog(incomplete).Confirms("install_pack", "starter", plugins), "Missing pack member cannot report success");
    var shared = JsonNode.Parse("""
        {"id":"paired.earth","category":"Public connections","title":"Earth","state":"available"}
        """)!.AsObject();
    Check(PluginCatalog.InstallAction(shared) == "install_enable", "Public connection uses a single install action");
    var before = listing.DeepClone().AsObject();
    before.Array("plugins").Add(shared);
    var previous = new PluginCatalog(before.DeepClone().AsObject());
    Check(!previous.Confirms("remove", "paired.earth", previous),
        "A missing connection alone cannot promise that automatic sync will leave it removed");
    shared["skip_auto_install"] = true;
    Check(new PluginCatalog(before).Confirms("remove", "paired.earth", previous),
        "Readback verifies a manual removal after losing an acknowledgement");
    Check(new PluginCatalog(before).Destinations("Earth").Single().Status.Contains("Removed"), "Explicit reinstall after removal");
    shared["can_link"] = true;
    MustReject(() => new PluginCatalog(before), "Removed provider cannot simultaneously offer linking");
    shared.Remove("can_link");
    shared.Remove("skip_auto_install");
    shared["state"] = "disabled";
    var disabled = new PluginCatalog(before.DeepClone().AsObject());
    Check(!disabled.Confirms("install_enable", "paired.earth", previous) &&
          disabled.Confirms("install", "paired.earth", previous), "Install only cannot confirm enablement");
    shared["state"] = "enabled";
    Check(!new PluginCatalog(before).Confirms("install_enable", "paired.earth", previous),
        "A manually managed connection cannot confirm a new auto-link offer");
    shared["can_link"] = true;
    var active = new PluginCatalog(before);
    Check(active.Confirms("install_enable", "paired.earth", previous) &&
          !active.Confirms("install_enable", "missing", previous) &&
          !active.Confirms("remove", "paired.earth", previous), "Install receipts verify the requested ID and state");
    listing.Array("packs")[0]!.Array("plugins").Add("missing");
    MustReject(() => new PluginCatalog(listing), "Unknown pack member accepted");
}
CheckPhoneAndMarketplace();
RenderStudioTests.Run(Check);
await RouterMeshTests.Run(Check);
var homeSnapshot = new JsonObject
{
    ["managerFresh"] = true, ["fresh"] = true,
    ["manager"] = new JsonObject { ["state"] = "running", ["backend"] = "unchecked" },
    ["devices"] = new JsonArray(new JsonObject { ["state"] = "active" }, new JsonObject { ["state"] = "recent" }, new JsonObject { ["state"] = "idle" })
};
var trust = JsonNode.Parse("""
    {"items":[{"device_id":"phone","revoked":true,"key_fingerprint":"test-key"}]}
    """)!.AsObject();
Check(!GatewayHomePresentation.HasTrustedDevice(trust) && !GatewayHomePresentation.HasTrustedDevice(homeSnapshot),
    "Socket activity and revoked phones are not successful pairing");
trust.Array("items")[0]!["revoked"] = false;
Check(GatewayHomePresentation.HasTrustedDevice(trust), "Setup checks persisted phone identity");
trust.Array("items")[0]!["revoked"] = "false";
Check(!GatewayHomePresentation.HasTrustedDevice(trust), "Malformed trust state cannot finish pairing");
var home = GatewayHomePresentation.From(homeSnapshot);
Check(home.RecentDevices == 2 && home.AiStatus == "Available on request" && !home.CanStart, "Home separates online and model readiness");
homeSnapshot["service"] = new JsonObject { ["preparingModels"] = 1, ["activeWorkers"] = 2, ["maxWorkers"] = 3, ["queuedWorkers"] = 1 };
Check(GatewayHomePresentation.From(homeSnapshot).AiStatus == "Preparing model" &&
      GatewayHomePresentation.WorkerSummary(homeSnapshot) == "2 of 3 workers busy · 1 awaiting dispatch", "AI center shows actual worker and model activity");
homeSnapshot["fresh"] = false;
Check(GatewayHomePresentation.From(homeSnapshot).AiStatus != "Preparing model" &&
      GatewayHomePresentation.WorkerSummary(homeSnapshot).StartsWith("Waiting"), "Stale snapshots cannot report active preparation");
Check(GatewayHomePresentation.From(homeSnapshot).RecentDevices is null, "Stale device observations are unknown");
homeSnapshot["managerFresh"] = false;
Check(GatewayHomePresentation.From(homeSnapshot).CanStart && GatewayHomePresentation.From(homeSnapshot).AiStatus == "Status unavailable",
    "Stale status offers reconnect without claiming readiness");
homeSnapshot["managerFresh"] = true;
homeSnapshot.Object("manager")["state"] = "stopped";
Check(GatewayHomePresentation.From(homeSnapshot).CanStart, "Stopped runtime can be started");
const string inconclusive = "Inconclusive · no qualified winner";
foreach (JsonNode? winner in new JsonNode?[] { null, JsonValue.Create(""), JsonValue.Create(" "), JsonValue.Create(42) })
    Check(BenchmarkComparisonPresentation.Headline(new JsonObject { ["status"] = "SUPERIOR_ON_MATCHED_SUITE", ["winner"] = winner }) == inconclusive,
        "Missing or invalid winner cannot become a superiority headline");
Check(BenchmarkComparisonPresentation.Headline(new JsonObject { ["status"] = "INCONCLUSIVE", ["winner"] = "model-a" }) == inconclusive,
    "Unqualified retained model name cannot become a winner");
Check(BenchmarkComparisonPresentation.Headline(new JsonObject { ["status"] = "INCONCLUSIVE", ["winner"] = null }) == inconclusive,
    "Normal inconclusive backend summary stays inconclusive");
Check(BenchmarkComparisonPresentation.Headline(new JsonObject { ["winner"] = "model-a" }) == inconclusive,
    "Missing qualification status cannot become a winner");
Check(BenchmarkComparisonPresentation.Headline(new JsonObject { ["status"] = "SUPERIOR_ON_MATCHED_SUITE", ["winner"] = "model-a" }) == "Superior on this matched suite: model-a",
    "Qualified matched-suite winner remains visible");
var nativeReport = new JsonObject
{
    ["evidenceLane"] = "SYNTHETIC_ONLY", ["comparativeModelQuality"] = "REGISTERED_SUITE_ONLY",
    ["nativeComparison"] = new JsonObject { ["verdict"] = "SUPERIOR_ON_REGISTERED_SUITE" }
};
Check(NativeProductCampaignPresentation.Headline(nativeReport) == "Synthetic fixture · product quality remains unmeasured",
    "A synthetic verdict cannot become a product superiority claim");
nativeReport["evidenceLane"] = "NATIVE_OBSERVED";
nativeReport["comparativeModelQuality"] = "NOT_MEASURED";
Check(NativeProductCampaignPresentation.Headline(nativeReport) == "Comparative product quality · Unknown",
    "A verdict without measured product evidence remains unknown");
nativeReport["comparativeModelQuality"] = "REGISTERED_SUITE_ONLY";
Check(NativeProductCampaignPresentation.Headline(nativeReport) == "GPT Mobile AI superior on this registered suite",
    "A canonical registered-suite verdict remains scoped to its suite");
nativeReport.Object("nativeComparison")["verdict"] = "INCOMPLETE";
Check(NativeProductCampaignPresentation.Headline(nativeReport).Contains("missing evidence remains Unknown"),
    "An incomplete native comparison cannot become a ranking");
nativeReport.Object("nativeComparison")["verdict"] = "unrecognized";
Check(NativeProductCampaignPresentation.Headline(nativeReport) == "Inconclusive · no qualified winner",
    "An unknown native verdict cannot become a winner");
Check(NativeProductCampaignPresentation.Headline(new JsonObject()) == "Comparative product quality · Unknown",
    "An unmeasured campaign remains unknown");
foreach (JsonNode? value in new JsonNode?[] { null, JsonValue.Create("0"), JsonValue.Create(true), new JsonObject() })
    Check(NativeProductCampaignPresentation.Metric(new JsonObject { ["cost"] = value }, "cost") == "Unknown",
        "Missing or nonnumeric native measurements are never coerced to zero");
Check(NativeProductCampaignPresentation.Metric(new JsonObject { ["cost"] = 0 }, "cost") == "0",
    "An observed zero remains different from unknown");
Check(NativeProductCampaignPresentation.Metric(new JsonObject { ["time"] = double.NaN }, "time") == "Unknown",
    "Nonfinite native measurements are not displayed as observations");
Check(NativeProductCampaignPresentation.Rate(new JsonObject { ["verifiedRate"] = null }) == "Unknown",
    "Partial verification does not manufacture a completion rate");
Check(NativeProductCampaignPresentation.Rate(new JsonObject { ["verifiedRate"] = 0.25 }) == "25%",
    "A canonical verified completion ratio is displayed as a percentage");
Check(NativeProductCampaignPresentation.Rate(new JsonObject { ["verifiedRate"] = 1.1 }) == "Unknown",
    "An invalid completion ratio stays unknown");
var customCampaignDefinition = new JsonObject
{
    ["tasks"] = new JsonArray(new JsonObject(), new JsonObject()),
    ["products"] = new JsonArray("GPT Mobile AI", "ChatGPT", "Codex", "Claude Code"),
    ["repeats"] = 3, ["maxSeconds"] = 600, ["maxCostUsd"] = 2.5, ["cache"] = "warm", ["marginPoints"] = 8
};
string campaignDefinitionSummary = NativeProductCampaignPresentation.CampaignDefinitionSummary(customCampaignDefinition);
Check(campaignDefinitionSummary.Contains("24 scheduled trials") && campaignDefinitionSummary.Contains("600 s") &&
    campaignDefinitionSummary.Contains("USD 2.5") && campaignDefinitionSummary.Contains("warm") && campaignDefinitionSummary.Contains("8 points"),
    "The campaign preview uses the selected definition's actual time, cost, repeats, cache and margin");
customCampaignDefinition["maxCostUsd"] = 0;
Check(NativeProductCampaignPresentation.CampaignDefinitionSummary(customCampaignDefinition).Contains("cost ceiling: USD 0"),
    "A zero campaign cost is displayed as a ceiling rather than a free-usage observation");
customCampaignDefinition["maxCostUsd"] = null;
customCampaignDefinition["repeats"] = null;
Check(NativeProductCampaignPresentation.CampaignDefinitionSummary(customCampaignDefinition).Contains("USD Unknown") &&
    NativeProductCampaignPresentation.CampaignDefinitionSummary(customCampaignDefinition).Contains("Unknown scheduled trials"),
    "Unknown campaign controls cannot become a zero budget or an invented trial count");
var unmeasuredNativeRows = NativeProductCampaignPresentation.ProductRows(new JsonObject()).ToArray();
Check(unmeasuredNativeRows.Length == 4 && unmeasuredNativeRows.All(row => row.Text("timing").Contains("Unknown") && row.Text("cost").Contains("Unknown")),
    "The empty scoreboard retains all four products with unknown timing and cost");
Check(NativeProductCampaignPresentation.SeparateMeasurements(new JsonObject()).Contains("GitHub Intelligence / 100: Unknown"),
    "Native final-answer evidence does not manufacture production GitHub Intelligence scores");
var unresolvedOperation = new JsonObject { ["receipts"] = new JsonArray(
    new JsonObject { ["scheduleIndex"] = 0, ["status"] = "UNRESOLVED", ["reason"] = "PRIVATE_CANDIDATE SECRET_KEY", ["requestId"] = "extref_" + new string('a', 32) },
    new JsonObject { ["scheduleIndex"] = 1, ["status"] = "RUNTIME_CHANGED_READBACK_ONLY", ["submissionState"] = "OBSERVED", ["state"] = "COMPLETED" },
    new JsonObject { ["scheduleIndex"] = 2, ["submissionState"] = "NOT_OBSERVED", ["requestId"] = "PRIVATE_CANDIDATE SECRET_KEY" }) };
Check(NativeProductCampaignPresentation.OperationHeadline(unresolvedOperation).Contains("1 unresolved") &&
    NativeProductCampaignPresentation.OperationHeadline(unresolvedOperation).Contains("1 readback-only"),
    "Unresolved and revision-changed grading receipts remain visible in the action summary");
var nativeReceiptRows = NativeProductCampaignPresentation.OperationRows(unresolvedOperation).ToArray();
Check(nativeReceiptRows[0].Text("state").Contains("extref_" + new string('a', 32)) &&
    nativeReceiptRows[0].Text("detail").Contains("recover performs status only"),
    "Recovery guidance retains the original validated request identity");
Check(nativeReceiptRows[1].Text("detail").Contains("cannot sign a new grade"),
    "A runtime-changed readback does not imply a new independent grade");
Check(nativeReceiptRows.All(row => !row.ToJsonString().Contains("PRIVATE_CANDIDATE") && !row.ToJsonString().Contains("SECRET_KEY")),
    "Operation summaries omit raw error payloads and invalid request identities");
Check(nativeReceiptRows[2].Text("detail").Contains("do not repeat or replace"),
    "Unobserved admission cannot be presented as safe resubmission");
var delta = BridgeFrame.Parse(Frame("delta", JsonValue.Create("Unicode reply · 你好")));
Check(delta.Event == "delta" && delta.Value?.ToString() == "Unicode reply · 你好", "Streaming text survives transport");
var accepted = BridgeFrame.Parse(Frame("accepted", new JsonObject { ["command_id"] = "send-123", ["detach_safe"] = true }));
Check(accepted.Value.Flag("detach_safe"), "Detach permission comes from receipt");
Check(BridgeFrame.Parse(Frame("result", new JsonObject { ["revision"] = 2 })).Value.Number("revision") == 2, "Revision receipt survives transport");
Reject("PRIVATE_REPLY SECRET_TOKEN");
Reject("[]");
Reject("{\"protocol\":\"other\",\"event\":\"result\",\"value\":{}}");
Reject(Frame("execute", new JsonObject { ["shell"] = "SECRET_TOKEN" }));
Reject(Frame("accepted", JsonValue.Create("PRIVATE_REPLY")));
Reject(Frame("error", JsonValue.Create("PRIVATE_REPLY")));
Reject(Frame("delta", new JsonArray("PRIVATE_REPLY")));
Reject(new string('x', 20 * 1024 * 1024 + 1));
var lines = new List<string>();
string first = Frame("delta", JsonValue.Create(new string('x', 4090) + "你好"));
string last = Frame("result", new JsonObject { ["revision"] = 4 });
await foreach (string line in BridgeStream.Lines(new StringReader(first + "\r\n" + last + "\n"))) lines.Add(line);
Check(lines.SequenceEqual(new[] { first, last }), "Chunk boundaries and CRLF preserve complete frames");
var privateOutput = new RepeatedReader(128 * 1024 * 1024);
await BridgeStream.DrainPrivateOutput(privateOutput);
Check(privateOutput.Remaining == 0 && privateOutput.MaximumRead <= 4096, "Private output is discarded with a fixed buffer");
var oversized = new RepeatedReader(BridgeStream.MaximumFrameCharacters + 100000);
try
{
    await foreach (var _ in BridgeStream.Lines(oversized)) { }
    throw new Exception("Unbounded line was accepted");
}
catch (InvalidOperationException)
{
    Check(oversized.MaximumRead <= 4096 && oversized.Remaining > 0, "Oversized line stops before reading or retaining the full stream");
}
try
{
    await foreach (var _ in BridgeStream.Lines(new StringReader("PRIVATE_REPLY SECRET_TOKEN"))) { }
    throw new Exception("Truncated frame was accepted");
}
catch (InvalidOperationException error)
{
    Check(!error.Message.Contains("PRIVATE_REPLY") && !error.Message.Contains("SECRET_TOKEN"), "Truncated streams fail without exposing payload");
}
var preview = new PublicPreview("turn");
JsonObject Observation(int sequence,string key,string text,string kind,double time) => new() {
    ["sequence"]=sequence,["coalescing_key"]=key,["public_text"]=text,["event_type"]=kind,["observed_at"]=time,
    ["fact"] = kind == "finding" ? new JsonObject { ["scope_id"]="turn",["criterion_id"]="tests",["subject_id"]=key,
        ["revision_id"]="source",["value"]="observed",["evidence_id"]="receipt" } : null };
Check(preview.Apply(Observation(1,"tool","Reading settings","tool_start",100)), "First public update is accepted");
Check(preview.Apply(Observation(2,"scope","Reviewed 3 settings.","finding",110)), "Substantive findings are retained");
Check(!preview.Apply(Observation(1,"tool","Stale","activity",112)), "Replaying an older event leaves the timeline intact");
preview.Apply(Observation(3,"tool","Read settings","activity",120));
Check(preview.Lines[0].Key=="tool" && preview.Lines[0].Text=="Read settings", "Refreshing a preview preserves chronology");
Check(!preview.Summarize(144.9) && preview.Summarize(145), "First substantive summary waits 45 seconds");
Check(!preview.Summarize(300), "Elapsed time alone cannot repeat a finding");
preview.Apply(Observation(4,"check","Two checks passed.","finding",200));
Check(!preview.Summarize(279.9) && preview.Summarize(280), "Later substantive summaries wait 135 seconds");
for(int i=5;i<=205;i++) preview.Apply(Observation(i,"phase-"+i,"Stage "+i,"activity",300+i));
Check(preview.Cursor==205 && preview.Lines.Count==20, "Public replay memory is bounded through a burst");
var contract = JsonNode.Parse(await File.ReadAllTextAsync(Path.Combine(AppContext.BaseDirectory,"public-preview-v1.json")))!;
foreach (var scenario in contract.Array("projection_cases"))
{
    var replay = new PublicPreview(scenario.Text("scope_id"));
    foreach (var step in scenario.Array("events"))
    {
        Check(replay.Project(step) == step.Text("expected"), "Public projection: " + scenario.Text("name"));
        if (step.Text("expected") == "correction")
            Check(replay.Lines.Last().Kind == "correction" && replay.Lines.Last().Text.Contains(step.Text("public_text")),
                "A scoped revision correction is visible");
    }
}
var correction = new PublicPreview("turn");
correction.Apply(Observation(1, "run", "Reading the PR", "activity", 100));
correction.Apply(Observation(2, "ci", "CI passed on the prior commit.", "finding", 145));
Check(correction.Lines.Any(line => line.Kind == "summary"), "A due, supported finding is summarized");
var moved = Observation(3, "ci", "The new commit is waiting for CI.", "finding", 146);
moved["fact"]!["revision_id"] = "new-commit";
moved["fact"]!["value"] = "pending";
Check(correction.Project(moved) == "correction" && correction.Lines.All(line => !line.Text.Contains("prior commit")),
    "A revision correction withdraws stale summary text as well as its source finding");
correction.Apply(Observation(4, "answer", "", "final", 150));
Check(!correction.Summarize(1000), "The start of the final answer seals pending public narration");
var motion = contract.Object("motion");
Check(PublicPreview.FadeInMs==motion.Number("entry_ms") && PublicPreview.RefreshMs==motion.Number("refresh_ms")
    && PublicPreview.ChangeIntervalMs==motion.Number("change_interval_ms") && PublicPreview.ActiveAccentMs==motion.Number("active_accent_ms")
    && PublicPreview.CollapsedLines==motion.Number("collapsed_lines"), "Windows preview motion matches the shared public event contract");
Check(1000*PublicPreview.FirstSummarySeconds==motion.Number("first_finding_ms")
    && 1000*PublicPreview.NextSummarySeconds==motion.Number("later_finding_ms"), "Findings use the shared summary cadence");
foreach(var example in contract.Array("reading"))
    Check(PublicPreview.ReadingMs((int)example!.Number("lines")!)==example.Number("duration_ms"), "Rendered-line reading example matches Android");
// Reproduce WPF's software glyph-over blend, rather than assuming every rendered alpha is 255.
for (int glyphAlpha = 1; glyphAlpha < 255; glyphAlpha++)
{
    byte renderedAlpha = (byte)(((255 * (255 - glyphAlpha)) >> 8) + glyphAlpha);
    byte[] glyphPixel = [0, 18, 25, renderedAlpha];
    Check(ReferenceCaptureCoverage.ValidatePbgra32(glyphPixel, 1, 1) == 1,
        "Fractional glyph coverage over an opaque background is fully rendered");
}
byte[] mixedCapture = [0, 18, 25, 255, 1, 2, 3, 254];
byte[] unchangedCapture = (byte[])mixedCapture.Clone();
Check(ReferenceCaptureCoverage.ValidatePbgra32(mixedCapture, 2, 1) == 1,
    "Capture validation reads alpha, not color channels");
Check(mixedCapture.SequenceEqual(unchangedCapture), "Capture validation preserves raw rendered pixels");
void RejectCapture(byte[] pixels, int width, int height, string name)
{
    try { ReferenceCaptureCoverage.ValidatePbgra32(pixels, width, height); }
    catch (InvalidOperationException) { Check(true, name); return; }
    throw new Exception(name);
}
foreach (byte alpha in new byte[] { 0, 1, 127, 253 })
    RejectCapture([0, 18, 25, 255, 0, 18, 25, alpha], 2, 1,
        "Pixels outside the documented glyph-alpha allowance are rejected");
byte repeatedGlyphAlpha = (byte)(((254 * (255 - 1)) >> 8) + 1);
RejectCapture([0, 18, 25, repeatedGlyphAlpha], 1, 1, "The allowance stays limited to a single glyph blend");
RejectCapture([0, 18, 25, 255], -1, 1, "Negative bitmap dimensions fail closed");
RejectCapture([0, 18, 25], 1, 1, "An incomplete final pixel fails closed");
RejectCapture(null!, 1, 1, "A missing bitmap buffer fails closed");
RejectCapture([], 0, 0, "An empty bitmap cannot pass reference coverage");
RejectCapture([0, 18, 25, 255], 2, 1, "A truncated bitmap cannot pass reference coverage");
RejectCapture(mixedCapture, 1, 1, "Extra pixel bytes cannot hide a dimension mismatch");
RejectCapture([], int.MaxValue, int.MaxValue, "Overflowing bitmap dimensions fail closed");

var queueIdentity=new JsonObject { ["gateway_id"]="pc-a",["principal_id"]="local:desktop" };
var waitingJob = new JsonObject
{
    ["job_kind"]="generation", ["state"]="queued", ["server_now"]=101, ["queue_position"]=2,
    ["queue_observation"]=new JsonObject { ["scope"]="inference_lane", ["lane"]="background", ["position"]=2,
        ["observed_at"]=101, ["revision"]="r1", ["resource_id"]="worker" }
};
Check(JobQueuePresentation.QueueStage(waitingJob) == "Background model · #2", "Use the scheduler's observed lane rank");
foreach (string field in new[] { "revision", "resource_id", "observed_at", "position", "lane", "scope" })
{
    var incomplete = (JsonObject)waitingJob.DeepClone();
    incomplete.Object("queue_observation").Remove(field);
    Check(JobQueuePresentation.QueueStage(incomplete) == "", "No rank without " + field);
}
waitingJob["server_now"] = 102;
Check(JobQueuePresentation.QueueStage(waitingJob) == "", "Old positions do not survive a refresh");
waitingJob["queue_reason"]="model_preparation";
waitingJob["phase"]="preparing_model";
Check(JobQueuePresentation.QueueStage(waitingJob) == "Preparing model" &&
    JobQueuePresentation.QueueGuidance(waitingJob).Contains("background"), "Background preparation is separate from worker waiting");
waitingJob["state"]="completed";
Check(JobQueuePresentation.QueueStage(waitingJob) == "" && JobQueuePresentation.QueueGuidance(waitingJob) == "", "Finished work cannot display pending preparation");
var hostQueueItem=new JsonObject { ["id"]="eng-original",["principal_id"]="paired:phone-a",["status"]="QUEUED",["revision"]=7,["title"]="owner/repo" };
var hostQueueRow=JobQueuePresentation.HostRow(hostQueueItem,"engineering",queueIdentity,100);
Check(JobQueuePresentation.Visible(hostQueueRow,"All",false,false),"A different phone's host job appears in the default queue");
Check(JobQueuePresentation.Visible(hostQueueRow,"queued",false,false),"A host job participates in the normal state filters");
Check(JobQueuePresentation.Visible(hostQueueRow,"Host receipts",false,false),"The optional host filter remains available");
Check(JobQueuePresentation.CanRequestCancellation(hostQueueRow),"An active host job can be read for exact cancellation authority");
Check(!hostQueueRow.Array("allowed_actions").Any(action=>action?.ToString()=="approve"),"Displaying host jobs does not grant merge approval authority");
Check(JobQueuePresentation.Visible(hostQueueRow,"All",false,true) && !JobQueuePresentation.Visible(hostQueueRow,"Removed",false,true),
    "A stale removal preference cannot hide a job that is active again");
var completedQueueRow=(JsonObject)hostQueueRow.DeepClone();completedQueueRow["state"]="completed";
Check(!JobQueuePresentation.Visible(completedQueueRow,"All",false,true) && JobQueuePresentation.Visible(completedQueueRow,"Removed",false,true),
    "Removed terminal jobs remain reachable in the reversible Removed filter");
Check(JobQueuePresentation.Visible(completedQueueRow,"All",false,false),"Restoring a removed job returns the same receipt to the default list");
var unresolvedCloudRow=(JsonObject)completedQueueRow.DeepClone();unresolvedCloudRow["job_kind"]="copilot";unresolvedCloudRow["state"]="failed";unresolvedCloudRow["phase"]="TIMED_OUT";
Check(JobQueuePresentation.Visible(unresolvedCloudRow,"All",false,true) && !JobQueuePresentation.Visible(unresolvedCloudRow,"Removed",false,true),
    "A cloud timeout mapped into the failed bucket cannot be hidden by a prior removal preference");
string originalQueueKey=JobQueuePresentation.ScopeKey(queueIdentity,hostQueueRow);
foreach(string field in new[]{"gateway_id","principal_id"})
{
    var changed=(JsonObject)queueIdentity.DeepClone();changed[field]="different";
    Check(JobQueuePresentation.ScopeKey(changed,hostQueueRow)!=originalQueueKey,"Job list preferences stay bound to the selected "+field);
}
foreach(string field in new[]{"principal_id","job_kind","job_id"})
{
    var changed=(JsonObject)hostQueueRow.DeepClone();changed[field]="different";
    Check(JobQueuePresentation.ScopeKey(queueIdentity,changed)!=originalQueueKey,"Original job "+field+" cannot collide in removal or cancellation history");
}
var ownerRead=new JsonObject { ["gateway_id"]="pc-a",["principal_id"]="paired:phone-a",["read_only"]=true,["cancel_available"]=true,
    ["job"]=new JsonObject { ["id"]="eng-original",["state"]="QUEUED" },
    ["control_target"]=new JsonObject { ["gateway_id"]="pc-a",["principal_id"]="paired:phone-a",["job_kind"]="engineering",["revision"]=7,["generation"]=null },
    ["cancellation_outcome"]="unconfirmed",["removal_available"]=false };
var exactQueueTarget=JobQueuePresentation.CancellationTarget(ownerRead,queueIdentity,hostQueueRow)!;
ownerRead.Object("control_target")["revision"]=8;
Check(exactQueueTarget.Number("revision")==7,"A reviewed cancellation target is immutable after a later host observation");
void RejectQueueTarget(JsonObject observation,string reason)
{
    try { JobQueuePresentation.CancellationTarget(observation,queueIdentity,hostQueueRow); }
    catch(InvalidOperationException) { Check(true,reason);return; }
    throw new Exception(reason);
}
foreach(string field in new[]{"gateway_id","principal_id","job_kind"})
{
    var changed=(JsonObject)ownerRead.DeepClone();changed.Object("control_target")[field]="different";
    RejectQueueTarget(changed,"A changed original cancellation "+field+" is rejected");
}
foreach(JsonNode? revision in new JsonNode?[]{null,JsonValue.Create(-1),JsonValue.Create(1.5)})
{
    var changed=(JsonObject)ownerRead.DeepClone();changed.Object("control_target")["revision"]=revision;
    RejectQueueTarget(changed,"A missing or invalid cancellation revision fails closed");
}
var deniedQueueRead=(JsonObject)ownerRead.DeepClone();deniedQueueRead["cancel_available"]=false;
Check(JobQueuePresentation.CancellationTarget(deniedQueueRead,queueIdentity,hostQueueRow) is null,"Only the current host read can admit cancellation");
var generationRow=(JsonObject)hostQueueRow.DeepClone();generationRow["job_kind"]="generation";
var generationRead=(JsonObject)ownerRead.DeepClone();generationRead.Object("control_target")["job_kind"]="generation";
try { JobQueuePresentation.CancellationTarget(generationRead,queueIdentity,generationRow);throw new Exception("Missing original generation accepted"); }
catch(InvalidOperationException) { Check(true,"Generation cancellation needs the original runtime generation"); }
generationRead.Object("control_target")["generation"]="original-generation";
Check(JobQueuePresentation.CancellationTarget(generationRead,queueIdentity,generationRow)!.Text("generation")=="original-generation",
    "Generation cancellation retains the exact original runtime generation");
var terminalQueueRead=(JsonObject)ownerRead.DeepClone();terminalQueueRead["removal_available"]=true;
terminalQueueRead.Object("job")["state"]="CANCELLED";terminalQueueRead["cancellation_outcome"]="confirmed";
Check(JobQueuePresentation.CanRemove(terminalQueueRead,queueIdentity,hostQueueRow),"Confirmed terminal cancellation can be removed reversibly");
foreach(string outcome in new[]{"pending","unconfirmed","unknown"})
{
    var pending=(JsonObject)terminalQueueRead.DeepClone();pending["cancellation_outcome"]=outcome;
    Check(!JobQueuePresentation.CanRemove(pending,queueIdentity,hostQueueRow),"An uncertain cancellation outcome cannot hide a job: "+outcome);
}
foreach(string phase in new[]{"QUEUED","CANCELLING","RECONCILE_REQUIRED","TIMED_OUT"})
{
    var pending=(JsonObject)terminalQueueRead.DeepClone();pending.Object("job")["state"]=phase;
    Check(!JobQueuePresentation.CanRemove(pending,queueIdentity,hostQueueRow),"An active or unresolved phase remains visible: "+phase);
}
terminalQueueRead["removal_available"]=false;
Check(!JobQueuePresentation.CanRemove(terminalQueueRead,queueIdentity,hostQueueRow),"A terminal-looking cache cannot substitute for host removal confirmation");
var interruptedGeneration=JobQueuePresentation.HostRow(new JsonObject { ["id"]="original-generation",["principal_id"]="paired:phone-a",["status"]="INTERRUPTED",["started"]=10,["updated"]=20 },"generation",queueIdentity,30);
Check(interruptedGeneration.Text("state")=="interrupted" && interruptedGeneration.Number("finished_at")==20 && !JobQueuePresentation.CanRequestCancellation(interruptedGeneration),
    "An interrupted generation is terminal, keeps its finish time and cannot be cancelled again");
var interruptedRead=new JsonObject { ["gateway_id"]="pc-a",["principal_id"]="paired:phone-a",["job"]=new JsonObject { ["job_id"]="original-generation",["status"]="INTERRUPTED" },
    ["removal_available"]=true,["cancellation_outcome"]="already_terminal" };
Check(JobQueuePresentation.CanRemove(interruptedRead,queueIdentity,interruptedGeneration),"Confirmed interrupted generation can be removed reversibly");
Check(JobQueuePresentation.CancellationLabel(new JsonObject { ["cancellation_outcome"]="pending" }).StartsWith("Cancellation pending"),
    "Acknowledged but running cancellation remains pending");
Check(JobQueuePresentation.CancellationLabel(new JsonObject { ["cancellation_outcome"]="confirmed" })=="Cancellation confirmed",
    "Only a confirmed cancellation receives the confirmed label");
Check(JobQueuePresentation.CancellationLabel(new JsonObject()).StartsWith("Cancellation unconfirmed"),
    "A missing response retains explicit readback guidance");

var savedCancellation=new JsonObject { ["command_id"]="c73108a50f6443a9b9057592b1d149a4",["job_id"]="eng-original",["target"]=exactQueueTarget.DeepClone() };
var rejectedCancellation=new JsonObject { ["gateway_id"]="pc-a",["principal_id"]="paired:phone-a",["job_kind"]="engineering",
    ["job_id"]="eng-original",["command_id"]=savedCancellation["command_id"]!.DeepClone(),["dispatch_state"]="not_dispatched",
    ["receipt"]=new JsonObject { ["actor"]="local:manager",["status"]="NOT_DISPATCHED",["dispatch_state"]="not_dispatched",
        ["command_id"]=savedCancellation["command_id"]!.DeepClone(),["job_id"]="eng-original",["target"]=exactQueueTarget.DeepClone(),["error_code"]="retained_work_changed" } };
Check(JobQueuePresentation.DefinitivelyNotDispatched(savedCancellation,rejectedCancellation),
    "Only an exact durable rejection permits reviewing a fresh target after the job revision advances");
Check(JobQueuePresentation.CancellationLabel(rejectedCancellation).StartsWith("Cancellation not sent"),
    "A rejected stale cancellation is not presented as a stopped job");
foreach(string field in new[]{"gateway_id","principal_id","job_kind","job_id","command_id","dispatch_state"})
{
    var mismatched=(JsonObject)rejectedCancellation.DeepClone();mismatched[field]="different";
    Check(!JobQueuePresentation.DefinitivelyNotDispatched(savedCancellation,mismatched),"A rejection cannot release a different original "+field);
}
foreach(string field in new[]{"actor","status","dispatch_state","command_id","job_id"})
{
    var mismatched=(JsonObject)rejectedCancellation.DeepClone();mismatched.Object("receipt")[field]="different";
    Check(!JobQueuePresentation.DefinitivelyNotDispatched(savedCancellation,mismatched),"A rejection needs matching immutable receipt "+field);
}
foreach(string field in new[]{"gateway_id","principal_id","job_kind","revision","generation"})
{
    var mismatched=(JsonObject)rejectedCancellation.DeepClone();mismatched.Object("receipt").Object("target")[field]="different";
    Check(!JobQueuePresentation.DefinitivelyNotDispatched(savedCancellation,mismatched),"A rejection cannot substitute target "+field);
}
foreach(var unknown in new JsonObject[]{[],new(){["status"]=404},new(){["dispatch_state"]="not_dispatched"},
    new(){["cancellation_outcome"]="pending"},new(){["receipt"]=new JsonObject{["status"]="INTENT_RECORDED"}}})
    Check(!JobQueuePresentation.DefinitivelyNotDispatched(savedCancellation,unknown),"Missing, pending or incomplete proof retains the original cancellation request");

string historyDirectory=Path.Combine(Path.GetTempPath(),"gateway-job-history-"+Guid.NewGuid().ToString("N"));
Directory.CreateDirectory(historyDirectory);
try
{
    string historyPath=Path.Combine(historyDirectory,"desktop-appearance.json");
    var freshHistory=JobControlHistory.Open(historyPath);
    Check(freshHistory.Writable,"A genuinely new installation can save its first cancellation command");
    var savedPreferences=new JsonObject { ["theme"]="Dark",["jobCancellationRequests"]=new JsonObject{[originalQueueKey]=savedCancellation.DeepClone()} };
    freshHistory.Save(savedPreferences);
    var restoredHistory=JobControlHistory.Open(historyPath);
    Check(restoredHistory.Writable && JsonNode.DeepEquals(restoredHistory.Preferences.Object("jobCancellationRequests")[originalQueueKey],savedCancellation),
        "Restart retains an ambiguous original command and its exact target");
    var rejectedRequest=(JsonObject)savedCancellation.DeepClone();rejectedRequest["rejection"]=rejectedCancellation.DeepClone();
    var replacementRequest=(JsonObject)savedCancellation.DeepClone();replacementRequest["command_id"]=Guid.NewGuid().ToString("N");
    replacementRequest.Object("target")["revision"]=8;replacementRequest["previous_requests"]=new JsonArray(rejectedRequest.DeepClone());
    savedPreferences.Object("jobCancellationRequests")[originalQueueKey]=replacementRequest;
    restoredHistory.Save(savedPreferences);
    Check(JobControlHistory.Open(historyPath).Preferences.Object("jobCancellationRequests").Object(originalQueueKey).Array("previous_requests").Count==1,
        "A new explicit attempt retains the earlier rejected command and its immutable proof across restart");
    foreach(string invalid in new[]{"{", "[]", "null", "{\"jobCancellationRequests\":null}", "{\"jobCancellationRequests\":{\"bad-key\":{}}}",
        new JsonObject{["jobCancellationRequests"]=new JsonObject{[originalQueueKey]=new JsonObject{["command_id"]=Guid.NewGuid().ToString("N"),["target"]=exactQueueTarget.DeepClone()}}}.ToJsonString()})
    {
        File.WriteAllText(historyPath,invalid);
        var blocked=JobControlHistory.Open(historyPath);
        Check(!blocked.Writable && blocked.Error.Contains("reload saved history"),"Malformed saved history blocks new control IDs and offers recovery");
        try { blocked.Save(new JsonObject());throw new Exception("Unreadable history was overwritten"); }
        catch(InvalidOperationException) { Check(File.ReadAllText(historyPath)==invalid,"An unrelated preference save cannot erase unreadable original commands"); }
    }
    var invalidEarlier=(JsonObject)savedPreferences.DeepClone();
    invalidEarlier.Object("jobCancellationRequests").Object(originalQueueKey).Array("previous_requests")[0]=savedCancellation.DeepClone();
    File.WriteAllText(historyPath,invalidEarlier.ToJsonString());
    Check(!JobControlHistory.Open(historyPath).Writable,"A history record cannot replace an earlier unresolved cancellation with a new command");
    using(var oversizedHistoryStream=new FileStream(historyPath,FileMode.Create,FileAccess.Write))oversizedHistoryStream.SetLength(JobControlHistory.MaximumBytes+1L);
    var tooLarge=JobControlHistory.Open(historyPath);
    Check(!tooLarge.Writable,"Oversized saved history fails closed instead of becoming empty defaults");
    try { tooLarge.Save(new JsonObject());throw new Exception("Oversized history was overwritten"); }
    catch(InvalidOperationException) { Check(new FileInfo(historyPath).Length==JobControlHistory.MaximumBytes+1L,"Oversized original history stays intact"); }
    File.Delete(historyPath);Directory.CreateDirectory(historyPath);
    Check(!JobControlHistory.Open(historyPath).Writable,"An inaccessible preferences path blocks cancellation instead of losing the journal");
    Directory.Delete(historyPath);File.WriteAllText(historyPath,savedPreferences.ToJsonString());
    Check(JobControlHistory.Open(historyPath).Writable,"Reloading repaired original history restores controls without discarding commands");
}
finally { Directory.Delete(historyDirectory,true); }

Check(GatewayPalette.Names.Length == 10, "Nine palettes and Windows synchronization");
foreach (string name in GatewayPalette.Names)
{
    var palette = GatewayPalette.Resolve(name, "", false, false);
    Check(palette.Count == 9 && palette.Values.All(color => color.StartsWith('#')), "Complete palette: " + name);
}
Check(GatewayPalette.Resolve("System", "", false, true)["CanvasBrush"] ==
    GatewayPalette.Resolve("Daylight", "", false, false)["CanvasBrush"], "System light follows Windows");
Check(GatewayPalette.Resolve("Dark", "", false, false)["CanvasBrush"] ==
    GatewayPalette.Resolve("Midnight", "", false, false)["CanvasBrush"], "Legacy dark migration");
Check(GatewayPalette.Resolve("Light", "", false, false)["CanvasBrush"] ==
    GatewayPalette.Resolve("Daylight", "", false, false)["CanvasBrush"], "Legacy light migration");
Check(!GatewayPalette.ValidAccent("#123456\n") && !GatewayPalette.ValidAccent("#xyz"), "Invalid accent rejected");
Check(GatewayPalette.Resolve("Midnight", "#000000", false, false)["PrimaryTextBrush"] == "#FFFFFF", "Dark accent readable");
Check(GatewayPalette.Resolve("Midnight", "#FFFFFF", true, false)["PrimaryTextBrush"] == "#10131A", "Light accent readable");
Check(GatewayPalette.Resolve("Midnight", "", true, false)["PanelBrush"].StartsWith("#F2"), "Panel transparency");
const string lineVisual = """{"version":2,"type":"line","title":"Demand","columns":["Day","Power"],"rows":[["A",1],["B",""],["C",-2.5]],"valueUnit":"W"}""";
var plotted = AnswerVisual.Parse("gptmobile-visual", lineVisual);
Check(plotted?.Rows[1][1] == "" && plotted.Rows[2][1] == "-2.5" && plotted.Note == "W", "Series preserve units, gaps and negative values");
Check(AnswerVisual.Parse("python", lineVisual) == null, "Ordinary code is never a visual");
Check(AnswerVisual.Parse("json", """{"type":"bar","data":{"labels":["A","B"],"datasets":[{"label":"Count","data":[3,4]}]}}""")?.Rows[1][1] == "4", "Chart.js numeric rows");
Check(AnswerVisual.Parse("chart", """{"type":"bar","data":{"labels":["A","B"],"datasets":[{"data":[3]}]}}""") == null, "Uneven series rejected");
Check(AnswerVisual.Parse("graph", lineVisual.Replace("-2.5", "1e500")) == null, "Unbounded scales rejected");
Check(AnswerVisual.Parse("mermaid", "flowchart LR\nA[Start] --> B\nB[End] --> C")?.Rows[0][1] == "End", "Flow resolves forward labels");
Check(AnswerVisual.Parse("mermaid", "flowchart TD\nA --> B\nclick B foo()") == null, "No callbacks in flow diagrams");
void CheckDeclarativeVisuals()
{
    const string trend = """{"type":"line","title":"Render times","labels":["Studio","Forest"],"values":[24,48]}""";
    Check(AnswerVisual.Preview(trend[..^3]) == "Preparing visual…" &&
        AnswerVisual.Preview("Intro\n~~~json\n" + trend) == "Intro\nPreparing visual…", "Streaming compact chart placeholder");
    Check(AnswerVisual.Preview("~~~json\n{\"type\":\"line\",\"name\":\"demo\"}\n~~~").Contains("demo"), "Preserve unrelated JSON");
    foreach (string fence in new[] { "json", "chart", "chart-json", "graph-json", "gptmobile-chart", "" })
    {
        var line = AnswerVisual.Parse(fence, trend);
        Check(line?.Kind == "line" && line.Title == "Render times" && line.Rows[1][1] == "48", "Compact chart: " + fence);
    }
    Check(AnswerVisual.Parse("chart", trend.Replace("values", "data"))?.Rows.Length == 2, "Compact data alias");
    Check(AnswerVisual.Parse("json", """{"type":"bar","labels":["A","B"],"datasets":[{"label":"Time","data":[1,2]}]}""")
        ?.Columns[1] == "Time", "Compact datasets");
    foreach (string rejected in new[] { trend.Replace("24,48", "24"), trend.Replace("48", "true"),
        trend.Replace("24,48", "null,null"), trend.Replace("48", "1e999"), trend.Replace("Forest", "Studio"),
        trend.Replace("24,48]", "24,48],\"data\":[1,2]") })
        Check(AnswerVisual.Parse("chart", rejected) == null, "Reject ambiguous or invalid compact charts");
    Check(AnswerVisual.Parse("javascript", trend) == null, "Executable fences never become charts");
    const string pie = "pie showData title Shares\n\"East\" : 22\n\"West\" : 38";
    var shares = AnswerVisual.Parse("mermaid", pie);
    Check(shares?.Kind == "distribution" && shares.Title == "Shares" && shares.Rows[1][1] == "38", "Mermaid pie");
    Check(AnswerVisual.Parse("mermaid", pie.Replace("38", "-1")) == null &&
        AnswerVisual.Parse("mermaid", pie.Replace("West", "East")) == null, "Reject negative and repeated shares");
    const string flow = "flowchart TD\nA[\"Input\"] --> B{Ready} --> C(Proceed)\nB --> D[Wait]";
    var diagram = AnswerVisual.Parse("mermaid", flow);
    Check(diagram?.Rows.Length == 3 && diagram.Rows[0][0] == "Input" && diagram.Rows[1][1] == "Proceed"
        && diagram.Rows[2][0] == "Ready", "Chained flows preserve branches and decision labels");
    foreach (string tail in new[] { "click A evil()", "B --> X[<script>]", "A[Duplicate] --> B", "C --> E[Wait]", "%% directive" })
        Check(AnswerVisual.Parse("diagram", flow + "\n" + tail) == null, "Unsupported or ambiguous flow");
    const string xy = "xychart-beta\n title \"Render times\"\n x-axis [Studio, Forest]\n y-axis \"Minutes\" 0 --> 60\n bar [24, 48]";
    var bars = AnswerVisual.Parse("mermaid", xy);
    Check(bars?.Kind == "grouped-bar" && bars.Columns[1] == "Minutes" && bars.Rows[1][1] == "48", "XY chart");
    Check(AnswerVisual.Parse("", xy.Replace("bar", "line"))?.Kind == "line", "XY line chart");
    Check(AnswerVisual.Parse("mermaid", xy + "\nline [9, 4]") == null &&
        AnswerVisual.Parse("mermaid", xy.Replace("24, 48", "24")) == null, "Reject mixed axes and uneven series");
}
CheckDeclarativeVisuals();
Check(AnswerVisual.Preview("Intro\n~~~chart\n{") == "Intro\nPreparing visual…", "Pending visual hides incomplete JSON");
Check(AnswerVisual.Preview("Intro\n~~~chart\n{}\n~~~\nText") == "Intro\nPreparing visual…\nText", "Streaming shows prose after visual");
Check(AnswerVisual.Preview("~~~csharp\ncode\n~~~") == "~~~csharp\ncode\n~~~", "Streaming leaves normal code unchanged");
Check(AnswerVisual.Preview("~~~chart\n{}\n~~~\n~~~nexus-ui\n{}\n~~~", "Demo") == "~~~chart\n{}\n~~~\nDemo", "Saved previews preserve ordinary charts");
void CheckInteractivePreviews()
{
    var examples = JsonNode.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "demo-fixtures.json")))!.AsArray();
    int seen = 0;
    foreach (var example in examples)
    foreach (var spec in example.Array("v").OfType<JsonObject>())
    {
        string content = "Intro\n~~~nexus-ui\n" + spec.ToJsonString() + "\n~~~\nAfter";
        var message = new JsonObject { ["role"] = "assistant", ["status"] = "completed", ["content"] = content };
        Check(UiDemo.Read(message) == null, "An unrequested block cannot activate itself");
        message["ui_demo"] = new JsonObject { ["number"] = 1, ["line"] = 1, ["parent"] = 0, ["summary"] = spec.Text("summary") };
        var demo = UiDemo.Read(message);
        Check(demo != null && demo.Last == 3 && !demo.Summary(content).Contains("nexus-ui"), "Demo with copyable summary");
        Check(AnswerVisual.Preview(content) == "Intro\nPreparing preview…\nAfter" && !AnswerVisual.Named("nexus-ui"), "Independent pending UI card");
        Check(AnswerVisual.Preview(content[..^12]) == "Intro\nPreparing preview…", "Incomplete preview remains hidden");
        message["role"] = "user";
        Check(UiDemo.Read(message) == null, "User examples are inert");
        message["role"] = "assistant";
        message["status"] = "cancelled";
        Check(UiDemo.Read(message) == null, "Cancelled design rejected");
        message["status"] = "completed";
        message["content"] = content[..^12];
        Check(UiDemo.Read(message) == null, "Incomplete preview rejected");
        message["content"] = content.Replace("nexus-ui\n{", "nexus-ui\n{\"version\":1,");
        Check(UiDemo.Read(message) == null, "Duplicate keys rejected");
        var state = new UiDemoState();
        var nodes = spec.Array("elements").OfType<JsonObject>().ToDictionary(x => x.Text("id"));
        foreach (var e in nodes.Values.Where(v => v["initial"] != null))
        {
            string before = state.Value(e);
            state.Set(e, "sample");
            Check(state.Value(e) == "sample" && new UiDemoState().Value(e) == before, "Per-card isolation");
            state.Reset();
            Check(state.Value(e) == before, "Reset to design defaults");
        }
        if (nodes.TryGetValue("page", out var page))
        {
            Check(state.Visible(nodes["work"], nodes) && !state.Visible(nodes["story"], nodes), "Initial route");
            state.Set(page, "Studio");
            Check(!state.Visible(nodes["work"], nodes) && state.Visible(nodes["story"], nodes), "Tab updates route");
        }
        spec["title"] = "</script><script>unsafe</script>";
        var html = UiDemoExport.Html(spec);
        Check(html.Contains("script-src 'sha256-") && !html.Contains("unsafe</script>") && !html.Contains("eval("),
            "Offline export contains only trusted script");
        seen++;
    }
    Check(seen == 6, "All example revisions");
}
CheckInteractivePreviews();
void CheckChoiceCarry()
{
    static UiDemo Example(int n)
    {
        var spec = JsonNode.Parse("""
            {"elements":[
              {"id":"sound","type":"switch","initial":false},
              {"id":"check","type":"checkbox","initial":true},
              {"id":"name","type":"field","initial":"Sample"},
              {"id":"style","type":"menu","options":["A","B"],"initial":"A"},
              {"id":"page","type":"tabs","options":["One","Two"],"initial":"One"},
              {"id":"gain","type":"slider","initial":50}
            ]}
            """)!.AsObject();
        return new UiDemo(n, n - 1, 1, 3, spec, spec.ToJsonString());
    }
    var source = Example(1);
    var old = source.Spec.Array("elements").OfType<JsonObject>().ToArray();
    string[] values = ["true", "false", "Local typing", "B", "Two", "75"];
    for (int i = 0; i < old.Length; i++) source.State.Set(old[i], values[i]);
    source.State.Result = "Finished";
    var choices = new UiDemoChoices(source);
    source.State.Reset();
    var revision = Example(2);
    var current = revision.Spec.Array("elements").OfType<JsonObject>().ToArray();
    Check(current.All(item => revision.State.Value(item) == item.Text("initial")), "Revisions start with their own defaults");
    choices.Apply(revision);
    Check(current.Select(revision.State.Value).SequenceEqual(new[]{"true","false","Sample","B","Two","75"}),
        "Only matching controls carry their selected values from send time");
    Check(revision.State.Result == "" && revision.Source == revision.Spec.ToJsonString(), "Results and local values stay out of the design");
    revision.State.Reset();
    current[0]["type"] = "checkbox";
    current[1]["id"] = "changed";
    current[3]["options"]![1] = "C";
    current[4]["type"] = "menu";
    source.State.Set(old[5], "101");
    choices.Apply(revision);
    Check(current.Take(5).All(item => revision.State.Value(item) == item.Text("initial")), "No migration across changed IDs, kinds or removed options");
    revision.State.Reset();
    new UiDemoChoices(source).Apply(revision);
    Check(revision.State.Value(current[5]) == "50", "Invalid levels cannot carry");
}
CheckChoiceCarry();
Console.WriteLine($"{count} native bridge contract assertions passed.");

sealed class RepeatedReader(int count) : TextReader
{
    public int Remaining { get; private set; } = count;
    public int MaximumRead { get; private set; }
    public override ValueTask<int> ReadAsync(Memory<char> buffer, CancellationToken cancellationToken = default)
    {
        MaximumRead = Math.Max(MaximumRead, buffer.Length);
        int take = Math.Min(Remaining, buffer.Length);
        buffer.Span[..take].Fill('x'); Remaining -= take;
        return ValueTask.FromResult(take);
    }
}
