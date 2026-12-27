using Gateway.Desktop.Core;
using Microsoft.Win32;
using System.Text.Json.Nodes;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Shapes;

namespace Gateway.Desktop;

internal sealed class ConversationDemo(UiDemo demo, UiDemo? prior, bool compareOriginal = false)
{
    private readonly UiDemoState state = compareOriginal ? new() : demo.State;
    private readonly Dictionary<string, JsonObject> nodes = demo.Spec.Array("elements").OfType<JsonObject>().ToDictionary(x => x.Text("id"));
    private readonly Brush accent = SystemParameters.HighContrast ? SystemColors.HighlightBrush :
        new SolidColorBrush((Color)ColorConverter.ConvertFromString(demo.Spec.Text("theme") switch
        {
            "lilac" => "#C7ADFF", "amber" => "#FFBD82", "paper" => "#DE6434", "ink" => "#A0CC53", _ => "#8EE8DD"
        }));

    public FrameworkElement Render()
    {
        var root = Ui.Column();
        var controls = new ContentControl { HorizontalContentAlignment = HorizontalAlignment.Stretch };
        void Refresh() => controls.Content = Surface();
        Refresh();
        var actions = Ui.Actions(
            Ui.Button("Reset", () => { state.Reset(); Refresh(); }),
            Ui.Button("Expand", () => { Open(root, false); Refresh(); }));
        if (prior != null) actions.Children.Add(Ui.Button("Compare", () => { Open(root, true); Refresh(); }));
        var feedback = Ui.Text("", 13);
        void Export(bool html)
        {
            var picker = new SaveFileDialog { FileName = "Nexus-UI-" + demo.Number, AddExtension = true,
                Filter = html ? "Offline HTML|*.html" : "Design JSON|*.json" };
            if (picker.ShowDialog(Window.GetWindow(root)) != true) return;
            try
            {
                File.WriteAllText(picker.FileName, html ? UiDemoExport.Html(demo.Spec) : demo.Source);
                feedback.Text = "Design exported with its original defaults.";
            }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException or ArgumentException or NotSupportedException)
            {
                feedback.Text = "Could not save this design. Try another location.";
            }
        }
        actions.Children.Add(Ui.Button("Export HTML", () => Export(true)));
        actions.Children.Add(Ui.Button("Export JSON", () => Export(false)));
        var source = new TextBox { Text = demo.Source, IsReadOnly = true, TextWrapping = TextWrapping.Wrap,
            MaxHeight = 190, VerticalScrollBarVisibility = ScrollBarVisibility.Auto };
        AutomationProperties.SetName(source, "Design JSON with original defaults");
        root.Children.Add(Ui.Text($"Interactive demo {demo.Number} · Local only", 13, "PrimaryBrush", true));
        root.Children.Add(controls);
        root.Children.Add(actions);
        root.Children.Add(new Expander { Header = "View JSON", Content = source });
        root.Children.Add(feedback);
        return Ui.Card(root);
    }

    private void Open(FrameworkElement origin, bool compare)
    {
        var window = new Window { Title = "Nexus AI · Interactive demo", Owner = Window.GetWindow(origin),
            WindowState = WindowState.Maximized, Background = Ui.Brush("CanvasBrush") };
        var viewport = new StackPanel { HorizontalAlignment = HorizontalAlignment.Center, Margin = new Thickness(16) };
        if (compare && prior != null)
        {
            var columns = new System.Windows.Controls.Primitives.UniformGrid { Columns = 2 };
            columns.Children.Add(Ui.Column(Ui.Text("Original · " + prior.Number), new ConversationDemo(prior, null, compareOriginal: true).Surface()));
            columns.Children.Add(Ui.Column(Ui.Text("Revision · " + demo.Number), Surface()));
            viewport.Children.Add(columns);
        }
        else viewport.Children.Add(Surface());
        var reader = new ScrollViewer { Content = viewport, VerticalScrollBarVisibility = ScrollBarVisibility.Auto,
            HorizontalScrollBarVisibility = ScrollBarVisibility.Auto };
        var count = compare ? 2 : 1;
        var toolbar = Ui.Actions(Ui.Button("Phone", () => viewport.Width = 390 * count),
            Ui.Button("Tablet", () => viewport.Width = 768 * count), Ui.Button("Desktop", () => viewport.Width = 1280 * count),
            Ui.Button("Close", window.Close));
        viewport.Width = compare ? 1200 : 768;
        var layout = new DockPanel();
        DockPanel.SetDock(toolbar, Dock.Top);
        layout.Children.Add(toolbar);
        layout.Children.Add(reader);
        window.Content = layout;
        window.KeyDown += (_, e) => { if (e.Key == Key.Escape) window.Close(); };
        window.ShowDialog();
    }

    private FrameworkElement Surface()
    {
        var content = Ui.Column(Ui.Text(demo.Spec.Text("title"), 21, bold: true),
            Ui.Text(demo.Spec.Text("summary"), 13, "MutedBrush"));
        var rows = new Dictionary<string, FrameworkElement>();
        var popup = Ui.Column();
        popup.Visibility = Visibility.Collapsed;
        var note = Ui.Text(state.Result, 14, "PrimaryBrush");
        AutomationProperties.SetLiveSetting(note, AutomationLiveSetting.Polite);
        var graphs = new List<Action>();
        void Refresh()
        {
            foreach (var (id, row) in rows)
                row.Visibility = state.Visible(nodes[id], nodes) ? Visibility.Visible : Visibility.Collapsed;
            foreach (var update in graphs) update();
            note.Text = state.Result;
        }
        void Edit(JsonObject item, string next) { state.Set(item, next); Refresh(); }
        void Ask(JsonObject item, Button owner)
        {
            var dialog = demo.Spec.Array("dialogs").OfType<JsonObject>().FirstOrDefault(d => d.Text("id") == item.Text("dialog"));
            if (dialog == null) return;
            void Close()
            {
                popup.KeyDown -= Escape;
                popup.Visibility = Visibility.Collapsed;
                content.Visibility = Visibility.Visible;
                owner.Focus();
                Refresh();
            }
            var cancel = Ui.Button("Cancel", Close);
            var accept = Ui.Button(dialog.Text("confirm"), () => { state.Result = dialog.Text("result"); Close(); }, true);
            popup.Children.Clear();
            popup.Children.Add(Ui.Text("Demo only · No changes will be applied", 13, "PrimaryBrush", true));
            popup.Children.Add(Ui.Text(dialog.Text("title"), 19, bold: true));
            popup.Children.Add(Ui.Text(dialog.Text("body")));
            popup.Children.Add(Ui.Actions(cancel, accept));
            popup.HorizontalAlignment = item.Text("type") == "sheet" ? HorizontalAlignment.Stretch : HorizontalAlignment.Center;
            content.Visibility = Visibility.Collapsed;
            popup.Visibility = Visibility.Visible;
            cancel.Focus();
            popup.KeyDown += Escape;
            void Escape(object sender, KeyEventArgs e)
            {
                if (e.Key == Key.Escape) { e.Handled = true; Close(); }
            }
        }
        foreach (var (id, item) in nodes)
        {
            var row = Ui.Column();
            rows[id] = row;
            content.Children.Add(row);
            string label = item.Text("label", ""), kind = item.Text("type"), value = state.Value(item);
            switch (kind)
            {
                case "switch":
                case "checkbox":
                    System.Windows.Controls.Primitives.ToggleButton toggle = kind == "switch"
                        ? new System.Windows.Controls.Primitives.ToggleButton { Background = Brushes.Transparent, HorizontalContentAlignment = HorizontalAlignment.Left }
                        : new CheckBox { Content = label };
                    row.Children.Add(toggle);
                    AutomationProperties.SetName(toggle, label);
                    toggle.IsChecked = bool.TryParse(value, out var on) && on;
                    toggle.MinHeight = 44;
                    if (kind == "switch")
                    {
                        var dot = new Ellipse { Fill = Ui.Brush("CanvasBrush"), Width = 16, Height = 16 };
                        var track = new Border { Child = dot, Width = 42, Height = 24, CornerRadius = new CornerRadius(12), Padding = new Thickness(4) };
                        var description = Ui.Text(label);
                        description.Margin = new Thickness(10, 2, 0, 2);
                        var line = new StackPanel { Orientation = Orientation.Horizontal };
                        line.Children.Add(track);
                        line.Children.Add(description);
                        toggle.Content = line;
                        void Paint()
                        {
                            dot.HorizontalAlignment = toggle.IsChecked == true ? HorizontalAlignment.Right : HorizontalAlignment.Left;
                            track.Background = toggle.IsChecked == true ? accent : Ui.Brush("MutedBrush");
                        }
                        toggle.Click += (_, _) => Paint();
                        Paint();
                    }
                    toggle.Click += (_, _) => Edit(item, toggle.IsChecked == true ? "true" : "false");
                    break;
                case "slider":
                    var sliderText = Ui.Text(label + " · " + value + "%");
                    var slider = new Slider { Minimum = 0, Maximum = 100, Value = int.TryParse(value, out var v) ? v : 0,
                        TickFrequency = 1, IsSnapToTickEnabled = true, MinHeight = 36 };
                    AutomationProperties.SetName(slider, label);
                    slider.ValueChanged += (_, _) =>
                    {
                        sliderText.Text = label + " · " + slider.Value + "%";
                        Edit(item, slider.Value.ToString("0", System.Globalization.CultureInfo.InvariantCulture));
                    };
                    row.Children.Add(sliderText);
                    row.Children.Add(slider);
                    break;
                case "field":
                    var field = Ui.Field(row, label + " · Sample data only", value);
                    field.MaxLength = 80;
                    field.TextChanged += (_, _) => Edit(item, field.Text);
                    break;
                case "menu":
                    var menu = Ui.Select(row, label, item.Array("options").Select(x => x!.ToString()), value);
                    menu.SelectionChanged += (_, _) => { if (menu.SelectedItem is string option) Edit(item, option); };
                    break;
                case "tabs":
                    row.Children.Add(Ui.Text(label, 13, "MutedBrush"));
                    var tabs = new WrapPanel();
                    foreach (var option in item.Array("options").Select(x => x!.ToString()))
                    {
                        var tab = new RadioButton { Content = option, IsChecked = option == value, Margin = new Thickness(6), MinHeight = 32 };
                        AutomationProperties.SetName(tab, option);
                        tab.Checked += (_, _) => Edit(item, option);
                        tabs.Children.Add(tab);
                    }
                    row.Children.Add(tabs);
                    break;
                case "button":
                case "sheet":
                    var trigger = new Button { Content = label, MinHeight = 42 };
                    AutomationProperties.SetName(trigger, label);
                    trigger.Click += (_, _) => Ask(item, trigger);
                    row.Children.Add(trigger);
                    break;
                case "divider":
                    row.Children.Add(new Separator { Margin = new Thickness(0, 6, 0, 6) });
                    break;
                case "text":
                    row.Children.Add(Ui.Text(item.Text("body")));
                    break;
                case "hero":
                case "section":
                    if (kind == "hero")
                    {
                        var art = new Canvas { Width = 250, Height = 150 };
                        for (int i = 0; i < 28; i++)
                        {
                            Shape shape = item.Text("art") == "prism" ? new Rectangle() : new Ellipse();
                            shape.Width = 100;
                            shape.Height = 54;
                            shape.StrokeThickness = 1.6;
                            shape.Stroke = accent;
                            shape.RenderTransform = new RotateTransform(i * 6, 50, 27);
                            Canvas.SetLeft(shape, 75 + 42 * Math.Cos(i * Math.PI / 14));
                            Canvas.SetTop(shape, item.Text("art") == "spiral" ? 22 + i * 1.8 : 48 + 18 * Math.Sin(i * Math.PI / 14));
                            art.Children.Add(shape);
                        }
                        row.Children.Add(new Viewbox { Child = art, MaxHeight = 180 });
                    }
                    row.Children.Add(Ui.Text(item.Text("heading"), kind == "hero" ? 28 : 19, bold: true));
                    row.Children.Add(Ui.Text(item.Text("body")));
                    break;
                case "waveform":
                    var graph = new Canvas { Width = 400, Height = 80 };
                    for (int i = 0; i < 80; i++) graph.Children.Add(new Line { X1 = 2 + i * 5, X2 = 2 + i * 5, Stroke = accent, StrokeThickness = 3 });
                    graphs.Add(() =>
                    {
                        if (!nodes.TryGetValue(item.Text("level"), out var level) || !nodes.TryGetValue(item.Text("enabled"), out var enabled)) return;
                        double gain = int.TryParse(state.Value(level), out var n) ? n / 100d : 0;
                        if (!bool.TryParse(state.Value(enabled), out var spatial) || !spatial) gain *= .5;
                        for (int i = 0; i < graph.Children.Count; i++)
                        {
                            double amp = 1 + gain * Math.Sin(i * Math.PI / 80) * (15 + 21 * Math.Abs(Math.Sin(i * 1.32)));
                            var bar = (Line)graph.Children[i];
                            bar.Y1 = 40 - amp;
                            bar.Y2 = 40 + amp;
                        }
                    });
                    row.Children.Add(new Viewbox { Child = graph, MaxHeight = 105 });
                    break;
            }
        }
        content.Children.Add(note);
        Refresh();
        var card = Ui.Card(Ui.Column(content, popup));
        if (!SystemParameters.HighContrast)
        {
            card.BorderBrush = accent;
            card.Background = demo.Spec.Text("theme") switch
            {
                "paper" => new SolidColorBrush(Color.FromRgb(247, 243, 235)),
                "ink" => new SolidColorBrush(Color.FromRgb(24, 22, 30)),
                "lilac" => new SolidColorBrush(Color.FromRgb(29, 22, 43)),
                "amber" => new SolidColorBrush(Color.FromRgb(39, 29, 26)),
                _ => new SolidColorBrush(Color.FromRgb(11, 31, 35))
            };
            card.Resources["TextBrush"] = demo.Spec.Text("theme") == "paper" ? Brushes.Black : Brushes.White;
            card.Resources["MutedBrush"] = demo.Spec.Text("theme") == "paper" ? Brushes.DimGray : Brushes.LightGray;
            card.Resources["PrimaryBrush"] = accent;
            card.Resources["RaisedBrush"] = card.Background;
            card.Resources["PanelBrush"] = card.Background;
        }
        return card;
    }
}
