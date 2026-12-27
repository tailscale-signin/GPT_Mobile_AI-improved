using System.Text.Json.Nodes;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using Gateway.Desktop.Core;

namespace Gateway.Desktop;

public partial class MainWindow
{
    private bool setupApplying;
    private bool checkingDevice;

    private void CompleteSetup(string target)
    {
        if (setupApplying) return;
        Run(() =>
        {
            preferences["setupComplete"] = true;
            try { SavePreferences(); }
            catch { preferences["setupComplete"] = false; throw; }
            setupStep = 0;
            Navigate(target);
            return Task.CompletedTask;
        });
    }

    private async Task CheckSetupDevice(TextBlock hint)
    {
        if (checkingDevice || setupStep != 1) return;
        checkingDevice = true;
        int view = epoch;
        hint.Text = "Checking trusted devices…";
        try
        {
            var devices = await Call("control-devices");
            if (closed || view != epoch) return;
            if (!GatewayHomePresentation.HasTrustedDevice(devices))
            {
                hint.Text = "No trusted device yet. Finish pairing on your phone or continue with just this PC.";
                return;
            }
            setupStep = 2;
            Navigate("Setup");
        }
        catch (Exception error) { hint.Text = error.Message + " Check again when Gateway is running."; }
        finally { checkingDevice = false; }
    }

    private void BuildSetup()
    {
        int view = epoch;
        bool Active() => view == epoch && !closed;
        var steps = new UniformGrid { Columns = 3, Margin = new Thickness(0, 0, 0, 12) };
        string[] labels = ["This PC", "Nexus AI", "Finish"];
        for (int i = 0; i < labels.Length; i++)
        {
            string color = i <= setupStep ? "PrimaryBrush" : "MutedBrush";
            var bar = new Border { Height = 3, CornerRadius = new CornerRadius(2), Margin = new Thickness(0, 0, 8, 0) };
            bar.SetResourceReference(Border.BackgroundProperty, i <= setupStep ? "PrimaryBrush" : "LineBrush");
            steps.Children.Add(Ui.Column(Ui.Text($"{i + 1:00}    {labels[i]}", 14, color, true), bar));
        }
        page.Children.Add(steps);
        var body = new StackPanel();
        page.Children.Add(setupStep == 1 ? Ui.Card(body) : IllustratedHeader(body));
        if (setupStep == 0)
        {
            body.Children.Add(Ui.Text("Welcome to Gateway", 28, bold: true));
            body.Children.Add(Ui.Text("Use this PC for chat and rendering. Connect Nexus AI now or later from Devices.", 15, "MutedBrush"));
            var info = Ui.Text("Looking for a private connection…", 14, "PrimaryBrush");
            AutomationProperties.SetLiveSetting(info, AutomationLiveSetting.Polite);
            body.Children.Add(info);
            var actions = new WrapPanel();
            var local = Ui.Button("Continue on this PC", () => CompleteSetup("Overview"));
            actions.Children.Add(local);
            body.Children.Add(actions);
            var pc = Ui.Text("Reading this PC’s hardware…", 14, "MutedBrush");
            page.Children.Add(Ui.Card(WithIcon("\uE7F8", Ui.Column(Ui.Text(Environment.MachineName, 18, bold: true), pc))));
            Run(async () =>
            {
                try
                {
                    var plan = await Call("workspace-setup-plan");
                    if (!Active()) return;
                    var hardware = plan.Object("hardware");
                    string ram = hardware.Number("ramBytes") is double bytes ? $" · {bytes / 1073741824:0.#} GiB RAM" : "";
                    string gpus = string.Join(", ", hardware.Array("gpus").OfType<JsonObject>().Select(g => g.Text("name")));
                    pc.Text = hardware.Text("cpu", "CPU unknown") + ram + (gpus.Length > 0 ? " · " + gpus : "");
                    if (plan.Flag("network_ready"))
                    {
                        info.Text = "Private network configured. Pair on the same network.";
                        actions.Children.Insert(0, Ui.Button("Connect phone", () => { setupStep = 1; Navigate("Setup"); }, true));
                    }
                    else if (plan.Flag("available"))
                    {
                        info.Text = "Private network found. Windows may ask for firewall permission.";
                        actions.Children.Insert(0, Ui.Button("Set up phone access", () => Run(() => Apply(plan)), true));
                    }
                    else
                    {
                        info.Text = "For phone access, join a private Wi-Fi network or Tailscale.";
                        actions.Children.Add(Ui.Button("Scan again", () => Navigate("Setup")));
                    }
                }
                catch (Exception)
                {
                    if (!Active()) return;
                    info.Text = "Couldn’t check this network. Open connection settings or try again.";
                    pc.Text = "Hardware information unavailable.";
                    actions.Children.Add(Ui.Button("Try again", () => Navigate("Setup")));
                }
            });

            async Task Apply(JsonObject plan)
            {
                if (!Active() || setupApplying) return;
                string host = plan.Text("recommended_host", "");
                if (!Confirm($"Allow phone access on {host}? Windows will request a scoped firewall rule. Gateway must restart when idle.")) return;
                if (!Active() || setupApplying) return;
                setupApplying = true;
                actions.IsEnabled = false;
                string issue = "Check the saved network settings before retrying.";
                try
                {
                    info.Text = "Saving the private connection…";
                    var saved = await Call("workspace-setup-apply", new JsonObject
                    {
                        ["original"] = plan.Object("original").DeepClone(), ["recommended_host"] = host
                    });
                    if (saved.Object("settings").Text("bind_host") != host || !saved.Flag("restart_required"))
                        throw new InvalidOperationException();
                    issue = "Network saved. Check firewall permission in connection settings.";
                    info.Text = "Waiting for firewall permission…";
                    if (!(await Call("workspace-connection-firewall", new JsonObject { ["remove"] = false })).Flag("applied"))
                        throw new InvalidOperationException();
                    issue = "Connection saved. Restart Gateway when current work finishes.";
                    info.Text = "Restarting Gateway…";
                    await Call("runtime-control", new JsonObject { ["action"] = "restart" });
                    if (!Active()) return;
                    setupStep = 1;
                    Navigate("Setup");
                }
                catch (Exception)
                {
                    if (closed) return;
                    status.Text = issue;
                    if (Active()) Navigate("Settings/Connection");
                }
                finally { setupApplying = false; actions.IsEnabled = true; }
            }
        }
        else if (setupStep == 1)
        {
            body.Children.Add(Ui.Text("Connect your phone", 26, bold: true));
            body.Children.Add(Ui.Text("Use the same private network on both devices.", 15, "MutedBrush"));
            AddNearbyRequests(body, reveal: true);
            var hint = Ui.Text("Already paired? Check your trusted devices.", 14, "MutedBrush");
            AutomationProperties.SetLiveSetting(hint, AutomationLiveSetting.Polite);
            body.Children.Add(hint);
            trustedDevicesChanged = _ => { if (Active()) Run(() => CheckSetupDevice(hint)); };
            body.Children.Add(Ui.Actions(Ui.Button("Check trusted devices", () => Run(() => CheckSetupDevice(hint)), true),
                Ui.Button("QR code and other options", () => Navigate("Connect phone")),
                Ui.Button("Continue on this PC", () => CompleteSetup("Overview"))));
        }
        else
        {
            body.Children.Add(Ui.Text("Trusted device confirmed", 26, bold: true));
            body.Children.Add(Ui.Text("Nexus AI can reconnect when this PC is online. Choose where to start.", 15, "MutedBrush"));
            body.Children.Add(Ui.Actions(Ui.Button("Finish setup", () => CompleteSetup("Overview"), true),
                Ui.Button("Choose a starter pack", () => CompleteSetup("Marketplace/Starter packs")),
                Ui.Button("Select a model", () => CompleteSetup("AI center"))));
        }
        var links = Ui.Actions();
        if (setupStep > 0) links.Children.Add(Ui.Button("Back", () => { setupStep--; Navigate("Setup"); }));
        links.Children.Add(Ui.Button("Connection settings", () => Navigate("Settings/Connection")));
        links.Children.Add(Ui.Button("Return home", () => Navigate("Overview")));
        page.Children.Add(links);
    }
}
