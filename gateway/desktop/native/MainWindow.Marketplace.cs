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
    private Func<string, bool>? selectMarketplaceItem;
    private Func<bool, Task>? checkPluginChanges;
    private readonly SemaphoreSlim pluginOperations = new(1, 1);

    private static string PluginGlyph(JsonObject item) => item.Text("category", item.Text("title")) switch
    {
        "Public connections" or "Web & links" => "\uE774",
        "Rendering" or "Game art" => "\uE809",
        "Writing" or "Markdown" => "\uE70F",
        "Numbers" => "\uE8EF",
        "Colour" => "\uE790",
        "Dates & time" => "\uE787",
        "Local AI" => "\uE945",
        "Video & audio" => "\uE768",
        "Tables" => "\uE80A",
        "Developer" or "JSON" or "Text encoding" => "\uE943",
        _ => "\uE719"
    };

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
        var session = new PluginWorkspace();
        JsonObject? displayed = null;
        FrameworkElement? readyControls = null;
        bool writing = false, rebuilding = false, observing = false;
        int revision = 0;
        DateTime nextCheck = DateTime.UtcNow.AddSeconds(20);
        JsonObject? lastResponse = null;

        var workspace = new DockPanel();
        var tools = new Grid();
        tools.ColumnDefinitions.Add(new ColumnDefinition());
        tools.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        tools.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        var find = new StackPanel { Margin = new Thickness(0, 0, 10, 0) };
        var query = Ui.Field(find, packs ? "Search packs or included tools" : "Search plugins");
        query.MaxLength = 120;
        query.Padding = new Thickness(10, 4, 10, 4);
        query.VerticalContentAlignment = VerticalAlignment.Center;
        query.Margin = new Thickness(0, 0, 0, 8);
        query.Height = 44;
        tools.Children.Add(find);
        var categories = new StackPanel { Width = 180, Margin = new Thickness(0, 0, 10, 0) };
        var category = Ui.Select(categories, "Category", ["All categories"]);
        category.Margin = query.Margin;
        category.Height = query.Height;
        Grid.SetColumn(categories, 1);
        if (!packs) tools.Children.Add(categories);

        var message = Ui.Text("Reading plugins on this PC…", 14, "MutedBrush");
        AutomationProperties.SetLiveSetting(message, AutomationLiveSetting.Polite);
        var count = Ui.Text("", 14, "PrimaryBrush", true);
        var busy = new ProgressBar { Height = 3, Margin = new Thickness(0, 0, 0, 8),
            IsIndeterminate = !ReducedMotion && !captureMode, Visibility = Visibility.Hidden };
        AutomationProperties.SetName(busy, "Reading Gateway plugin state");
        message.Margin = new Thickness(0, 0, 0, 4);
        count.Margin = message.Margin;
        var header = Ui.Column(tools, count, message, busy);
        DockPanel.SetDock(header, Dock.Top);
        workspace.Children.Add(header);

        var content = new Grid();
        content.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(39, GridUnitType.Star) });
        content.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(61, GridUnitType.Star) });
        var list = new ListBox { Margin = new Thickness(0, 0, 12, 0) };
        AutomationProperties.SetName(list, packs ? "Starter packs" : "Gateway plugins");
        list.SetResourceReference(BackgroundProperty, "CanvasBrush");
        content.Children.Add(list);
        var detail = new StackPanel();
        var scroller = new ScrollViewer { Content = detail, VerticalScrollBarVisibility = ScrollBarVisibility.Auto,
            HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled };
        FrameworkElement? firstAction = null;
        Grid.SetColumn(scroller, 1);
        content.Children.Add(scroller);
        workspace.Children.Add(content);
        FillWindow(workspace);

        bool Active() => !closed && viewEpoch == epoch;
        void Reveal(FrameworkElement group)
        {
            // Wait for the card to acquire its final size before scrolling its inner viewport.
            group.Dispatcher.InvokeAsync(() =>
            {
                if (Active() && group.IsVisible) group.BringIntoView();
            }, System.Windows.Threading.DispatcherPriority.Loaded);
        }
        void OpenPlugin(string id)
        {
            requestedPlugin = id;
            Navigate("Marketplace/Plugins");
        }

        void ShowDetail()
        {
            var active = (list.SelectedItem as ListBoxItem)?.Tag as JsonObject;
            // Keep focus, selection and scroll position when only another tool changed.
            if (!packs && active != null && JsonNode.DeepEquals(active, displayed)) return;
            displayed = active;
            readyControls = null;
            firstAction = null;
            detail.Children.Clear();
            Present(detail);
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
            var body = Ui.Column(WithIcon(PluginGlyph(selected), Ui.Column(
                Ui.Text(packs ? "STARTER PACK" : selected.Text("category").ToUpperInvariant(), 12, "PrimaryBrush", true),
                Ui.Text(name, 23, bold: true)), true), Ui.Text(selected.Text("description"), 15, "MutedBrush"));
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
                var coverage = new ProgressBar { Height = 5, Maximum = members.Length, Value = members.Length - missing };
                coverage.SetResourceReference(ForegroundProperty, "PrimaryBrush");
                coverage.SetResourceReference(BackgroundProperty, "LineBrush");
                AutomationProperties.SetName(coverage, "Installed plugins in this pack");
                body.Children.Add(coverage);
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
                "available" when publicConnection => Ui.Actions(Change("Install & enable", PluginCatalog.InstallAction(selected), true),
                    Change("Install only", "install")),
                "available" => Ui.Actions(Change("Install", PluginCatalog.InstallAction(selected), true)),
                "disabled" => Ui.Actions(Change("Enable", "enable", true), Change("Remove", "remove")),
                _ => Ui.Actions(Change("Disable", "disable"), Change("Remove", "remove"))
            });
            if (publicConnection)
            {
                string access = state switch
                {
                    "available" when selected.Flag("skip_auto_install") => "Removed on this PC. Automatic sync will leave it off until you install it again.",
                    "available" => "Install & enable lets the first authorized Nexus AI owner link this connection. Removing it on that phone also removes it here. Install only keeps it off.",
                    "disabled" => "Off on this PC. Enable it here for manual use.",
                    _ when selected["managed_by"] is not null => "Linked to Nexus AI. Changing its state here ends automatic management.",
                    _ when selected.Flag("can_link") => "Ready on this PC. Enable the matching connection in Nexus AI to link it. Removing it from the linked phone also removes it here.",
                    _ => "Enabled manually on this PC. Automatic sync leaves this setting alone."
                };
                body.Children.Add(Ui.Text(access, 14, "MutedBrush"));
                body.Children.Add(Ui.Text("The example stays local. Lookups contact the provider. Chat requires permission for each profile.", 13, "MutedBrush"));
            }
            else
                body.Children.Add(Ui.Text(state == "enabled"
                    ? "Ready on this PC. A connected Nexus AI owner can run it from Gateway plugins."
                    : "Runs locally on this PC. No download or account required.", 14, "MutedBrush"));
            string example = selected.Text("example", "");
            if (state != "enabled")
            {
                var preview = Editor("Example input", example, 64);
                preview.AcceptsTab = false;
                preview.IsReadOnly = true;
                string guidance = state == "disabled" ? "Enable this plugin to run it."
                    : publicConnection ? "Install & enable to run the example on this PC."
                    : "Install to try the example or use your own text.";
                detail.Children.Add(Ui.Card(Ui.Column(Ui.Text("Example input", 18, bold: true), preview,
                    Ui.Text(guidance, 14, "MutedBrush"))));
                return;
            }

            var saved = session.Restore(selected);
            var search = CatalogSearch.From(selected);
            var input = Editor("Plugin input", saved.Input, 72);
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
            string? draftText = null;
            var toChat = Ui.Button("Add to chat draft", () => Run(async () =>
            {
                if (!Active() || writing || draftText == null) return;
                try { await AppendDraft(draftText); }
                catch (Exception error) { runStatus.Text = error.Message; runStatus.BringIntoView(); }
            }), true);
            toChat.ToolTip = "Append to your current chat for review. Nothing is sent.";
            var actions = Ui.Actions(toChat, copy);
            output.Children.Add(actions);
            output.Visibility = Visibility.Collapsed;
            void Invalidate()
            {
                session.Remember(selected, input.Text);
                draftText = null;
                while (actions.Children.Count > 2) actions.Children.RemoveAt(2);
                output.Visibility = Visibility.Collapsed;
                result.Clear();
                runStatus.Text = "";
            }
            input.TextChanged += (_, _) => Invalidate();
            void Display(string value)
            {
                var data = publicConnection ? JsonNode.Parse(value) as JsonObject : null;
                bool failed = data.Flag("isError");
                string? summary = data != null && search != null ? CatalogSearch.ReadableResult(data, name) : null;
                result.Text = summary ?? value;
                if (summary != null)
                {
                    actions.Children.Add(Ui.Button("Copy JSON", () => Run(() =>
                    {
                        Clipboard.SetText(value);
                        runStatus.Text = "Original JSON copied.";
                        return Task.CompletedTask;
                    })));
                }
                copy.IsEnabled = result.Text.Length > 0;
                output.Visibility = Visibility.Visible;
                if (failed) runStatus.Text = "Lookup failed. See the result below.";
                else if (string.IsNullOrWhiteSpace(result.Text)) runStatus.Text = "Finished with an empty result.";
                else
                {
                    try
                    {
                        draftText = PluginCatalog.ForDraft(selected, result.Text);
                        runStatus.Text = "Ready to review. Nothing has been sent to chat.";
                    }
                    catch (InvalidOperationException error) { runStatus.Text = error.Message; }
                    if (data != null && PluginCatalog.LookupExample(input.Text, data) is { } next)
                    {
                        actions.Children.Add(Ui.Button(next.Label, () =>
                        {
                            input.Text = next.Input;
                            input.Focus();
                            input.BringIntoView();
                            runStatus.Text = next.Hint;
                        }));
                        runStatus.Text = "Operations available. Load a sample to review or edit it before running.";
                    }
                    session.Remember(selected, input.Text, value);
                }
                toChat.IsEnabled = draftText != null;
            }
            if (saved.Output is { } previous) Display(previous);
            async Task Execute()
            {
                if (writing || !Active()) return;
                revision++;
                writing = true;
                workspace.IsEnabled = false;
                busy.Visibility = Visibility.Visible;
                Invalidate();
                runStatus.Text = publicConnection ? "Running through Gateway…" : "Running on this PC…";
                try
                {
                    var request = PluginCatalog.RunRequest(selected, input.Text);
                    var reply = await Call("gateway-plugins", request);
                    if (!Active()) return;
                    Display(PluginCatalog.ReadOutput(reply, id));
                    Reveal(output);
                }
                catch (Exception error)
                {
                    runStatus.Text = error.Message;
                    runStatus.BringIntoView();
                }
                finally { writing = false; busy.Visibility = Visibility.Hidden; workspace.IsEnabled = true; }
            }
            var editor = Ui.Column(Ui.Text(publicConnection ? "Input (JSON)" : "Input", 18, bold: true), input,
                Ui.Actions(Ui.Button(publicConnection ? "Run via Gateway" : "Run", () => Run(Execute), true),
                    Ui.Button("Use example", () => { input.Text = example; input.Focus(); }),
                    Ui.Button("Clear", () => { input.Clear(); input.Focus(); })));
            readyControls = editor;
            if (search != null)
            {
                // Keep both coordinates and the submit button together at the minimum window size.
                var fields = new Grid();
                fields.ColumnDefinitions.Add(new ColumnDefinition());
                var left = Ui.Column();
                fields.Children.Add(left);
                var simple = Ui.Column(Ui.Text("Search " + name, 18, bold: true),
                    Ui.Text("Search sends these fields to the provider. Use public data only.", 13, "MutedBrush"));
                string label = search.Coordinates ? "Latitude" : "Search term";
                var first = Ui.Field(left, label);
                TextBox? second = null;
                if (search.Coordinates)
                {
                    fields.ColumnDefinitions.Add(new ColumnDefinition());
                    var right = Ui.Column();
                    right.Margin = new Thickness(12, 0, 0, 0);
                    Grid.SetColumn(right, 1);
                    fields.Children.Add(right);
                    second = Ui.Field(right, "Longitude");
                }
                var guidance = Ui.Text("", 13, "MutedBrush");
                AutomationProperties.SetLiveSetting(guidance, AutomationLiveSetting.Polite);
                void Guide(string message)
                {
                    guidance.Text = message;
                    guidance.Visibility = message.Length == 0 ? Visibility.Collapsed : Visibility.Visible;
                }
                var submit = Ui.Button("Search provider", () => Run(async () =>
                {
                    if (!Active() || writing) return;
                    try { input.Text = search.Command(first.Text, second?.Text ?? ""); }
                    catch (InvalidOperationException error) { Guide(error.Message); return; }
                    await Execute();
                }), true);
                string? ValidateFields()
                {
                    Guide("");
                    try
                    {
                        string value = search.Command(first.Text, second?.Text ?? "");
                        submit.IsEnabled = true;
                        return value;
                    }
                    catch (InvalidOperationException error)
                    {
                        submit.IsEnabled = false;
                        if (first.Text.Length > 0 || second?.Text.Length > 0) Guide(error.Message);
                        return null;
                    }
                }
                bool changing = false;
                void RestoreFields()
                {
                    var restored = search.Fields(input.Text);
                    changing = true;
                    first.Text = restored?.First ?? "";
                    if (second != null) second.Text = restored?.Second ?? "";
                    changing = false;
                    ValidateFields();
                }
                void EditField(object sender, TextChangedEventArgs args)
                {
                    if (changing) return;
                    string edited = ValidateFields() ?? example;
                    if (input.Text == edited) Invalidate();
                    else input.Text = edited;
                }
                first.TextChanged += EditField;
                if (second != null) second.TextChanged += EditField;
                RestoreFields();
                simple.Children.Add(fields);
                simple.Children.Add(Ui.Actions(submit, Ui.Button("Clear search", () =>
                {
                    first.Clear();
                    second?.Clear();
                    first.Focus();
                })));
                simple.Children.Add(guidance);
                var controls = Ui.Column();
                var advanced = Ui.Toggle(controls, "Advanced JSON", saved.Input != example && search.Fields(saved.Input) == null);
                controls.Children.Add(simple);
                controls.Children.Add(editor);
                void Mode()
                {
                    bool raw = advanced.IsChecked == true;
                    simple.Visibility = raw ? Visibility.Collapsed : Visibility.Visible;
                    editor.Visibility = raw ? Visibility.Visible : Visibility.Collapsed;
                    firstAction = raw ? editor : simple;
                }
                advanced.Click += (_, _) =>
                {
                    if (advanced.IsChecked != true)
                    {
                        if (input.Text != example && search.Fields(input.Text) == null) Invalidate();
                        RestoreFields();
                    }
                    Mode();
                    Reveal(firstAction!);
                };
                Mode();
                readyControls = controls;
            }
            detail.Children.Add(Ui.Card(Ui.Column(readyControls, runStatus, output)));
        }

        static string StateLabel(JsonObject item) => item.Text("state") switch
        {
            "enabled" => "Enabled", "disabled" => "Disabled",
            _ when item.Flag("skip_auto_install") => "Removed", _ => "Available"
        };

        void Filter(bool observingChanges = false)
        {
            if (rebuilding || catalog is null) return;
            rebuilding = true;
            var rows = catalog.Filter(packs, installed, category.SelectedIndex <= 0 ? "" : category.SelectedItem?.ToString() ?? "", query.Text);
            string? keep = preferred ?? ((list.SelectedItem as ListBoxItem)?.Tag as JsonObject).Text("id", "");
            preferred = null;
            // A phone update should not reset list focus or scroll position when the same rows remain.
            bool sameRows = rows.Length == list.Items.Count && rows.Select(entry => entry.Text("id"))
                .SequenceEqual(list.Items.Cast<ListBoxItem>().Select(item => ((JsonObject)item.Tag).Text("id")));
            if (!sameRows) list.Items.Clear();
            for (int index = 0; index < rows.Length; index++)
            {
                var entry = rows[index];
                string summary = packs ? $"{catalog.Members(entry).Count(p => p.Text("state") != "available")} of {catalog.Members(entry).Length} installed"
                    : entry.Text("category") + "  ·  " + StateLabel(entry);
                var item = sameRows ? (ListBoxItem)list.Items[index] : new ListBoxItem { Padding = new Thickness(10, 10, 8, 2) };
                var label = entry.Text("title") + ", " + summary;
                if (AutomationProperties.GetName(item) != label)
                {
                    item.Content = WithIcon(PluginGlyph(entry), Ui.Column(Ui.Text(entry.Text("title"), 15, bold: true),
                        Ui.Text(summary, 13, entry.Text("state") == "enabled" ? "PrimaryBrush" : "MutedBrush")),
                        entry.Text("category") == "Public connections");
                    AutomationProperties.SetName(item, label);
                }
                item.Tag = entry;
                if (!sameRows) list.Items.Add(item);
                if (entry.Text("id") == keep) list.SelectedItem = item;
            }
            if (list.SelectedIndex < 0 && rows.Length > 0) list.SelectedIndex = 0;
            if ((!observingChanges || !sameRows) && list.SelectedItem is not null) list.ScrollIntoView(list.SelectedItem);
            count.Text = $"{rows.Length} {(packs ? "packs" : "plugins")}   ·   {catalog.Installed} installed   ·   {catalog.Enabled} enabled";
            rebuilding = false;
            ShowDetail();
        }

        void Apply(PluginCatalog current, bool observingChanges = false)
        {
            session.Reconcile(current);
            string? selected = category.SelectedItem?.ToString();
            rebuilding = true;
            catalog = current;
            var labels = current.Plugins.Select(plugin => plugin.Text("category")).Distinct()
                .OrderBy(label => label).Prepend("All categories").ToArray();
            if (!category.Items.Cast<string>().SequenceEqual(labels))
            {
                category.ItemsSource = labels;
                category.SelectedItem = selected;
                if (category.SelectedIndex < 0) category.SelectedIndex = 0;
            }
            rebuilding = false;
            Filter(observingChanges);
            detail.IsEnabled = true;
        }

        async Task Load(string? action = null, string? id = null)
        {
            if (writing || !Active()) return;
            revision++;
            writing = true;
            workspace.IsEnabled = false;
            busy.Visibility = Visibility.Visible;
            message.Text = action switch
            {
                null => "Checking installed plugins…",
                "install" or "install_pack" or "install_enable" => "Installing on this PC…",
                _ => "Updating this PC…"
            };
            // A new page must observe the previous write even if its caller navigated away.
            await pluginOperations.WaitAsync();
            var previous = catalog;
            void ShowReceipt(JsonObject response, bool recovered)
            {
                var current = new PluginCatalog(response);
                if (id is not null && !installed) preferred = id;
                Apply(current);
                lastResponse = response;
                if (action is not null && (id is null || previous is null || !current.Confirms(action, id, previous)))
                {
                    message.Text = recovered
                        ? "Couldn’t confirm the change. Check the latest state below before trying again."
                        : "The installed state changed. Review the current status before continuing.";
                    return;
                }
                message.Text = action switch
                {
                    "install_pack" => "Pack installed. Select an included plugin to run it.",
                    "remove" when id!.StartsWith("paired.", StringComparison.Ordinal) => "Removed. Sync will leave it off until you install it again.",
                    "remove" => "Removed from this PC.",
                    "disable" => "Plugin disabled on this PC.",
                    "install" when id!.StartsWith("paired.", StringComparison.Ordinal) => "Installed and off. Choose Enable to run it manually.",
                    "install" or "install_enable" or "enable" => "Ready on this PC. Run the example or enter your own input.",
                    _ => ""
                };
                if (action is "install" or "install_enable" or "enable" && readyControls != null &&
                    displayed.Text("id", "") == id)
                    Reveal(firstAction ?? readyControls);
            }
            try
            {
                if (!Active()) return;
                var command = action is null ? new JsonObject() : new JsonObject { ["action"] = action, ["id"] = id };
                var response = await Call("gateway-plugins", command);
                if (!Active()) return;
                ShowReceipt(response, recovered: false);
            }
            catch (Exception error)
            {
                if (!Active()) return;
                message.Text = error.Message;
                if (action is not null)
                {
                    // A lost reply can follow a completed write. Re-read only.
                    try
                    {
                        var read = await Call("gateway-plugins");
                        if (!Active()) return;
                        ShowReceipt(read, recovered: true);
                        return;
                    }
                    catch (Exception) { /* Keep Refresh available and discard stale controls. */ }
                }
                lastResponse = null;
                catalog = null;
                displayed = null;
                list.Items.Clear();
                detail.Children.Clear();
                count.Text = "Status unavailable";
                message.Text += " Refresh to check this PC.";
            }
            finally
            {
                pluginOperations.Release();
                busy.Visibility = Visibility.Hidden;
                writing = rebuilding = false;
                workspace.IsEnabled = true;
            }
        }

        // Phone changes are read-only observations. Never steal keyboard focus from an editor,
        // update a newer command from an old response, or replay a timed-out installation.
        checkPluginChanges = async immediate =>
        {
            if (!Active() || writing || observing || (!immediate && (!IsActive || DateTime.UtcNow < nextCheck))) return;
            nextCheck = DateTime.UtcNow.AddSeconds(20);
            int stamp = revision;
            observing = true;
            try
            {
                var response = await Call("gateway-plugins");
                if (!Active() || writing || stamp != revision || JsonNode.DeepEquals(lastResponse, response)) return;
                var current = new PluginCatalog(response);
                var notice = catalog == null || lastResponse == null
                    ? "Plugin status refreshed." : current.UpdateNotice(catalog);
                Apply(current, observingChanges: true);
                lastResponse = response;
                message.Text = notice;
            }
            catch (Exception)
            {
                if (Active() && stamp == revision)
                {
                    lastResponse = null;
                    detail.IsEnabled = false;
                    nextCheck = DateTime.UtcNow.AddSeconds(5);
                    message.Text = "Couldn’t verify plugin access. Checking again shortly.";
                }
            }
            finally { observing = false; }
        };
        selectMarketplaceItem = id =>
        {
            if (!Active() || writing || catalog == null) return false;
            if (((list.SelectedItem as ListBoxItem)?.Tag as JsonObject).Text("id", "") == id) return true;
            rebuilding = true;
            category.SelectedIndex = 0;
            query.Clear();
            preferred = id;
            rebuilding = false;
            Filter();
            return ((list.SelectedItem as ListBoxItem)?.Tag as JsonObject).Text("id", "") == id;
        };
        var refresh = Ui.Button("Refresh", () => Run(() => Load()));
        refresh.VerticalAlignment = VerticalAlignment.Bottom;
        refresh.Margin = query.Margin;
        Grid.SetColumn(refresh, 2);
        tools.Children.Add(refresh);
        list.SelectionChanged += (_, _) => { if (!rebuilding) ShowDetail(); };
        category.SelectionChanged += (_, _) => Filter();
        query.TextChanged += (_, _) => Filter();
        Run(() => Load());
    }
}
