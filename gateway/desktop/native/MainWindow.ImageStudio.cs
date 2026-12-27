using System.Text.Json.Nodes;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Threading;
using Gateway.Desktop.Core;

namespace Gateway.Desktop;

public partial class MainWindow
{
    // Navigating away must not start a second installation or orphan its receipt.
    private Task<JsonObject>? imageSetupWork;

    private void BuildImageStudio()
    {
        int viewEpoch = epoch, revision = 0, remaining = 0;
        var watch = new DispatcherTimer { Interval = TimeSpan.FromSeconds(4) };
        bool Active() => !closed && epoch == viewEpoch;
        var headline = Ui.Text("Checking this PC…", 24, bold: true);
        var details = Ui.Text("", 15, "MutedBrush");
        var hardware = Ui.Text("", 14, "SecondaryBrush", true);
        var meter = StudioMeter("Image Studio setup");
        var refresh = StudioButton("Refresh status");
        var off = StudioButton("Turn off");
        var controls = Ui.Actions(refresh, off);
        page.Children.Add(StudioHeader(false, headline, Ui.Column(details, hardware, meter, controls)));

        var models = new StackPanel { Visibility = Visibility.Collapsed };
        page.Children.Add(models);
        var managedTitle = Ui.Text("Install a local renderer", 19, bold: true);
        var managedDetail = Ui.Text("", 15, "MutedBrush");
        var install = StudioButton("Install and enable · 14 GB", true);
        var start = StudioButton("Start installed renderer", true);
        var checkFiles = StudioButton("Verify and install missing files");
        var managed = Ui.Card(Ui.Column(Ui.Text("NVIDIA   /   MANAGED", 12, "PrimaryBrush", true),
            managedTitle, managedDetail, Ui.Actions(start, install, checkFiles)));
        var existing = StudioButton("Connect ComfyUI");
        var external = Ui.Card(Ui.Column(Ui.Text("COMFYUI   /   PORT 8188", 12, "SecondaryBrush", true),
            Ui.Text("Use your own installation", 19, bold: true),
            Ui.Text("Start ComfyUI on this PC. Add a Stable Diffusion checkpoint for masked edits. This setup may keep reference files, so private jobs need the managed renderer.", 15, "MutedBrush"),
            Ui.Actions(existing)));
        var choices = StudioColumns(managed, external);
        refresh.Click += (_, _) => Run(() => Change("status"));
        off.Click += (_, _) => Run(() => Change("off"));
        install.Click += (_, _) => Run(() => Change("install"));
        start.Click += (_, _) => Run(() => Change("managed"));
        checkFiles.Click += (_, _) => Run(() => Change("install"));
        existing.Click += (_, _) => Run(() => Change("external"));
        choices.Visibility = Visibility.Collapsed;
        page.Children.Add(choices);
        watch.Tick += (_, _) => Run(Observe);
        controls.Unloaded += (_, _) => watch.Stop();

        // Check readiness while the page is visible, including after navigating
        // back to an in-flight install. Never repeat setup or block Turn off.
        async Task Observe()
        {
            if (!Active()) { watch.Stop(); return; }
            if (!IsVisible || WindowState == WindowState.Minimized) return;
            watch.Stop();
            int stamp = revision;
            remaining--;
            try
            {
                var status = await Call("gateway-image-studio", new JsonObject { ["operation"] = "status" });
                if (Active() && stamp == revision) Show(status);
            }
            catch (Exception)
            {
                if (Active() && stamp == revision) details.Text = "Status checks paused. Refresh to reconnect.";
            }
        }

        void Show(JsonObject result)
        {
            var state = result.Text("state");
            var mode = result.Text("mode");
            bool installed = result.Flag("installed");
            string[] names = RenderStudio.ImageModels(result);
            headline.Text = state switch
            {
                "ready" when names.Length > 0 => mode == "managed" ? "Managed renderer ready" : "ComfyUI connected",
                "waiting" => "Waiting for ComfyUI",
                "empty" => "Add a model to start rendering",
                "off" => "Choose your renderer",
                _ => "Renderer status unavailable"
            };
            details.Text = state == "off" ? "Create and edit images from Nexus AI on this PC. Photos stay on the local route."
                : state == "ready" && names.Length == 0 ? "Refresh to check for compatible models."
                : result.Text("message", "Check the renderer and refresh.");
            if (RenderStudio.WatchRenderer(result))
            {
                if (remaining > 0)
                {
                    details.Text += " Checking automatically…";
                    watch.Start();
                }
                else details.Text += " Refresh status to check again.";
            }
            hardware.Text = RenderStudio.Hardware(result);
            hardware.Visibility = hardware.Text.Length > 0 ? Visibility.Visible : Visibility.Collapsed;
            off.Visibility = state == "off" ? Visibility.Collapsed : Visibility.Visible;
            start.Visibility = installed && mode != "managed" ? Visibility.Visible : Visibility.Collapsed;
            install.Visibility = installed ? Visibility.Collapsed : Visibility.Visible;
            checkFiles.Visibility = installed ? Visibility.Visible : Visibility.Collapsed;
            existing.IsEnabled = mode != "external";
            managedTitle.Text = installed ? "Manage local files" : "Install a local renderer";
            managedDetail.Text = "Gateway runs ComfyUI and FLUX.2 Klein 4B for image creation and reference edits. " +
                (installed ? "It starts automatically when enabled." : "Allow 26 GB of free space.");
            choices.Visibility = Visibility.Visible;
            models.Children.Clear();
            if (names.Length > 0)
            {
                var list = new ListBox { MaxHeight = 178, ItemsSource = names };
                AutomationProperties.SetName(list, "Available image models on this PC");
                models.Children.Add(Ui.Card(Ui.Column(
                    Ui.Text(names.Length == 1 ? "1 image model" : $"{names.Length} image models", 19, bold: true),
                    Ui.Text("On your phone, open Image Studio in Nexus AI. Choose Gateway and select a model from this list.", 15, "MutedBrush"),
                    list, Ui.Actions(Ui.Button("Manage phones", () => Navigate("Devices"))))));
            }
            models.Visibility = names.Length > 0 ? Visibility.Visible : Visibility.Collapsed;
        }

        async Task Change(string operation)
        {
            if (!Active() || !controls.IsEnabled) return;
            if (operation == "install" && MessageBox.Show(this,
                "Download and verify ComfyUI from GitHub and FLUX.2 Klein model files from Hugging Face? This needs up to 14 GB of downloads and 26 GB of free space. Gateway will start the renderer on this PC.",
                "Install Image Studio", MessageBoxButton.OKCancel, MessageBoxImage.Question, MessageBoxResult.Cancel) != MessageBoxResult.OK) return;
            if (!Active()) return;
            watch.Stop();
            revision++;
            remaining = 30;
            choices.IsEnabled = controls.IsEnabled = false;
            models.Visibility = off.Visibility = hardware.Visibility = Visibility.Collapsed;
            headline.Text = operation switch
            {
                "install" => "Preparing the local renderer…",
                "external" => "Connecting to ComfyUI…",
                "managed" => "Starting the managed renderer…",
                "off" => "Turning off rendering…",
                _ => "Checking this PC…"
            };
            details.Text = "";
            meter.IsIndeterminate = !ReducedMotion;
            meter.Visibility = ReducedMotion ? Visibility.Collapsed : Visibility.Visible;
            var args = new JsonObject { ["operation"] = operation };
            if (operation != "status") args["confirmed"] = true;
            var work = imageSetupWork;
            try
            {
                if (work is not null) details.Text = "Waiting for the current setup to finish…";
                else
                    work = imageSetupWork = bridge.Call("gateway-image-studio", args, (_, note) =>
                    {
                        if (Active() && note is JsonObject update) details.Text = update.Text("message");
                    });
                var result = await work;
                if (Active()) Show(result);
            }
            catch (Exception error)
            {
                if (!Active()) return;
                headline.Text = "Refresh to check the renderer";
                details.Text = error.Message;
                off.Visibility = Visibility.Visible;
                choices.Visibility = Visibility.Collapsed;
            }
            finally
            {
                if (imageSetupWork == work) imageSetupWork = null;
                choices.IsEnabled = controls.IsEnabled = true;
                meter.IsIndeterminate = false;
                meter.Visibility = Visibility.Collapsed;
            }
        }
        Run(() => Change("status"));
    }
}
