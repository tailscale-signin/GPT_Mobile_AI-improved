using System.Text.RegularExpressions;

namespace Gateway.Desktop;

// Palette values are shared by all native controls through dynamic resources.
internal static class GatewayPalette
{
    private sealed record Colors(string Canvas, string Panel, string Raised, string Accent, string Secondary,
        string Text, string Muted, string Line, bool Light = false);

    private static readonly Dictionary<string, Colors> Palettes = new()
    {
        ["Midnight"] = new("#111722", "#1A2332", "#243044", "#91B9FF", "#B2CAFF", "#F1F5FF", "#AEBBD0", "#35435A"),
        ["AMOLED"] = new("#000000", "#0A0A0D", "#16161B", "#A5BFFF", "#C5D2FF", "#F5F5FA", "#B0B0BE", "#2A2A33"),
        ["Aurora"] = new("#0B1C20", "#102B30", "#193C40", "#62DFC3", "#9BEADA", "#ECFFFA", "#A2C8C1", "#2A5054"),
        ["Glacier"] = new("#101B2C", "#192B43", "#233D59", "#83D2FF", "#ACDFFF", "#EFF9FF", "#ABC5DB", "#344F69"),
        ["Crimson"] = new("#20131A", "#301D27", "#422635", "#FF91A6", "#FFB7C6", "#FFF1F5", "#D6AEBB", "#573544"),
        ["Daylight"] = new("#F3F6FB", "#FFFFFF", "#E6EDF7", "#2459A6", "#375E9B", "#202B3B", "#4B5B70", "#C7D3E3", true),
        ["Royal"] = new("#191329", "#261D3A", "#36294E", "#C5A4FF", "#D9C5FF", "#F7F0FF", "#C2B1D6", "#49365F"),
        ["Graphite"] = new("#191A1D", "#24262A", "#30333A", "#B8C6D7", "#D0D9E6", "#F1F2F4", "#B0B5BF", "#41454E"),
        ["Sunset"] = new("#241820", "#34232E", "#49313D", "#FFB28B", "#FFD0B2", "#FFF3EC", "#D7B9B5", "#60404A")
    };

    internal static string[] Names => ["System", .. Palettes.Keys];

    internal static bool ValidAccent(string value) =>
        value.Length == 7 && Regex.IsMatch(value, "^#[0-9a-fA-F]{6}$", RegexOptions.CultureInvariant);

    internal static Dictionary<string, string> Resolve(string name, string accent, bool translucent, bool systemLight)
    {
        name = name switch { "Dark" => "Midnight", "Light" => "Daylight", "System" => systemLight ? "Daylight" : "Midnight", _ => name };
        var c = Palettes.GetValueOrDefault(name, Palettes["Midnight"]);
        string primary = ValidAccent(accent) ? accent : c.Accent;
        // Choose the foreground by relative luminance for readable accent buttons.
        double Channel(int n) { double v = n / 255d; return v <= .04045 ? v / 12.92 : Math.Pow((v + .055) / 1.055, 2.4); }
        int rgb = Convert.ToInt32(primary[1..], 16);
        double luminance = .2126 * Channel(rgb >> 16) + .7152 * Channel((rgb >> 8) & 255) + .0722 * Channel(rgb & 255);
        string primaryText = luminance > .179 ? "#10131A" : "#FFFFFF";
        string panel = translucent ? "#F2" + c.Panel[1..] : c.Panel;
        string raised = translucent ? "#F2" + c.Raised[1..] : c.Raised;
        return new() { ["CanvasBrush"] = c.Canvas, ["PanelBrush"] = panel, ["RaisedBrush"] = raised,
            ["PrimaryBrush"] = primary, ["PrimaryTextBrush"] = primaryText,
            ["SecondaryBrush"] = ValidAccent(accent) ? accent : c.Secondary, ["TextBrush"] = c.Text,
            ["MutedBrush"] = c.Muted, ["LineBrush"] = c.Line };
    }
}
