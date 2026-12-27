using System.Text.Json.Nodes;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Media;
using Gateway.Desktop.Core;

namespace Gateway.Desktop;

public partial class MainWindow
{
    private string? requestedPlugin;

    private void BuildMarketplace()
    {
        if (Section == "Image Studio") { BuildImageStudio(); return; }
        if (Section == "3D Studio") { BuildMeshStudio(); return; }
        if (Section == "Web & PDF") { BuildWebPacks(); return; }
        bool packs = Section == "Starter packs", installed = Section == "Installed";
        int viewEpoch = epoch;
        string? preferred = requestedPlugin;
        requestedPlugin = null;
        PluginCatalog? catalog = null;
        // Keep unsaved input while filtering this view. Never put plugin input in preferences.
        var drafts = new Dictionary<string, string>();
        bool writing = false, rebuilding = false;

        var workspace = new DockPanel();
        var tools = new Grid();
        tools.ColumnDefinitions.Add(new ColumnDefinition());
        tools.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        tools.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        var find = new StackPanel { Margin = new Thickness(0, 0, 10, 0) };
        var query = Ui.Field(find, packs ? "Search packs or included tools" : "Search plugins");
        query.MaxLength = 120;
        tools.Children.Add(find);
        var categories = new StackPanel { Width = 180, Margin = new Thickness(0, 0, 10, 0) };
        var category = Ui.Select(categories, "Category", ["All categories"]);
        Grid.SetColumn(categories, 1);
        if (!packs) tools.Children.Add(categories);

        var message = Ui.Text("Reading plugins on this PC…", 14, "MutedBrush");
        AutomationProperties.SetLiveSetting(message, AutomationLiveSetting.Polite);
        var count = Ui.Text("", 14, "PrimaryBrush", true);
        var header = Ui.Column(tools, count, message);
        DockPanel.SetDock(header, Dock.Top);
        workspace.Children.Add(header);

        var content = new Grid();
        content.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(36, GridUnitType.Star) });
        content.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(64, GridUnitType.Star) });
        var list = new ListBox { Margin = new Thickness(0, 0, 12, 0) };
        AutomationProperties.SetName(list, packs ? "Starter packs" : "Gateway plugins");
        content.Children.Add(list);
        var detail = new StackPanel();
        var scroller = new ScrollViewer { Content = detail, VerticalScrollBarVisibility = ScrollBarVisibility.Auto,
            HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled };
        Grid.SetColumn(scroller, 1);
        content.Children.Add(scroller);
        workspace.Children.Add(content);
        FillWindow(workspace);

        bool Active() => !closed && viewEpoch == epoch;
        void OpenPlugin(string id)
        {
            requestedPlugin = id;
            Navigate("Marketplace/Plugins");
        }

        void ShowDetail()
        {
            detail.Children.Clear();
            scroller.ScrollToTop();
            if (catalog is null) return;
            if ((list.SelectedItem as ListBoxItem)?.Tag is not JsonObject selected)
            {
                if (installed && catalog.Installed == 0)
                    detail.Children.Add(Ui.Card(Ui.Column(Ui.Text("Your first plugin", 22, bold: true),
                        Ui.Text("Choose Quick start to try several tools together, or install them individually.", 15, "MutedBrush"),
                        Ui.Actions(Ui.Button("See starter packs", () => Navigate("Marketplace/Starter packs"), true),
                            Ui.Button("Browse plugins", () => Navigate("Marketplace/Plugins")))), true));
                else
                    detail.Children.Add(Ui.Card(Ui.Column(Ui.Text("No matches", 20, bold: true),
                        Ui.Button("Clear filters", () => { category.SelectedIndex = 0; query.Clear(); query.Focus(); }))));
                return;
            }

            string id = selected.Text("id");
            string name = selected.Text("title");
            var body = Ui.Column(Ui.Text(packs ? "STARTER PACK" : selected.Text("category").ToUpperInvariant(), 13, "PrimaryBrush", true),
                Ui.Text(name, 24, bold: true), Ui.Text(selected.Text("description"), 15, "MutedBrush"));
            detail.Children.Add(Ui.Card(body, true));
            Button Change(string title, string action, bool primary = false)
            {
                var button = Ui.Button(title, () => Run(() => Load(action, id)), primary);
                AutomationProperties.SetName(button, title + " · " + name);
                return button;
            }

            if (packs)
            {
                var members = catalog.Members(selected);
                int missing = members.Count(member => member.Text("state") == "available");
                body.Children.Add(Ui.Text($"{members.Length - missing} of {members.Length} installed", 15, "PrimaryBrush", true));
                if (missing > 0)
                    body.Children.Add(Ui.Actions(Change($"Install {missing} new", "install_pack", true)));
                else
                    body.Children.Add(Ui.Actions(Ui.Button("View installed", () => Navigate("Marketplace/Installed"), true)));
                body.Children.Add(Ui.Text("Disabled tools stay off. Choose a tool to preview its input and controls.", 14, "MutedBrush"));
                var membersPanel = Ui.Column(Ui.Text("Included plugins", 18, bold: true));
                foreach (var plugin in members)
                {
                    var open = Ui.Button(plugin.Text("title") + "   ·   " + StateLabel(plugin), () => OpenPlugin(plugin.Text("id")));
                    open.HorizontalContentAlignment = HorizontalAlignment.Left;
                    membersPanel.Children.Add(open);
                }
                detail.Children.Add(Ui.Card(membersPanel));
                return;
            }

            string state = selected.Text("state");
            bool publicConnection = id.StartsWith("paired.", StringComparison.Ordinal);
            body.Children.Add(state switch
            {
                "available" => Ui.Actions(Change("Install", "install", true)),
                "disabled" => Ui.Actions(Change("Enable", "enable", true), Change("Remove", "remove")),
                _ => Ui.Actions(Change("Disable", "disable"), Change("Remove", "remove"))
            });
            if (publicConnection)
            {
                body.Children.Add(Ui.Text("The example lists operations on this PC. A lookup sends your input to the provider over the internet.", 14, "MutedBrush"));
                if (selected["managed_by"] is not null)
                    body.Children.Add(Ui.Text("Android manages this plugin. Changing its state here ends automatic management.", 14, "PrimaryBrush"));
            }
            else
                body.Children.Add(Ui.Text("Runs on this PC. No download, account or model needed.", 13, "MutedBrush"));
            string example = selected.Text("example", "");
            if (state != "enabled")
            {
                var preview = Editor("Example input", example, 64);
                preview.AcceptsTab = false;
                preview.IsReadOnly = true;
                string guidance = state == "disabled" ? "Enable this plugin to run it."
                    : publicConnection ? "New connections start disabled. Choose Enable after installation to use this plugin."
                    : "Install to try the example or use your own text.";
                detail.Children.Add(Ui.Card(Ui.Column(Ui.Text("Example input", 18, bold: true), preview,
                    Ui.Text(guidance, 14, "MutedBrush"))));
                return;
            }

            var input = Editor("Plugin input", drafts.GetValueOrDefault(id, example), 72);
            input.AcceptsTab = false;
            var result = Editor("Plugin result", "", 84);
            result.IsReadOnly = true;
            result.AcceptsTab = false;
            result.FontFamily = new FontFamily("Consolas");
            var runStatus = Ui.Text("", 14, "MutedBrush");
            AutomationProperties.SetLiveSetting(runStatus, AutomationLiveSetting.Polite);
            var output = Ui.Column(Ui.Text("Result", 18, bold: true), result);
            var copy = Ui.Button("Copy result", () => Run(() =>
            {
                Clipboard.SetText(result.Text);
                runStatus.Text = "Result copied.";
                return Task.CompletedTask;
            }));
            output.Children.Add(Ui.Actions(copy));
            output.Visibility = Visibility.Collapsed;
            void Invalidate()
            {
                output.Visibility = Visibility.Collapsed;
                result.Clear();
                runStatus.Text = "";
            }
            input.TextChanged += (_, _) =>
            {
                drafts[id] = input.Text;
                Invalidate();
            };
            async Task Execute()
            {
                if (writing || !Active()) return;
                writing = true;
                workspace.IsEnabled = false;
                Invalidate();
                runStatus.Text = publicConnection ? "Running through Gateway…" : "Running on this PC…";
                try
                {
                    var request = PluginCatalog.RunRequest(selected, input.Text);
                    var reply = await Call("gateway-plugins", request);
                    if (!Active()) return;
                    result.Text = PluginCatalog.ReadOutput(reply, id);
                    copy.IsEnabled = result.Text.Length > 0;
                    output.Visibility = Visibility.Visible;
                    bool lookupFailed = publicConnection && JsonNode.Parse(result.Text) is JsonObject data &&
                        data["isError"] is JsonValue flag && flag.TryGetValue<bool>(out var failed) && failed;
                    runStatus.Text = lookupFailed ? "Lookup failed. See the result below."
                        : copy.IsEnabled ? "Finished." : "Finished with an empty result.";
                    result.BringIntoView();
                }
                catch (Exception error)
                {
                    runStatus.Text = error.Message;
                    runStatus.BringIntoView();
                }
                finally { writing = false; workspace.IsEnabled = true; }
            }
            detail.Children.Add(Ui.Card(Ui.Column(Ui.Text("Input", 18, bold: true), input,
                Ui.Actions(Ui.Button("Run", () => Run(Execute), true),
                    Ui.Button("Use example", () => { input.Text = example; input.Focus(); }),
                    Ui.Button("Clear", () => { input.Clear(); input.Focus(); })),
                runStatus, output)));
        }

        static string StateLabel(JsonObject item) => item.Text("state") switch
        {
            "enabled" => "Enabled", "disabled" => "Disabled", _ => "Available"
        };

        void Filter()
        {
            if (rebuilding || catalog is null) return;
            rebuilding = true;
            var rows = catalog.Filter(packs, installed, category.SelectedIndex <= 0 ? "" : category.SelectedItem?.ToString() ?? "", query.Text);
            string? keep = preferred ?? ((list.SelectedItem as ListBoxItem)?.Tag as JsonObject).Text("id", "");
            preferred = null;
            list.Items.Clear();
            foreach (var entry in rows)
            {
                string summary = packs ? $"{catalog.Members(entry).Length} plugins" : entry.Text("category") + "  ·  " + StateLabel(entry);
                var item = new ListBoxItem { Tag = entry, Content = Ui.Column(Ui.Text(entry.Text("title"), 16, bold: true),
                    Ui.Text(summary, 13, entry.Text("state") == "enabled" ? "PrimaryBrush" : "MutedBrush")) };
                AutomationProperties.SetName(item, entry.Text("title") + ", " + summary);
                list.Items.Add(item);
                if (entry.Text("id") == keep) list.SelectedItem = item;
            }
            if (list.SelectedIndex < 0 && rows.Length > 0) list.SelectedIndex = 0;
            if (list.SelectedItem is not null) list.ScrollIntoView(list.SelectedItem);
            count.Text = $"{rows.Length} {(packs ? "packs" : "plugins")} shown   ·   {catalog.Installed} of {catalog.Plugins.Length} installed";
            rebuilding = false;
            ShowDetail();
        }

        async Task Load(string? action = null, string? id = null)
        {
            if (writing || !Active()) return;
            writing = true;
            workspace.IsEnabled = false;
            message.Text = action is null ? "Checking installed plugins…" : "Updating this PC…";
            try
            {
                var command = action is null ? new JsonObject() : new JsonObject { ["action"] = action, ["id"] = id };
                var response = await Call("gateway-plugins", command);
                if (!Active()) return;
                var current = new PluginCatalog(response);
                foreach (var inactive in current.Plugins.Where(entry => entry.Text("state") != "enabled"))
                    drafts.Remove(inactive.Text("id"));
                string? selected = category.SelectedItem?.ToString();
                rebuilding = true;
                catalog = current;
                category.ItemsSource = current.Plugins.Select(plugin => plugin.Text("category")).Distinct()
                    .OrderBy(label => label).Prepend("All categories").ToArray();
                category.SelectedItem = selected;
                if (category.SelectedIndex < 0) category.SelectedIndex = 0;
                rebuilding = false;
                Filter();
                message.Text = action switch
                {
                    "install_pack" => "Pack installed. Select any included plugin to use it.",
                    "remove" => "Removed from this PC. You can install it again at any time.",
                    "disable" => "Plugin disabled on this PC.",
                    "install" when current.Plugins.Any(plugin => plugin.Text("id") == id && plugin.Text("state") == "disabled")
                        => "Installed and disabled. Choose Enable when you want to use it.",
                    "install" or "enable" => "Try the example below or enter your own input.",
                    _ => packs ? "Install related plugins together. Select a pack to see what’s inside."
                        : "Choose a plugin to see its example and controls."
                };
            }
            catch (Exception error)
            {
                message.Text = error.Message + " Refresh to check the current state.";
            }
            finally { writing = false; rebuilding = false; workspace.IsEnabled = true; }
        }

        var refresh = Ui.Button("Refresh", () => Run(() => Load()));
        refresh.VerticalAlignment = VerticalAlignment.Bottom;
        refresh.Margin = new Thickness(0, 0, 0, 12);
        Grid.SetColumn(refresh, 2);
        tools.Children.Add(refresh);
        list.SelectionChanged += (_, _) => { if (!rebuilding) ShowDetail(); };
        category.SelectionChanged += (_, _) => Filter();
        query.TextChanged += (_, _) => Filter();
        Run(() => Load());
    }
}
