using System.Diagnostics;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Animation;
using System.Windows.Shapes;
using System.Windows.Threading;
using Gateway.Desktop.Core;
using Microsoft.Win32;

namespace Gateway.Desktop;

public partial class MainWindow : Window
{
    internal static readonly string[] Pages = ["Overview", "Devices", "AI center", "Marketplace", "Setup", "Chat", "Saved", "Jobs", "Tools", "Benchmarks", "Android controls", "Diagnostics", "Settings", "Connect phone", "Advanced settings"];
    private readonly string root;
    private readonly BridgeClient bridge;
    private StackPanel page = new();
    private readonly WrapPanel sections = new();
    private static readonly Dictionary<string, string[]> Sections = new()
    {
        ["Marketplace"] = ["Plugins", "Starter packs", "Installed", "Image Studio", "3D Studio", "Web & PDF"],
        ["Jobs"] = ["Tasks", "Schedules", "Approvals"],
        ["Diagnostics"] = ["Overview", "Performance", "Failures", "Events", "Benchmarks", "Reports"],
        ["Tools"] = ["Capabilities", "GitHub", "Coding agents", "Repositories", "Tests and release checks", "Environments", "Add-ons / MCP", "Analysis"],
        ["Settings"] = ["General", "Connection", "Models", "Execution", "Devices", "Updates", "Appearance", "Advanced"]
    };
    private readonly Dictionary<string, string> lastSection = [];
    private readonly Dictionary<string, (StackPanel Body, object Content, double Offset)> views = [];
    private string route = "";
    private string Section => lastSection.GetValueOrDefault(selectedPage, "");
    private bool ReducedMotion => suppressMotion || preferences.Flag("reduceMotion") || !SystemParameters.ClientAreaAnimation || SystemParameters.HighContrast;
    private JsonObject preferences = [];
    private void FillWindow(UIElement child) { pageScroll.VerticalScrollBarVisibility = ScrollBarVisibility.Disabled; pageScroll.Content = child; }
    private readonly TextBlock heading = Ui.Text("Overview", 28, bold: true);
    private readonly TextBlock status = Ui.Text(string.Empty, 13, "MutedBrush");
    private readonly TextBlock connection = Ui.Text("Connecting", 13, "MutedBrush");
    private readonly ScrollViewer pageScroll;
    private readonly Dictionary<string, Button> navigation = [];
    private readonly DispatcherTimer timer = new() { Interval = TimeSpan.FromSeconds(2) };
    private readonly double openedAt = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() / 1000d;
    private JsonObject snapshot = [];
    private JsonObject? identity;
    private string[] models = [];
    private string selectedPage = "Overview";
    private TextBlock? updateInfo;
    private Button? checkUpdate, installUpdate;
    private bool requestingUpdate;
    private bool refreshing;
    private bool closed;
    private bool sending;
    private bool detachSafe;
    private bool suppressMotion;
    private int epoch;
    private readonly Dictionary<string, double> handledWindowRequests = [];
    private readonly HashSet<Task> uiWork = [];

    public MainWindow(string[] args)
    {
        static string? Arg(string[] arguments, string name)
        {
            int index = Array.IndexOf(arguments, name);
            return index >= 0 && index + 1 < arguments.Length ? arguments[index + 1] : null;
        }
        root = System.IO.Path.GetFullPath(Arg(args, "--root") ?? throw new ArgumentException("An installed Gateway folder is required."));
        string runtime = System.IO.Path.GetFullPath(Arg(args, "--runtime") ?? System.IO.Path.Combine(AppContext.BaseDirectory, "..", "Gateway.exe"));
        if (!File.Exists(System.IO.Path.Combine(root, "current.json"))) throw new ArgumentException("This Gateway is not configured. Run Setup first.");
        bridge = new BridgeClient(root, runtime);
        phoneSignals = new PhoneApprovalSignals(root);
        captureMode = args.Contains("--smoke-ui");
        if (args.Contains("--background") && double.TryParse(Arg(args, "--background-since"),
            System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out var launchedAt)
            && launchedAt > openedAt - 120 && launchedAt <= openedAt)
            openedAt = launchedAt;
        Title = "Nexus AI · Gateway";
        var workArea = SystemParameters.WorkArea;
        MinWidth = Math.Min(740, workArea.Width); MinHeight = Math.Min(480, workArea.Height);
        Width = Math.Min(1220, workArea.Width); Height = Math.Min(820, workArea.Height);
        UseLayoutRounding = SnapsToDevicePixels = true;
        SetResourceReference(BackgroundProperty, "CanvasBrush");
        SetResourceReference(ForegroundProperty, "TextBrush");
        FontFamily = new FontFamily("Segoe UI");
        ReadPreferences();
        WindowStartupLocation = WindowStartupLocation.CenterScreen;
        pageScroll = new ScrollViewer { Content = page, VerticalScrollBarVisibility = ScrollBarVisibility.Auto,
            HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled, Padding = new Thickness(0, 8, 12, 0) };
        Content = BuildShell();
        Activated += (_, _) =>
        {
            if (nearbyPanel is not null) nextNearbyCheck = DateTime.MinValue;
            if (!captureMode && checkPluginChanges is { } check) Run(() => check(true));
        };
        Loaded += async (_, _) =>
        {
            if (route.Length == 0) OpenFirstView(Arg(args, "--view") ?? "Overview");
            if (!timer.IsEnabled) ListenInTray();
            await RefreshSnapshot();
            if (args.Contains("--smoke-ui")) await Smoke();
        };
        timer.Tick += async (_, _) =>
        {
            PollWindowRequests();
            Run(() => ObservePhones());
            if (IsVisible && WindowState != WindowState.Minimized) await RefreshSnapshot();
        };
        Closing += (_, e) =>
        {
            if (!allowWindowExit && (!preferences.ContainsKey("tray") || preferences.Flag("tray")) && !args.Contains("--smoke-ui")) {e.Cancel=true;Hide();return;}
            if (sending && !detachSafe && MessageBox.Show(this,
                    "Gateway has not confirmed that this send can continue without its connection. Close the window and check its saved receipt later?",
                    "Send still connecting", MessageBoxButton.YesNo, MessageBoxImage.Question) != MessageBoxResult.Yes)
            { e.Cancel = true; return; }
            closed = true; timer.Stop();
            phonePopup?.Close();
            if (!captureMode) phoneSignals.Stop();
        };
        PreviewKeyDown += (_, e) =>
        {
            if (e.Key == Key.F5) { e.Handled = true; Run(RefreshSnapshot); }
            if (e.Key == Key.K && Keyboard.Modifiers == ModifierKeys.Control) { e.Handled = true; ShowDestinationPicker(); }
        };
    }

    internal void ListenInTray()
    {
        timer.Start();
        Run(() => ObservePhones());
    }

    private void OpenFirstView(string destination) =>
        Navigate(destination == "Overview" && !preferences.Flag("setupComplete") && !captureMode ? "Setup" : destination);

    private async void Run(Func<Task> action)
    {
        Task? work = null;
        try { work = action(); uiWork.Add(work); await work; }
        catch (Exception error) { if (!closed) status.Text = error.Message; }
        finally { if (work is not null) uiWork.Remove(work); }
    }

    private async Task<JsonObject> Call(string action, JsonObject? args = null)
    {
        var result = await bridge.Call(action, args);
        return result;
    }

    private JsonObject WithIdentity(JsonObject? value = null)
    {
        if (identity is null) throw new InvalidOperationException("Connect to this Gateway before continuing.");
        value ??= [];
        value["identity"] = identity.DeepClone();
        return value;
    }

    private void Navigate(string name)
    {
        name = name switch { "Activity" => "Jobs", "AI" => "AI center", "Advanced settings" => "Settings/Advanced", "Android controls" => "Settings/Devices",
            "Benchmarks" => "Diagnostics/Benchmarks", "Home" => "Overview", _ => name };
        if(selectedPage=="Jobs" && Section!="Schedules") RememberJobsPosition(Section);
        var parts = name.Split('/', 2);
        string destination = parts[0];
        if (!Pages.Contains(destination)) destination = "Overview";
        string? section = null;
        if (Sections.TryGetValue(destination, out var options))
        {
            section = parts.Length == 2 && options.Contains(parts[1]) ? parts[1] : lastSection.GetValueOrDefault(destination, options[0]);
            lastSection[destination] = section;
        }
        string next = destination + (section is null ? "" : "/" + section);
        if (status.Text == DraftNotice) status.Text = "";
        if (route != next && route.Length > 0 && CacheRoute(route))
            views[route] = (page, pageScroll.Content, pageScroll.VerticalOffset);
        bool repeat = next == route;
        nearbyPanel = null;
        approvalVisibility = null;
        trustedDevicesChanged = null;
        showPhoneAddress = null;
        phoneStatus = null;
        route = next; epoch++; selectedPage = destination;
        updateHome = null;
        checkPluginChanges = null;
        selectMarketplaceItem = null;
        UpdateShell(destination, section, options);
        updateInfo = null; checkUpdate = installUpdate = null;
        if (!repeat && views.Remove(route, out var saved))
        {
            page = saved.Body;
            pageScroll.VerticalScrollBarVisibility = saved.Content == page ? ScrollBarVisibility.Auto : ScrollBarVisibility.Disabled;
            pageScroll.Content = saved.Content; pageScroll.ScrollToVerticalOffset(saved.Offset);
        }
        else
        {
            page = new(); pageScroll.Content = page; pageScroll.VerticalScrollBarVisibility = ScrollBarVisibility.Auto;
            pageScroll.ScrollToTop();
            switch (destination)
            {
                case "Overview": BuildOverview(); break;
                case "Marketplace": BuildMarketplace(); break;
                case "Devices": BuildDevicesCenter(); break;
                case "Setup": BuildSetup(); break;
                case "AI center": BuildAiCenter(); break;
                case "Chat": BuildChat(); break;
                case "Saved": BuildSaved(); break;
                case "Jobs": if (section == "Schedules") BuildSchedules(); else BuildJobs(); break;
                case "Tools": BuildTools(); break;
                case "Diagnostics": BuildDiagnostics(); break;
                case "Settings": BuildCategory(); break;
                case "Connect phone": BuildConnectPhone(); break;
            }
        }
        Present(pageScroll, !repeat);
        if (destination == "Jobs" && section != "Schedules") Run(RefreshCatalog);
    }

    private static bool CacheRoute(string path) => path.StartsWith("Tools/") || path.StartsWith("Settings/") && !path.EndsWith("/Updates")
        || path is "Saved" or "Jobs/Schedules";

    private async Task RefreshSnapshot()
    {
        if (refreshing || closed) return;
        refreshing = true;
        try
        {
            var previous = OverviewData(snapshot);
            try { snapshot = await Call("snapshot"); }
            catch { snapshot["fresh"] = false; snapshot["managerFresh"] = false; }
            RefreshUpdateCard();
            if (selectedPage == "AI center") RefreshAiCenter();
            if (checkPluginChanges is { } check && !captureMode) Run(() => check(false));
            bool activeWork = snapshot.Object("service").Number("activeWorkers") > 0 || jobs.Any(job => job.State is "running" or "queued");
            int catalogInterval = catalogOffline ? 30 : selectedPage == "Jobs" || activeWork ? 8 : 45;
            if (selectedPage is "Jobs" or "Overview" or "Diagnostics" && (DateTime.UtcNow - catalogAttempt).TotalSeconds >= catalogInterval)
                Run(RefreshCatalog);
            if (selectedPage == "Chat") Run(RefreshChatActivity);
            if (selectedPage == "Diagnostics") RefreshDiagnosticValues();
            // Detailed readiness is loaded by its own settings/diagnostic surfaces.
            UpdateConnection();
            if (selectedPage == "Overview")
            {
                overviewRefreshPending |= !JsonNode.DeepEquals(previous, OverviewData(snapshot));
                if (overviewRefreshPending && Mouse.LeftButton != MouseButtonState.Pressed)
                { overviewRefreshPending = false; RefreshOverview(); }
            }
        }
        catch (Exception error) { if (!closed) status.Text = error.Message; }
        finally { refreshing = false; }
    }

    private bool overviewRefreshPending;
    private static JsonArray OverviewData(JsonObject data) => new(
        data.Object("manager")["state"]?.DeepClone(), data.Object("manager")["backend"]?.DeepClone(),
        data["fresh"]?.DeepClone(), data["managerFresh"]?.DeepClone(), data.Object("manager")["recoveryCause"]?.DeepClone(),
        data.Object("manager")["recoveryAttempt"]?.DeepClone(), data.Object("manager")["recoveryRetryAt"]?.DeepClone(),
        data["openJobs"]?.DeepClone(), data["usage"]?.DeepClone(), data["measurements"]?.DeepClone(), data["devices"]?.DeepClone(),
        data.Object("service")["activeWorkers"]?.DeepClone(), data.Object("service")["maxWorkers"]?.DeepClone(),
        data.Object("service")["preparingModels"]?.DeepClone(), data.Object("service")["queuedWorkers"]?.DeepClone(),
        data["recentInference"]?.DeepClone(), data["activities"]?.DeepClone(), data.Object("manager")["version"]?.DeepClone());

    // Retain controls, keyboard focus, scroll position and in-flight animation across observations.
    private Action? updateHome;
    private void RefreshOverview() => updateHome?.Invoke();

    private void BuildUpdateCard()
    {
        updateInfo = Ui.Text("", color: "MutedBrush");
        System.Windows.Automation.AutomationProperties.SetLiveSetting(updateInfo, System.Windows.Automation.AutomationLiveSetting.Polite);
        checkUpdate = Ui.Button("Check for updates", () => Run(() => RequestUpdate("check")));
        installUpdate = Ui.Button("Install when idle", () => Run(() => RequestUpdate("install")), true);
        page.Children.Add(Ui.Card(Ui.Column(Ui.Text("Gateway updates", 20, bold: true), updateInfo, Ui.Actions(checkUpdate, installUpdate))));
        RefreshUpdateCard();
    }

    private void RefreshUpdateCard()
    {
        if (updateInfo is null || checkUpdate is null || installUpdate is null) return;
        var manager = snapshot.Object("manager");
        string state = manager.Text("updateState", "unchecked");
        string available = manager.Text("availableVersion", "");
        string installed = manager.Text("version", snapshot.Text("version"));
        string detail = state switch
        {
            "checking" => "Checking published Gateway releases…",
            "available" => $"Version {available} is available.",
            "downloading" => $"Downloading and verifying version {available}…",
            "retrying" => $"Connection interrupted. Gateway will retry version {available} at {TimeOf(manager.Number("updateRetryAt"))}.",
            "waiting-for-idle" => $"Version {available} will install when current work finishes.",
            "validating" => $"Starting version {available} and checking its health…",
            "installed" => "Update installed and runtime health confirmed.",
            "up-to-date" => "No newer stable Gateway release found.",
            "rolled-back" or "startup-failed" => $"Version {manager.Text("failedVersion")} could not start. Restored the previous version.",
            "error" => manager.Text("updateError", "Update failed. Check the Gateway log and retry."),
            _ => "Updates have not been checked yet."
        };
        updateInfo.Text = snapshot.Flag("managerFresh") ? $"Installed {installed}  ·  {detail}" : "Waiting for the Gateway supervisor to confirm update status.";
        bool ready = !requestingUpdate && snapshot.Flag("managerFresh") && manager.Text("state") == "running" && state is not ("checking" or "downloading" or "validating" or "waiting-for-idle" or "retrying");
        checkUpdate.IsEnabled = ready;
        installUpdate.IsEnabled = ready && state == "available" && !string.IsNullOrWhiteSpace(available);
    }

    private async Task RequestUpdate(string action)
    {
        if (requestingUpdate) return;
        requestingUpdate = true; RefreshUpdateCard();
        try
        {
            var command = new JsonObject { ["action"] = action };
            if (action == "install") command["target"] = snapshot.Object("manager").Text("availableVersion", "");
            await Call("runtime-control", command);
            await RefreshSnapshot();
        }
        finally { requestingUpdate = false; RefreshUpdateCard(); }
    }

    private void SaveJson(JsonNode value, string name)
    {
        var picker = new SaveFileDialog { FileName = name, Filter = "JSON document|*.json", DefaultExt = ".json" };
        if (picker.ShowDialog(this) == true) { File.WriteAllText(picker.FileName, value.ToJsonString(new JsonSerializerOptions { WriteIndented = true })); status.Text = "Export saved."; }
    }

    private void ShowDetails(string title, JsonNode value)
    {
        var viewer = new TextBox { Text = value.ToJsonString(new JsonSerializerOptions { WriteIndented = true }), IsReadOnly = true,
            AcceptsReturn = true, TextWrapping = TextWrapping.Wrap, VerticalScrollBarVisibility = ScrollBarVisibility.Auto, Height = 380 };
        var dialog = new Window { Owner = this, Title = title, Width = 700, Height = 550, MinWidth = 500, MinHeight = 400,
            WindowStartupLocation = WindowStartupLocation.CenterOwner };
        var content = Ui.Column(Ui.Text(title, 24, bold: true), viewer,
            Ui.Actions(Ui.Button("Export", () => SaveJson(value, "gateway-evidence.json")), Ui.Button("Close", () => dialog.Close())));
        content.Margin = new Thickness(24); dialog.Content = content;
        dialog.PreviewKeyDown += (_, e) => { if (e.Key == Key.Escape) dialog.Close(); };
        dialog.ShowDialog();
    }

    private void PollWindowRequests()
    {
        foreach (var name in new[] { "close-desktop.json", "show-native.json", "show-dashboard.json" })
        {
            try
            {
                string file = System.IO.Path.Combine(root, name); if (!File.Exists(file) || new FileInfo(file).Length > 4096) continue;
                var value = JsonNode.Parse(File.ReadAllText(file));
                if (value.Number("requestedAt") is not { } stamp || stamp < openedAt ||
                    handledWindowRequests.TryGetValue(name, out double handled) && stamp <= handled) continue;
                handledWindowRequests[name] = stamp;
                if (name == "close-desktop.json") { allowWindowExit=true;Close(); return; }
                var destination = name == "show-native.json" ? value.Text("view", "Overview") : "Overview";
                if (route.Length == 0) OpenFirstView(destination);
                else Navigate(destination);
                Show();
                if (WindowState == WindowState.Minimized) WindowState = WindowState.Normal;
                Activate();
            }
            catch (IOException) { }
            catch (JsonException) { }
        }
    }

    private async Task SettleSmokeReads()
    {
        try { await Task.WhenAll(uiWork.ToArray()).WaitAsync(TimeSpan.FromSeconds(45)); }
        catch (InvalidOperationException) { /* An offline dataset has its own empty/error state. */ }
    }

    private static void VerifyReferenceClipBounds(DataGrid table, DataGridRow row)
    {
        var viewport = Ui.Descendants<System.Windows.Controls.ScrollContentPresenter>(table).First();
        var clip = VisualTreeHelper.GetClip(viewport) ?? throw new InvalidOperationException("Reference viewport has no clip.");
        var bounds = clip.Bounds;
        void Check(string name, Geometry testedClip, Rect testedBounds, bool expected)
        {
            if (Ui.ClipContainsRenderBounds(testedClip, testedBounds) != expected)
                throw new InvalidOperationException($"Reference clip assertion failed: {name}, expected={expected}, bounds={testedBounds}, clip={testedClip.Bounds}.");
        }

        Check("actual viewport row", clip, row.TransformToAncestor(viewport).TransformBounds(new Rect(row.RenderSize)), true);
        Check("exact viewport equality", clip, bounds, true);
        Check("one DIP outside left", clip, new Rect(bounds.Left - 1, bounds.Top, bounds.Width + 1, bounds.Height), false);
        Check("one DIP outside top", clip, new Rect(bounds.Left, bounds.Top - 1, bounds.Width, bounds.Height + 1), false);
        Check("one DIP outside right", clip, new Rect(bounds.Left, bounds.Top, bounds.Width + 1, bounds.Height), false);
        Check("one DIP outside bottom", clip, new Rect(bounds.Left, bounds.Top, bounds.Width, bounds.Height + 1), false);
        Check("rounded corners remain clipped", new RectangleGeometry(bounds, 4, 4), bounds, false);
        Check("translated rectangle remains clipped", new RectangleGeometry(bounds, 0, 0, new TranslateTransform(1, 0)), bounds, false);
    }

    // Only the packaging job opts its temporary installation into this round trip.
    // No network plugin or inference command is involved.
    private async Task ExerciseMarketplaceDraft()
    {
        // Refresh and install can rebuild the detail pane. Find the current control
        // each time, and verify the nested viewport actually exposes it at 900×600.
        async Task<T> Reach<T>(string name, bool scroll = true) where T : FrameworkElement
        {
            UpdateLayout();
            var control = Ui.Descendants<T>(pageScroll).SingleOrDefault(item =>
                System.Windows.Automation.AutomationProperties.GetName(item) == name && item.IsEnabled && item.IsVisible)
                ?? throw new InvalidOperationException("Unavailable Marketplace control: " + name);
            if (scroll)
            {
                // Clear search puts the caret back in the field. WPF queues its own
                // scroll, which can otherwise run after the next button's scroll.
                // Move keyboard focus before revealing the target, as Tab does.
                if (control is Button button) button.Focus();
                await Dispatcher.InvokeAsync(() => { }, DispatcherPriority.ContextIdle);
                control.BringIntoView();
            }
            UpdateLayout();
            await Dispatcher.InvokeAsync(() => { }, DispatcherPriority.ContextIdle);
            UpdateLayout();
            if (!Ui.FullyWithinRenderBounds(control, pageScroll, out string rejection))
                throw new InvalidOperationException("Clipped Marketplace control: " + name + ". " + rejection);
            return control;
        }
        async Task ActivateButton(string name)
        {
            var button = await Reach<Button>(name);
            button.RaiseEvent(new RoutedEventArgs(Button.ClickEvent));
            await SettleSmokeReads();
            UpdateLayout();
        }
        const string prior = "Review this count before publishing.";
        const string model = "offline-density-fixture";
        await EnsureConnected();
        var seed = await Call("draft-save", WithIdentity(new JsonObject
        {
            ["conversation_id"] = "", ["draft"] = prior, ["model"] = model
        }));
        if (!seed.Flag("saved")) throw new InvalidOperationException("Could not seed the disposable chat draft.");

        await ActivateButton("Install · Word counter");
        (await Reach<TextBox>("Plugin input", scroll: false)).Text = "Nexus AI";
        await Reach<Button>("Run", scroll: false);
        await ActivateButton("Run");
        string output = (await Reach<TextBox>("Plugin result", scroll: false)).Text;
        await Reach<Button>("Add to chat draft", scroll: false);
        await Reach<Button>("Copy result", scroll: false);
        if (output.ReplaceLineEndings("\n") != "Words: 2\nCharacters: 8\nLines: 1\nUTF-8 bytes: 8")
            throw new InvalidOperationException("Word counter did not run on the disposable installation.");
        Ui.Capture(this, System.IO.Path.Combine(root, "native-plugin-result.png"));
        await ActivateButton("Refresh");
        if ((await Reach<TextBox>("Plugin input")).Text != "Nexus AI" ||
            (await Reach<TextBox>("Plugin result")).Text != output)
            throw new InvalidOperationException("Refreshing Marketplace lost the plugin input or result.");
        await ActivateButton("Add to chat draft");
        await SettleSmokeReads();
        string expected = prior + "\n\nGateway result · Word counter\n" + output;
        var stored = await Call("draft-context", WithIdentity(new JsonObject { ["conversation_id"] = "" }));
        if (route != "Chat" || sending || stored["pending"] != null || stored.Text("model") != model ||
            stored.Text("draft") != expected)
            throw new InvalidOperationException("The unsent draft must retain its model, prior text and exactly one plugin result.");
        var composer = await Reach<TextBox>("Your message");
        if (composer.Text.ReplaceLineEndings("\n") != expected.ReplaceLineEndings("\n"))
            throw new InvalidOperationException("Chat did not display the complete saved draft.");
        Ui.Capture(this, System.IO.Path.Combine(root, "native-plugin-draft.png"));
        Navigate("Marketplace/Plugins");
        await SettleSmokeReads();
        if (selectMarketplaceItem?.Invoke("word-count") != true)
            throw new InvalidOperationException("Reopened catalog lost the installed tool.");
        // Change the installation separately, as a paired phone would, with the input focused.
        // The polling path must revoke the editor without requiring a manual refresh.
        var liveInput = await Reach<TextBox>("Plugin input");
        liveInput.Text = "Discard when disabled";
        liveInput.Focus();
        await Call("gateway-plugins", new JsonObject { ["action"] = "disable", ["id"] = "word-count" });
        var check = checkPluginChanges ?? throw new InvalidOperationException("Marketplace refresh is not connected.");
        await check(true);
        await Reach<Button>("Enable · Word counter");
        if (Ui.Descendants<TextBox>(pageScroll).Contains(liveInput))
            throw new InvalidOperationException("A disabled plugin retained its input.");
        await ActivateButton("Remove · Word counter");
        var catalog = new PluginCatalog(await Call("gateway-plugins"));
        if (catalog.Plugins.Single(p => p.Text("id") == "word-count").Text("state") != "available")
            throw new InvalidOperationException("Plugin removal was not persisted.");

        // Exercise the public search editor without submitting a provider request.
        if (selectMarketplaceItem?.Invoke("paired.polyhaven") != true)
            throw new InvalidOperationException("The asset catalog is missing.");
        await ActivateButton("Install & enable · Poly Haven");
        var term = await Reach<TextBox>("Search term", scroll: false);
        var search = Ui.Descendants<Button>(pageScroll).Single(button =>
            System.Windows.Automation.AutomationProperties.GetName(button) == "Search provider");
        if (search.IsEnabled) throw new InvalidOperationException("Empty searches must stay disabled.");
        term.Text = "oak floor";
        await Reach<Button>("Search provider", scroll: false);
        Ui.Capture(this, System.IO.Path.Combine(root, "native-plugin-search.png"));
        await ActivateButton("Clear search");
        if (await Reach<TextBox>("Search term", scroll: false) != term || term.Text.Length != 0 || search.IsEnabled)
            throw new InvalidOperationException("Clear search left a public query active.");
        await ActivateButton("Remove · Poly Haven");
        if (selectMarketplaceItem?.Invoke("paired.usgs") != true)
            throw new InvalidOperationException("The coordinate search is missing.");
        await ActivateButton("Install & enable · USGS Earthquakes");
        (await Reach<TextBox>("Latitude", scroll: false)).Text = "45.5";
        (await Reach<TextBox>("Longitude", scroll: false)).Text = "-73.6";
        await Reach<Button>("Search provider", scroll: false);
        await Reach<Button>("Clear search", scroll: false);
        await ActivateButton("Remove · USGS Earthquakes");
    }

    private async Task Smoke()
    {
        var layout = (FrameworkElement)Content;
        bool marketplaceDraftExercised = false;
        string phase = "minimum-size pages";
        try
        {
            Width = 900; Height = 600;
            foreach (var item in Rail)
                if (!navigation.TryGetValue(item.Target, out var link) || !link.IsEnabled ||
                    System.Windows.Automation.AutomationProperties.GetName(link) != item.Label)
                    throw new InvalidOperationException("Missing navigation destination: " + item.Label);
            foreach (string name in Pages)
            {
                phase = "minimum-size page: " + name;
                Navigate(name);
                await SettleSmokeReads();
                await Task.Delay(250); UpdateLayout();
                if (pageScroll.ActualWidth < 300 || pageScroll.ActualHeight < 200) throw new InvalidOperationException("Native page is not usable at minimum size: " + name);
                Ui.Capture(this, System.IO.Path.Combine(root, "native-" + name.ToLowerInvariant().Replace(' ', '-') + ".png"));
                if (name == "Marketplace")
                {
                    // Read-only unless the packaging harness provided its own disposable root.
                    var plugins = Ui.Descendants<ListBox>(pageScroll).Single(list =>
                        System.Windows.Automation.AutomationProperties.GetName(list) == "Gateway plugins");
                    var search = Ui.Descendants<TextBox>(pageScroll).Single(box =>
                        System.Windows.Automation.AutomationProperties.GetName(box) == "Search plugins");
                    if (plugins.Items.Count < 2) throw new InvalidOperationException("The packaged plugin catalog did not load.");
                    search.Text = "word-count";
                    UpdateLayout();
                    if ((plugins.SelectedItem as ListBoxItem)?.Tag is not JsonObject entry || entry.Text("id") != "word-count")
                        throw new InvalidOperationException("Marketplace search did not select the requested plugin.");
                    search.Text = "frame-gaps";
                    UpdateLayout();
                    if ((plugins.SelectedItem as ListBoxItem)?.Tag is not JsonObject rendering || rendering.Text("id") != "frame-gaps")
                        throw new InvalidOperationException("Rendering pack is missing from this build.");
                    if (selectMarketplaceItem?.Invoke("word-count") != true || search.Text.Length != 0 ||
                        (plugins.SelectedItem as ListBoxItem)?.Tag is not JsonObject found || found.Text("id") != "word-count")
                        throw new InvalidOperationException("Opening a plugin did not clear a conflicting search.");
                    Ui.Capture(this, System.IO.Path.Combine(root, "native-plugin-detail.png"));
                    if (string.Equals(Environment.GetEnvironmentVariable("NEXUS_DISPOSABLE_MARKETPLACE_ROOT"),
                            root, StringComparison.OrdinalIgnoreCase))
                    {
                        phase = "plugin installation, run, draft and removal";
                        await ExerciseMarketplaceDraft();
                        marketplaceDraftExercised = true;
                        phase = "studio navigation";
                    }
                    navigation["Marketplace/Image Studio"].RaiseEvent(new RoutedEventArgs(Button.ClickEvent));
                    await SettleSmokeReads(); UpdateLayout();
                    if (route != "Marketplace/Image Studio" || heading.Text != "Image Studio")
                        throw new InvalidOperationException("Image Studio shortcut opened the wrong page.");
                    Ui.Capture(this, System.IO.Path.Combine(root, "native-image-studio.png"));
                    navigation["Marketplace/3D Studio"].RaiseEvent(new RoutedEventArgs(Button.ClickEvent));
                    await SettleSmokeReads(); UpdateLayout();
                    if (!Ui.Descendants<ListBox>(page).Any(list =>
                            System.Windows.Automation.AutomationProperties.GetName(list) == "3D Studio jobs on this PC"))
                        throw new InvalidOperationException("3D Studio did not open from Marketplace.");
                    Ui.Capture(this, System.IO.Path.Combine(root, "native-3d-studio.png"));
                    CheckTurntableControls();
                    phase = "3D model download controls and progress";
                    await CheckMeshDownloadControls();
                    navigation["Marketplace"].RaiseEvent(new RoutedEventArgs(Button.ClickEvent));
                    await SettleSmokeReads(); UpdateLayout();
                    if (route != "Marketplace/Plugins")
                        throw new InvalidOperationException("Marketplace shortcut must reopen the catalog.");
                }
                if (name == "Devices")
                {
                    if (!Ui.Descendants<Button>(page).Any(button =>
                            System.Windows.Automation.AutomationProperties.GetName(button) == "Show pairing code"))
                        throw new InvalidOperationException("Pairing is missing from Devices.");
                    await VerifyPhonePopup();
                }
            }
            // Exercise the actual native-product navigation at minimum size.
            // Only local history reads run; execution controls are inspected, not invoked.
            phase = "native product campaign setup";
            Navigate("Diagnostics/Benchmarks");
            await SettleSmokeReads(); await Task.Delay(250); UpdateLayout();
            Button CampaignButton(string title) => Ui.Descendants<Button>(page).SingleOrDefault(button => button.IsVisible &&
                System.Windows.Automation.AutomationProperties.GetName(button) == title)
                ?? throw new InvalidOperationException("Native campaign control is unavailable: " + title);
            TextBlock CampaignText(Func<TextBlock, bool> matches, string title) => Ui.Descendants<TextBlock>(page)
                .SingleOrDefault(text => text.IsVisible && matches(text))
                ?? throw new InvalidOperationException("Native campaign text is unavailable: " + title);
            async Task RequireCampaignRender(FrameworkElement control, string title)
            {
                control.BringIntoView(); UpdateLayout();
                await Dispatcher.InvokeAsync(() => { }, DispatcherPriority.ContextIdle);
                UpdateLayout();
                if (!Ui.FullyWithinRenderBounds(control, pageScroll, out string rejection))
                    throw new InvalidOperationException("Native campaign control is clipped at 900x600: " + title + ". " + rejection);
            }
            var nativeProducts = CampaignButton("Native products");
            await RequireCampaignRender(nativeProducts, "Native products");
            nativeProducts.RaiseEvent(new RoutedEventArgs(Button.ClickEvent));
            await SettleSmokeReads(); UpdateLayout();
            var campaignHistoryState = Ui.Descendants<TextBlock>(page).SingleOrDefault(text => text.IsVisible &&
                System.Windows.Automation.AutomationProperties.GetLiveSetting(text) == System.Windows.Automation.AutomationLiveSetting.Polite)
                ?? throw new InvalidOperationException("Native campaign history has no visible operation status.");
            if (campaignHistoryState.Text != "Choose a saved campaign or prepare a new matched campaign.")
                throw new InvalidOperationException("Packaged native campaign history did not complete. Operation state: " + campaignHistoryState.Text);
            await RequireCampaignRender(CampaignText(text => text.Text == "Compare native products", "Compare native products"), "Compare native products");
            await RequireCampaignRender(CampaignButton("Choose campaign definition"), "Choose campaign definition");
            await RequireCampaignRender(CampaignButton("Freeze matched campaign"), "Freeze matched campaign");
            await RequireCampaignRender(CampaignText(text => text.Text.Contains("64 scheduled trials") &&
                text.Text.Contains("cost ceiling: USD 0"), "Quick budget preview"), "Quick budget preview");
            Ui.Capture(this, System.IO.Path.Combine(root, "native-native-products.png"));
            phase = "native product campaign scoreboard";
            var campaignScoreboard = CampaignButton("Scoreboard");
            await RequireCampaignRender(campaignScoreboard, "Scoreboard");
            campaignScoreboard.RaiseEvent(new RoutedEventArgs(Button.ClickEvent));
            await SettleSmokeReads(); UpdateLayout();
            await RequireCampaignRender(CampaignText(text => text.Text == "Comparative product quality · Unknown", "Unknown product quality"), "Unknown product quality");
            Ui.Capture(this, System.IO.Path.Combine(root, "native-native-products-scoreboard.png"));
            // Reference screen with room reserved for the taskbar and non-client chrome.
            phase = "reference layout and catalog";
            var referenceSize = new Size(1904, 1000);
            Width=1920; Height=1040;
            layout.Width=referenceSize.Width; layout.Height=referenceSize.Height;
            Navigate("Jobs/Tasks"); await SettleSmokeReads(); await RefreshCatalog();
            UpdateLayout(); await Dispatcher.InvokeAsync(()=>{},System.Windows.Threading.DispatcherPriority.ContextIdle);
            var table=jobsTable ?? throw new InvalidOperationException("Jobs table unavailable.");
            var visible=FullyVisibleRows(table);
            if(visible.Length<30 || visible.Select(row=>((JobRow)row.Item).Id).Distinct().Count()!=visible.Length)
                throw new InvalidOperationException($"Compact table exposed {visible.Length} distinct full rows at reference size.");
            var first=(JobRow)visible[0].Item; var second=(JobRow)visible[1].Item;
            table.SelectedItems.Add(first);table.SelectedItems.Add(second);pins.Add(first.Id);
            var scroll=Ui.Descendants<ScrollViewer>(table).First();
            scroll.ScrollToVerticalOffset(8);UpdateLayout();
            var anchor=((JobRow)FullyVisibleRows(table)[0].Item).Id;
            catalogPages++;await RefreshCatalog();UpdateLayout();
            bool observed=table.SelectedItems.Contains(first) && table.SelectedItems.Contains(second) && pins.Contains(first.Id)
                && FullyVisibleRows(table).Any(row=>((JobRow)row.Item).Id==anchor);
            int receiptCount=knownJobs.Count;
            if(!observed || receiptCount<105)throw new InvalidOperationException("Catalog refresh lost the selection, pin, viewport or next page.");
            var peer=System.Windows.Automation.Peers.UIElementAutomationPeer.CreatePeerForElement(table);
            if(peer?.GetPattern(System.Windows.Automation.Peers.PatternInterface.Selection)==null)
                throw new InvalidOperationException("Jobs does not expose UI Automation selection.");
            phase = "reference capture";
            await Ui.CaptureReference(this, layout, referenceSize, System.IO.Path.Combine(root,"native-jobs-reference.png"), captureRoot =>
            {
                var candidates = FullyVisibleRows(table);
                if (candidates.Length > 0) VerifyReferenceClipBounds(table, candidates[0]);
                var rendered = new List<DataGridRow>();
                string? firstRejection = null;
                foreach (var row in candidates)
                {
                    if (Ui.FullyWithinRenderBounds(row, captureRoot, out string rejection)) rendered.Add(row);
                    else firstRejection ??= rejection;
                }
                visible = rendered.ToArray();
                if (visible.Length < 30 || visible.Select(row => ((JobRow)row.Item).Id).Distinct().Count() != visible.Length)
                    throw new InvalidOperationException($"Reference capture contains only {visible.Length} distinct fully rendered job rows out of {candidates.Length} locally visible rows. First rejection: {firstRejection ?? "none"}.");
            });
            phase = "restored overview focus and scroll";
            pins.Remove(first.Id);selectedJobs.Clear();
            layout.Width=double.NaN;layout.Height=double.NaN;Width=900;Height=600;
            Navigate("Overview"); UpdateLayout();
            var focused = Ui.Descendants<Button>(page).First(button => button.IsVisible && button.IsEnabled); focused.Focus();
            string focusName = System.Windows.Automation.AutomationProperties.GetName(focused);
            pageScroll.ScrollToVerticalOffset(120); UpdateLayout(); double offset = pageScroll.VerticalOffset;
            RefreshOverview(); UpdateLayout();
            if (Keyboard.FocusedElement is not Button retained || System.Windows.Automation.AutomationProperties.GetName(retained) != focusName || Math.Abs(pageScroll.VerticalOffset - offset) > 1)
                throw new InvalidOperationException("Overview refresh lost keyboard focus or reading position.");

            // Exercise the same resources used for the OS preference, without
            // changing the runner's Windows accessibility settings.
            phase = "high-contrast palette";
            ((App)Application.Current).ApplyContrast(true); suppressMotion = true;
            Navigate("Settings");
            await SettleSmokeReads();
            UpdateLayout();
            if (page.Opacity != 1) throw new InvalidOperationException("Reduced-motion view is still animating.");
            Ui.Capture(this, System.IO.Path.Combine(root, "native-high-contrast-palette.png"));
            ((App)Application.Current).ApplyContrast();
            double[] scales=[1.0,1.25,1.5,2.0];
            Width=1366;Height=900;
            foreach(double scale in scales)
            {
                phase = $"simulated layout scale: {scale}";
                layout.LayoutTransform=new ScaleTransform(scale,scale);
                Navigate("Settings/Models");await SettleSmokeReads();UpdateLayout();
                if(pageScroll.ActualWidth<160 || pageScroll.ActualHeight<80)
                    throw new InvalidOperationException($"No usable settings viewport at {scale:P0}.");
                if(scale==1.5)Ui.Capture(this,System.IO.Path.Combine(root,"native-simulated-scale-150.png"));
            }
            layout.LayoutTransform = Transform.Identity; suppressMotion = false;
            File.WriteAllText(System.IO.Path.Combine(root, "native-ui-smoke.json"), JsonSerializer.Serialize(new
            { pages = Pages, width = ActualWidth, height = ActualHeight, highContrast = SystemParameters.HighContrast, animations = SystemParameters.ClientAreaAnimation,
                visibleCompactRows = visible.Length, catalogReceipts = receiptCount, selectionAndPinsPreserved = observed,
                referenceCapture = new { width = (int)referenceSize.Width, height = (int)referenceSize.Height, dpi = 96, mode = "offscreenWpf" },
                simulatedScales = scales, highContrastPaletteExercised = true, simulatedLayoutScale = 1.5, reducedMotionExercised = true,
                focusAndScrollPreserved = true, nativeProductCampaignsExercised = true, marketplaceDraftExercised,
                runtime = "WPF", passed = true }));
            allowWindowExit=true;Close();
        }
        catch (Exception error) { File.WriteAllText(System.IO.Path.Combine(root, "native-ui-failure.txt"), $"Phase: {phase}{Environment.NewLine}{error}"); Application.Current.Shutdown(1); }
        finally { layout.LayoutTransform = Transform.Identity; suppressMotion = false; ((App)Application.Current).ApplyContrast(); }
    }
}
