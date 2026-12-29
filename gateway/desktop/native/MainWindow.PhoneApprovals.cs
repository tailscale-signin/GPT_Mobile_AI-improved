using System.Text.Json.Nodes;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Threading;
using Gateway.Desktop.Core;

namespace Gateway.Desktop;

public partial class MainWindow
{
    private readonly PhoneApprovalSignals phoneSignals;
    private readonly PhoneApprovalQueue phoneRequests = new();
    private readonly Dictionary<string, PhoneApproval> pendingTrust = [];
    private string? lastPhoneSignal;
    private DateTime nextNearbyCheck;
    private bool readingSignal, nearbyBusy, deciding;
    private Action<JsonObject>? reconcileDecision;
    private int decisionVersion;
    private Window? phonePopup;
    private PhoneApproval? displayedPhone;
    private StackPanel? nearbyPanel;
    private string? nearbyIds;
    private TextBlock? phoneStatus;
    private Action<JsonObject[]>? trustedDevicesChanged;
    private Action<string>? showPhoneAddress;
    private static long PhoneTime => DateTimeOffset.UtcNow.ToUnixTimeSeconds();

    // Runs on the window timer, including while hidden in the tray. Idle checks
    // touch only a liveness marker. Do not spawn a bridge process on every tick.
    private async Task ObservePhones(bool force = false)
    {
        if (closed || captureMode || readingSignal) return;
        bool busy = nearbyBusy || deciding;
        string? signal;
        readingSignal = true;
        try { signal = await Task.Run(() => phoneSignals.Observe(busy)); }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException)
        {
            // Still let the owner check requests and pair using a code.
            signal = "";
        }
        finally { readingSignal = false; }
        if (closed || signal is null || nearbyBusy || deciding ||
            (!force && lastPhoneSignal == signal && DateTime.UtcNow < nextNearbyCheck)) return;
        lastPhoneSignal = signal;
        nearbyBusy = true;
        int version = decisionVersion;
        bool Stale() => closed || version != decisionVersion;
        try
        {
            var result = await Call("control-pairing-list");
            if (Stale()) return;
            if (result["items"] is not JsonArray) throw new InvalidOperationException();
            phoneRequests.Update(result, PhoneTime);
            if (reconcileDecision is { } reconcile)
            {
                reconcileDecision = null;
                reconcile(result);
            }
            if (displayedPhone is { } visible && !phoneRequests.Contains(visible, PhoneTime))
                phonePopup?.Close();
            if (phonePopup is null && phoneRequests.Next(PhoneTime) is { } next)
                ShowPhonePopup(next);
            showPhoneAddress?.Invoke(result.Text("phone_endpoint", ""));
            foreach (var row in result.Array("items").OfType<JsonObject>())
                if (row.Text("state") is "cancelled" or "denied" && pendingTrust.Remove(row.Text("pairing_id")))
                    PhoneNotice("Pairing stopped. Send another request to try again.");
            if (pendingTrust.Count > 0)
            {
                var devices = await Call("control-devices");
                if (Stale()) return;
                var trusted = devices.Array("items").OfType<JsonObject>().Where(device => !device.Flag("revoked")).ToArray();
                foreach (var request in pendingTrust.Values.ToArray())
                {
                    if (trusted.Any(request.Trusted))
                    {
                        pendingTrust.Remove(request.Id);
                        PhoneNotice("Phone trusted. Nexus AI can reconnect automatically.");
                        trustedDevicesChanged?.Invoke(trusted);
                    }
                    else if (request.Expires <= PhoneTime)
                    {
                        pendingTrust.Remove(request.Id);
                        PhoneNotice("Pairing could not be confirmed. Check Trusted devices before trying again.");
                    }
                }
            }
            RenderPhoneRequests();
            nextNearbyCheck = phoneRequests.Pending.Length > 0 || pendingTrust.Count > 0 ||
                nearbyPanel is not null && IsVisible && WindowState != WindowState.Minimized
                ? DateTime.UtcNow.AddSeconds(4) : DateTime.MaxValue;
        }
        catch (Exception)
        {
            if (Stale()) return;
            nextNearbyCheck = DateTime.UtcNow.AddSeconds(6);
            nearbyIds = null;
            if (nearbyPanel is { } panel)
            {
                panel.Children.Clear();
                panel.Children.Add(Ui.Text("Waiting for Gateway. Check that the private connection is running.", 14, "MutedBrush"));
            }
        }
        finally { nearbyBusy = false; }
    }

    private void PhoneNotice(string message)
    {
        if (phoneStatus is not null) phoneStatus.Text = message;
        else status.Text = message;
    }

    private void RenderPhoneRequests()
    {
        if (nearbyPanel is not { } panel) return;
        var pending = phoneRequests.Pending;
        approvalVisibility?.Invoke(pendingTrust.Count > 0 || pending.Length > 0);
        string ids = string.Join(",", pending.Select(request => request.Id));
        if (ids == nearbyIds) return;
        nearbyIds = ids;
        panel.Children.Clear();
        if (pending.Length == 0)
            panel.Children.Add(Ui.Text("No pending requests", 14, "MutedBrush"));
        foreach (var request in pending) panel.Children.Add(Ui.Card(PhoneReview(request)));
    }

    private void ShowPhonePopup(PhoneApproval request)
    {
        // An owned window disappears when its owner is minimized. This independent,
        // nonmodal prompt leaves the active chat and keyboard focus alone.
        var area = SystemParameters.WorkArea;
        var dialog = new Window
        {
            Title = "Nexus AI · Phone pairing request",
            Width = Math.Min(485, area.Width), MaxHeight = area.Height,
            SizeToContent = SizeToContent.Height, ResizeMode = ResizeMode.NoResize,
            WindowStartupLocation = WindowStartupLocation.CenterScreen,
            ShowActivated = false, Topmost = true,
            Content = new ScrollViewer
            {
                Content = PhoneReview(request), Padding = new Thickness(24, 20, 24, 12),
                VerticalScrollBarVisibility = ScrollBarVisibility.Auto,
                HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled
            }
        };
        dialog.ContentRendered += (_, _) => { if (dialog.IsVisible) dialog.Topmost = false; };
        dialog.PreviewKeyDown += (_, e) => { if (e.Key == Key.Escape) dialog.Close(); };
        dialog.Closed += (_, _) =>
        {
            phonePopup = null;
            displayedPhone = null;
            nextNearbyCheck = DateTime.MinValue;
        };
        dialog.Show();
        phonePopup = dialog;
        displayedPhone = request;
    }

    private async Task VerifyPhonePopup()
    {
        if (!captureMode) throw new InvalidOperationException("Synthetic data is for UI smoke runs only.");
        var request = new PhoneApproval("ui_smoke", "Test phone", "ABCD 1234 E567", new string('a', 64),
            PhoneTime + 120, false, new JsonObject());
        ShowPhonePopup(request);
        var dialog = phonePopup ?? throw new InvalidOperationException("Pairing popup did not open.");
        try
        {
            await System.Windows.Threading.Dispatcher.Yield(DispatcherPriority.Loaded);
            dialog.UpdateLayout();
            var actions = Ui.Descendants<Button>(dialog).Where(button => button.IsVisible)
                .Select(AutomationProperties.GetName).ToArray();
            if (dialog.ShowActivated || !actions.Contains("Decline") || !actions.Contains("Approve and remember") ||
                !Ui.Descendants<TextBlock>(dialog).Any(block => block.Text == request.Match && block.IsVisible))
                throw new InvalidOperationException("Pairing popup is missing its match or decision controls.");
        }
        finally { dialog.Close(); }
        if (phonePopup is not null || displayedPhone is not null)
            throw new InvalidOperationException("Pairing popup remained active after dismissal.");
    }

    private StackPanel PhoneReview(PhoneApproval request)
    {
        var expiry = Ui.Text("", 14, "MutedBrush");
        var match = Ui.Text(request.Match, 29, "PrimaryBrush", true);
        match.FontFamily = new FontFamily("Consolas");
        match.TextAlignment = TextAlignment.Center;
        AutomationProperties.SetName(match, "Compare with your phone: " + request.Match);
        var notice = Ui.Text("", 14, "MutedBrush");
        AutomationProperties.SetLiveSetting(notice, AutomationLiveSetting.Polite);
        var review = Ui.Column(
            WithIcon("\uE8EA", Ui.Column(Ui.Text("Pair this phone?", 22, bold: true), expiry)),
            Ui.Text(request.Name, 18, bold: true),
            Ui.Card(Ui.Column(Ui.Text("Only approve if all three groups match your phone.", 15), match), true),
            Ui.Text("Owner access lets this phone change Gateway settings and use Engineering with approved repositories. You can remove it in Devices.", 14, "MutedBrush"));
        string List(string key) => request.Scope.Array(key).Count > 0
            ? string.Join(", ", request.Scope.Array(key).Select(item => item?.ToString())) : "None";
        review.Children.Add(new Expander
        {
            Header = "Review permissions",
            Content = Ui.Column(Ui.Text("Repositories", 14, bold: true), Ui.Text(List("repositories"), 14),
                Ui.Text("Settings", 14, bold: true), Ui.Text(List("fields"), 14))
        });
        var actions = Ui.Actions();
        actions.Children.Add(Ui.Button("Decline", () => Run(() => Decide(false))));
        actions.Children.Add(Ui.Button("Approve and remember", () => Run(() => Decide(true)), true));
        review.Children.Add(notice);
        review.Children.Add(actions);
        var timer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(1) };
        void Tick()
        {
            long left = request.Expires - PhoneTime;
            if (left > 0) { expiry.Text = $"Request expires in {left / 60}:{left % 60:00}"; return; }
            timer.Stop();
            actions.IsEnabled = false;
            expiry.Text = "Request expired";
            if (displayedPhone?.Id == request.Id) phonePopup?.Close();
            nextNearbyCheck = DateTime.MinValue;
        }
        timer.Tick += (_, _) => Tick();
        review.Loaded += (_, _) => { timer.Start(); Tick(); };
        review.Unloaded += (_, _) => timer.Stop();

        async Task Decide(bool allow)
        {
            if (captureMode || deciding || reconcileDecision is not null || closed ||
                !review.IsLoaded || !phoneRequests.Contains(request, PhoneTime)) return;
            deciding = true;
            decisionVersion++;
            actions.IsEnabled = false;
            notice.Text = allow ? "Approving…" : "Declining…";
            try
            {
                var receipt = await Call("control-pairing-confirm", request.Decision(allow, PhoneTime));
                if (closed) return;
                if (!request.Confirmed(receipt, allow)) throw new InvalidOperationException();
                if (allow) pendingTrust[request.Id] = request;
                PhoneNotice(allow ? "Approved. Keep Nexus AI open to finish pairing." : "Request declined.");
                if (displayedPhone?.Id == request.Id) phonePopup?.Close();
                if (nearbyPanel is { } panel) { panel.Children.Clear(); nearbyIds = null; }
            }
            catch (Exception)
            {
                if (closed) return;
                notice.Text = "Checking whether Gateway received your decision…";
                PhoneNotice(notice.Text);
                reconcileDecision = result =>
                {
                    var state = request.Reconcile(result, PhoneTime);
                    if (state == "approved") pendingTrust[request.Id] = request;
                    actions.IsEnabled = state == "awaiting_confirmation";
                    notice.Text = state switch
                    {
                        "approved" => "Approved. Keep Nexus AI open to finish pairing.",
                        "denied" => "Request declined.",
                        "cancelled" => "Request cancelled on the phone.",
                        "awaiting_confirmation" when allow && result.Text("phone_endpoint", "").Length == 0 =>
                            "Check Automatic in AI center and your private network. Decline this request and send a new one after setup.",
                        "awaiting_confirmation" => "Still pending. Compare the groups again and choose Approve or Decline.",
                        _ => "Request unavailable. Check Trusted devices before trying again."
                    };
                    PhoneNotice(notice.Text);
                };
            }
            finally
            {
                deciding = false;
                nextNearbyCheck = DateTime.MinValue;
            }
        }
        return review;
    }
}
