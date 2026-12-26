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
        int viewEpoch = epoch;
        bool Active() => !closed && epoch == viewEpoch;
        bool reading = false;
        int readEpoch = 0;
        var hint = Ui.Text("Checking installed tools…", 15, "MutedBrush");
        System.Windows.Automation.AutomationProperties.SetLiveSetting(hint, System.Windows.Automation.AutomationLiveSetting.Polite);
        // Keep a skipped action separate from the status refreshed by the polling timer.
        var notice = Ui.Text("", 15, "PrimaryBrush");
        notice.Visibility = System.Windows.Visibility.Collapsed;
        System.Windows.Automation.AutomationProperties.SetLiveSetting(notice, System.Windows.Automation.AutomationLiveSetting.Polite);
        var progress = new ProgressBar { Height = 5, IsIndeterminate = true };
        System.Windows.Automation.AutomationProperties.SetName(progress, "Installing and testing Gateway tools");
        var header = Ui.Column(Ui.Text("INSTALL ON  ·  " + Environment.MachineName, 13, "PrimaryBrush", true),
            Ui.Text("Web Search tools", 24, bold: true),
            Ui.Text("Open Docker Desktop on this PC. Choose Install to download and test a tool. Sizes are approximate.", 15, "MutedBrush"),
            notice, hint, progress);
        page.Children.Add(Ui.Card(header, true));
        var cards = new System.Windows.Controls.Primitives.UniformGrid { Columns = 1 };
        cards.SizeChanged += (_, _) => cards.Columns = cards.ActualWidth >= 860 ? 3 : 1;
        page.Children.Add(cards);
        var catalog = new[] {
            ("core", "Page reader", "Extract clean text from articles and web pages.", "400 MB"),
            ("browser", "Offline browser", "Render captured pages in an isolated browser.", "600 MB"),
            ("documents", "PDF and OCR", "Read documents and scanned text.", "250 MB")
        };
        var rows = new Dictionary<string, (TextBlock State, Button Install, string Title, string Size)>();
        var poll = new System.Windows.Threading.DispatcherTimer { Interval = TimeSpan.FromSeconds(5) };
        var check = new Button { Content = "Test installed tools" };
        System.Windows.Automation.AutomationProperties.SetName(check, "Test installed tools");
        check.Click += (_, _) => Run(() => Check());
        void Show(JsonObject packages, bool active)
        {
            foreach (var (id, row) in rows)
            {
                string state = packages.Text(id, "");
                row.State.Text = state switch
                {
                    "ready" => "Ready",
                    "installed" => "Installed · Test to verify",
                    "installing" => "Downloading and installing…",
                    "testing" => "Testing on this PC…",
                    "access_revoked" => "Check phone permissions",
                    "interrupted" => "Setup interrupted",
                    "verification_failed" => "Test failed · Not activated",
                    "build_failed" => "Check Docker, storage and internet",
                    "unavailable" => "Start Docker Desktop to continue",
                    "not_prepared" => "Available",
                    _ => "Status unavailable"
                };
                bool installed = state is "installed" or "ready";
                string action = state == "not_prepared" ? "Install" : installed ? "Installed" : "Retry";
                row.Install.Visibility = installed ? System.Windows.Visibility.Collapsed : System.Windows.Visibility.Visible;
                row.Install.Content = action + " · " + row.Size;
                System.Windows.Automation.AutomationProperties.SetName(row.Install, action + " " + row.Title + " on this PC, about " + row.Size);
                row.Install.IsEnabled = !active && !installed && state.Length > 0 && state is not ("installing" or "testing");
            }
            check.IsEnabled = !active;
            progress.Visibility = active ? System.Windows.Visibility.Visible : System.Windows.Visibility.Collapsed;
            poll.Interval = TimeSpan.FromSeconds(active ? 5 : 20);
        }

        async Task Refresh()
        {
            if (!Active() || reading || !IsVisible || WindowState == System.Windows.WindowState.Minimized) return;
            reading = true;
            int observed = readEpoch;
            try
            {
                var report = await Call("gateway-marketplace-status");
                if (!Active() || observed != readEpoch) return;
                bool active = report.Flag("busy") || marketplaceBusy;
                var packages = report.Object("packages");
                Show(packages, active);
                hint.Text = active ? "Setup continues on this PC. You can leave this page."
                    : $"{rows.Keys.Count(id => packages.Text(id) == "ready")} of {rows.Count} tools recently tested and ready.";
            }
            catch (Exception)
            {
                if (!Active() || observed != readEpoch) return;
                hint.Text = "Status unavailable. Check Gateway before trying again.";
                Show(new JsonObject(), marketplaceBusy);
            }
            finally { if (observed == readEpoch) reading = false; }
        }

        async Task Check(string? profile = null)
        {
            if (!Active() || marketplaceBusy) return;
            marketplaceBusy = true;
            notice.Visibility = System.Windows.Visibility.Collapsed;
            cards.IsEnabled = false;
            check.IsEnabled = false;
            progress.Visibility = System.Windows.Visibility.Visible;
            poll.Interval = TimeSpan.FromSeconds(5);
            try
            {
                hint.Text = profile is null ? "Testing installed tools without downloading…"
                    : "Downloading and testing on this PC. This may take several minutes.";
                var result = profile is null ? await Call("gateway-crawler-probe")
                    : await Call("gateway-crawler-prepare", new JsonObject { ["confirmed"] = true, ["profile"] = profile });
                if (!Active()) return;
                if (result.Text("state") == "busy")
                {
                    string action = profile is null ? "The test" : rows[profile].Title + " installation";
                    notice.Text = result.Text("outcome") == "already_running"
                        ? action + " was already running. No duplicate was started."
                        : action + " did not start. Try again when the PC is free.";
                    notice.Visibility = System.Windows.Visibility.Visible;
                }
            }
            catch (Exception)
            {
                if (!Active()) return;
                notice.Text = "Could not confirm the action. Check installed tools before trying again.";
                notice.Visibility = System.Windows.Visibility.Visible;
            }
            finally
            {
                marketplaceBusy = false;
                // A pre-action poll cannot overwrite the final observation or the skipped-action notice.
                readEpoch++;
                reading = false;
                if (Active()) await Refresh();
                cards.IsEnabled = true;
            }
        }
        foreach (var (id, title, description, size) in catalog)
        {
            var state = Ui.Text("Checking…", 14, "PrimaryBrush", true);
            var install = Ui.Button("Install · " + size, () => Run(() => Check(id)), true);
            install.IsEnabled = false;
            var card = Ui.Card(Ui.Column(Ui.Text(title, 20, bold: true), Ui.Text(description, 15, "MutedBrush"), state, Ui.Actions(install)));
            card.Margin = new System.Windows.Thickness(0, 0, 10, 10);
            cards.Children.Add(card);
            rows[id] = (state, install, title, size);
        }
        page.Children.Add(Ui.Actions(check, Ui.Button("Web Search preferences", () => Navigate("AI center"))));
        poll.Tick += (_, _) => Run(Refresh);
        cards.Unloaded += (_, _) => poll.Stop();
        cards.Loaded += (_, _) => { if (!captureMode) poll.Start(); };
        Run(Refresh);
    }
}
