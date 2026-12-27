using System.Text.Json.Nodes;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using Gateway.Desktop.Core;
using Microsoft.Win32;

namespace Gateway.Desktop;

public partial class MainWindow
{
    private void BuildMeshStudio()
    {
        var view = epoch;
        bool Active() => !closed && view == epoch;
        bool busy = false;
        var statusLine = Ui.Text("Checking the local 3D engines…", 15, "PrimaryBrush", true);
        AutomationProperties.SetLiveSetting(statusLine, AutomationLiveSetting.Polite);
        var hardware = Ui.Text("", 14, "MutedBrush");
        var tools = Ui.Column(Ui.Text("3D Studio   ·   Alpha", 24, bold: true),
            Ui.Text("Generate a model from a PNG with TRELLIS.2 in local ComfyUI. Open a GLB for rendering or conversion with Blender on this PC. No cloud fallback.", 15),
            hardware, statusLine);
        page.Children.Add(Ui.Card(tools, true));
        var settings = new StackPanel();
        var labels = new Dictionary<string, string> {
            ["generate"] = "PNG → textured GLB", ["smoke"] = "GPU test · sample mug",
            ["render"] = "Render a PNG", ["turntable"] = "Turntable · PNG frames in ZIP",
            ["lod"] = "Reduce triangles", ["remesh"] = "Retopologize", ["bake"] = "UV unwrap and bake",
            ["obj"] = "OBJ + materials in ZIP", ["fbx"] = "FBX", ["blend"] = "Blender project", ["stl"] = "STL",
            ["3mf"] = "3MF", ["usdz"] = "USDZ"
        };
        var operation = Ui.Select(settings, "Tool", labels.Values);
        var faces = Ui.Select(settings, "Target faces", ["3000", "10000", "20000", "50000", "100000"], "20000");
        var size = Ui.Select(settings, "Texture or output size", ["512", "1024", "2048"], "1024");
        var device = Ui.Select(settings, "Cycles device", ["auto", "cpu", "gpu"]);
        var frames = Ui.Select(settings, "Turntable frames", ["8", "16", "24", "48"], "24");
        var jobs = new ListBox { MinHeight = 100, MaxHeight = 260 };
        var supported = new HashSet<string>();
        Button submit = null!;
        submit = Ui.Button("Choose file and run locally", () => Run(Submit), true);
        string Operation() => labels.FirstOrDefault(p => p.Value == operation.SelectedItem as string).Key ?? "";
        void Enable()
        {
            var op = Operation();
            faces.IsEnabled = op is "generate" or "lod" or "remesh";
            size.IsEnabled = op is "generate" or "render" or "turntable" or "bake";
            device.IsEnabled = op is "render" or "turntable";
            frames.IsEnabled = op == "turntable";
            var label = op == "smoke" ? "Run local GPU test" : "Choose file and run locally";
            submit.Content = label;
            AutomationProperties.SetName(submit, label);
            submit.IsEnabled = !busy && supported.Contains(op);
        }
        operation.SelectionChanged += (_, _) => Enable();
        settings.Children.Add(Ui.Actions(submit, Ui.Button("Refresh engines and jobs", () => Run(Refresh))));
        settings.Children.Add(Ui.Text("Install Blender 4.3+ on this PC or set NEXUS_BLENDER to its full path. For generation, run ComfyUI on 127.0.0.1:8188 with the native TRELLIS.2 INT8 workflow weights. Turntables are capped at 1024 px. Check scale and geometry before printing.", 14, "MutedBrush"));
        page.Children.Add(Ui.Card(settings));
        AutomationProperties.SetName(jobs, "3D Studio jobs on this PC");
        page.Children.Add(Ui.Card(Ui.Column(Ui.Text("Local jobs", 18, bold: true), jobs,
            Ui.Actions(Ui.Button("Save selected result", () => Run(() => Selected("save")), true),
                Ui.Button("Cancel selected job", () => Run(() => Selected("cancel")))),
            Ui.Text("Results are kept for 24 hours. Save a copy to Documents / NexusAI-3D.", 14, "MutedBrush"))));

        async Task LoadJobs(string? focus = null)
        {
            var data = await Call("gateway-3d-studio", new JsonObject { ["action"] = "jobs" });
            if (!Active()) return;
            var items = data["jobs"] as JsonArray ?? new JsonArray();
            focus ??= Ui.Selected(jobs)?.Text("id");
            foreach (var item in items.OfType<JsonObject>())
            {
                var id = item.Text("id");
                item["title"] = labels.GetValueOrDefault(item.Text("operation"), "3D") + "   ·   " + id[..Math.Min(8, id.Length)];
                item["detail"] = item.Text("message");
            }
            Ui.Rows(jobs, items);
            jobs.SelectedItem = jobs.Items.OfType<ListBoxItem>().FirstOrDefault(i => (i.Tag as JsonObject)?.Text("id") == focus);
        }

        async Task Execute(Func<Task> work)
        {
            if (busy || !Active()) return;
            busy = true;
            Enable();
            try { await work(); }
            catch (Exception e) { if (Active()) statusLine.Text = e.Message; }
            finally { busy = false; if (Active()) Enable(); }
        }

        Task Refresh() => Execute(async () => {
            supported.Clear();
            var models = await Call("gateway-3d-studio", new JsonObject { ["action"] = "models" });
            if (!Active()) return;
            foreach (var item in models["operations"] as JsonArray ?? new JsonArray())
                if (item is not null && labels.ContainsKey(item.ToString())) supported.Add(item.ToString());
            operation.ItemsSource = labels.Where(p => supported.Contains(p.Key)).Select(p => p.Value).ToArray();
            operation.SelectedIndex = supported.Count > 0 ? 0 : -1;
            hardware.Text = string.Join("  ·  ", (models["models"] as JsonArray ?? new JsonArray()).OfType<JsonObject>()
                .Select(item => item.Text("id") + "   " + item.Text("message", item.Flag("ready") ? "Ready" : "Unavailable")));
            statusLine.Text = supported.Count > 0 ? "Choose a tool to begin." : "Start Gateway and check the local engine installation.";
            await LoadJobs();
        });

        Task Submit() => Execute(async () => {
            var op = Operation();
            if (!supported.Contains(op)) return;
            if (op == "smoke")
            {
                var approved = MessageBox.Show(this,
                    "Generate a textured sample mug on this PC using ComfyUI? This may take several minutes and uses GPU memory. No personal file is needed. A new test resets the previous result until it passes.",
                    "Run local GPU test", MessageBoxButton.OKCancel, MessageBoxImage.Information, MessageBoxResult.Cancel);
                if (approved != MessageBoxResult.OK || !Active()) return;
                var testId = Guid.NewGuid().ToString("D");
                await Call("gateway-3d-studio", new JsonObject { ["action"] = "submit", ["id"] = testId, ["operation"] = op });
                if (!Active()) return;
                supported.Remove("generate");
                statusLine.Text = "GPU test queued. Refresh engines and jobs to check progress and enable generation when it passes.";
                await LoadJobs(testId);
                return;
            }
            var picker = new OpenFileDialog { CheckFileExists = true, Multiselect = false,
                Filter = op == "generate" ? "Reference PNG|*.png" : "Binary glTF|*.glb" };
            if (picker.ShowDialog(this) != true || !Active()) return;
            int edge = int.Parse((string)size.SelectedItem);
            int count = int.Parse((string)faces.SelectedItem);
            var options = new JsonObject();
            if (op is "lod" or "remesh") options["targetTriangles"] = count;
            if (op == "bake") options["size"] = edge;
            if (op is "render" or "turntable")
            {
                options["device"] = (string)device.SelectedItem;
                options["size"] = op == "turntable" ? Math.Min(1024, edge) : edge;
                options["samples"] = 16;
                if (op == "turntable") options["frames"] = int.Parse((string)frames.SelectedItem);
            }
            var id = Guid.NewGuid().ToString("D");
            var args = new JsonObject { ["action"] = "submit", ["id"] = id, ["operation"] = op,
                ["path"] = picker.FileName, ["options"] = options };
            if (op == "generate") { args["faces"] = count; args["texture_size"] = edge; args["seed"] = 42; }
            statusLine.Text = "Submitting " + id[..8] + " locally…";
            var response = await Call("gateway-3d-studio", args);
            if (!Active()) return;
            statusLine.Text = response.Text("status") + " · " + id[..8] + " · Refresh to check progress.";
            await LoadJobs(id);
        });

        Task Selected(string action) => Execute(async () => {
            var row = Ui.Selected(jobs);
            if (row is null) { statusLine.Text = "Select a job first."; return; }
            if (action == "save" && row.Text("status") != "completed") { statusLine.Text = "Wait for the job to complete."; return; }
            var response = await Call("gateway-3d-studio", new JsonObject { ["action"] = action, ["id"] = row.Text("id") });
            if (!Active()) return;
            statusLine.Text = action == "save" ? "Saved to " + response.Text("path") : response.Text("status");
            await LoadJobs();
        });
        Enable();
        Run(Refresh);
    }
}
