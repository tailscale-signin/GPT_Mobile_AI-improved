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
        page.Children.Add(Ui.Card(Ui.Column(Ui.Text("Connect your phone", 24, bold: true),
            Ui.Text("On the same private Wi-Fi, open Nexus AI and select this PC. Trusted phones reconnect automatically.", 15, "MutedBrush"),
            Ui.Actions(Ui.Button("Connection options", () => Navigate("Connect phone"), true),
                Ui.Button("Setup guide", () => { setupStep = 0; Navigate("Setup"); }))), true));
        AddNearbyRequests(page);
        var devices = Ui.Column(Ui.Text("Trusted devices", 21, bold: true));
        var list = new StackPanel();
        devices.Children.Add(list);
        async Task LoadDevices()
        {
            var result = await Call("control-devices");
            list.Children.Clear();
            var rows = result.Array("items").OfType<JsonObject>().Where(d => !d.Flag("revoked")).ToArray();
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

    private void BuildSetup()
    {
        var body = new StackPanel();
        page.Children.Add(Ui.Card(body, true));
        var steps = new UniformGrid { Columns = 3, Margin = new Thickness(0, 0, 0, 16) };
        int index = 0;
        foreach (string label in new[] { "01   Your PC", "02   Your phone", "03   Finish" })
            steps.Children.Add(Ui.Text(label, 15, index++ == setupStep ? "PrimaryBrush" : "MutedBrush", true));
        body.Children.Add(steps);
        if (setupStep == 0)
        {
            body.Children.Add(Ui.Text("Welcome to Gateway", 26, bold: true));
            body.Children.Add(Ui.Text("Step 1 of 3 · Set up this computer", 15, "PrimaryBrush"));
            body.Children.Add(Ui.Text("We’ll find a private network for your phone and keep your existing AI settings.", 15, "MutedBrush"));
            var info = Ui.Text("Detecting this PC’s connection…", 15, "MutedBrush");
            body.Children.Add(info);
            var actions = new WrapPanel();
            body.Children.Add(actions);
            Run(async () =>
            {
                var plan = await Call("workspace-setup-plan");
                var hardware = plan.Object("hardware");
                string ram = hardware.Number("ramBytes") is double bytes ? $" · {bytes / 1073741824:0.#} GiB RAM" : "";
                string gpus = string.Join(", ", hardware.Array("gpus").OfType<JsonObject>().Select(g => g.Text("name")));
                body.Children.Add(Ui.Text(hardware.Text("cpu", "CPU unknown") + ram +
                    (gpus.Length > 0 ? " · " + gpus : ""), 14, "MutedBrush"));
                if (plan.Flag("network_ready"))
                {
                    info.Text = "A network connection is already configured.";
                    actions.Children.Add(Ui.Button("Connect phone", () => { setupStep = 1; Navigate("Setup"); }, true));
                }
                else if (plan.Flag("available"))
                {
                    info.Text = "A private connection is available. Windows may request permission for the firewall rule.";
                    actions.Children.Add(Ui.Button("Enable private connection", () => Run(async () =>
                    {
                        if (!Confirm("Enable this PC’s detected private network connection and request a scoped Windows Firewall rule? Gateway must restart when idle.")) return;
                        await Call("workspace-setup-apply", new JsonObject
                        {
                            ["original"] = plan.Object("original").DeepClone(),
                            ["recommended_host"] = plan.Text("recommended_host")
                        });
                        try { await Call("workspace-connection-firewall", new JsonObject { ["remove"] = false }); }
                        catch (Exception)
                        {
                            status.Text = "Network saved. Firewall permission was not confirmed. Open connection settings to finish.";
                            Navigate("Settings/Connection");
                            return;
                        }
                        try { await Call("runtime-control", new JsonObject { ["action"] = "restart" }); }
                        catch (Exception)
                        {
                            status.Text = "Connection saved. Restart Gateway when current work finishes.";
                            Navigate("Settings/Connection");
                            return;
                        }
                        setupStep = 1; Navigate("Setup");
                    }), true));
                }
                else
                {
                    info.Text = "No private network was detected. Connect this PC to Wi-Fi or an authorized VPN, then try again.";
                    actions.Children.Add(Ui.Button("Try again", () => Navigate("Setup")));
                }
            });
        }
        else if (setupStep == 1)
        {
            body.Children.Add(Ui.Text("Connect your phone", 26, bold: true));
            body.Children.Add(Ui.Text("Step 2 of 3", 15, "PrimaryBrush"));
            body.Children.Add(Ui.Text("Open Nexus AI on the same private Wi-Fi. Choose this PC and tap Connect. Approved phones reconnect on their own.", 15, "MutedBrush"));
            AddNearbyRequests(body);
            body.Children.Add(Ui.Actions(Ui.Button("Other connection options", () => Navigate("Connect phone")),
                Ui.Button("I’ve connected my phone", () => { setupStep = 2; Navigate("Setup"); })));
        }
        else
        {
            body.Children.Add(Ui.Text("Connection guide complete", 26, bold: true));
            body.Children.Add(Ui.Text("Open Home to check the connection. You can add web tools any time in Marketplace.", 15, "MutedBrush"));
            body.Children.Add(Ui.Text("Step 3 of 3 · Start using Gateway from your phone.", 15, "MutedBrush"));
            body.Children.Add(Ui.Button("Finish setup", () =>
            {
                preferences["setupComplete"] = true; SavePreferences(); Navigate("Overview");
            }, true));
        }
        if (setupStep > 0) body.Children.Add(Ui.Button("Back", () => { setupStep--; Navigate("Setup"); }));
        body.Children.Add(Ui.Button("Return home", () => Navigate("Overview")));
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
