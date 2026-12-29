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
        Microsoft.Win32.SystemEvents.UserPreferenceChanged += OnUserPreferenceChanged;
        bool background = e.Args.Contains("--background") && !e.Args.Contains("--smoke-ui");
        try
        {
            var desktop = new MainWindow(e.Args);
            MainWindow = desktop;
            if (background)
            {
                ShutdownMode = ShutdownMode.OnMainWindowClose;
                desktop.ListenInTray();
            }
            else desktop.Show();
        }
        catch (Exception error)
        {
            if (!background) MessageBox.Show(error.Message, "Gateway could not open", MessageBoxButton.OK, MessageBoxImage.Error);
            Shutdown(1);
        }
    }

    private void OnUserPreferenceChanged(object sender, Microsoft.Win32.UserPreferenceChangedEventArgs args)
    {
        if (Appearance == "System") Dispatcher.BeginInvoke(new Action(() => ApplyContrast()));
    }

    protected override void OnExit(ExitEventArgs e)
    {
        Microsoft.Win32.SystemEvents.UserPreferenceChanged -= OnUserPreferenceChanged;
        base.OnExit(e);
    }

    internal string Appearance { get; set; } = "Midnight";
    internal string CustomAccent { get; set; } = "";
    internal bool Translucent { get; set; }

    internal static bool SystemLight()
    {
        try
        {
            return Microsoft.Win32.Registry.GetValue(
                @"HKEY_CURRENT_USER\Software\Microsoft\Windows\CurrentVersion\Themes\Personalize",
                "AppsUseLightTheme", 1) is int value && value != 0;
        }
        catch (System.Security.SecurityException) { return false; }
    }

    internal void ApplyContrast(bool? highContrast = null)
    {
        var palette = GatewayPalette.Resolve(Appearance, CustomAccent, Translucent, SystemLight());
        foreach (var (key, color) in palette)
            Resources[key] = new SolidColorBrush((Color)ColorConverter.ConvertFromString(color));
        var panel = ((SolidColorBrush)Resources["PanelBrush"]).Color;
        var raised = ((SolidColorBrush)Resources["RaisedBrush"]).Color;
        Resources["HeroBrush"] = new LinearGradientBrush(panel, raised, 18);
        if (!(highContrast ?? SystemParameters.HighContrast)) return;
        foreach (var key in new[] { "CanvasBrush", "PanelBrush", "RaisedBrush" }) Resources[key] = SystemColors.WindowBrush;
        foreach (var key in new[] { "TextBrush", "MutedBrush" }) Resources[key] = SystemColors.WindowTextBrush;
        Resources["PrimaryBrush"] = SystemColors.HighlightBrush;
        Resources["PrimaryTextBrush"] = SystemColors.HighlightTextBrush;
        Resources["SecondaryBrush"] = SystemColors.HighlightBrush;
        Resources["LineBrush"] = SystemColors.WindowTextBrush;
        Resources["HeroBrush"] = SystemColors.WindowBrush;
    }
}
