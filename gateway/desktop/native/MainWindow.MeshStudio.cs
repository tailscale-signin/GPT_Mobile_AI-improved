using System.IO;
using System.Text.Json.Nodes;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Documents;
using System.Windows.Media.Animation;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using Gateway.Desktop.Core;
using Microsoft.Win32;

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
        var generator = Ui.Text("TRELLIS.2 · Checking", 13, "SecondaryBrush", true);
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
                Ui.Text("To generate a 3D model from a PNG, run local ComfyUI on port 8188 with the TRELLIS.2 INT8 weights. Run the sample GPU test before choosing a personal photo.", 14, "MutedBrush"))
        };
        var engineDetails = new Expander
        {
            Header = "Engine details", Content = engines, Margin = new Thickness(0, 0, 0, 6)
        };
        page.Children.Add(StudioHeader(true, headline, Ui.Column(badges, hardware, engineDetails, help, Ui.Actions(refresh))));

        RenderStudio.Tool[] available = [];
        var groups = Ui.Actions();
        var settings = Ui.Column(Ui.Text("01    /    WORKSPACE", 12, "PrimaryBrush", true),
            Ui.Text("New local job", 20, bold: true), groups);
        var operation = Ui.Select(settings, "Tool", []);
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
        var route = Ui.Text("", 14, "SecondaryBrush", true);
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
        var format = Ui.Card(Ui.Column(route, hint));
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
        var saved = Ui.Column(Ui.Text("Last saved on this PC", 15, bold: true), preview, savedPath, Ui.Actions(copy));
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
        void Controls()
        {
            var tool = Current();
            bool ready = currentJobs && tool != null && !(smokePending && tool.Group == "Create");
            refresh.IsEnabled = settings.IsEnabled = !busy;
            submit.IsEnabled = ready && !busy;
            jobs.IsEnabled = currentJobs && !busy;
            var row = Ui.Selected(jobs);
            save.IsEnabled = currentJobs && !busy && RenderStudio.CanSave(row);
            cancel.IsEnabled = currentJobs && !busy && RenderStudio.Pending(row);
            forget.IsEnabled = currentJobs && !busy && RenderStudio.CanForget(row) && RenderStudio.Expiry(row) > DateTimeOffset.UtcNow;
        }
        void Adjust()
        {
            var tool = Current();
            faces.Field.Visibility = tool?.UsesFaces == true ? Visibility.Visible : Visibility.Collapsed;
            size.Field.Visibility = tool?.UsesSize == true ? Visibility.Visible : Visibility.Collapsed;
            frames.Field.Visibility = tool?.Id == "turntable" ? Visibility.Visible : Visibility.Collapsed;
            samples.Field.Visibility = device.Field.Visibility = tool?.UsesCycles == true ? Visibility.Visible : Visibility.Collapsed;
            if (tool != null)
            {
                var previous = size.Input.SelectedItem as string;
                size.Input.ItemsSource = tool.Sizes;
                size.Input.SelectedItem = previous != null && tool.Sizes.Contains(previous) ? previous : "1024";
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
                "generate" => "PNG  →  Textured GLB",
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
                "generate" => "Choose a PNG up to 32 MiB. TRELLIS.2 creates a textured GLB on this PC.",
                "turntable" => "Choose an embedded GLB up to 32 MiB. Save the result to play or scrub through the full orbit here.",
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
            foreach (Button button in groups.Children)
            {
                bool selected = (string)button.Content == group;
                button.SetResourceReference(BackgroundProperty, selected ? "PrimaryBrush" : "RaisedBrush");
                button.SetResourceReference(ForegroundProperty, selected ? "PrimaryTextBrush" : "TextBrush");
            }
            operation.ItemsSource = available.Where(tool => tool.Group == group).ToArray();
            if (keep != null && operation.Items.Contains(keep)) operation.SelectedItem = keep;
            else if (operation.Items.Count > 0) operation.SelectedIndex = 0;
            operation.IsEnabled = operation.Items.Count > 0;
            Adjust();
        }

        void EngineBadges()
        {
            bool renders = available.Any(t => t.Group != "Create");
            bool qualified = available.Any(t => t.Id == "generate") && !smokePending;
            blender.Text = renders ? "Blender · Ready" : "Blender · Unavailable";
            generator.Text = smokePending ? "TRELLIS.2 · Testing GPU" : qualified ? "TRELLIS.2 · Ready" :
                available.Any(t => t.Id == "smoke") ? "TRELLIS.2 · Test GPU" : "TRELLIS.2 · Unavailable";
            blender.SetResourceReference(TextBlock.ForegroundProperty, renders ? "PrimaryBrush" : "MutedBrush");
            generator.SetResourceReference(TextBlock.ForegroundProperty, qualified ? "PrimaryBrush" : "MutedBrush");
        }

        void PresentEngines(JsonObject data)
        {
            available = RenderStudio.Available(data);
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
            EngineBadges();
            headline.Text = available.Length switch
            {
                0 => "Set up a 3D engine", 1 => "1 local tool available", _ => $"{available.Length} local tools available"
            };
            engines.Text = string.Join("\n", data.Array("models").OfType<JsonObject>().Select(item =>
                (item.Text("id") == "blender" ? "Blender" : "TRELLIS.2") + "   ·   " + item.Text("message")));
            hardware.Text = RenderStudio.Hardware(data);
            hardware.Visibility = hardware.Text.Length == 0 ? Visibility.Collapsed : Visibility.Visible;
            engineDetails.Visibility = engines.Text.Length == 0 ? Visibility.Collapsed : Visibility.Visible;
            engineDetails.IsExpanded = available.Length == 0;
            help.IsExpanded = available.Length == 0;
        }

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
            generator.Text = "TRELLIS.2 · Checking";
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
                available = [];
                groups.Children.Clear();
                SelectGroup(null);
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
                if (picker.ShowDialog(this) != true || !Active()) return;
                path = picker.FileName;
            }
            var request = tool.Request(path, int.Parse((string)faces.Input.SelectedItem), int.Parse((string)size.Input.SelectedItem),
                (string)device.Input.SelectedItem, int.Parse((string)frames.Input.SelectedItem), int.Parse((string)samples.Input.SelectedItem));
            var id = request.Text("id");
            watch.Submitted = id;
            statusLine.Text = $"Submitting {id[..8]} on this PC…";
            if (tool.Id == "smoke")
            {
                // Retesting invalidates the previous qualification immediately.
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
        Controls();
        Run(Refresh);
    }

    private static BitmapImage[] SavedFrames(JsonObject job, string path, CancellationToken cancellation)
    {
        // Only this job's saved local output is eligible for an inline preview.
        var folder = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Documents", "NexusAI-3D");
        var turntable = job.Text("operation") == "turntable";
        var name = Path.GetFileName(path);
        var suffix = turntable ? "-turntable.zip" : "-preview.png";
        if (!string.Equals(Path.GetDirectoryName(path), folder, StringComparison.OrdinalIgnoreCase) ||
            name.Length != 17 + suffix.Length || !name.StartsWith(job.Text("id")[..8] + "-", StringComparison.OrdinalIgnoreCase) ||
            !name.EndsWith(suffix, StringComparison.OrdinalIgnoreCase) || !name.Substring(9, 8).All(char.IsAsciiHexDigit) ||
            File.GetAttributes(folder).HasFlag(FileAttributes.ReparsePoint) || File.GetAttributes(path).HasFlag(FileAttributes.ReparsePoint))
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
