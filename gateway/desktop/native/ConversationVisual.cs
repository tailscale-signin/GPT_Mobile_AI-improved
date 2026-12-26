using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Shapes;
using Gateway.Desktop.Core;

namespace Gateway.Desktop;

internal static class ConversationVisual
{
    public static FrameworkElement Render(AnswerVisual data, string source)
    {
        var body = Ui.Column(Ui.Text(data.Title, 18, bold: true));
        if (data.Note.Length > 0) body.Children.Add(Ui.Text(data.Note, 13, "MutedBrush"));
        bool chart = data.Kind is "bars" or "grouped-bar" or "line" or "distribution" or "area";
        if (chart)
        {
            var numbers = data.Rows.SelectMany(row => row.Skip(1)).Select(AnswerVisual.Number)
                .Where(value => value.HasValue).Select(value => value!.Value).Append(0).ToArray();
            var (low, high) = (numbers.Min(), numbers.Max());
            if (high == low) high = 1;
            // Separate panels share a zero baseline. Missing values are gaps, never fabricated zeros.
            for (int series = 1; series < data.Columns.Length; series++)
            {
                body.Children.Add(Ui.Text($"{data.Columns[series]}   ·   {low:G5} to {high:G5}", 14, "PrimaryBrush", true));
                body.Children.Add(Plot(data, series, low, high));
                body.Children.Add(Ui.Text($"{data.Columns[0]}   ·   {data.Rows[0][0]}  →  {data.Rows[^1][0]}", 13, "MutedBrush"));
            }
        }
        var table = new StackPanel();
        if (data.Kind != "diagram") table.Children.Add(Ui.Text(string.Join("    ·    ", data.Columns), 14, "PrimaryBrush", true));
        foreach (var row in data.Rows)
        {
            string label = string.Join(data.Kind == "diagram" ? "   →   " : "    ·    ", row.Select(x => x.Length == 0 ? "—" : x));
            var values = Ui.Text(label, 14);
            if (data.Kind == "diagram")
            {
                var edge = Ui.Card(values);
                edge.Padding = new Thickness(10);
                edge.Margin = new Thickness(0, 0, 0, 6);
                table.Children.Add(edge);
            }
            else table.Children.Add(values);
        }
        if (chart) body.Children.Add(new Expander { Header = "View data", Content = table });
        else body.Children.Add(table);
        var original = new TextBox { Text = source, IsReadOnly = true, TextWrapping = TextWrapping.Wrap, MaxHeight = 210,
            VerticalScrollBarVisibility = ScrollBarVisibility.Auto };
        AutomationProperties.SetName(original, "Original visual data");
        body.Children.Add(new Expander { Header = "Show source", Content = original });
        return Ui.Card(body);
    }

    private static Viewbox Plot(AnswerVisual data, int series, double low, double high)
    {
        var canvas = new Canvas { Width = 480, Height = 150 };
        double Y(double value) => 142 - 134 * ((value - low) / (high - low));
        double baseline = Y(0);
        var axis = new Line { X1 = 0, X2 = 480, Y1 = baseline, Y2 = baseline, StrokeThickness = 1.5 };
        axis.SetResourceReference(Shape.StrokeProperty, "MutedBrush");
        canvas.Children.Add(axis);
        Point? last = null;
        double step = 480.0 / data.Rows.Length;
        bool line = data.Kind is "line" or "area";
        for (int i = 0; i < data.Rows.Length; i++)
        {
            var row = data.Rows[i];
            if (AnswerVisual.Number(row[series]) is not double n) { last = null; continue; }
            double x = step * (i + 0.5), y = Y(n);
            if (line && last is Point prior)
            {
                var segment = new Line { X1 = prior.X, Y1 = prior.Y, X2 = x, Y2 = y, StrokeThickness = 2.5 };
                segment.SetResourceReference(Shape.StrokeProperty, "PrimaryBrush");
                canvas.Children.Add(segment);
            }
            Shape mark = line ? new Ellipse { Width = 7, Height = 7 }
                : new Rectangle { Width = Math.Min(72, step * 0.7), Height = Math.Abs(y - baseline), RadiusX = 2, RadiusY = 2 };
            Canvas.SetLeft(mark, x - mark.Width / 2);
            Canvas.SetTop(mark, line ? y - 3.5 : Math.Min(y, baseline));
            mark.SetResourceReference(Shape.FillProperty, "PrimaryBrush");
            string label = $"{row[0]} · {data.Columns[series]} {row[series]}";
            mark.ToolTip = label;
            AutomationProperties.SetName(mark, label);
            canvas.Children.Add(mark);
            last = new Point(x, y);
        }
        var view = new Viewbox { Child = canvas, Stretch = Stretch.Uniform, MaxHeight = 220, HorizontalAlignment = HorizontalAlignment.Stretch };
        AutomationProperties.SetName(view, string.Join(", ", data.Rows.Select(row => $"{row[0]} {row[series]}")));
        return view;
    }
}
