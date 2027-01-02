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
        var checkFiles = StudioButton("Verify or install FLUX.2 Klein 4B");
        var ming = StudioButton("Download Ming-Image-0.2-Design · 19.3 GB");
        var managed = Ui.Card(Ui.Column(Ui.Text("NVIDIA   /   MANAGED", 12, "PrimaryBrush", true),
            managedTitle, managedDetail, Ui.Actions(start, install, checkFiles), ming));
        bool needsRuntime = false;
        var flux = Ui.Column(Ui.Text("FLUX 3 Image Klein", 19, bold: true));
        var fluxModels = Ui.Select(flux, "Download to the managed renderer", []);
        var fluxDetail = Ui.Text("", 14, "MutedBrush");
        var downloadFlux = StudioButton("Download", true);
        var accessStatus = Ui.Text("", 14, "SecondaryBrush");
        var token = new PasswordBox { MaxLength = 512, Padding = new Thickness(7) };
        AutomationProperties.SetName(token, "Hugging Face read token");
        var access = Ui.Column(
            Ui.Text("Accept the model terms, then create a read token with access to this gated repository. Save it on this PC for downloads from Windows or Android.", 14, "MutedBrush"),
            Ui.Actions(Ui.Button("Review model terms", () => OpenWeb("https://huggingface.co/black-forest-labs/flux-3-image-klein-comfy")),
                Ui.Button("Create read token", () => OpenWeb("https://huggingface.co/settings/tokens/new"))),
            Ui.Text("Hugging Face read token · stored in Windows Credential Manager", 14), token);
        access.Children.Add(Ui.Actions(Ui.Button("Save token", () => Run(() => UpdateAccess(true))),
            Ui.Button("Remove token", () => Run(() => UpdateAccess(false)))));
        access.Children.Add(accessStatus);
        var accessPanel = new Expander { Header = "FLUX 3 access", Content = access };
        flux.Children.Add(fluxDetail);
        flux.Children.Add(Ui.Actions(downloadFlux));
        flux.Children.Add(accessPanel);
        var fluxCard = Ui.Card(flux);
        fluxCard.Visibility = Visibility.Collapsed;
        fluxModels.SelectionChanged += (_, _) =>
        {
            var offer = fluxModels.SelectedItem as RenderStudio.FluxOffer;
            fluxDetail.Text = offer == null ? "" : $"{offer.Memory} · FLUX Kommunity License. Set up FLUX 3 access once before downloading.";
            downloadFlux.Content = needsRuntime ? "Install ComfyUI and FLUX 3" : offer?.Action ?? "Download";
            downloadFlux.IsEnabled = access.IsEnabled && offer?.CanInstall == true;
        };

        async Task UpdateAccess(bool save)
        {
            if (!Active() || !access.IsEnabled) return;
            if (!save && !Confirm("Remove the saved FLUX 3 download token from this PC?")) return;
            var args = new JsonObject { ["operation"] = save ? "save-flux-access" : "forget-flux-access", ["confirmed"] = true };
            if (save) args["token"] = token.Password.Trim();
            token.Clear();
            access.IsEnabled = false;
            downloadFlux.IsEnabled = false;
            try
            {
                var result = await Call("gateway-image-studio", args);
                if (Active()) accessStatus.Text = result.Text("message");
            }
            finally
            {
                args.Remove("token");
                access.IsEnabled = true;
                downloadFlux.IsEnabled = (fluxModels.SelectedItem as RenderStudio.FluxOffer)?.CanInstall == true;
            }
        }
        var existing = StudioButton("Connect ComfyUI");
        var external = Ui.Card(Ui.Column(Ui.Text("COMFYUI   /   PORT 8188", 12, "SecondaryBrush", true),
            Ui.Text("Use your own installation", 19, bold: true),
            Ui.Text("Start ComfyUI on this PC. Add a Stable Diffusion checkpoint for masked edits. This setup may keep reference files, so private jobs need the managed renderer.", 15, "MutedBrush"),
            Ui.Actions(existing)));
        var toolSetup = Ui.Column(
            Ui.Text("Use only trusted services configured for offline use on 127.0.0.1. A service can store inputs. This replaces ComfyUI as the active renderer.", 14, "MutedBrush"));
        var endpoints = new Dictionary<string, (CheckBox Enabled, TextBox Port)>();
        void Endpoint(string key, string title, int defaultPort)
        {
            var row = new StackPanel();
            var enabled = Ui.Toggle(row, title, false);
            var port = Ui.Field(row, title + " port", defaultPort.ToString());
            port.MaxLength = 5;
            port.IsEnabled = false;
            enabled.Checked += (_, _) => port.IsEnabled = true;
            enabled.Unchecked += (_, _) => port.IsEnabled = false;
            endpoints[key] = (enabled, port);
            toolSetup.Children.Add(row);
        }
        Endpoint("rembg", "rembg cutout", 7000);
        Endpoint("withoutbg", "withoutBG cutout", 8000);
        Endpoint("automatic1111", "AUTOMATIC1111 with PNG output", 7860);
        Endpoint("localai", "LocalAI, stable-diffusion.cpp or compatible local image API", 8081);
        var modelId = Ui.Field(toolSetup, "Exact local image model IDs (comma-separated, up to 16)");
        modelId.MaxLength = 4096;
        modelId.IsEnabled = false;
        toolSetup.Children.Add(Ui.Text("Use the image model IDs advertised by your offline local API. For stable-diffusion.cpp, use sd-cpp-local: its compatibility API renders the model loaded by sd-server. Change that model in sd-server, then refresh.", 14, "MutedBrush"));
        endpoints["localai"].Enabled.Checked += (_, _) => modelId.IsEnabled = true;
        endpoints["localai"].Enabled.Unchecked += (_, _) => modelId.IsEnabled = false;
        Endpoint("diffusers", "Hugging Face Diffusers · local GMS server", 8000);
        var pipeline = Ui.Field(toolSetup, "Exact Diffusers pipeline IDs (comma-separated, up to 16)");
        pipeline.MaxLength = 4096;
        pipeline.IsEnabled = false;
        endpoints["diffusers"].Enabled.Checked += (_, _) => pipeline.IsEnabled = true;
        endpoints["diffusers"].Enabled.Unchecked += (_, _) => pipeline.IsEnabled = false;
        var enableTools = StudioButton("Use selected tools", true);
        toolSetup.Children.Add(Ui.Actions(enableTools));
        var toolCard = new Expander { Header = "Other local image tools", Content = toolSetup };
        var choices = Ui.Column(StudioColumns(managed, external), fluxCard,
            Ui.Card(Ui.Column(Ui.Text("For 2× upscaling, install RealESRGAN_x2plus.pth in the ComfyUI models/upscale_models folder, then refresh.", 14, "MutedBrush"),
                toolCard)));
        enableTools.Click += (_, _) => Run(() => Change("tools"));
        refresh.Click += (_, _) => Run(() => Change("status"));
        off.Click += (_, _) => Run(() => Change("off"));
        install.Click += (_, _) => Run(() => Change("install"));
        start.Click += (_, _) => Run(() => Change("managed"));
        checkFiles.Click += (_, _) => Run(() => Change("install"));
        downloadFlux.Click += (_, _) => Run(() => Change(needsRuntime ? "setup-flux" : "install-flux"));
        ming.Click += (_, _) => Run(() => Change("install-ming"));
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
                "ready" when mode == "tools" && names.Length > 0 => "Local tools ready",
                "waiting" when mode == "tools" => "Start the selected tools",
                "ready" when names.Length > 0 => mode == "managed" ? "Managed renderer ready" : "ComfyUI connected",
                "waiting" => "Waiting for ComfyUI",
                "empty" => "Add a model to start rendering",
                "incompatible" => "Update the local renderer",
                "off" => "Choose your renderer",
                _ => "Renderer status unavailable"
            };
            details.Text = state == "off" ? "Create and edit images from Nexus AI on this PC. Photos stay on the local route."
                : state == "ready" && names.Length == 0 ? "Refresh to check for compatible models."
                : result.Text("message", "Check the renderer and refresh.");
            if (!result.Flag("fluxInstallFailed") && RenderStudio.WatchRenderer(result))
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
            ming.Visibility = installed ? Visibility.Visible : Visibility.Collapsed;
            needsRuntime = !installed;
            if (result.Flag("fluxInstallFailed"))
            {
                headline.Text = "FLUX 3 download needs attention";
                details.Text = result.Text("message");
                accessPanel.IsExpanded = true;
            }
            var previous = (fluxModels.SelectedItem as RenderStudio.FluxOffer)?.Id;
            var offers = RenderStudio.FluxOffers(result);
            fluxModels.ItemsSource = offers;
            fluxModels.SelectedItem = offers.FirstOrDefault(item => item.Id == previous) ?? offers.FirstOrDefault();
            fluxCard.Visibility = offers.Length > 0 ? Visibility.Visible : Visibility.Collapsed;
            existing.IsEnabled = mode != "external";
            if (mode == "tools")
            {
                var tools = result.Object("tools");
                foreach (var (key, entry) in endpoints)
                {
                    entry.Enabled.IsChecked = tools.ContainsKey(key);
                    if (entry.Enabled.IsChecked == true) entry.Port.Text = tools.Text(key);
                }
                modelId.Text = ImageModelSelection.Read(tools);
                pipeline.Text = ImageModelSelection.Read(tools, pipelines: true);
            }
            managedTitle.Text = installed ? "Manage local files" : "Install a local renderer";
            managedDetail.Text = installed
                ? "ComfyUI starts automatically when enabled. Choose FLUX 3 below or add the FLUX.2 starter model."
                : "Install ComfyUI with FLUX.2 Klein 4B (26 GB free), or choose a FLUX 3 model below for a direct setup.";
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
            var args = new JsonObject { ["operation"] = operation };
            if (operation != "status") args["confirmed"] = true;
            if (operation == "tools")
            {
                var tools = new JsonObject();
                foreach (var (key, entry) in endpoints)
                {
                    if (entry.Enabled.IsChecked != true) continue;
                    if (!int.TryParse(entry.Port.Text, out int port) || port < 1024 || port > 65535)
                    {
                        details.Text = "Choose ports from 1024 to 65535.";
                        entry.Port.Focus();
                        return;
                    }
                    tools[key] = port;
                }
                if (tools.Count == 0)
                {
                    details.Text = "Select at least one local tool.";
                    return;
                }
                foreach (var (key, field) in new[] { ("localai", modelId), ("diffusers", pipeline) })
                {
                    if (!tools.ContainsKey(key)) continue;
                    try { ImageModelSelection.Write(tools, field.Text, pipelines: key == "diffusers"); }
                    catch (InvalidOperationException error)
                    {
                        details.Text = error.Message;
                if (operation is "install-flux" or "setup-flux") accessPanel.IsExpanded = true;
                        field.Focus();
                        return;
                    }
                }
                if (MessageBox.Show(this, "Allow the selected services on this PC to process prompts or photos from connected devices? Check that each service runs locally with no paid or external fallback.",
                    "Use local image tools", MessageBoxButton.OKCancel, MessageBoxImage.Question, MessageBoxResult.Cancel) != MessageBoxResult.OK) return;
                args["tools"] = tools;
            }
            if (operation == "install" && MessageBox.Show(this,
                "Download and verify ComfyUI from GitHub and FLUX.2 Klein model files from Hugging Face? This needs up to 14 GB of downloads and 26 GB of free space. Gateway will start the renderer on this PC.",
                "Install Image Studio", MessageBoxButton.OKCancel, MessageBoxImage.Question, MessageBoxResult.Cancel) != MessageBoxResult.OK) return;
            if (operation is "install-flux" or "setup-flux")
            {
                if (fluxModels.SelectedItem is not RenderStudio.FluxOffer { CanInstall: true } offer) return;
                var setup = needsRuntime ? " This also installs and starts ComfyUI for NVIDIA from GitHub (2.1 GB). Allow 46 GB free for setup." : "";
                if (MessageBox.Show(this,
                    $"Download and verify {offer.Name} on this PC? The full bundle is {offer.Size} GB. Matching files are reused. {offer.Memory}. The FLUX Kommunity License applies.{setup}",
                    "Install FLUX 3 Image Klein", MessageBoxButton.OKCancel, MessageBoxImage.Question, MessageBoxResult.Cancel) != MessageBoxResult.OK) return;
                args["model"] = offer.Id;
            }
            if (operation == "install-ming" && MessageBox.Show(this,
                "Download and verify 19.3 GB of Ming model files? Allow at least 22 GB free space. Recent Ming-compatible ComfyUI and memory offloading may be required.",
                "Download Ming Image", MessageBoxButton.OKCancel, MessageBoxImage.Question, MessageBoxResult.Cancel) != MessageBoxResult.OK) return;
            if (!Active()) return;
            watch.Stop();
            revision++;
            remaining = 30;
            choices.IsEnabled = controls.IsEnabled = false;
            models.Visibility = off.Visibility = hardware.Visibility = Visibility.Collapsed;
            headline.Text = operation switch
            {
                "install" => "Preparing the local renderer…",
                "install-flux" or "setup-flux" => "Preparing FLUX 3 Image Klein…",
                "install-ming" => "Downloading Ming Image…",
                "external" => "Connecting to ComfyUI…",
                "tools" => "Checking local tools…",
                "managed" => "Starting the managed renderer…",
                "off" => "Turning off rendering…",
                _ => "Checking this PC…"
            };
            details.Text = "";
            meter.IsIndeterminate = !ReducedMotion;
            meter.Visibility = ReducedMotion ? Visibility.Collapsed : Visibility.Visible;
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
                if (operation is "install-flux" or "setup-flux") accessPanel.IsExpanded = true;
                off.Visibility = Visibility.Visible;
                choices.Visibility = Visibility.Visible;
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
