using System.Text.Json.Nodes;
using System.Windows.Controls;
using Gateway.Desktop.Core;

namespace Gateway.Desktop;

public partial class MainWindow
{
    private StackPanel? nearbyPanel;
    private DateTime nextNearbyCheck;
    private bool nearbyBusy;
    private string? nearbyIds;

    private void AddNearbyRequests(StackPanel parent)
    {
        var panel = new StackPanel();
        nearbyPanel = panel;
        nearbyIds = null;
        nextNearbyCheck = DateTime.MinValue;
        parent.Children.Add(Ui.Card(Ui.Column(
            Ui.Text("New phone requests", 19, bold: true),
            Ui.Text("Approve only your own phone when both screens show the same code. No typing or scanning is needed.", 14, "MutedBrush"),
            panel,
            Ui.Actions(Ui.Button("Check now", () => Run(() => RefreshNearbyRequests(panel))),
                Ui.Button("Automatic settings", () => Navigate("AI center"))))));
        panel.Children.Add(Ui.Text("Checking for requests…", 14, "MutedBrush"));
    }

    private async Task RefreshNearbyRequests(StackPanel panel)
    {
        if (nearbyBusy || nearbyPanel != panel || closed) return;
        nearbyBusy = true;
        nextNearbyCheck = DateTime.UtcNow.AddSeconds(4);
        try
        {
            var result = await Call("control-pairing-list");
            if (closed || nearbyPanel != panel || !panel.IsLoaded) return;
            var requests = result.Array("items").OfType<JsonObject>()
                .Where(row => row.Text("state") == "awaiting_confirmation" && row.Text("approval_match", "").Length > 0)
                .ToArray();
            string ids = string.Join(",", requests.Select(row => row.Text("pairing_id")));
            if (ids == nearbyIds) return;
            nearbyIds = ids;
            panel.Children.Clear();
            if (requests.Length == 0)
                panel.Children.Add(Ui.Text("No new requests. This list refreshes automatically.", 14, "MutedBrush"));
            foreach (var request in requests)
            {
                var row = Ui.Column(Ui.Text(request.Text("device_name", "Phone"), 16, bold: true),
                    Ui.Text(request.Text("approval_match"), 24, "PrimaryBrush", true),
                    Ui.Text("This phone will have owner access to Gateway settings, Engineering and approved repositories.", 14));
                async Task Decide(bool allow)
                {
                    if (nearbyBusy || !row.IsLoaded || nearbyPanel != panel) return;
                    nearbyBusy = true;
                    row.IsEnabled = false;
                    try
                    {
                        await Call("control-pairing-confirm", new JsonObject
                        {
                            ["pairing_id"] = request.Text("pairing_id"), ["approved"] = allow
                        });
                        row.Children.Clear();
                        row.Children.Add(Ui.Text(allow ? "Approved. Keep the phone open to finish connecting." : "Request declined.", 15));
                        status.Text = allow ? "Phone approved. Remove access at any time under Devices." : "Phone declined.";
                    }
                    finally
                    {
                        row.IsEnabled = true;
                        nearbyBusy = false;
                        nextNearbyCheck = DateTime.MinValue;
                    }
                }
                row.Children.Add(Ui.Actions(
                    Ui.Button("Codes match · Allow and remember", () => Run(() => Decide(true)), true),
                    Ui.Button("Decline", () => Run(() => Decide(false))),
                    Ui.Button("Review permissions", () => ShowDetails("Phone access", request))));
                panel.Children.Add(Ui.Card(row));
            }
        }
        catch (Exception)
        {
            if (nearbyPanel != panel || closed) return;
            nearbyIds = null;
            panel.Children.Clear();
            panel.Children.Add(Ui.Text("Waiting for Gateway. Check that the private connection is running.", 14, "MutedBrush"));
        }
        finally { nearbyBusy = false; }
    }

    private void BuildAutomaticGateway()
    {
        var panel = Ui.Column(Ui.Text("Automatic Gateway", 21, bold: true));
        var message = Ui.Text("Checking preferences…", 14, "MutedBrush");
        panel.Children.Add(message);
        page.Children.Add(Ui.Card(panel));
        Run(async () =>
        {
            var info = await Call("gateway-automation-read");
            var original = info.Object("settings");
            message.Text = "Find this PC on a private network and use its available features in supported chats. A new phone still needs approval.";
            var automatic = Ui.Toggle(panel, "Automatic", original.Flag("automatic"));
            var web = Ui.Toggle(panel, "Use Web Intelligence for relevant requests", original.Flag("web_intelligence"));
            void UpdateEnabled() => web.IsEnabled = automatic.IsChecked == true;
            automatic.Checked += (_, _) => UpdateEnabled();
            automatic.Unchecked += (_, _) => UpdateEnabled();
            UpdateEnabled();
            var advanced = Ui.Column(Ui.Text("Enter exact approved read tool names, one per line. Leave empty to keep external tools off.", 14, "MutedBrush"));
            var tools = Editor("Approved read tools", string.Join(Environment.NewLine,
                original.Array("exclusive_read_tools").Select(name => name?.ToString() ?? "")), 70);
            advanced.Children.Add(tools);
            panel.Children.Add(new Expander { Header = "Advanced read permissions", Content = advanced });
            var saved = Ui.Text("", 14, "MutedBrush");
            panel.Children.Add(Ui.Button("Save and restart when idle", () => Run(async () =>
            {
                var names = new JsonArray();
                foreach (string name in tools.Text.Split(new[] { '\r', '\n' }, StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries))
                    names.Add(name);
                var changes = new JsonObject
                {
                    ["automatic"] = automatic.IsChecked == true, ["web_intelligence"] = web.IsChecked == true,
                    ["exclusive_read_tools"] = names
                };
                panel.IsEnabled = false;
                try
                {
                    original = await Call("gateway-automation-save", new JsonObject
                    {
                        ["original"] = original.DeepClone(), ["changes"] = changes
                    });
                    saved.Text = "Saved. Restart Gateway when active jobs finish.";
                    await Call("runtime-control", new JsonObject { ["action"] = "restart" });
                    saved.Text = "Preferences saved. Gateway restart requested.";
                }
                finally { panel.IsEnabled = true; }
            }), true));
            panel.Children.Add(saved);
            AddCrawlerWorkers(panel, info.Object("workers"));
        });
    }

    private void AddCrawlerWorkers(StackPanel panel, JsonObject workers)
    {
        var details = Ui.Text("", 14, "MutedBrush");
        var progress = Ui.Text("", 14, "MutedBrush");
        var actions = new WrapPanel();
        var profiles = new[] { ("core", "HTML", "400 MB"), ("browser", "Offline browser", "600 MB"),
                               ("documents", "PDF and OCR", "250 MB") };
        void Show(JsonObject report)
        {
            string Describe(string profile)
            {
                var row = report.Object("profiles").Object(profile);
                if (row.Flag("ok")) return "ready";
                return row.Text("state", "") switch
                {
                    "installed" => "installed, check to verify",
                    "unavailable" => "unavailable",
                    "not_prepared" or "" => "not installed",
                    _ => "check needed"
                };
            }
            details.Text = string.Join("  ·  ", profiles.Select(item => item.Item2 + " " + Describe(item.Item1)));
        }
        async Task Check(string? profile = null)
        {
            actions.IsEnabled = false;
            try
            {
                if (profile != null)
                {
                    progress.Text = "Downloading and testing in Docker. This can take several minutes.";
                    var result = await Call("gateway-crawler-prepare", new JsonObject { ["confirmed"] = true, ["profile"] = profile });
                    if (!result.Flag("ok"))
                    {
                        progress.Text = result.Text("state") == "busy" ? "Setup is already running."
                            : "Setup did not finish. Check Docker, available storage and internet access, then try again.";
                        return;
                    }
                }
                progress.Text = "Verifying installed workers. This may take a few minutes.";
                var report = await Call("gateway-crawler-probe");
                Show(report);
                progress.Text = "Check complete. Ready workers can be used automatically.";
            }
            catch (Exception)
            {
                progress.Text = "Could not verify workers. Start Docker Desktop and try again.";
                throw;
            }
            finally { actions.IsEnabled = true; }
        }
        foreach (var (profile, title, size) in profiles)
            actions.Children.Add(Ui.Button("Set up " + title, () =>
            {
                if (Confirm("Set up " + title + " on this PC? Docker will download about " + size +
                    " of components and run a local test. Actual size may vary.")) Run(() => Check(profile));
            }));
        actions.Children.Add(Ui.Button("Check workers", () => Run(() => Check())));
        Show(workers);
        panel.Children.Add(Ui.Text("Optional Docker web tools", 19, bold: true));
        panel.Children.Add(Ui.Text("Choose the extra tools you need. Setup downloads each worker once and checks that it runs.", 14, "MutedBrush"));
        panel.Children.Add(details);
        panel.Children.Add(actions);
        panel.Children.Add(progress);
    }
}
