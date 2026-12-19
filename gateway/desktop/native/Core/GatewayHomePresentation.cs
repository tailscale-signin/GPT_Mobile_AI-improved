using System.Text.Json.Nodes;

namespace Gateway.Desktop.Core;

/// <summary>Beginner-facing status derived only from current observations.</summary>
public sealed record GatewayHomePresentation(string Title, string Guidance, string AiStatus, int? RecentDevices, bool CanStart)
{
    public static GatewayHomePresentation From(JsonObject snapshot)
    {
        var manager = snapshot.Object("manager");
        string state = snapshot.Flag("managerFresh") ? manager.Text("state", "unknown") : "unknown";
        string title = state switch
        {
            "running" => "Your Gateway is online",
            "starting" or "restarting" => "Gateway is starting",
            "recovering" => "Gateway is reconnecting",
            "stopped" => "Gateway is stopped",
            "rollback" => "Gateway restored its previous version",
            _ => "Gateway status unavailable"
        };
        string guidance = state switch
        {
            "running" => "Connect your phone or open a chat to use your personal AI.",
            "starting" or "restarting" or "recovering" => "Gateway is checking this PC automatically. Your saved work stays here.",
            "stopped" => "Start Gateway to use AI on this PC.",
            _ => "Refresh the status or open Diagnostics for details."
        };
        string backend = manager.Text("backend", "unchecked");
        string ai = state == "unknown" ? "Status unavailable" : state != "running" ? "Gateway offline" : backend switch
        {
            "ready" => "Ready at startup",
            "loading" => "Loading in background",
            "unavailable" => "Model needs attention",
            _ => "Available on request"
        };
        int? devices = snapshot.Flag("fresh") && snapshot["devices"] is JsonArray
            ? snapshot.Array("devices").Count(device => device.Text("state", "") is "active" or "recent") : null;
        return new(title, guidance, ai, devices, state is "stopped" or "unknown");
    }

    public string DeviceLabel => RecentDevices is int count ? count.ToString() : "Unknown";
}
