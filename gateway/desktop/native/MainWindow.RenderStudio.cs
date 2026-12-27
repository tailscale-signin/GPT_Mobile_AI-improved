using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Media.Animation;
using ShapePath = System.Windows.Shapes.Path;

namespace Gateway.Desktop;

public partial class MainWindow
{
    // The artwork scales as vector geometry and follows the current theme.
    private Border StudioHeader(bool mesh, TextBlock headline, UIElement details)
    {
        AutomationProperties.SetLiveSetting(headline, AutomationLiveSetting.Polite);
        var art = new Canvas { Width = 160, Height = 106, IsHitTestVisible = false };
        void Draw(string data, string brush, double opacity = 1, double thickness = 2)
        {
            var path = new ShapePath
            {
                Data = Geometry.Parse(data), Opacity = opacity, StrokeThickness = thickness,
                StrokeLineJoin = PenLineJoin.Round, StrokeStartLineCap = PenLineCap.Round, StrokeEndLineCap = PenLineCap.Round
            };
            path.SetResourceReference(ShapePath.StrokeProperty, brush);
            art.Children.Add(path);
        }
        Draw("M 6,79 Q 72,107 150,63 M 12,89 Q 75,119 155,74", "SecondaryBrush", .32, 1);
        if (mesh)
        {
            Draw("M 79,6 L 123,28 123,74 79,97 35,74 35,28 Z M 35,28 L 79,51 123,28 M 79,51 V 97", "PrimaryBrush", 1, 2.5);
            Draw("M 35,28 L 79,97 123,28 M 35,74 L 79,51 123,74 M 79,6 L 79,51 M 57,17 L 101,40 101,85 M 101,17 L 57,40 57,85", "SecondaryBrush", .55, 1.2);
        }
        else
        {
            Draw("M 25,61 V 20 Q 25,12 33,12 H 111 Q 119,12 119,20 M 15,51 V 10 Q 15,2 23,2 H 101", "SecondaryBrush", .55, 1.5);
            Draw("M 43,22 H 126 Q 134,22 134,30 V 80 Q 134,88 126,88 H 43 Q 35,88 35,80 V 30 Q 35,22 43,22 Z", "PrimaryBrush", 1, 2.5);
            Draw("M 35,76 L 64,48 96,78 M 82,64 L 99,48 134,77 M 107,38 A 6,6 0 1 0 119,38 A 6,6 0 1 0 107,38", "SecondaryBrush");
        }
        Draw("M 143,6 V 18 M 137,12 H 149 M 13,67 H 21 M 17,63 V 71", "PrimaryBrush");
        var logo = new Viewbox { Child = art, Width = 134, Margin = new Thickness(14, 0, 0, 0) };
        var layout = new DockPanel();
        DockPanel.SetDock(logo, Dock.Right);
        layout.Children.Add(logo);
        layout.Children.Add(Ui.Column(Ui.Text(mesh ? "3D STUDIO   /   ALPHA" : "IMAGE STUDIO   /   2.0", 13, "PrimaryBrush", true),
            headline, details));
        layout.SizeChanged += (_, e) => logo.Visibility = e.NewSize.Width >= 530 ? Visibility.Visible : Visibility.Collapsed;
        if (!ReducedMotion)
            logo.BeginAnimation(OpacityProperty, new DoubleAnimation(0, 1, TimeSpan.FromMilliseconds(350)));
        return Ui.Card(layout, true);
    }

    private static Grid StudioColumns(Border left, Border right)
    {
        var grid = new Grid();
        grid.ColumnDefinitions.Add(new ColumnDefinition());
        grid.ColumnDefinitions.Add(new ColumnDefinition());
        grid.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        grid.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        grid.Children.Add(left);
        grid.Children.Add(right);
        void Reflow(double width)
        {
            bool wide = width >= 740;
            Grid.SetColumnSpan(left, wide ? 1 : 2);
            Grid.SetColumnSpan(right, wide ? 1 : 2);
            Grid.SetColumn(right, wide ? 1 : 0);
            Grid.SetRow(right, wide ? 0 : 1);
            left.Margin = new Thickness(0, 0, wide ? 8 : 0, 16);
            right.Margin = new Thickness(wide ? 8 : 0, 0, 0, 16);
        }
        Reflow(0);
        grid.SizeChanged += (_, e) => { if (e.WidthChanged) Reflow(e.NewSize.Width); };
        return grid;
    }

    // Bind click handlers after every dependent control has been created.
    private static Button StudioButton(string title, bool primary = false)
    {
        var button = new Button { Content = title };
        AutomationProperties.SetName(button, title);
        if (primary) button.SetResourceReference(StyleProperty, "PrimaryButton");
        return button;
    }

    private static ProgressBar StudioMeter(string name)
    {
        var meter = new ProgressBar
        {
            Height = 6, Minimum = 0, Maximum = 100, BorderThickness = new Thickness(0),
            Visibility = Visibility.Collapsed, Margin = new Thickness(0, 5, 0, 10)
        };
        meter.SetResourceReference(ForegroundProperty, "PrimaryBrush");
        meter.SetResourceReference(BackgroundProperty, "LineBrush");
        AutomationProperties.SetName(meter, name);
        return meter;
    }
}
