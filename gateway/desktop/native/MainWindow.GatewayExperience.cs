using System.Text.Json.Nodes;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using Gateway.Desktop.Core;

namespace Gateway.Desktop;

public partial class MainWindow
{
    private int setupStep;

    private void BuildDevicesCenter()
    {
        AddNearbyRequests(page);
        page.Children.Add(Ui.Actions(Ui.Button("QR code and connection options", () => Navigate("Connect phone")),
            Ui.Button("Setup guide", () => { setupStep = 0; Navigate("Setup"); })));
        var devices = Ui.Column(Ui.Text("Trusted devices", 21, bold: true));
        var list = new StackPanel();
        devices.Children.Add(list);
        async Task LoadDevices()
        {
            var result = await Call("control-devices");
            RenderDevices(result.Array("items").OfType<JsonObject>().Where(d => !d.Flag("revoked")).ToArray());
        }
        void RenderDevices(JsonObject[] rows)
        {
            list.Children.Clear();
            if (rows.Length == 0) list.Children.Add(Ui.Text("No trusted devices yet.", 15, "MutedBrush"));
            foreach (var device in rows)
            {
                var row = Ui.Column(Ui.Text(device.Text("name", "Phone"), 17, bold: true),
                    Ui.Text("Trusted · " + device.Text("role", "device"), 13, "MutedBrush"));
                row.Children.Add(Ui.Button("Revoke access", () => Run(async () =>
                {
                    if (!Confirm("Revoke access for " + device.Text("name", "this device") + "?")) return;
                    await Call("control-device-revoke", new JsonObject { ["device_id"] = device.Text("device_id") });
                    await LoadDevices();
                })));
                list.Children.Add(Ui.Card(row));
            }
        }
        trustedDevicesChanged = RenderDevices;
        devices.Children.Add(Ui.Button("Refresh devices", () => Run(LoadDevices)));
        devices.Children.Add(Ui.Button("Device permissions and approvals", () => Navigate("Settings/Devices")));
        page.Children.Add(Ui.Card(devices));
        Run(LoadDevices);
    }

    private TextBlock? aiStatus, workerSummary;

    private void RefreshAiCenter()
    {
        if (aiStatus is null || workerSummary is null) return;
        aiStatus.Text = GatewayHomePresentation.From(snapshot).AiStatus;
        workerSummary.Text = GatewayHomePresentation.WorkerSummary(snapshot);
    }

    private void BuildAiCenter()
    {
        aiStatus = Ui.Text("", 22, "PrimaryBrush", true);
        workerSummary = Ui.Text("", 18, "SecondaryBrush", true);
        RefreshAiCenter();
        var body = Ui.Column(Ui.Text("Your AI engine", 24, bold: true), aiStatus,
            Ui.Text("Gateway prepares local models in the background. Closing this window leaves accepted jobs on this PC.", 15, "MutedBrush"));
        var model = Ui.Text("Reading the configured AI route…", 16, "SecondaryBrush");
        var pending = Ui.Text("", 14, "MutedBrush");
        body.Children.Add(model);
        body.Children.Add(pending);
        body.Children.Add(Ui.Actions(Ui.Button("Open Gateway chat", () => Navigate("Chat"), true),
            Ui.Button("Saved conversations", () => Navigate("Saved")),
            Ui.Button("Model settings", () => Navigate("Settings/Models"))));
        page.Children.Add(Ui.Card(body, true));
        BuildBackendSupervision();
        BuildAutomaticGateway();
        page.Children.Add(Ui.Card(Ui.Column(Ui.Text("Chat activity", 20, bold: true), workerSummary,
            Ui.Text("A job preparing its model can hold a worker while it waits for dispatch.", 14, "MutedBrush"),
            Ui.Actions(Ui.Button("View queued jobs", () => OpenJobs("queued")), Ui.Button("Execution settings", () => Navigate("Settings/Execution"))))));
        Run(async () =>
        {
            var result = await Call("control-settings-read");
            var effective = result.Object("effective");
            string name = effective.Text("model", "").Trim();
            model.Text = "Configured model · " + (name.Length > 0 ? name : "Selected by each chat") +
                "  ·  " + effective.Text("backend", "Default route");
            pending.Text = result.Array("pending").Any(change => change.Text("field") is "backend" or "model")
                ? "A model setting is pending. Open Model settings to review it." : "";
        });
    }

    private void BuildBackendSupervision()
    {
        var state = Ui.Text("Checking local backend configuration…", 14, "MutedBrush");
        // Initialize both captured locals before creating the click handlers.
        Button enable = null!, disable = null!;
        enable = Ui.Button("Enable automatic backend recovery", () => Run(async () =>
        {
            if (!Confirm("Allow this PC’s Gateway to start and recover the configured local llama-server? Existing servers are never stopped or replaced.")) return;
            Apply(await Call("backend-supervision-save", new JsonObject { ["enabled"] = true, ["confirmed"] = true }));
            status.Text = "Automatic local backend recovery enabled.";
        }), true);
        disable = Ui.Button("Disable automatic recovery", () => Run(async () =>
        {
            if (!Confirm("Disable future automatic backend launches? A running server is retained until normal Gateway shutdown.")) return;
            Apply(await Call("backend-supervision-save", new JsonObject { ["enabled"] = false, ["confirmed"] = true }));
            status.Text = "Automatic backend recovery disabled.";
        }));
        enable.IsEnabled = disable.IsEnabled = false;
        void Apply(JsonObject result)
        {
            bool configured = result.Flag("configured"), enabled = result.Flag("enabled");
            enable.IsEnabled = configured && !enabled;
            disable.IsEnabled = configured && enabled;
            state.Text = !configured ? "A valid local llama-server profile is required. External servers remain independently managed."
                : enabled ? "Enabled · Gateway starts and recovers its own local backend automatically."
                : "Available · One-time authorization required on this PC.";
        }
        page.Children.Add(Card("Automatic backend recovery", state,
            Ui.Text("Keeps the configured local AI engine available without changing the selected model or interrupting live inference.", 13, "MutedBrush"),
            Ui.Actions(enable, disable)));
        Run(async () => Apply(await Call("backend-supervision-read")));
    }

    private void ShowInvitation(JsonObject result)
    {
        string link = result.Text("address", result.Text("link", ""));
        if (link.Length == 0) throw new InvalidOperationException("Gateway did not return a pairing invitation.");
        var body = Ui.Column(Ui.Text("Scan with Nexus AI", 22, bold: true),
            Ui.Text("This invitation is single-use and expires in five minutes. Keep it private.", 14, "MutedBrush"));
        string qr = result.Text("qr_png_base64", "");
        if (qr.Length > 0)
        {
            using var stream = new MemoryStream(Convert.FromBase64String(qr));
            var bitmap = new BitmapImage();
            bitmap.BeginInit(); bitmap.CacheOption = BitmapCacheOption.OnLoad; bitmap.StreamSource = stream; bitmap.EndInit();
            body.Children.Add(new Image { Source = bitmap, Width = 260, Height = 260,
                Stretch = Stretch.Uniform, HorizontalAlignment = HorizontalAlignment.Center });
        }
        else body.Children.Add(Ui.Text("QR rendering is unavailable. Copy the secure link to connect.", 14, "MutedBrush"));
        var dialog = new Window { Owner = this, Title = "Pair a device", Width = 400, SizeToContent = SizeToContent.Height,
            WindowStartupLocation = WindowStartupLocation.CenterOwner, Content = body };
        body.Margin = new Thickness(24);
        body.Children.Add(Ui.Actions(Ui.Button("Copy secure link", () => { Clipboard.SetText(link); status.Text = "Secure link copied."; }),
            Ui.Button("Close", () => dialog.Close(), true)));
        dialog.ShowDialog();
    }

    private void PairAtHost(string host)
    {
        Run(async () =>
        {
            var result = await Call("control-connect-address", new JsonObject { ["host"] = host });
            if (!closed) ShowInvitation(result);
        });
    }
}
