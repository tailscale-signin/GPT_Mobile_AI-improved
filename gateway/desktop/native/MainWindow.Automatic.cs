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
    private bool deciding;
    private int decisionVersion;
    private (string Key, double Expires)? pendingTrust;
    private TextBlock? phoneStatus;
    private Action<JsonObject[]>? trustedDevicesChanged;

    private void AddNearbyRequests(StackPanel parent, bool reveal = false)
    {
        var panel = new StackPanel();
        nearbyPanel = panel;
        nearbyIds = null;
        nextNearbyCheck = DateTime.MinValue;
        var pairing = new StackPanel();
        phoneStatus = Ui.Text("", 15, "PrimaryBrush", true);
        System.Windows.Automation.AutomationProperties.SetLiveSetting(phoneStatus, System.Windows.Automation.AutomationLiveSetting.Polite);
        pairing.Children.Add(phoneStatus);
        AddPairingCode(pairing, reveal);
        pairing.Children.Add(panel);
        pairing.Children.Add(Ui.Actions(Ui.Button("Check for requests", () => Run(() => RefreshNearbyRequests(panel)))));
        parent.Children.Add(Ui.Card(pairing));
        panel.Children.Add(Ui.Text(captureMode ? "No requests displayed during capture." : "Checking for requests…", 14, "MutedBrush"));
    }

    private async Task RefreshNearbyRequests(StackPanel panel)
    {
        if (captureMode || nearbyBusy || deciding || nearbyPanel != panel || closed) return;
        int observedVersion = decisionVersion;
        bool Stale() => closed || nearbyPanel != panel || !panel.IsLoaded || observedVersion != decisionVersion;
        nearbyBusy = true;
        nextNearbyCheck = DateTime.UtcNow.AddSeconds(4);
        try
        {
            if (pendingTrust is { } trust)
            {
                var devices = await Call("control-devices");
                if (Stale()) return;
                var trusted = devices.Array("items").OfType<JsonObject>().Where(device => !device.Flag("revoked")).ToArray();
                if (trusted.Any(device => device.Text("key_fingerprint", "") == trust.Key))
                {
                    pendingTrust = null;
                    phoneStatus!.Text = "Phone trusted. Nexus AI can reconnect automatically.";
                    trustedDevicesChanged?.Invoke(trusted);
                }
                else if (DateTimeOffset.UtcNow.ToUnixTimeSeconds() >= trust.Expires)
                {
                    pendingTrust = null;
                    phoneStatus!.Text = "Pairing could not be confirmed. Check Trusted devices before trying again.";
                }
            }
            var result = await Call("control-pairing-list");
            if (Stale()) return;
            var requests = result.Array("items").OfType<JsonObject>()
                .Where(row => row.Text("state") == "awaiting_confirmation" && row.Text("approval_match", "").Length > 0)
                .ToArray();
            string ids = string.Join(",", requests.Select(row => row.Text("pairing_id")));
            approvalVisibility?.Invoke(pendingTrust is not null || requests.Any(request => request.Flag("code_claimed")));
            if (ids == nearbyIds) return;
            nearbyIds = ids;
            panel.Children.Clear();
            if (requests.Length == 0)
                panel.Children.Add(Ui.Text("No new requests. This list refreshes automatically.", 14, "MutedBrush"));
            foreach (var request in requests)
            {
                var row = Ui.Column(Ui.Text("Confirm " + request.Text("device_name", "Phone"), 19, bold: true),
                    Ui.Text("Compare all three groups with your phone. Only approve a match.", 15),
                    Ui.Text(request.Text("approval_match"), 24, "PrimaryBrush", true),
                    Ui.Text("This phone will have owner access to Gateway settings, Engineering and approved repositories.", 14));
                async Task Decide(bool allow)
                {
                    if (deciding || !row.IsLoaded || nearbyPanel != panel) return;
                    deciding = true;
                    decisionVersion++;
                    row.IsEnabled = false;
                    try
                    {
                        await Call("control-pairing-confirm", new JsonObject
                        {
                            ["pairing_id"] = request.Text("pairing_id"), ["approved"] = allow
                        });
                        if (closed || nearbyPanel != panel) return;
                        row.Children.Clear();
                        phoneStatus!.Text = allow ? "Approved. Keep Nexus AI open while your phone finishes pairing." : "Request declined.";
                        if (allow && request.Text("key_fingerprint", "") is { Length: > 0 } key)
                            pendingTrust = (key, request.Number("expires_at") ?? DateTimeOffset.UtcNow.ToUnixTimeSeconds() + 180);
                        status.Text = allow ? "You can remove access any time under Devices." : "Phone declined.";
                    }
                    finally
                    {
                        row.IsEnabled = true;
                        deciding = false;
                        nextNearbyCheck = DateTime.MinValue;
                    }
                }
                row.Children.Add(Ui.Actions(
                    Ui.Button("Codes match · Allow and remember", () => Run(() => Decide(true)), true),
                    Ui.Button("Decline", () => Run(() => Decide(false))),
                    Ui.Button("Review permissions", () => ShowDetails("Phone access", request))));
                panel.Children.Add(Ui.Card(row, true));
            }
        }
        catch (Exception)
        {
            if (Stale()) return;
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
            message.Text = "Find this PC on a private network and use its features in supported chats. New phones need a pairing code and your approval.";
            var automatic = Ui.Toggle(panel, "Automatic", original.Flag("automatic"));
            var web = Ui.Toggle(panel, "Use Web Search for relevant requests", original.Flag("web_intelligence"));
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
            panel.Children.Add(Ui.Button("Browse Marketplace", () => Navigate("Marketplace/Plugins")));
        });
    }

    private bool marketplaceBusy;

    private void BuildWebPacks()
    {
        var panel = new StackPanel();
        var hint = Ui.Text("Reading the tools on this computer…", 15, "MutedBrush");
        var progress = new ProgressBar { Height = 5, IsIndeterminate = true };
        System.Windows.Automation.AutomationProperties.SetName(progress, "Installing and verifying Gateway tools");
        page.Children.Add(Ui.Card(Ui.Column(Ui.Text("Web Search tools", 24, bold: true),
            Ui.Text("Install on this PC with Docker Desktop. Each package is tested before activation. Download sizes are approximate.", 15, "MutedBrush"),
            hint, progress), true));
        page.Children.Add(panel);
        var catalog = new[] {
            ("core", "Page reader", "Extract readable text from web pages.", "400 MB"),
            ("browser", "Offline browser", "Render complex pages in an isolated browser.", "600 MB"),
            ("documents", "PDF and OCR", "Read documents and scanned text.", "250 MB")
        };
        var rows = new Dictionary<string, (TextBlock State, Button Install)>();
        void Show(JsonObject report)
        {
            foreach (var (id, row) in rows)
            {
                var item = report.Object("profiles").Object(id);
                row.State.Text = item.Flag("ok") ? "Ready" : item.Text("state", "") switch
                {
                    "installed" => "Installed · Check to verify",
                    "unavailable" => "Unavailable · Check Docker",
                    "not_prepared" => "Available",
                    _ => "Check needed"
                };
                row.Install.IsEnabled = !item.Flag("ok") && item.Text("state", "") != "installed";
            }
        }
        async Task Check(string? profile = null)
        {
            if (marketplaceBusy) { hint.Text = "Setup is running. Check again after it finishes."; return; }
            marketplaceBusy = true;
            panel.IsEnabled = false;
            progress.Visibility = System.Windows.Visibility.Visible;
            try
            {
                if (profile != null)
                {
                    hint.Text = "Downloading and testing on this PC. This may take several minutes.";
                    var result = await Call("gateway-crawler-prepare", new JsonObject { ["confirmed"] = true, ["profile"] = profile });
                    if (!result.Flag("ok"))
                    {
                        hint.Text = result.Text("state") == "busy" ? "An install is already in progress."
                            : "Install failed. Check Docker Desktop, storage and internet access, then retry.";
                        return;
                    }
                }
                hint.Text = "Checking installed tools…";
                var report = await Call("gateway-crawler-probe");
                Show(report);
                hint.Text = profile != null && !report.Object("profiles").Object(profile).Flag("ok")
                    ? "Verification failed. Check Docker and try again."
                    : "Check complete. Ready tools are available to Web Search.";
            }
            catch (Exception)
            {
                hint.Text = "Could not verify the tools. Start Docker Desktop, then check again.";
            }
            finally
            {
                marketplaceBusy = false;
                progress.Visibility = System.Windows.Visibility.Collapsed;
                panel.IsEnabled = true;
            }
        }
        foreach (var (id, title, description, size) in catalog)
        {
            var state = Ui.Text("Checking…", 14, "PrimaryBrush", true);
            var install = Ui.Button("Install · " + size, () => Run(() => Check(id)), true);
            System.Windows.Automation.AutomationProperties.SetName(install, "Install " + title + " on this PC, about " + size);
            var body = Ui.Column(Ui.Text(title, 20, bold: true), Ui.Text(description, 15, "MutedBrush"), state);
            panel.Children.Add(Ui.Card(Ui.Column(body, Ui.Actions(install))));
            rows[id] = (state, install);
        }
        panel.Children.Add(Ui.Actions(Ui.Button("Check installed tools", () => Run(() => Check())),
            Ui.Button("Web Search preferences", () => Navigate("AI center"))));
        progress.Visibility = System.Windows.Visibility.Collapsed;
        if (marketplaceBusy) hint.Text = "An install is in progress. Check installed tools when it finishes.";
        else Run(async () =>
        {
            var original = await Call("gateway-automation-read");
            if (marketplaceBusy) return;
            Show(original.Object("workers"));
            hint.Text = "Choose Install to download and activate a tool.";
        });
    }
}
