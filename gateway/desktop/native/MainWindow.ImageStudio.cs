using System.Text.Json.Nodes;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using Gateway.Desktop.Core;

namespace Gateway.Desktop;

public partial class MainWindow
{
    private bool imageSetupBusy;

    private void BuildImageStudio()
    {
        int viewEpoch = epoch;
        bool Active() => !closed && epoch == viewEpoch;
        var statusText = Ui.Text("Checking this PC…", 16, "PrimaryBrush", true);
        AutomationProperties.SetLiveSetting(statusText, AutomationLiveSetting.Polite);
        var details = Ui.Text("", 15, "MutedBrush");
        var activity = new ProgressBar { IsIndeterminate = true, Height = 5, Visibility = Visibility.Collapsed };
        AutomationProperties.SetName(activity, "Image Studio setup");
        var header = Ui.Column(Ui.Text("LOCAL RENDERING  ·  " + Environment.MachineName, 13, "PrimaryBrush", true),
            Ui.Text("Image Studio 2.0", 25, bold: true), statusText, details, activity);
        page.Children.Add(Ui.Card(header, true));
        var options = new StackPanel();
        Button installed = null!;
        installed = Ui.Button("Start installed renderer", () => Run(() => Change("managed")), true);
        installed.Visibility = Visibility.Collapsed;
        options.Children.Add(Ui.Card(Ui.Column(Ui.Text("Render on an NVIDIA GPU", 20, bold: true),
            Ui.Text("Install ComfyUI and FLUX.2 Klein 4B for new photos and reference edits. Allow 26 GB of free space. Gateway starts the local renderer automatically while enabled.", 15, "MutedBrush"),
            Ui.Actions(Ui.Button("Install and enable · 14 GB", () => Run(() => Change("install")), true), installed))));
        options.Children.Add(Ui.Card(Ui.Column(Ui.Text("Use an existing ComfyUI installation", 20, bold: true),
            Ui.Text("Connect to ComfyUI on this PC at port 8188. Add a compatible Stable Diffusion checkpoint for masked edits. External installations can keep reference files, so private jobs require the managed renderer.", 15, "MutedBrush"),
            Ui.Actions(Ui.Button("Connect local ComfyUI", () => Run(() => Change("external")))))));
        options.Children.Add(Ui.Actions(Ui.Button("Refresh status", () => Run(() => Change("status"))),
            Ui.Button("Turn off", () => Run(() => Change("off")))));
        page.Children.Add(options);
        page.Children.Add(Ui.Text("On Android, select Gateway in Image Studio and choose one of the models listed here. This route never sends your photos to a cloud model.", 15, "MutedBrush"));
        async Task Change(string operation)
        {
            if (!Active()) return;
            if (imageSetupBusy) { statusText.Text = "Setup is running. Refresh status when it finishes."; return; }
            if (operation == "install" && MessageBox.Show(this,
                "Download the verified ComfyUI Windows package from GitHub and FLUX.2 Klein model files from Hugging Face? Gateway will run them on this PC.",
                "Install Image Studio", MessageBoxButton.OKCancel, MessageBoxImage.Question) != MessageBoxResult.OK) return;
            var args = new JsonObject { ["operation"] = operation };
            if (operation != "status") args["confirmed"] = true;
            imageSetupBusy = true;
            options.IsEnabled = false;
            activity.Visibility = Visibility.Visible;
            try
            {
                var result = await bridge.Call("gateway-image-studio", args, (_, note) =>
                {
                    if (Active() && note is JsonObject update) statusText.Text = update.Text("message");
                });
                for (int i = 0; Active() && (operation is "install" or "managed") && result.Text("state") == "waiting" && i < 30; i++)
                {
                    statusText.Text = "Starting the local renderer…";
                    await Task.Delay(2000);
                    if (!Active()) return;
                    result = await Call("gateway-image-studio", new JsonObject { ["operation"] = "status" });
                }
                if (!Active()) return;
                installed.Visibility = result.Flag("installed") ? Visibility.Visible : Visibility.Collapsed;
                statusText.Text = result.Text("message");
                var facts = new List<string>();
                if (result["device"] != null) facts.Add(result.Text("device"));
                if (result["freeVramMiB"] != null) facts.Add($"{result["freeVramMiB"]} MiB VRAM free");
                if (result["models"] is JsonArray models)
                    facts.AddRange(models.Select(item => item?.ToString() ?? ""));
                details.Text = string.Join("  ·  ", facts);
            }
            catch (Exception error) { if (Active()) statusText.Text = error.Message; }
            finally
            {
                imageSetupBusy = false;
                options.IsEnabled = true;
                activity.Visibility = Visibility.Collapsed;
            }
        }
        Run(() => Change("status"));
    }
}
