using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Media.Animation;
using System.Windows.Shapes;
using Path = System.Windows.Shapes.Path;

namespace Gateway.Desktop;

public partial class MainWindow
{
    // All geometry is in device-independent coordinates. Theme and DPI changes
    // can be applied directly without loading an image or starting a render job.
    private Border IllustratedHeader(StackPanel content)
    {
        var grid = new Grid();
        grid.ColumnDefinitions.Add(new ColumnDefinition());
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(0) });
        grid.Children.Add(content);
        var drawing = new Canvas { Width = 320, Height = 184, IsHitTestVisible = false };
        var art = new Viewbox { Child = drawing, Stretch = Stretch.Uniform, MaxHeight = 192, ClipToBounds = true };
        Grid.SetColumn(art, 1);
        grid.Children.Add(art);
        grid.SizeChanged += (_, _) =>
        {
            double width = grid.ActualWidth;
            grid.ColumnDefinitions[1].Width = new GridLength(width < 540 || SystemParameters.HighContrast ? 0 : Math.Min(325, width * .36));
        };
        void Shape(Panel panel, string path, string color, double opacity, double stroke = 0)
        {
            var shape = new Path { Data = Geometry.Parse(path), Opacity = opacity, StrokeThickness = stroke,
                StrokeLineJoin = PenLineJoin.Round, StrokeStartLineCap = PenLineCap.Round, StrokeEndLineCap = PenLineCap.Round };
            shape.SetResourceReference(stroke > 0 ? Path.StrokeProperty : Path.FillProperty, color);
            panel.Children.Add(shape);
        }
        var glow = new Ellipse { Width = 300, Height = 176, Opacity = .22, Fill = Ui.Brush("PrimaryBrush"),
            OpacityMask = new RadialGradientBrush(Colors.White, Colors.Transparent) };
        Canvas.SetLeft(glow, 10); Canvas.SetTop(glow, 8);
        drawing.Children.Add(glow);
        Shape(drawing, "M 7,90 L 159,14 313,90 159,166 Z M 7,116 L 159,40 313,116 192,177 M 126,177 L 7,116", "MutedBrush", .25, 1);
        Shape(drawing, "M 7,90 L 7,116 M 313,90 L 313,116 M 159,14 L 159,40 M 60,64 L 259,164 M 260,64 L 61,164 M 42,127 L 144,178 M 278,127 L 176,178", "MutedBrush", .32, 1);
        Shape(drawing, "M 48,110 L 160,55 272,110 160,166 Z", "SecondaryBrush", .2);
        Shape(drawing, "M 48,110 L 160,55 272,110 160,166 Z", "SecondaryBrush", .72, 1.4);
        Shape(drawing, "M 49,111 L 49,118 160,174 271,118 271,111 M 160,166 L 160,174", "SecondaryBrush", .45, 1.4);
        var lifted = new Canvas { Width = 320, Height = 184 };
        drawing.Children.Add(lifted);
        Shape(lifted, "M 62,88 L 160,39 258,88 160,137 Z", "PanelBrush", .92);
        Shape(lifted, "M 62,88 L 160,39 258,88 160,137 Z", "PrimaryBrush", .75, 1.5);
        Shape(lifted, "M 62,88 L 62,96 160,145 258,96 258,88 L 160,137 Z", "PrimaryBrush", .36);
        Shape(lifted, "M 78,59 L 160,18 242,59 160,100 Z", "PrimaryBrush", .95);
        Shape(lifted, "M 78,59 L 160,100 160,114 78,73 Z", "PrimaryBrush", .54);
        Shape(lifted, "M 160,100 L 242,59 242,73 160,114 Z", "SecondaryBrush", .81);
        Shape(lifted, "M 78,59 L 160,18 242,59 160,100 Z", "TextBrush", .86, 1.1);
        Shape(lifted, "M 119,60 L 153,43 164,48 164,66 190,53 201,58 167,75 156,70 156,52 130,65 Z", "PrimaryTextBrush", .92);
        Shape(lifted, "M 51,26 L 54,36 64,39 54,42 51,52 48,42 38,39 48,36 Z M 269,39 L 271,45 277,47 271,49 269,55 267,49 261,47 267,45 Z", "PrimaryBrush", .89);
        Shape(lifted, "M 284,127 L 286,134 293,136 286,138 284,145 282,138 275,136 282,134 Z M 216,12 L 218,17 223,19 218,21 216,26 214,21 209,19 214,17 Z", "SecondaryBrush", .97);
        var lift = new TranslateTransform();
        lifted.RenderTransform = lift;
        art.Loaded += (_, _) =>
        {
            if (ReducedMotion || captureMode) return;
            lift.BeginAnimation(TranslateTransform.YProperty, new DoubleAnimation(8, 0, TimeSpan.FromMilliseconds(680))
                { EasingFunction = new CubicEase { EasingMode = EasingMode.EaseOut }, FillBehavior = FillBehavior.Stop });
        };
        return Ui.Card(grid, true);
    }

    private static Border GlyphTile(string glyph, bool alternate = false)
    {
        var icon = new TextBlock { Text = glyph, FontFamily = new FontFamily("Segoe MDL2 Assets"), FontSize = 19,
            HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center };
        string brush = alternate ? "SecondaryBrush" : "PrimaryBrush";
        icon.SetResourceReference(TextBlock.ForegroundProperty, brush);
        var tint = new Border { CornerRadius = new CornerRadius(11), Opacity = .11 };
        tint.SetResourceReference(Border.BackgroundProperty, brush);
        return new Border { Width = 40, Height = 40, VerticalAlignment = VerticalAlignment.Top,
            Margin = new Thickness(0, 0, 12, 0), Child = new Grid { Children = { tint, icon } } };
    }

    private static DockPanel WithIcon(string glyph, UIElement child, bool alternate = false)
    {
        var dock = new DockPanel();
        var tile = GlyphTile(glyph, alternate);
        DockPanel.SetDock(tile, Dock.Left);
        dock.Children.Add(tile);
        dock.Children.Add(child);
        return dock;
    }

    private Button Shortcut(string target, string glyph, string title, string summary, bool alternate = false)
    {
        var button = Ui.Button(title, () => Navigate(target));
        button.ContentTemplate = null;
        button.Content = WithIcon(glyph, Ui.Column(Ui.Text(title, 17, bold: true), Ui.Text(summary, 13, "MutedBrush")), alternate);
        button.SetResourceReference(BackgroundProperty, "PanelBrush");
        button.HorizontalContentAlignment = HorizontalAlignment.Stretch;
        button.VerticalContentAlignment = VerticalAlignment.Center;
        button.Padding = new Thickness(16, 16, 10, 10);
        button.Margin = new Thickness(0, 0, 10, 10);
        return button;
    }
}
