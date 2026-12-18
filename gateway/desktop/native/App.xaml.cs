using System.Windows;
using System.Windows.Media;

namespace Gateway.Desktop;

public partial class App : Application
{
    protected override void OnStartup(StartupEventArgs e)
    {
        base.OnStartup(e);
        if (e.Args.Length == 0)
        {
            // Double-clicks also go through the installed version pointer and the one-window lock.
            string launcher = Path.GetFullPath(Path.Combine(AppContext.BaseDirectory, "..", "..", "..", "Start-Gateway.ps1"));
            try
            {
                if (!File.Exists(launcher)) throw new FileNotFoundException("Run the Gateway installer to set up this PC.");
                var start = new System.Diagnostics.ProcessStartInfo(Path.Combine(Environment.SystemDirectory, @"WindowsPowerShell\v1.0\powershell.exe"))
                    { UseShellExecute = false, CreateNoWindow = true };
                foreach (var arg in new[] { "-NoProfile", "-WindowStyle", "Hidden", "-ExecutionPolicy", "Bypass", "-File", launcher, "-Command", "dashboard" })
                    start.ArgumentList.Add(arg);
                System.Diagnostics.Process.Start(start)?.Dispose();
                Shutdown();
            }
            catch (Exception error)
            {
                MessageBox.Show(error.Message, "Open Gateway", MessageBoxButton.OK, MessageBoxImage.Error);
                Shutdown(1);
            }
            return;
        }
        ApplyContrast();
        SystemParameters.StaticPropertyChanged += (_, args) =>
        {
            if (args.PropertyName == nameof(SystemParameters.HighContrast) || Appearance=="System") ApplyContrast();
        };
        try
        {
            MainWindow = new MainWindow(e.Args);
            MainWindow.Show();
        }
        catch (Exception error)
        {
            MessageBox.Show(error.Message, "Gateway could not open", MessageBoxButton.OK, MessageBoxImage.Error);
            Shutdown(1);
        }
    }

    internal string Appearance { get; set; } = "Dark";

    internal void ApplyContrast(bool? highContrast = null)
    {
        var colors = new Dictionary<string, string>
        {
            ["CanvasBrush"] = "#17191D", ["PanelBrush"] = "#202329", ["RaisedBrush"] = "#2A2E35",
            ["PrimaryBrush"] = "#8BB8FF", ["PrimaryTextBrush"] = "#17191D", ["SecondaryBrush"] = "#A9C7FF", ["TextBrush"] = "#F0F1F4",
            ["MutedBrush"] = "#ADB3BF", ["LineBrush"] = "#383D46"
        };
        bool light = Appearance=="Light" || Appearance=="System" && Microsoft.Win32.Registry.GetValue(
            @"HKEY_CURRENT_USER\Software\Microsoft\Windows\CurrentVersion\Themes\Personalize","AppsUseLightTheme",1) is int v && v!=0;
        if(light) {
            colors["CanvasBrush"]="#F4F5F7";colors["PanelBrush"]="#FFFFFF";colors["RaisedBrush"]="#E8EDF5";
            colors["PrimaryBrush"]="#2459A6";colors["PrimaryTextBrush"]="#FFFFFF";colors["SecondaryBrush"]="#375E9B";
            colors["TextBrush"]="#20242C";colors["MutedBrush"]="#505967";colors["LineBrush"]="#C5CBD4";
        }
        foreach (var (key, color) in colors)
            Resources[key] = new SolidColorBrush((Color)ColorConverter.ConvertFromString(color));
        if (!(highContrast ?? SystemParameters.HighContrast)) return;
        foreach (var key in new[] { "CanvasBrush", "PanelBrush", "RaisedBrush" }) Resources[key] = SystemColors.WindowBrush;
        foreach (var key in new[] { "TextBrush", "MutedBrush" }) Resources[key] = SystemColors.WindowTextBrush;
        Resources["PrimaryBrush"] = SystemColors.HighlightBrush;
        Resources["PrimaryTextBrush"] = SystemColors.HighlightTextBrush;
        Resources["SecondaryBrush"] = SystemColors.HighlightBrush;
        Resources["LineBrush"] = SystemColors.WindowTextBrush;
    }
}
