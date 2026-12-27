using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Animation;
using Gateway.Desktop.Core;

namespace Gateway.Desktop;

public partial class MainWindow
{
    private static readonly (string Group, string Target, string Label, string Glyph)[] Rail =
    [
        ("Workspace", "Overview", "Home", "\uE80F"),
        ("Workspace", "Chat", "Chat", "\uE8BD"),
        ("Workspace", "Jobs", "Activity", "\uE9F9"),
        ("Create", "Marketplace/Image Studio", "Image Studio", "\uEB9F"),
        ("Create", "Marketplace/3D Studio", "3D Studio", "\uE809"),
        ("Create", "Marketplace", "Marketplace", "\uE719"),
        ("Manage", "AI center", "Models", "\uE945"),
        ("Manage", "Devices", "Devices", "\uE8CC"),
        ("Manage", "Tools", "Tools", "\uE90F"),
        ("Manage", "Diagnostics", "Diagnostics", "\uE9D9"),
        ("Manage", "Settings", "Settings", "\uE713")
    ];

    private static string PageTitle(string target) => Rail.FirstOrDefault(item => item.Target == target).Label ?? target;

    private static string DefaultTarget(string target) => target switch
    {
        "Settings" => "Settings/General",
        "Marketplace" => "Marketplace/Plugins",
        "Jobs" => "Jobs/Tasks",
        "Diagnostics" => "Diagnostics/Overview",
        _ => target
    };

    private Grid BuildShell()
    {
        var layout = new Grid();
        layout.ColumnDefinitions.Add(new ColumnDefinition());
        layout.ColumnDefinitions.Add(new ColumnDefinition());
        var brand = new DockPanel { Margin = new Thickness(6, 0, 0, 12) };
        var mark = new Image { Width = 38, Height = 38, Margin = new Thickness(0, 0, 10, 0),
            Source = new System.Windows.Media.Imaging.BitmapImage(new Uri("pack://application:,,,/gateway.png")) };
        DockPanel.SetDock(mark, Dock.Left);
        brand.Children.Add(mark);
        brand.Children.Add(Ui.Column(Ui.Text("NEXUS AI", 11, "PrimaryBrush", true), Ui.Text("Gateway", 20, bold: true)));
        var rail = Ui.Column(brand);
        var groupLabels = new List<TextBlock>();
        bool compact = Width < 1000;
        var toggle = new Button();
        AutomationProperties.SetName(toggle, "Toggle navigation menu");
        toggle.Click += (_, _) => ResizeRail(!compact);
        rail.Children.Add(toggle);
        foreach (var group in Rail.GroupBy(item => item.Group))
        {
            var label = Ui.Text(group.Key.ToUpperInvariant(), 11, "MutedBrush", true);
            label.Margin = new Thickness(12, 16, 0, 6);
            groupLabels.Add(label);
            rail.Children.Add(label);
            foreach (var item in group)
            {
                var button = Ui.Button(item.Label, () => Navigate(DefaultTarget(item.Target)));
                button.ToolTip = item.Label;
                button.ContentTemplate = null;
                button.MinHeight = 42;
                button.Margin = new Thickness(0, 1, 0, 1);
                navigation[item.Target] = button;
                rail.Children.Add(button);
            }
        }
        void ResizeRail(bool small)
        {
            compact = small;
            layout.ColumnDefinitions[0].Width = new GridLength(small ? 78 : 216);
            rail.Margin = new Thickness(small ? 8 : 14, 18, small ? 8 : 14, 14);
            brand.Visibility = small ? Visibility.Collapsed : Visibility.Visible;
            foreach (var group in groupLabels) group.Visibility = brand.Visibility;
            toggle.ContentTemplate = null;
            toggle.Content = Ui.NavigationLabel("\uE700", small ? null : "Collapse menu");
            toggle.ToolTip = small ? "Expand menu" : "Collapse menu";
            toggle.Padding = new Thickness(5);
            toggle.Margin = new Thickness(0, 0, 0, 4);
            toggle.MinHeight = 36;
            foreach (var item in Rail)
            {
                var button = navigation[item.Target];
                button.Content = Ui.NavigationLabel(item.Glyph, small ? null : item.Label);
                button.HorizontalContentAlignment = small ? HorizontalAlignment.Center : HorizontalAlignment.Left;
                button.Padding = new Thickness(small ? 4 : 12, 8, 4, 8);
            }
        }
        SizeChanged += (_, e) =>
        {
            if ((e.PreviousSize.Width < 1000) != (e.NewSize.Width < 1000)) ResizeRail(e.NewSize.Width < 1000);
        };
        ResizeRail(compact);
        var sidebar = new ScrollViewer { Content = rail, VerticalScrollBarVisibility = ScrollBarVisibility.Auto,
            HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled };
        sidebar.SetResourceReference(BackgroundProperty, "PanelBrush");
        layout.Children.Add(sidebar);

        var workspace = new Grid { Margin = new Thickness(22, 12, 12, 6) };
        workspace.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        workspace.RowDefinitions.Add(new RowDefinition());
        workspace.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        var title = new DockPanel { Margin = new Thickness(0, 0, 12, 4) };
        var find = Ui.Button("Find tools    Ctrl+K", ShowDestinationPicker);
        find.MinHeight = 36;
        find.FontSize = 13;
        find.Padding = new Thickness(12, 6, 12, 6);
        find.Margin = new Thickness(12, 0, 0, 0);
        AutomationProperties.SetAcceleratorKey(find, "Ctrl+K");
        DockPanel.SetDock(find, Dock.Right);
        title.Children.Add(find);
        connection.Margin = new Thickness(8, 0, 0, 0);
        connection.VerticalAlignment = VerticalAlignment.Center;
        DockPanel.SetDock(connection, Dock.Right);
        title.Children.Add(connection);
        heading.Margin = new Thickness(0);
        title.Children.Add(heading);
        title.SizeChanged += (_, _) =>
        {
            find.Content = title.ActualWidth < 630 ? "Find" : "Find tools    Ctrl+K";
            connection.Visibility = title.ActualWidth < 440 ? Visibility.Collapsed : Visibility.Visible;
        };
        workspace.Children.Add(Ui.Column(title, sections));
        Grid.SetRow(pageScroll, 1);
        workspace.Children.Add(pageScroll);
        status.MaxHeight = 38;
        status.Margin = new Thickness(0, 3, 0, 0);
        AutomationProperties.SetLiveSetting(status, AutomationLiveSetting.Polite);
        Grid.SetRow(status, 2);
        workspace.Children.Add(status);
        Grid.SetColumn(workspace, 1);
        layout.Children.Add(workspace);
        return layout;
    }

    private void UpdateShell(string destination, string? section, string[]? tabs)
    {
        string active = destination switch
        {
            "Saved" => "Chat",
            "Setup" => "Overview",
            "Connect phone" => "Devices",
            "Marketplace" when navigation.ContainsKey(route) => route,
            _ => destination
        };
        heading.Text = PageTitle(destination == "Marketplace" ? active : destination);
        foreach (var (key, button) in navigation)
        {
            bool selected = key == active;
            button.SetResourceReference(BackgroundProperty, selected ? "RaisedBrush" : "PanelBrush");
            button.SetResourceReference(ForegroundProperty, selected ? "PrimaryBrush" : "MutedBrush");
            button.SetResourceReference(BorderBrushProperty, selected ? "LineBrush" : "PanelBrush");
            AutomationProperties.SetItemStatus(button, selected ? "Current page" : "");
        }
        sections.Children.Clear();
        foreach (string tab in tabs ?? [])
        {
            var button = Ui.Button(tab, () => Navigate(destination + "/" + tab), tab == section);
            button.Padding = new Thickness(11, 5, 11, 5);
            button.FontSize = 14;
            button.MinHeight = 36;
            button.Margin = new Thickness(0, 6, 6, 0);
            if (tab != section) button.SetResourceReference(BackgroundProperty, "CanvasBrush");
            AutomationProperties.SetItemStatus(button, tab == section ? "Current section" : "");
            sections.Children.Add(button);
        }
    }

    private void UpdateConnection()
    {
        string state = snapshot.Flag("managerFresh") ? snapshot.Object("manager").Text("state") : "";
        connection.Text = state switch
        {
            "running" => "●   Online", "starting" or "restarting" => "◌   Starting",
            "recovering" => "◌   Recovering", "stopped" => "○   Stopped", _ => "○   Checking connection"
        };
        connection.SetResourceReference(TextBlock.ForegroundProperty, state == "running" ? "PrimaryBrush" : "MutedBrush");
    }

    private void Present(FrameworkElement element, bool animate = true)
    {
        element.BeginAnimation(OpacityProperty, null);
        element.RenderTransform = Transform.Identity;
        if (!animate || ReducedMotion || captureMode) return;
        var slide = new TranslateTransform();
        element.RenderTransform = slide;
        var ease = new CubicEase { EasingMode = EasingMode.EaseOut };
        slide.BeginAnimation(TranslateTransform.YProperty, new DoubleAnimation(8, 0, TimeSpan.FromMilliseconds(220))
            { EasingFunction = ease, FillBehavior = FillBehavior.Stop });
        element.BeginAnimation(OpacityProperty, new DoubleAnimation(0, 1, TimeSpan.FromMilliseconds(170))
            { EasingFunction = ease, FillBehavior = FillBehavior.Stop });
    }

    private sealed record Destination(string Label, string Route, string? Plugin, string Detail);

    private void ShowDestinationPicker()
    {
        var dialog = new Window { Owner = this, Title = "Find a page or plugin",
            WindowStartupLocation = WindowStartupLocation.CenterOwner,
            Width = Math.Min(560, ActualWidth - 30), Height = Math.Min(512, ActualHeight - 30) };
        var body = new DockPanel { Margin = new Thickness(18) };
        var search = new TextBox { MaxLength = 120, VerticalContentAlignment = VerticalAlignment.Center };
        AutomationProperties.SetName(search, "Find a page, setting or plugin");
        var guidance = Ui.Text("Reading plugins on this PC…", 13, "MutedBrush");
        AutomationProperties.SetLiveSetting(guidance, AutomationLiveSetting.Polite);
        var top = Ui.Column(Ui.Text("Pages and plugins", 19, bold: true), search, guidance);
        DockPanel.SetDock(top, Dock.Top);
        body.Children.Add(top);
        var listing = new ListBox();
        AutomationProperties.SetName(listing, "Matching pages and plugins");
        body.Children.Add(listing);
        dialog.Content = body;
        var pages = Pages.Where(p => !Sections.ContainsKey(p) && p is not ("Advanced settings" or "Android controls" or "Benchmarks"))
            .Select(p => new Destination(PageTitle(p), p, null, "Page"))
            .Concat(Sections.SelectMany(pair => pair.Value.Select(tab =>
                new Destination(tab, pair.Key + "/" + tab, null, PageTitle(pair.Key))))).ToArray();
        PluginCatalog? plugins = null;
        bool searching = true;
        void Search(bool keepSelection = false)
        {
            var prior = keepSelection ? (listing.SelectedItem as ListBoxItem)?.Tag as Destination : null;
            var terms = search.Text.Split(' ', StringSplitOptions.RemoveEmptyEntries);
            var matches = pages.Where(entry => terms.All(term =>
                (entry.Label + " " + entry.Detail + " " + entry.Route).Contains(term, StringComparison.OrdinalIgnoreCase)));
            if (plugins != null)
                matches = matches.Concat(plugins.Destinations(search.Text).Select(tool =>
                    new Destination(tool.Label, tool.Route, tool.Id, tool.Status)));
            listing.Items.Clear();
            foreach (var target in matches)
            {
                var name = Ui.Text(target.Label, 15, bold: true);
                var detail = Ui.Text(target.Detail, 13, target.Plugin == null ? "MutedBrush" : "PrimaryBrush");
                name.Margin = new Thickness(0, 0, 0, 2);
                detail.Margin = new Thickness(0);
                var row = new ListBoxItem { Content = Ui.Column(name, detail), Tag = target, Padding = new Thickness(12, 6, 12, 6) };
                AutomationProperties.SetName(row, target.Label + ", " + target.Detail);
                row.MouseDoubleClick += (_, e) => { e.Handled = true; Open(target); };
                listing.Items.Add(row);
                if (prior == target) listing.SelectedItem = row;
            }
            if (listing.SelectedIndex < 0 && listing.Items.Count > 0) listing.SelectedIndex = 0;
            if (listing.SelectedItem != null) listing.ScrollIntoView(listing.SelectedItem);
            guidance.Text = searching ? "Reading plugins on this PC…"
                : plugins == null ? "Pages only. Open Marketplace to retry loading plugins."
                : listing.Items.Count == 0 ? "No matches. Try a page, plugin name or category."
                : terms.Length == 0 ? $"Find a page, {plugins.Plugins.Length} plugins or {plugins.Packs.Length} packs."
                : $"{listing.Items.Count} matches   ·   Enter to open   ·   Esc to close";
        }
        void Open(Destination target)
        {
            dialog.Close();
            if (closed) return;
            if (target.Plugin != null && route == target.Route && selectMarketplaceItem?.Invoke(target.Plugin) == true) return;
            requestedPlugin = target.Plugin;
            Navigate(target.Route);
        }
        search.TextChanged += (_, _) => Search();
        dialog.PreviewKeyDown += (_, e) =>
        {
            if (e.Key == Key.Escape) { e.Handled = true; dialog.Close(); }
            else if (e.Key == Key.Enter && listing.SelectedItem is ListBoxItem { Tag: Destination target })
            { e.Handled = true; Open(target); }
            else if (search.IsKeyboardFocused && e.Key is Key.Down or Key.Up && listing.Items.Count > 0)
            {
                e.Handled = true;
                listing.SelectedIndex = Math.Clamp(listing.SelectedIndex + (e.Key == Key.Up ? -1 : 1), 0, listing.Items.Count - 1);
                listing.ScrollIntoView(listing.SelectedItem);
            }
        };
        Search();
        dialog.Loaded += (_, _) =>
        {
            search.Focus();
            Run(async () =>
            {
                // No search text leaves this dialog. A listing can never dispatch a plugin.
                await pluginOperations.WaitAsync();
                try
                {
                    if (!dialog.IsVisible) return;
                    plugins = new PluginCatalog(await Call("gateway-plugins"));
                }
                catch (Exception) { plugins = null; }
                finally { pluginOperations.Release(); }
                searching = false;
                if (dialog.IsVisible) Search(true);
            });
        };
        dialog.ShowDialog();
    }
}
