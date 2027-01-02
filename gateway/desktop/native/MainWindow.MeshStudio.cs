using System.IO;
using System.Text.Json.Nodes;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Documents;
using System.Windows.Media;
using System.Windows.Media.Animation;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using Gateway.Desktop.Core;
using Microsoft.Win32;
using ShapePath = System.Windows.Shapes.Path;

namespace Gateway.Desktop;

public partial class MainWindow
{
    // Use the same palette as the vector studio header, including system high contrast.
    private static Border MeshBadge(TextBlock label)
    {
        label.Margin = new Thickness(0);
        var badge = new Border
        {
            Child = label, CornerRadius = new CornerRadius(14), BorderThickness = new Thickness(1),
            Padding = new Thickness(11, 5, 11, 5), Margin = new Thickness(0, 0, 8, 8)
        };
        badge.SetResourceReference(Border.BackgroundProperty, "CanvasBrush");
        badge.SetResourceReference(Border.BorderBrushProperty, "LineBrush");
        return badge;
    }

    private static void MeshChoice(Button button, bool selected)
    {
        button.SetResourceReference(BackgroundProperty, selected ? "PrimaryBrush" : "RaisedBrush");
        button.SetResourceReference(ForegroundProperty, selected ? "PrimaryTextBrush" : "TextBrush");
        AutomationProperties.SetItemStatus(button, selected ? "Selected" : "");
    }

    // Use a different silhouette for each output family. Keep the actual format in the text label.
    private static Geometry MeshOutputMark(RenderStudio.Tool tool) => Geometry.Parse(tool.Id switch
    {
        "turntable" => "M 5,24 A 19,8 0 1 1 12,30 M 5,24 L 2,18 M 5,24 L 11,20 M 24,9 L 34,14 34,25 24,30 14,25 14,14 Z M 14,14 L 24,19 34,14 M 24,19 V 30",
        "render" => "M 4,8 H 44 V 40 H 4 Z M 4,35 L 17,21 27,32 34,25 44,35 M 35,16 A 4,4 0 1 0 27,16 A 4,4 0 1 0 35,16",
        _ when tool.Group == "Export" => "M 6,24 V 40 H 42 V 24 M 24,31 V 5 M 13,16 L 24,5 35,16",
        _ => "M 24,4 L 42,14 42,34 24,44 6,34 6,14 Z M 6,14 L 24,24 42,14 M 24,24 V 44 M 6,34 L 24,24 42,34 M 24,4 V 24"
    });

    private Border NexusLinkSettings(int view)
    {
        var panel = Ui.Column(Ui.Text("Unreal Editor   /   Nexus Link", 18, bold: true),
            Ui.Text("Pair an owner device and enable Nexus Link and Unreal MCP in the editor. Keep MCP on this PC. Each import requires your approval in Unreal.", 14, "MutedBrush"));
        var enabled = Ui.Toggle(panel, "Allow paired owners to send models for review", false);
        var port = Ui.Field(panel, "Local MCP port", "8000");
        port.MaxLength = 5;
        port.Width = 120;
        port.HorizontalAlignment = HorizontalAlignment.Left;
        var info = Ui.Text("Reading PC settings…", 14, "SecondaryBrush", true);
        AutomationProperties.SetLiveSetting(info, AutomationLiveSetting.Polite);
        var save = StudioButton("Apply settings", true);
        var probe = StudioButton("Check editor");
        bool busy = false, loaded = false, current = false;
        bool Active() => !closed && epoch == view;
        void Update()
        {
            enabled.IsEnabled = port.IsEnabled = !busy;
            save.IsEnabled = !busy;
            probe.IsEnabled = !busy && loaded && current && enabled.IsChecked == true;
        }
        async Task Perform(string action)
        {
            if (busy || !Active()) return;
            var args = new JsonObject { ["action"] = action };
            if (action == "unreal-save")
            {
                if (!int.TryParse(port.Text, out int number) || number is < 1024 or > 65535)
                {
                    info.Text = "Choose a local port from 1024 to 65535.";
                    return;
                }
                args["port"] = number;
                args["enabled"] = enabled.IsChecked == true;
            }
            busy = true;
            Update();
            try
            {
                if (action == "unreal-test") info.Text = "Checking the editor and Nexus Link toolset…";
                var value = await Call("gateway-3d-studio", args);
                if (!Active()) return;
                if (action == "unreal-test")
                {
                    if (value.Flag("online"))
                    {
                        string selected = value.Text("selection", "");
                        string target = string.IsNullOrWhiteSpace(selected) ? "No single actor selected" : $"Selected   ·   {selected}";
                        info.Text = $"Connected   ·   UE {value.Text("engine")}   ·   {value.Text("project")} / {value.Text("level")}\n{target}";
                    }
                    else
                    {
                        info.Text = value.Text("reason") switch
                        {
                            "busy" => "An editor check or transfer is in progress. Try again when it finishes.",
                            "settings" => "Check Nexus Link settings and enable durable Gateway jobs, then try again.",
                            _ => "Open a UE 5.9 level outside Play mode. Check the MCP port and wait for Nexus Link to finish loading."
                        };
                    }
                    return;
                }
                port.Text = value.Text("port", "8000");
                enabled.IsChecked = value.Flag("enabled");
                loaded = current = true;
                info.Text = enabled.IsChecked == true ? "Enabled on this PC. Check the editor before sending." : "New transfers are off. Check Unreal for any outstanding request.";
            }
            catch (Exception)
            {
                if (Active()) info.Text = action == "unreal-test" ? "Start Gateway and Unreal Editor and try again." : "Could not verify PC settings. Apply again.";
            }
            finally { busy = false; if (Active()) Update(); }
        }
        void Changed()
        {
            if (busy) return;
            current = false;
            info.Text = "Apply these settings to update the connection.";
            Update();
        }
        enabled.Click += (_, _) => Changed();
        port.TextChanged += (_, _) => Changed();
        save.Click += (_, _) => Run(() => Perform("unreal-save"));
        probe.Click += (_, _) => Run(() => Perform("unreal-test"));
        panel.Children.Add(Ui.Actions(save, probe));
        panel.Children.Add(info);
        panel.Children.Add(Ui.Text("Paired owners can see the project, level and selected actor. While Gateway is running, disabling this link asks Unreal to cancel pending reviews. Approved edits stay in the project. Gateway retains staged files and approved captures for up to 24 hours.", 13, "MutedBrush"));
        Run(() => Perform("unreal-settings"));
        return Ui.Card(new Expander { Header = "Nexus Link   ·   Unreal Engine", Content = panel });
    }

    private UIElement MeshDownloadsPanel(int view, Func<Task> refresh, Func<JsonObject, Task<JsonObject>> send)
    {
        var list = new StackPanel();
        var status = Ui.Text("", 14, "MutedBrush");
        var check = StudioButton("Refresh downloads");
        var token = new PasswordBox { MaxLength = 512, Padding = new Thickness(7) };
        AutomationProperties.SetName(token, "Hugging Face read token for DINOv3");
        var accessStatus = Ui.Text("", 13, "MutedBrush");
        async Task SaveAccess(bool save)
        {
            if (!save && !Confirm("Remove the saved DINOv3 download token from this PC?")) return;
            var args = new JsonObject { ["action"] = save ? "save-dino" : "forget-dino" };
            if (save) args["token"] = token.Password.Trim();
            token.Clear();
            try
            {
                await Call("gateway-3d-studio", args);
                accessStatus.Text = save ? "Saved on this PC. Install or resume Kandinsky." : "Token removed.";
            }
            finally { args.Remove("token"); }
        }
        var setup = Ui.Column(
            Ui.Text("For Kandinsky, get Meta approval and enter a Hugging Face read token. It stays in Windows Credential Manager. This model also needs the CUDA 12.8 Toolkit and Visual Studio 2022 C++ build tools.", 14, "MutedBrush"),
            Ui.Actions(Ui.Button("DINOv3 access", () => OpenWeb("https://huggingface.co/facebook/dinov3-vith16plus-pretrain-lvd1689m")),
                Ui.Button("Read tokens", () => OpenWeb("https://huggingface.co/settings/tokens"))),
            token, Ui.Actions(Ui.Button("Save token", () => Run(() => SaveAccess(true))),
                Ui.Button("Forget token", () => Run(() => SaveAccess(false)))), accessStatus);
        var all = StudioButton("Install all 4 and test");
        var panel = new Expander { Header = "Download 3D models   ·   16 GB GPU target",
            Content = Ui.Column(Ui.Text("Setup downloads the models, installs isolated ComfyUI and required nodes, then tests a sample on this PC. Allow about 43 GB for all weights plus runtime and build space. Shared files download once. Complex scenes can need more memory.", 14, "MutedBrush"),
                Ui.Actions(all, check, Ui.Button("Hi3D terms", () => OpenWeb("https://huggingface.co/Aero-Ex/ComfyUI-Hi3D/blob/main/LICENSE"))),
                new Expander { Header = "Kandinsky access and requirements", Content = setup }, status, list) };
        var timer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(3) };
        var watch = new RenderStudio.MeshDownloadWatch();
        AutomationProperties.SetLiveSetting(status, AutomationLiveSetting.Polite);
        all.IsEnabled = false;
        bool updating = false;
        bool VisiblePanel() => !closed && view == epoch && panel.IsExpanded && panel.IsLoaded;
        void NextCheck(int seconds)
        {
            timer.Interval = TimeSpan.FromSeconds(seconds);
            timer.Start();
        }
        async Task Update(string action = "bundles", string? id = null)
        {
            timer.Stop();
            if (!VisiblePanel() || updating) return;
            updating = true;
            all.IsEnabled = list.IsEnabled = check.IsEnabled = false;
            if (id != null || list.Children.Count == 0)
                status.Text = action switch
                {
                    "setup" => "Starting download on this PC…", "pause-setup" => "Requesting pause…",
                    _ => "Checking 3D downloads…"
                };
            try
            {
                var request = new JsonObject { ["action"] = action };
                if (id != null)
                {
                    watch.Expect(id);
                    request["model"] = id;
                }
                var data = await send(request);
                if (!VisiblePanel()) return;
                var rows = watch.Receive(data);
                int remaining = rows.Count(row => !RenderStudio.MeshTested(row));
                var allLabel = rows.Length != 4 || remaining == 4 ? "Install all 4 and test" :
                    remaining == 0 ? "All 4 GPU tested" : $"Finish setup · {remaining} remaining";
                all.Content = allLabel;
                AutomationProperties.SetName(all, allLabel);
                all.IsEnabled = !watch.Active && rows.Length == 4 && remaining > 0;
                list.Children.Clear();
                status.Text = watch.Active ? "Setup is running on this PC. You can leave this screen." :
                    rows.Any(row => row.Text("state") is "failed" or "paused") ? "Check each unfinished model below. Resume one or use the button above to finish the rest." :
                    remaining == 0 ? "All four models passed their GPU tests on this PC." : "";
                foreach (var row in rows)
                {
                    var key = row.Text("id");
                    var state = row.Text("state");
                    var title = $"{row.Text("name")}   ·   {row.Text("downloadGB")} GB";
                    var msg = row.Text("message", "");
                    var progress = row.Object("progress");
                    if (state == "installing" && progress.Number("fileIndex") is double n)
                        msg = $"File {n} of {progress.Text("fileCount")}  ·  {msg}";
                    var label = state switch
                    {
                        "installing" => "Pause", "pausing" => "Pausing…",
                        "paused" or "failed" => "Resume", "installed" when RenderStudio.MeshTested(row) => "GPU tested",
                        "installed" => "Set up and test", _ => "Install and test"
                    };
                    var button = StudioButton($"{title}    ·    {label}");
                    button.Click += (_, _) =>
                    {
                        if (updating || !VisiblePanel()) return;
                        bool pause = state == "installing";
                        button.Content = title + (pause ? "    ·    Pausing…" : "    ·    Starting…");
                        Run(() => Update(pause ? "pause-setup" : "setup", key));
                    };
                    button.HorizontalAlignment = HorizontalAlignment.Stretch;
                    button.IsEnabled = state == "installing" || (!watch.Active && !RenderStudio.MeshTested(row));
                    AutomationProperties.SetName(button, label + " " + title);
                    var entry = Ui.Column(button, Ui.Text(row.Text("memory"), 14, "MutedBrush"));
                    if (RenderStudio.MeshFilePercent(row) is double percent)
                    {
                        var meter = StudioMeter(title + " file download");
                        meter.Value = percent;
                        meter.Visibility = Visibility.Visible;
                        entry.Children.Add(meter);
                        msg = $"{percent:0.#}%  ·  {msg}";
                    }
                    if (msg.Length > 0) entry.Children.Add(Ui.Text(msg, 14, state == "failed" ? "TextBrush" : "MutedBrush"));
                    list.Children.Add(entry);
                }
                if (watch.Active) NextCheck(3);
                list.IsEnabled = true;
            }
            catch (Exception error)
            {
                if (!VisiblePanel()) return;
                if (watch.Missed() is int delay)
                {
                    status.Text = "Checking whether the download started. Reconnecting to Gateway…";
                    NextCheck(delay);
                }
                else
                {
                    watch.StopWaiting();
                    status.Text = error.Message + " Check Image Studio for other downloads, then refresh downloads.";
                }
                return;
            }
            finally { updating = false; check.IsEnabled = true; }
            if (watch.RefreshEngines) await refresh();
        }
        // A tick is always a read. A lost setup receipt must never repeat the command.
        timer.Tick += (_, _) => Run(() => Update());
        all.Click += (_, _) => Run(() => Update("setup", "all"));
        check.Click += (_, _) => Run(() => Update());
        panel.Expanded += (_, e) => { if (e.OriginalSource == panel) Run(() => Update()); };
        panel.Collapsed += (_, e) => { if (e.OriginalSource == panel) timer.Stop(); };
        panel.Unloaded += (_, _) => timer.Stop();
        return Ui.Card(panel);
    }

    // Exercise the actual WPF controls during installer smoke without issuing a real setup command.
    private async Task CheckMeshDownloadControls()
    {
        if (!captureMode) throw new InvalidOperationException("Download fixtures require UI smoke mode.");
        string[] keys = [RenderStudio.Trellis, RenderStudio.Hi3D, RenderStudio.Refinement, RenderStudio.Geometry];
        var sent = new List<(string, string)>();
        bool firstTested = false;
        var polled = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        Task<JsonObject> Reply(JsonObject request)
        {
            var action = request.Text("action");
            var model = request.Text("model", "");
            if (action == "bundles")
            {
                if (sent.Count > 0)
                {
                    firstTested = true;
                    polled.TrySetResult();
                }
            }
            else sent.Add((action, model));
            var catalog = new JsonArray();
            foreach (var key in keys)
            {
                bool tested = firstTested && key == keys[0];
                bool running = action == "setup" && (model == key || (model == "all" && key == keys[firstTested ? 1 : 0]));
                catalog.Add(new JsonObject
                {
                    ["id"] = key, ["name"] = key, ["downloadGB"] = 1,
                    ["state"] = tested ? "installed" : running ? "installing" : action == "pause-setup" && model == key ? "paused" : "available",
                    ["verified"] = tested, ["generationVerified"] = tested,
                    ["progress"] = running ? new JsonObject { ["phase"] = "downloading", ["totalBytes"] = 100, ["downloadedBytes"] = 25 } : null
                });
            }
            return Task.FromResult(new JsonObject { ["schemaVersion"] = 1, ["catalog"] = catalog });
        }

        var fixture = MeshDownloadsPanel(epoch, () => Task.CompletedTask, Reply);
        void Click(string name, string operation, string model)
        {
            UpdateLayout();
            var button = Ui.Descendants<Button>(fixture).Single(b =>
                AutomationProperties.GetName(b).StartsWith(name, StringComparison.Ordinal));
            if (!button.IsVisible || !button.IsEnabled || !button.IsHitTestVisible || button.ActualWidth <= 0)
                throw new InvalidOperationException("Unavailable 3D download button: " + name);
            int count = sent.Count;
            button.RaiseEvent(new RoutedEventArgs(Button.ClickEvent));
            if (sent.Count != count + 1 || sent[^1] != (operation, model))
                throw new InvalidOperationException("Incorrect 3D download command: " + name);
        }

        page.Children.Add(fixture);
        try
        {
            await Dispatcher.InvokeAsync(() => { }, DispatcherPriority.ContextIdle);
            UpdateLayout();
            var panel = Ui.Descendants<Expander>(fixture).First();
            panel.IsExpanded = true;
            foreach (var key in keys)
            {
                Click("Install and test " + key, "setup", key);
                UpdateLayout();
                if (!Ui.Descendants<ProgressBar>(fixture).Any(meter => meter.IsVisible && meter.Value == 25))
                    throw new InvalidOperationException("Missing 3D download progress.");
                Click("Pause " + key, "pause-setup", key);
            }
            Click("Install all 4 and test", "setup", "all");
            await polled.Task.WaitAsync(TimeSpan.FromSeconds(12));
            UpdateLayout();
            if (sent.Count != 9 || Ui.Descendants<ProgressBar>(fixture).Any(meter => meter.IsVisible))
                throw new InvalidOperationException("A 3D progress check repeated setup or retained stale progress.");
            Click("Finish setup · 3 remaining", "setup", "all");
            UpdateLayout();
            if (Ui.Descendants<Button>(fixture).Single(b => AutomationProperties.GetName(b).StartsWith("GPU tested ", StringComparison.Ordinal)).IsEnabled)
                throw new InvalidOperationException("A tested model was enabled during resume.");
            panel.IsExpanded = false;
        }
        finally { page.Children.Remove(fixture); }
    }

    private void BuildMeshStudio()
    {
        int view = epoch, revision = 0;
        bool Active() => !closed && view == epoch;
        bool busy = false, observing = false, smokePending = false, currentJobs = false, enginesMissing = false;
        DateTimeOffset? nextExpiry = null;
        var poll = new DispatcherTimer { Interval = TimeSpan.FromSeconds(4) };
        var watch = new RenderStudio.QueueWatch();
        var headline = Ui.Text("Checking local engines…", 24, bold: true);
        var blender = Ui.Text("Blender · Checking", 13, "SecondaryBrush", true);
        var generator = Ui.Text("3D · Checking", 13, "SecondaryBrush", true);
        var activity = Ui.Text("Reading jobs…", 13, "PrimaryBrush", true);
        AutomationProperties.SetLiveSetting(activity, AutomationLiveSetting.Polite);
        var badges = Ui.Actions(MeshBadge(blender), MeshBadge(generator), MeshBadge(activity));
        badges.Margin = new Thickness(0, 2, 0, 4);
        var engines = Ui.Text("", 15, "MutedBrush");
        var hardware = Ui.Text("", 14, "SecondaryBrush", true);
        var refresh = StudioButton("Check engines and jobs");
        var help = new Expander
        {
            Header = "What to install on this PC",
            Content = Ui.Column(
                Ui.Text("For renders, edits and exports, install Blender 4.2 or newer. You can also set NEXUS_BLENDER to its full path.", 14, "MutedBrush"),
                Ui.Text("Use Download 3D models to install and test on this PC. You can also connect your own local ComfyUI. Each model needs a passing GPU test before using a personal photo.", 14, "MutedBrush"))
        };
        var engineDetails = new Expander
        {
            Header = "Engine details", Content = engines, Margin = new Thickness(0, 0, 0, 6)
        };
        page.Children.Add(StudioHeader(true, headline, Ui.Column(badges, hardware, engineDetails, help, Ui.Actions(refresh))));

        var downloads = new StackPanel();
        page.Children.Add(downloads);
        page.Children.Add(NexusLinkSettings(view));
        page.Children.Add(RouterMeshPanel(view));
        RenderStudio.Tool[] available = [];
        var groups = Ui.Actions();
        var settings = Ui.Column(Ui.Text("01    /    WORKSPACE", 12, "PrimaryBrush", true),
            Ui.Text("New local job", 20, bold: true), groups);
        var modelField = new StackPanel();
        settings.Children.Add(modelField);
        var meshModel = Ui.Select(modelField, "3D model", []);
        modelField.Visibility = Visibility.Collapsed;
        JsonObject? meshCatalog = null;
        string? preferredModel = null;
        bool changingModels = false;
        var operation = Ui.Select(settings, "Tool", []);
        var presets = Ui.Actions();
        var presetLabel = Ui.Text("Quality", 14, "MutedBrush", true);
        var quality = Ui.Column(presetLabel, presets);
        quality.Visibility = Visibility.Collapsed;
        settings.Children.Add(quality);
        var choices = new Dictionary<string, RenderStudio.Output>();
        bool adjusting = false;
        var fields = new WrapPanel();
        (StackPanel Field, ComboBox Input) Choice(string label, string[] options, string initial)
        {
            var field = new StackPanel { Width = 144, Margin = new Thickness(0, 0, 12, 0) };
            fields.Children.Add(field);
            return (field, Ui.Select(field, label, options, initial));
        }
        var faces = Choice("Target faces", ["3000", "10000", "20000", "50000", "100000"], "20000");
        var size = Choice("Size in pixels", ["512", "1024", "2048"], "1024");
        var device = Choice("Cycles device", ["auto", "cpu", "gpu"], "auto");
        var frames = Choice("Frames", ["8", "16", "24", "48"], "24");
        var samples = Choice("Samples", ["4", "8", "16", "32"], "16");
        var mark = new ShapePath { Width = 40, Height = 40, Stretch = Stretch.Uniform, StrokeThickness = 1.8,
            StrokeLineJoin = PenLineJoin.Round, StrokeStartLineCap = PenLineCap.Round, StrokeEndLineCap = PenLineCap.Round,
            Margin = new Thickness(0, 0, 14, 8), IsHitTestVisible = false };
        mark.SetResourceReference(ShapePath.StrokeProperty, "PrimaryBrush");
        var route = Ui.Text("", 16, "SecondaryBrush", true);
        var output = Ui.Text("", 14);
        AutomationProperties.SetLiveSetting(output, AutomationLiveSetting.Polite);
        var plan = new DockPanel();
        plan.Children.Add(mark);
        plan.Children.Add(Ui.Column(route, output));
        var hint = Ui.Text("", 14, "MutedBrush");
        var jobs = new ListBox { MaxHeight = 240 };
        AutomationProperties.SetName(jobs, "3D Studio jobs on this PC");
        var statusLine = Ui.Text("", 14, "PrimaryBrush", true);
        var detail = Ui.Text("", 14, "MutedBrush");
        var progress = StudioMeter("Selected job progress");
        AutomationProperties.SetLiveSetting(statusLine, AutomationLiveSetting.Polite);
        var submit = StudioButton("Choose file and run locally", true);
        var save = StudioButton("Save result", true);
        var cancel = StudioButton("Cancel job");
        var forget = StudioButton("Remove");
        settings.Children.Add(fields);
        var source = Ui.Text("", 14, "SecondaryBrush", true);
        string? savedModel = null;
        var suggested = Ui.Column(source);
        suggested.Children.Add(Ui.Actions(Ui.Button("Clear selection", () => suggested.Visibility = Visibility.Collapsed)));
        suggested.Visibility = Visibility.Collapsed;
        var format = Ui.Card(Ui.Column(plan, hint, suggested));
        format.SetResourceReference(Border.BackgroundProperty, "CanvasBrush");
        format.Padding = new Thickness(14, 12, 14, 4);
        format.Margin = new Thickness(0, 10, 0, 4);
        settings.Children.Add(format);
        settings.Children.Add(Ui.Actions(submit));
        var savedPath = Ui.Text("", 14, "MutedBrush");
        var preview = new StackPanel();
        CancellationTokenSource? decoding = null;
        preview.Unloaded += (_, _) => decoding?.Cancel();
        var copy = Ui.Button("Copy file path", () =>
        {
            try { Clipboard.SetText(savedPath.Text); statusLine.Text = "Saved path copied."; }
            catch (System.Runtime.InteropServices.ExternalException) { statusLine.Text = "Clipboard busy. Try again."; }
        });
        var nextTools = Ui.Actions();
        var nextStep = Ui.Column(Ui.Text("Continue in Blender", 15, bold: true), nextTools);
        nextStep.Visibility = Visibility.Collapsed;
        var saved = Ui.Column(Ui.Text("Last saved on this PC", 15, bold: true), preview, savedPath, Ui.Actions(copy), nextStep);
        saved.Visibility = Visibility.Collapsed;
        var jobPanel = Ui.Column(Ui.Text("02    /    QUEUE", 12, "PrimaryBrush", true),
            Ui.Text("Local jobs", 20, bold: true), statusLine, jobs, progress, detail,
            Ui.Actions(save, cancel, forget), saved,
            Ui.Text("Results expire after 24 hours. Saved copies stay in Documents / NexusAI-3D.", 14, "MutedBrush"));
        page.Children.Add(StudioColumns(Ui.Card(settings), Ui.Card(jobPanel)));

        refresh.Click += (_, _) => Run(Refresh);
        submit.Click += (_, _) => Run(Submit);
        save.Click += (_, _) => Run(() => Selected("save"));
        cancel.Click += (_, _) => Run(() => Selected("cancel"));
        forget.Click += (_, _) => Run(() => Selected("forget"));

        RenderStudio.Tool? Current() => operation.SelectedItem as RenderStudio.Tool;
        RenderStudio.Output Values() => new(int.Parse((string)faces.Input.SelectedItem), int.Parse((string)size.Input.SelectedItem),
            int.Parse((string)frames.Input.SelectedItem), int.Parse((string)samples.Input.SelectedItem), (string)device.Input.SelectedItem);

        void UpdateOutput()
        {
            if (adjusting || Current() is not { } tool) return;
            var values = choices[tool.Id] = Values();
            output.Text = tool.Id == "generate" && preferredModel == RenderStudio.Geometry
                ? $"{values.Faces:N0} target faces · Geometry only" : tool.Describe(values);
            output.Visibility = tool.HasPresets ? Visibility.Visible : Visibility.Collapsed;
            presetLabel.Text = "Quality   /   Custom";
            foreach (Button button in presets.Children)
            {
                var level = (RenderStudio.Quality)button.Tag;
                var preset = tool.Apply(level, values);
                bool selected = tool.HasPresets && values == preset;
                MeshChoice(button, selected);
                if (selected) presetLabel.Text = "Quality   /   " + level;
                button.ToolTip = tool.Describe(preset);
                AutomationProperties.SetHelpText(button, (string)button.ToolTip);
            }
        }
        void ShowValues(RenderStudio.Output values, string[]? sizes = null)
        {
            adjusting = true;
            try
            {
                if (sizes != null) size.Input.ItemsSource = sizes;
                faces.Input.SelectedItem = values.Faces.ToString();
                size.Input.SelectedItem = values.Size.ToString();
                frames.Input.SelectedItem = values.Frames.ToString();
                samples.Input.SelectedItem = values.Samples.ToString();
            }
            finally { adjusting = false; }
            UpdateOutput();
        }
        foreach (var level in Enum.GetValues<RenderStudio.Quality>())
        {
            var button = Ui.Button(level.ToString(), () =>
            {
                if (Current() is { HasPresets: true } tool) ShowValues(tool.Apply(level, Values()));
            });
            button.Tag = level;
            button.Padding = new Thickness(12, 6, 12, 6);
            presets.Children.Add(button);
        }
        foreach (var control in new[] { faces.Input, size.Input, frames.Input, samples.Input, device.Input })
            control.SelectionChanged += (_, _) => UpdateOutput();

        void Controls()
        {
            var tool = Current();
            bool ready = currentJobs && tool != null && !(smokePending && tool.Group == "Create");
            refresh.IsEnabled = settings.IsEnabled = !busy;
            submit.IsEnabled = ready && !busy;
            jobs.IsEnabled = currentJobs && !busy;
            nextStep.IsEnabled = currentJobs && !busy;
            var row = Ui.Selected(jobs);
            save.IsEnabled = currentJobs && !busy && RenderStudio.CanSave(row);
            cancel.IsEnabled = currentJobs && !busy && RenderStudio.Pending(row);
            forget.IsEnabled = currentJobs && !busy && RenderStudio.CanForget(row) && RenderStudio.Expiry(row) > DateTimeOffset.UtcNow;
        }
        void Adjust()
        {
            var tool = Current();
            quality.Visibility = tool?.HasPresets == true ? Visibility.Visible : Visibility.Collapsed;
            if (tool?.Group == "Create") suggested.Visibility = Visibility.Collapsed;
            faces.Field.Visibility = tool?.UsesFaces == true ? Visibility.Visible : Visibility.Collapsed;
            size.Field.Visibility = tool?.UsesSize == true && !(tool.Id == "generate" && preferredModel == RenderStudio.Geometry) ? Visibility.Visible : Visibility.Collapsed;
            frames.Field.Visibility = tool?.Id == "turntable" ? Visibility.Visible : Visibility.Collapsed;
            samples.Field.Visibility = device.Field.Visibility = tool?.UsesCycles == true ? Visibility.Visible : Visibility.Collapsed;
            mark.Data = tool == null ? null : MeshOutputMark(tool);
            mark.Visibility = tool == null ? Visibility.Collapsed : Visibility.Visible;
            if (tool == null) output.Visibility = Visibility.Collapsed;
            else
            {
                // Never carry a turntable cap into a still render, or a decimation target into generation.
                ShowValues(choices.GetValueOrDefault(tool.Id) ?? new RenderStudio.Output(), tool.Sizes);
            }
            var label = tool?.Id switch
            {
                "smoke" => "Run local GPU test",
                "generate" => "Choose PNG and generate",
                "render" or "turntable" => "Choose GLB and render",
                null => "Choose file and run locally",
                _ => "Choose GLB and run"
            };
            submit.Content = label;
            AutomationProperties.SetName(submit, label);
            route.Text = tool?.Id switch
            {
                "smoke" => "Built-in sample  →  GPU check",
                "generate" => preferredModel == RenderStudio.Geometry ? "PNG  →  Geometry GLB" : "PNG  →  Textured GLB",
                "render" => "GLB  →  PNG",
                "turntable" => "GLB  →  360° preview + PNG frames in ZIP",
                "lod" or "remesh" or "bake" => "GLB  →  New GLB",
                "obj" => "GLB  →  OBJ + materials in ZIP",
                null => "No tool selected",
                _ => $"GLB  →  {tool.Id.ToUpperInvariant()}"
            };
            hint.Text = tool?.Id switch
            {
                "smoke" => "Test generation with a built-in mug. No personal files needed.",
                "generate" => "Choose a PNG up to 32 MiB. The selected model runs on this PC.",
                "turntable" => "Choose an embedded GLB up to 32 MiB. Save the result to play or scrub through the full orbit here.",
                "remesh" => "Choose a GLB up to 32 MiB. Retopology produces static geometry without the original materials.",
                "lod" => "Choose a GLB up to 32 MiB. Reduce the triangle count for a lighter, static copy.",
                "bake" => "Choose a GLB up to 32 MiB. Blender unwraps the UVs and bakes the material into a texture.",
                "stl" or "3mf" => "Choose a GLB up to 32 MiB. Check scale and geometry before printing.",
                null => "Check the local engines to unlock compatible tools.",
                _ => "Choose a GLB with embedded assets, up to 32 MiB. Blender runs on this PC."
            };
            Controls();
        }
        operation.DisplayMemberPath = nameof(RenderStudio.Tool.Title);
        operation.SelectionChanged += (_, _) => Adjust();
        void SelectGroup(string? group, RenderStudio.Tool? keep = null)
        {
            foreach (Button button in groups.Children) MeshChoice(button, (string)button.Content == group);
            operation.ItemsSource = available.Where(tool => tool.Group == group).ToArray();
            if (keep != null && operation.Items.Contains(keep)) operation.SelectedItem = keep;
            else if (operation.Items.Count > 0) operation.SelectedIndex = 0;
            operation.IsEnabled = operation.Items.Count > 0;
            Adjust();
        }

        void PresentNextSteps()
        {
            nextTools.Children.Clear();
            suggested.Visibility = Visibility.Collapsed;
            if (savedModel is string path)
            {
                foreach (string group in available.Where(tool => tool.Group != "Create").Select(tool => tool.Group).Distinct())
                {
                    var button = Ui.Button(group, () =>
                    {
                        if (!Active() || busy || !currentJobs || savedModel != path || !available.Any(tool => tool.Group == group)) return;
                        SelectGroup(group);
                        source.Text = $"Review {Path.GetFileName(path)} in the file picker or choose a different GLB.";
                        suggested.Visibility = Visibility.Visible;
                        operation.Focus();
                        settings.BringIntoView();
                    });
                    AutomationProperties.SetName(button, group + " saved GLB");
                    nextTools.Children.Add(button);
                }
            }
            nextStep.Visibility = nextTools.Children.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
        }

        void EngineBadges()
        {
            bool renders = available.Any(t => t.Group != "Create");
            bool qualified = available.Any(t => t.Id == "generate") && !smokePending;
            blender.Text = renders ? "Blender · Ready" : "Blender · Unavailable";
            generator.Text = smokePending ? "3D · Testing GPU" : qualified ? "3D · Ready" :
                available.Any(t => t.Id == "smoke") ? "3D · Test GPU" : "3D · Unavailable";
            blender.SetResourceReference(TextBlock.ForegroundProperty, renders ? "PrimaryBrush" : "MutedBrush");
            generator.SetResourceReference(TextBlock.ForegroundProperty, qualified ? "PrimaryBrush" : "MutedBrush");
        }

        void PresentEngines(JsonObject data)
        {
            var models = RenderStudio.MeshModels(data);
            var names = models.Select(row => row.Text("id")).Distinct().ToArray();
            preferredModel ??= models.FirstOrDefault(row => row.Flag("ready"))?.Text("id") ?? names.FirstOrDefault();
            changingModels = true;
            try
            {
                meshCatalog = data;
                meshModel.ItemsSource = names;
                meshModel.SelectedItem = preferredModel != null && names.Contains(preferredModel) ? preferredModel : null;
                modelField.Visibility = names.Length > 0 ? Visibility.Visible : Visibility.Collapsed;
            }
            finally { changingModels = false; }
            available = RenderStudio.Available(data, preferredModel);
            enginesMissing = false;
            var keep = Current();
            if (keep?.Id == "smoke" && available.Any(t => t.Id == "generate")) keep = null;
            if (keep != null && !available.Contains(keep)) keep = null;
            groups.Children.Clear();
            foreach (string group in available.Select(tool => tool.Group).Distinct())
            {
                var button = Ui.Button(group, () => SelectGroup(group));
                button.Padding = new Thickness(12, 6, 12, 6);
                groups.Children.Add(button);
            }
            SelectGroup(keep?.Group ?? available.FirstOrDefault()?.Group, keep);
            PresentNextSteps();
            EngineBadges();
            headline.Text = available.Length switch
            {
                0 => "Set up a 3D engine", 1 => "1 local tool available", _ => $"{available.Length} local tools available"
            };
            engines.Text = string.Join("\n", data.Array("models").OfType<JsonObject>().Select(item =>
                (item.Text("id") == "blender" ? "Blender" : item.Text("id")) + "   ·   " + item.Text("message")));
            hardware.Text = RenderStudio.Hardware(data);
            hardware.Visibility = hardware.Text.Length == 0 ? Visibility.Collapsed : Visibility.Visible;
            engineDetails.Visibility = engines.Text.Length == 0 ? Visibility.Collapsed : Visibility.Visible;
            engineDetails.IsExpanded = available.Length == 0;
            help.IsExpanded = available.Length == 0;
        }

        meshModel.SelectionChanged += (_, _) =>
        {
            if (changingModels || busy || meshCatalog == null || meshModel.SelectedItem is not string name) return;
            preferredModel = name;
            PresentEngines(meshCatalog);
            Controls();
        };

        void PresentSelection()
        {
            var row = Ui.Selected(jobs);
            var message = row.Text("message", "");
            if (RenderStudio.CanSave(row))
            {
                var file = row.Array("artifacts")[0];
                if (file.Number("bytes") is double bytes)
                    message += $"   ·   {file.Text("name")}   ·   {bytes / 1048576:N2} MiB";
            }
            if (RenderStudio.Expiry(row) is DateTimeOffset expires)
                message += expires <= DateTimeOffset.UtcNow ? "   ·   Expired" : $"   ·   Expires {expires.LocalDateTime:g}";
            if (RenderStudio.Progress(row) is double amount && RenderStudio.Pending(row))
            {
                var previous = progress.Value;
                bool animate = !ReducedMotion && progress.Tag as string == row.Text("id") && previous < amount;
                progress.Tag = row.Text("id");
                progress.BeginAnimation(ProgressBar.ValueProperty, null);
                progress.Value = amount;
                if (animate) progress.BeginAnimation(ProgressBar.ValueProperty,
                    new DoubleAnimation(previous, amount, TimeSpan.FromMilliseconds(260)) { FillBehavior = FillBehavior.Stop });
                progress.Visibility = Visibility.Visible;
                message = $"{amount:0}%   ·   " + message;
            }
            else progress.Visibility = Visibility.Collapsed;
            detail.Text = message;
            Controls();
        }
        jobs.SelectionChanged += (_, _) => PresentSelection();
        async Task LoadJobs()
        {
            int stamp = revision;
            JsonObject[] rows;
            try
            {
                var data = await Call("gateway-3d-studio", new JsonObject { ["action"] = "jobs" });
                if (!Active() || stamp != revision) return;
                rows = RenderStudio.ReadJobs(data);
            }
            catch
            {
                if (Active() && stamp == revision)
                {
                    currentJobs = false;
                    poll.Stop();
                    nextExpiry = null;
                    var delay = watch.Missed();
                    activity.Text = delay == null ? "Jobs · Disconnected" : "Jobs · Reconnecting";
                    progress.Visibility = Visibility.Collapsed;
                    detail.Text = delay == null ? "Last known state. Check engines and jobs to reconnect."
                        : $"Last known state. Checking again in {delay} seconds.";
                    if (delay is int seconds)
                    {
                        poll.Interval = TimeSpan.FromSeconds(seconds);
                        poll.Start();
                    }
                    Controls();
                }
                throw;
            }
            bool reconnected = !currentJobs;
            currentJobs = true;
            poll.Interval = TimeSpan.FromSeconds(4);
            bool checkTest = smokePending;
            smokePending = rows.Any(item => item.Text("operation") == "smoke" && RenderStudio.Pending(item));
            var pending = rows.Count(RenderStudio.Pending);
            EngineBadges();
            var running = rows.Count(item => item.Text("status") == "running");
            var ready = rows.Count(RenderStudio.CanSave);
            activity.Text = pending > 0 ? $"{running} running · {pending - running} queued" :
                ready > 0 ? $"{ready} ready to save" : "Queue idle";
            nextExpiry = pending > 0 ? null : rows.Select(RenderStudio.Expiry).Min();
            if (pending > 0 || nextExpiry != null) poll.Start(); else poll.Stop();
            string? submitted = watch.Submitted;
            var focus = watch.Received(rows, Ui.Selected(jobs)?.Text("id"), initial: jobs.Items.Count == 0);
            // Update in place so a progress tick preserves focus and scrolling.
            var existing = jobs.Items.OfType<ListBoxItem>().ToDictionary(item => ((JsonObject)item.Tag).Text("id"));
            foreach (var item in existing.Values.Where(old => !rows.Any(row => row.Text("id") == ((JsonObject)old.Tag).Text("id"))))
                jobs.Items.Remove(item);
            for (int index = 0; index < rows.Length; index++)
            {
                var row = rows[index];
                string id = row.Text("id");
                if (!existing.TryGetValue(id, out var entry))
                {
                    var title = Ui.Text("", 14, bold: true);
                    title.Margin = new Thickness(0);
                    entry = new ListBoxItem { Content = title };
                    jobs.Items.Insert(index, entry);
                }
                var tool = RenderStudio.Tools.FirstOrDefault(t => t.Id == row.Text("operation"));
                string name = tool?.Title ?? "3D job";
                string metadata = $"{row.Text("status")}   ·   {id[..Math.Min(id.Length, 8)]}";
                string summary = $"{name}   ·   {metadata}";
                entry.Tag = row;
                if (AutomationProperties.GetName(entry) != summary)
                {
                    var label = (TextBlock)entry.Content;
                    label.Inlines.Clear();
                    label.Inlines.Add(new Run(name));
                    label.Inlines.Add(new LineBreak());
                    var caption = new Run(metadata) { FontSize = 13, FontWeight = FontWeights.Normal };
                    caption.SetResourceReference(TextElement.ForegroundProperty, RenderStudio.Pending(row) ? "PrimaryBrush" : "MutedBrush");
                    label.Inlines.Add(caption);
                    AutomationProperties.SetName(entry, summary);
                }
                if (focus == id) jobs.SelectedItem = entry;
            }
            if (focus == null) jobs.SelectedIndex = -1;
            if (submitted != null && focus == null) statusLine.Text = $"Job {submitted[..8]} not listed. Check engines and jobs before trying again.";
            else if (rows.Length == 0) statusLine.Text = "Your first render will appear here.";
            else if (smokePending) statusLine.Text = "Waiting for the GPU test to finish…";
            else if (reconnected || checkTest || statusLine.Text == "Your first render will appear here.") statusLine.Text = "";
            if (submitted != null && jobs.SelectedItem != null) jobs.ScrollIntoView(jobs.SelectedItem);
            PresentSelection();
            if ((checkTest && !smokePending) || (enginesMissing && reconnected && observing))
            {
                var current = await Call("gateway-3d-studio", new JsonObject { ["action"] = "models" });
                if (Active() && stamp == revision) PresentEngines(current);
            }
        }
        async Task Observe()
        {
            if (!Active()) { poll.Stop(); return; }
            if (busy || observing || !IsVisible || WindowState == WindowState.Minimized) return;
            // No bridge traffic for a finished job until its actual retention deadline.
            if (nextExpiry > DateTimeOffset.UtcNow) return;
            observing = true;
            int stamp = revision;
            try { await LoadJobs(); }
            catch (Exception)
            {
                if (!Active() || stamp != revision) return;
                statusLine.Text = !currentJobs && poll.IsEnabled ? "Waiting for the PC…" : "Check engines and jobs to reconnect.";
            }
            finally { observing = false; }
        }
        poll.Tick += (_, _) => Run(Observe);
        jobs.Unloaded += (_, _) => poll.Stop();

        async Task Execute(Func<Task> action)
        {
            if (!Active() || busy) return;
            busy = true;
            revision++;
            Controls();
            try { await action(); }
            catch (Exception error) { if (Active()) statusLine.Text = error.Message; }
            finally { busy = false; if (Active()) Controls(); }
        }
        Task Refresh() => Execute(async () =>
        {
            watch.Restart();
            headline.Text = "Checking local engines…";
            blender.Text = "Blender · Checking";
            generator.Text = "3D · Checking";
            activity.Text = "Reading jobs…";
            engineDetails.Visibility = Visibility.Collapsed;
            engines.Text = hardware.Text = statusLine.Text = "";
            try
            {
                var data = await Call("gateway-3d-studio", new JsonObject { ["action"] = "models" });
                if (Active()) PresentEngines(data);
            }
            catch (Exception error)
            {
                if (!Active()) return;
                enginesMissing = true;
                meshCatalog = null;
                modelField.Visibility = Visibility.Collapsed;
                available = [];
                groups.Children.Clear();
                SelectGroup(null);
                PresentNextSteps();
                headline.Text = "Start Gateway and check the engines";
                EngineBadges();
                engineDetails.Visibility = Visibility.Visible;
                engineDetails.IsExpanded = true;
                engines.Text = error.Message;
                help.IsExpanded = true;
            }
            if (Active()) await LoadJobs();
        });

        Task Submit() => Execute(async () =>
        {
            var tool = Current();
            if (!currentJobs || tool == null || !available.Contains(tool) || (tool.Group == "Create" && smokePending)) return;
            string? path = null;
            if (tool.Id == "smoke")
            {
                if (MessageBox.Show(this, "Generate a sample mug on this PC? The GPU test can take several minutes and replaces the previous test result. It uses no personal file.",
                    "Run local GPU test", MessageBoxButton.OKCancel, MessageBoxImage.Information, MessageBoxResult.Cancel) != MessageBoxResult.OK || !Active()) return;
            }
            else
            {
                var picker = new OpenFileDialog { CheckFileExists = true, Multiselect = false,
                    Filter = tool.Id == "generate" ? "Reference PNG|*.png" : "Binary glTF|*.glb" };
                if (tool.Group != "Create" && savedModel != null && suggested.Visibility == Visibility.Visible)
                {
                    picker.InitialDirectory = RenderStudio.SavedFolder;
                    picker.FileName = savedModel;
                }
                if (picker.ShowDialog(this) != true || !Active()) return;
                path = picker.FileName;
                suggested.Visibility = Visibility.Collapsed;
            }
            var request = tool.Request(path, Values());
            if (tool.Group == "Create" && preferredModel != null) request["model"] = preferredModel;
            var id = request.Text("id");
            watch.Submitted = id;
            statusLine.Text = $"Submitting {id[..8]} on this PC…";
            if (tool.Id == "smoke")
            {
                // Retesting invalidates the previous qualification immediately.
                if (meshCatalog != null)
                    foreach (var row in RenderStudio.MeshModels(meshCatalog))
                        if (row.Text("id") == preferredModel) row["ready"] = false;
                available = available.Where(t => t.Id != "generate").ToArray();
                SelectGroup(tool.Group, tool);
                smokePending = true;
                EngineBadges();
                headline.Text = "Verifying the local GPU";
                engines.Text = "Generation is paused until the new GPU test passes.";
            }
            string? warning = null;
            try
            {
                var receipt = await Call("gateway-3d-studio", request);
                if (!Active()) return;
                if (receipt.Text("id") != id) throw new InvalidOperationException("Gateway returned a different job ID.");
                statusLine.Text = "";
            }
            catch (Exception error)
            {
                if (!Active()) return;
                warning = $"Check job {id[..8]} before trying again. " + error.Message;
            }
            try { await LoadJobs(); }
            catch (Exception error)
            {
                warning ??= $"Check job {id[..8]} before trying again. " + error.Message;
            }
            if (!Active()) return;
            if (warning != null && (!currentJobs || Ui.Selected(jobs).Text("id") != id)) statusLine.Text = warning;
        });

        Task Selected(string action) => Execute(async () =>
        {
            var row = Ui.Selected(jobs);
            if (!currentJobs || row == null || RenderStudio.Expiry(row) <= DateTimeOffset.UtcNow || (action == "cancel" && !RenderStudio.Pending(row))
                || (action == "save" && !RenderStudio.CanSave(row)) || (action == "forget" && !RenderStudio.CanForget(row))) return;
            if (action == "forget" && (MessageBox.Show(this,
                "Remove this job and its result from Gateway? Saved copies in Documents will stay on this PC.",
                "Remove job", MessageBoxButton.YesNo, MessageBoxImage.Question, MessageBoxResult.No) != MessageBoxResult.Yes || !Active())) return;
            JsonObject response;
            try { response = await Call("gateway-3d-studio", new JsonObject { ["action"] = action, ["id"] = row.Text("id") }); }
            catch
            {
                if (Active()) await LoadJobs();
                throw;
            }
            if (!Active()) return;
            if (action == "save" && response.Text("path", "") is { Length: > 0 } path)
            {
                savedPath.Text = path;
                savedModel = RenderStudio.CanSuggestModel(row, path) ? path : null;
                PresentNextSteps();
                saved.Visibility = Visibility.Visible;
                preview.Children.Clear();
                if (row.Text("operation") is "render" or "turntable")
                {
                    using var lifetime = new CancellationTokenSource();
                    decoding = lifetime;
                    preview.Children.Add(Ui.Text("Preparing preview…", 14, "MutedBrush"));
                    saved.BringIntoView();
                    try
                    {
                        var images = await Task.Run(() => SavedFrames(row, path, lifetime.Token));
                        if (!Active()) return;
                        preview.Children.Clear();
                        preview.Children.Add(BuildSavedPreview(images));
                    }
                    catch (Exception error) when (error is IOException or InvalidDataException or UnauthorizedAccessException
                        or NotSupportedException or ArgumentException or FormatException or OperationCanceledException
                        or InvalidOperationException or System.Runtime.InteropServices.COMException)
                    {
                        if (!Active()) return;
                        preview.Children.Clear();
                        preview.Children.Add(Ui.Text("Saved. Preview unavailable for this copy.", 14, "MutedBrush"));
                    }
                    finally { decoding = null; }
                }
                if (!Active()) return;
                saved.BringIntoView();
            }
            statusLine.Text = action switch
            {
                "save" when response.Text("path", "").Length > 0 => $"Saved a copy of job {row.Text("id")[..8]}.",
                "forget" when response.Flag("forgotten") => "Job removed.",
                "cancel" when response.Text("id") == row.Text("id") => response.Text("message"),
                _ => "Could not confirm this action. Check the job before trying again."
            };
            await LoadJobs();
        });
        downloads.Children.Add(MeshDownloadsPanel(view, Refresh, request => Call("gateway-3d-studio", request)));
        Adjust();
        Run(Refresh);
    }

    private static BitmapImage[] SavedFrames(JsonObject job, string path, CancellationToken cancellation)
    {
        // Only this job's saved local output is eligible for an inline preview.
        var turntable = job.Text("operation") == "turntable";
        if (!RenderStudio.MatchesSavedPath(job, path, turntable ? "turntable.zip" : "preview.png") ||
            File.GetAttributes(RenderStudio.SavedFolder).HasFlag(FileAttributes.ReparsePoint) ||
            File.GetAttributes(path).HasFlag(FileAttributes.ReparsePoint))
            throw new InvalidDataException();
        using var input = File.OpenRead(path);
        if (turntable) return RenderStudio.ReadTurntable(job, input, DecodePreview, cancellation);
        if (input.Length is <= 0 or > 32 * 1048576 || input.Length != job.Array("artifacts")[0].Number("bytes"))
            throw new InvalidDataException();
        var bytes = new byte[(int)input.Length];
        input.ReadExactly(bytes);
        if (!RenderStudio.MatchesPreview(job, bytes)) throw new InvalidDataException();
        using var source = new MemoryStream(bytes, writable: false);
        return [DecodePreview(source, 512)];
    }

    private static BitmapImage DecodePreview(Stream source, int width)
    {
        var bitmap = new BitmapImage();
        bitmap.BeginInit();
        bitmap.CacheOption = BitmapCacheOption.OnLoad;
        bitmap.DecodePixelWidth = width;
        bitmap.StreamSource = source;
        bitmap.EndInit();
        bitmap.Freeze();
        return bitmap;
    }
}
