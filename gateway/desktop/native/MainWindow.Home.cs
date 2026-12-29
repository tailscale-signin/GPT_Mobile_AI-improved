using System.Text.Json.Nodes;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using Gateway.Desktop.Core;

namespace Gateway.Desktop;

public partial class MainWindow
{
    private (string State, string Title, string Guidance) RuntimeStatus()
    {
        var manager = snapshot.Object("manager");
        bool current = snapshot.Flag("managerFresh");
        string state = current ? manager.Text("state", "unknown") : "unknown";
        string title = state switch
        {
            "running" => "Gateway is running",
            "starting" or "restarting" => "Starting Gateway",
            "recovering" => "Gateway needs attention",
            "stopped" => "Gateway is stopped",
            "rollback" => "Gateway update rolled back",
            _ => "Gateway status unavailable"
        };
        string cause = manager.Text("recoveryCause", "");
        string guidance = state == "recovering" ? cause switch
        {
            "RUNTIME_PORT_IN_USE" => "The configured port is in use. Check Connection settings or close the other listener.",
            "RUNTIME_FILES_UNAVAILABLE" => "Gateway could not access its installed files. Check installation permissions.",
            "RUNTIME_PACKAGE_INVALID" => "The installed package could not be verified. Repair or update Gateway.",
            "RUNTIME_STARTUP_TIMEOUT" => "The runtime did not confirm startup. Open Diagnostics for details.",
            "RUNTIME_CONTROL_UNREACHABLE" => "The local runtime did not answer. Check Diagnostics and the Gateway log.",
            "RUNTIME_JOURNAL_UNAVAILABLE" => "The job journal is busy or unavailable. Recovery will retry without changing stored jobs.",
            "RUNTIME_PROTOCOL_MISMATCH" => "The runtime and supervisor versions do not match. Repair or update Gateway.",
            "RUNTIME_ADMISSION_UNCONFIRMED" => "The existing runtime has not confirmed it can accept work. Retrying checks the same process without replacing it.",
            _ => "The supervisor is retrying startup. Open Diagnostics if recovery continues."
        } : GatewayHomePresentation.From(snapshot).Guidance;
        return (state, title, guidance);
    }

    private bool runtimeChange;

    private async Task ChangeRuntime(string expected, string operation)
    {
        if (runtimeChange || expected != RuntimeStatus().State) return;
        if (operation == "start" && !GatewayHomePresentation.From(snapshot).CanStart) return;
        if (operation == "stop" && !Confirm("Pause Gateway? Gateway will keep running if there are active jobs.")) return;
        if (expected != RuntimeStatus().State) return;
        runtimeChange = true;
        try
        {
            RefreshOverview();
            if (operation == "start") await Call("runtime-start");
            else await Call("runtime-control", new JsonObject { ["action"] = operation });
            await RefreshSnapshot();
        }
        finally { runtimeChange = false; RefreshOverview(); }
    }

    private void BuildOverview()
    {
        var title = Ui.Text("", 30, bold: true);
        var guidance = Ui.Text("", 15, "MutedBrush");
        var detail = Ui.Text("", 13, "SecondaryBrush");
        var primary = Ui.Button("Open chat", () => Navigate("Chat"), true);
        var pair = Ui.Button("Pair phone", () => Navigate("Connect phone"));
        var guide = Ui.Button("Guided setup", () => { setupStep = 0; Navigate("Setup"); });
        var recovery = Ui.Actions(Ui.Button("Refresh status", () => Run(RefreshSnapshot)),
            Ui.Button("Connection settings", () => Navigate("Settings/Connection")),
            Ui.Button("Diagnostics", () => Navigate("Diagnostics")));
        var start = Ui.Button("Start Gateway", () => Run(() => ChangeRuntime(RuntimeStatus().State, "start")), true);
        var pause = Ui.Button("Pause Gateway", () => Run(() => ChangeRuntime("running", "stop")));
        var retry = Ui.Button("Retry now", () => Run(() => ChangeRuntime("recovering", "retry-startup")), true);
        var hero = Ui.Column(Ui.Text(Environment.MachineName, 13, "PrimaryBrush", true), title, guidance, detail,
            Ui.Actions(primary, start, retry, pair, guide, pause), recovery);
        page.Children.Add(IllustratedHeader(hero));

        var shortcuts = new UniformGrid { Columns = 3, Margin = new Thickness(0, 0, -10, 4) };
        shortcuts.SizeChanged += (_, _) => shortcuts.Columns = shortcuts.ActualWidth >= 660 ? 3 : 1;
        shortcuts.Children.Add(Shortcut("Marketplace/Image Studio", "\uEB9F", "Image Studio", "Set up local images"));
        shortcuts.Children.Add(Shortcut("Marketplace/3D Studio", "\uE809", "3D Studio", "Build or render a model", true));
        shortcuts.Children.Add(Shortcut("Marketplace/Plugins", "\uE719", "Marketplace", "Browse and install tools"));
        page.Children.Add(shortcuts);

        var readings = new UniformGrid { Columns = 3, Margin = new Thickness(0, 0, -9, 4) };
        readings.SizeChanged += (_, _) => readings.Columns = readings.ActualWidth >= 540 ? 3 : 1;
        page.Children.Add(readings);
        var hardware = Ui.Column();
        var details = new Expander { Header = "CPU, memory and graphics", Content = hardware,
            IsExpanded = preferences.Flag("homeHardware") };
        void SaveHardware(bool value)
        {
            if (!JobHistoryReady) return;
            Run(() => { preferences["homeHardware"] = value; SavePreferences(); return Task.CompletedTask; });
        }
        details.Expanded += (_, _) => SaveHardware(true);
        details.Collapsed += (_, _) => SaveHardware(false);
        page.Children.Add(Ui.Card(details));

        var engine = Ui.Text("", 19, "PrimaryBrush", true);
        var workers = Ui.Text("", 14, "MutedBrush");
        var phones = Ui.Text("", 19, "PrimaryBrush", true);
        var inference = Ui.Text("", 14, "SecondaryBrush");
        Pair(page, Card("AI engine", engine, workers, inference,
                Ui.Actions(Ui.Button("Open AI", () => Navigate("AI center")), Ui.Button("Saved chats", () => Navigate("Saved")))),
            Card("Devices", phones, Ui.Text("Recent activity on this Gateway", 14, "MutedBrush"),
                Ui.Actions(Ui.Button("Manage devices", () => Navigate("Devices")), Ui.Button("Setup guide", () => { setupStep = 0; Navigate("Setup"); }))));
        var queue = new ContentControl { HorizontalContentAlignment = HorizontalAlignment.Stretch };
        page.Children.Add(queue);
        page.Children.Add(Ui.Actions(Ui.Button("Starter packs", () => Navigate("Marketplace/Starter packs")),
            Ui.Button("My plugins", () => Navigate("Marketplace/Installed")),
            Ui.Button("Web & PDF", () => Navigate("Marketplace/Web & PDF")),
            Ui.Button("Diagnostics", () => Navigate("Diagnostics/Overview"))));

        (DateTime, bool)? queueStamp = null;
        JsonNode? lastMetrics = null;
        bool? lastFresh = null;
        updateHome = () =>
        {
            var home = GatewayHomePresentation.From(snapshot);
            var runtime = RuntimeStatus();
            bool running = runtime.State == "running", recovering = runtime.State == "recovering";
            static Visibility Show(bool value) => value ? Visibility.Visible : Visibility.Collapsed;
            title.Text = runtime.Title;
            guidance.Text = runtime.Guidance;
            primary.Visibility = Show(running);
            pair.Visibility = Show(running);
            guide.Visibility = Show(!preferences.Flag("setupComplete"));
            start.Visibility = Show(home.CanStart);
            pause.Visibility = Show(running);
            recovery.Visibility = Show(!running);
            retry.Visibility = Show(recovering);
            start.IsEnabled = pause.IsEnabled = retry.IsEnabled = !runtimeChange;
            var manager = snapshot.Object("manager");
            var parts = new List<string>();
            if (recovering)
            {
                if (manager.Number("recoveryAttempt") is double attempt) parts.Add($"Recovery attempt {attempt:0}");
                if (manager.Number("recoveryRetryAt") is double next && next is > 0 and <= 253402300799)
                    parts.Add("Next retry at " + TimeOf(next));
            }
            if (runtimeChange) parts.Add("Waiting for Gateway…");
            detail.Text = string.Join("   ·   ", parts);
            detail.Visibility = Show(parts.Count > 0);
            engine.Text = home.AiStatus;
            workers.Text = GatewayHomePresentation.WorkerSummary(snapshot);
            phones.Text = home.RecentDevices switch { null => "Waiting for activity", 1 => "1 recent device", _ => $"{home.DeviceLabel} recent devices" };
            inference.Text = RecentInference(snapshot) ?? "";
            inference.Visibility = Show(inference.Text.Length > 0);
            bool fresh = snapshot.Flag("fresh");
            if (fresh != lastFresh || !JsonNode.DeepEquals(lastMetrics, snapshot["measurements"]))
            {
                lastMetrics = snapshot["measurements"];
                lastFresh = fresh;
                DrawHardware(readings, hardware, fresh);
            }
            if (queueStamp != (catalogObserved, catalogOffline) && !queue.IsKeyboardFocusWithin)
            {
                queueStamp = (catalogObserved, catalogOffline);
                queue.Content = QueueSummary();
            }
        };
        RefreshOverview();
    }

    private void DrawHardware(UniformGrid readings, StackPanel hardware, bool fresh)
    {
        var metrics = fresh ? snapshot.Array("measurements").OfType<JsonObject>().TakeLast(24).ToArray() : [];
        var adapters = metrics.LastOrDefault()?.Array("adapters").OfType<JsonObject>().ToArray() ?? [];
        var adapter = adapters.FirstOrDefault()?.Text("name", "") ?? "";
        readings.Children.Clear();
        void Plot(string label, double?[] samples, string unit)
        {
            string reading = samples.LastOrDefault() is double value ? $"{value:0.#}{unit}" : "Unavailable";
            var number = Ui.Text(reading, 21, "PrimaryBrush", true);
            var chart = Trend(samples, label + " history");
            chart.Height = 52;
            var card = Card(label, number, chart);
            AutomationProperties.SetName(card, label + ", " + reading);
            readings.Children.Add(card);
        }
        Plot("CPU", metrics.Select(m => m.Number("cpuPercent")).ToArray(), "%");
        Plot("Memory", metrics.Select(m => m.Number("memoryGiB")).ToArray(), " GiB");
        Plot("GPU", metrics.Select(m => m.Array("adapters").OfType<JsonObject>()
            .FirstOrDefault(a => adapter.Length > 0 && a.Text("name", "") == adapter)?.Number("gpuPercent")).ToArray(), "%");
        hardware.Children.Clear();
        hardware.Children.Add(Ui.Text(fresh && metrics.Length > 0 ? "Latest samples from this PC" : "Waiting for measurements from this PC", 14, "MutedBrush"));
        foreach (var graphics in adapters) hardware.Children.Add(Ui.Text(AdapterMetrics(graphics), 14, "MutedBrush"));
        if (adapters.Length == 0) hardware.Children.Add(Ui.Text("No graphics adapter data reported.", 14, "MutedBrush"));
    }

    private Border QueueSummary()
    {
        var work = Ui.Column(Ui.Text("Execution queue", 19, bold: true));
        if (catalogOffline || catalogObserved == default)
            work.Children.Add(Ui.Text(catalogOffline ? "Showing the last observed queue." : "Waiting for job status.", 14, "MutedBrush"));
        foreach (var (stateKey, label) in new[] { ("running", "Running"), ("queued", "Pending") })
        {
            var rows = jobs.Where(job => job.Kind != "host receipt" && job.State == stateKey).Take(3).ToArray();
            if (rows.Length == 0) continue;
            work.Children.Add(Ui.Text(label, 15, "MutedBrush", true));
            foreach (var row in rows)
            {
                string stage = !catalogOffline && row.QueueStage.Length > 0 ? " · " + row.QueueStage : "";
                work.Children.Add(Ui.Button(row.Title + stage, () => OpenJobs(stateKey, row.Id)));
            }
        }
        if (work.Children.Count == 1)
            work.Children.Add(Ui.Text("No running or pending jobs in the loaded catalog.", 14, "MutedBrush"));
        work.Children.Add(Ui.Actions(Ui.Button("View all jobs", () => Navigate("Jobs/Tasks")),
            Ui.Button("Approvals", () => Navigate("Jobs/Approvals")),
            Ui.Button("Schedules", () => Navigate("Jobs/Schedules"))));
        return Ui.Card(work);
    }
}
