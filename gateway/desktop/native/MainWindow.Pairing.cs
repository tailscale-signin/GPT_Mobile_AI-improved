using System.Text.Json.Nodes;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Threading;
using Gateway.Desktop.Core;

namespace Gateway.Desktop;

public partial class MainWindow
{
    private readonly bool captureMode;
    private Action<bool>? approvalVisibility;

    private void AddPairingCode(StackPanel parent)
    {
        int viewEpoch = epoch;
        var title = WithIcon("\uE8EA", Ui.Column(Ui.Text("Pair a phone", 21, bold: true),
            Ui.Text(Environment.MachineName, 16, "PrimaryBrush", true)));
        var guide = Ui.Text("On the same private Wi-Fi, open Nexus AI → Settings → Gateway. Select this PC and request pairing. Compare the three groups on both screens, then approve the popup here.", 15);
        var address = Ui.Text("", 15, "SecondaryBrush", true);
        var copy = Ui.Button("Copy address", () =>
        {
            Clipboard.SetText(address.Text);
            PhoneNotice("PC address copied.");
        });
        var network = Ui.Column(Ui.Text("PC address for manual setup", 14, "MutedBrush"), address, Ui.Actions(copy));
        network.Visibility = Visibility.Collapsed;
        var fallback = Ui.Text("Using an older phone app? Show a code and enter it on the phone.", 14, "MutedBrush");
        var code = Ui.Text("", 42, "PrimaryBrush", true);
        code.FontFamily = new FontFamily("Consolas");
        code.Visibility = Visibility.Collapsed;
        var countdown = Ui.Text("", 14, "MutedBrush");
        var unavailable = Ui.Text("", 14, "MutedBrush");
        var troubleshooting = Ui.Actions(
            Ui.Button("Set up network", () => { setupStep = 0; Navigate("Setup"); }),
            Ui.Button("Automatic settings", () => Navigate("AI center")),
            Ui.Button("Phone controls", () => Navigate("Settings/Devices")));
        troubleshooting.Visibility = Visibility.Collapsed;

        var clock = new DispatcherTimer { Interval = TimeSpan.FromSeconds(1) };
        long expires = 0;
        bool displaying = false, pending = false, loading = false;
        int requestId = 0;
        var show = new Button { Content = "Show pairing code" };
        AutomationProperties.SetName(show, "Show pairing code");
        show.Click += (_, _) => Run(Load);
        var body = Ui.Column(title, guide, network, unavailable, troubleshooting, fallback, code, countdown, Ui.Actions(show));
        showPhoneAddress = raw =>
        {
            bool ready = Uri.TryCreate(raw, UriKind.Absolute, out var url) && url.Scheme == Uri.UriSchemeHttp &&
                url.UserInfo.Length == 0 && url.Query.Length == 0 && url.Fragment.Length == 0 &&
                url.AbsolutePath == "/v1" && !url.IsLoopback && url.HostNameType is UriHostNameType.IPv4 or UriHostNameType.IPv6;
            address.Text = ready ? url!.AbsoluteUri : "";
            network.Visibility = ready ? Visibility.Visible : Visibility.Collapsed;
            unavailable.Text = ready ? "" : "For nearby requests, enable Automatic and set up private network access. You can also use a QR code.";
            troubleshooting.Visibility = ready ? Visibility.Collapsed : Visibility.Visible;
        };
        parent.Children.Add(body);

        void ClearCode(string hint)
        {
            clock.Stop();
            code.Text = "";
            code.Visibility = Visibility.Collapsed;
            countdown.Text = hint;
            displaying = false;
            show.Content = "Show pairing code";
            AutomationProperties.SetName(show, "Show pairing code");
        }

        void Tick()
        {
            long seconds = expires - DateTimeOffset.UtcNow.ToUnixTimeSeconds();
            if (seconds is <= 0 or > 180)
            {
                ClearCode("The code expired. Show another when your phone is ready.");
                return;
            }
            countdown.Text = $"Expires in {seconds / 60}:{seconds % 60:00}  ·  Single use";
        }

        async Task Load()
        {
            // Smoke captures are retained as CI artifacts. Never issue a real code there.
            if (captureMode || pending || loading || closed || epoch != viewEpoch) return;
            int request = ++requestId;
            if (phoneStatus is not null) phoneStatus.Text = "";
            bool rotate = displaying;
            loading = true;
            show.IsEnabled = false;
            troubleshooting.Visibility = Visibility.Collapsed;
            ClearCode("Preparing a private code…");
            try
            {
                var reply = await Call("control-pairing-code", rotate ? new JsonObject { ["rotate"] = true } : null);
                if (epoch != viewEpoch || closed || request != requestId || pending) return;
                long now = DateTimeOffset.UtcNow.ToUnixTimeSeconds();
                int seconds = PairingCodePresentation.Remaining(reply, now);
                if (seconds == 0) throw new InvalidOperationException("This code is unavailable. Try again.");
                expires = now + seconds;
                code.Text = string.Join(" ", reply.Text("code").ToCharArray());
                code.Visibility = Visibility.Visible;
                showPhoneAddress?.Invoke(reply.Text("endpoint", ""));
                displaying = true;
                show.Content = "New code";
                AutomationProperties.SetName(show, "Replace pairing code");
                Tick();
                if (displaying) clock.Start();
            }
            catch (Exception error)
            {
                if (epoch != viewEpoch || closed || request != requestId) return;
                ClearCode(error.Message);
                troubleshooting.Visibility = Visibility.Visible;
            }
            finally
            {
                loading = false;
                show.IsEnabled = true;
            }
        }

        approvalVisibility = visible =>
        {
            if (pending == visible) return;
            pending = visible;
            if (pending)
            {
                requestId++;
                ClearCode("");
            }
            body.Visibility = pending ? Visibility.Collapsed : Visibility.Visible;
            if (!pending) countdown.Text = "";
        };
        clock.Tick += (_, _) => Tick();
        body.Unloaded += (_, _) => { requestId++; ClearCode(""); };
    }
}
