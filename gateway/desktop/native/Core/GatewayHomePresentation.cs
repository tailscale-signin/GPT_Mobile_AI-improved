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
        if (state == "running")
        {
            var managed = manager.Object("managedBackend");
            ai = managed.Text("state") switch
            {
                "starting" or "recovering" or "listener_missing" => "Reconnecting AI engine",
                "managed_unresponsive" => "AI engine not responding",
                "configuration_required" => "Check local model settings",
                "retained_configuration_changed" => "Model settings changed · restart when idle",
                "managed_running" or "existing_listener" => managed.Text("health") switch
                {
                    "health_ready" => "AI engine reachable · model checked on send",
                    "not_ready" => "AI engine not ready yet",
                    "unreachable" => "Checking AI engine connection",
                    _ => "Checking AI engine readiness"
                },
                _ => ai
            };
            if (snapshot.Flag("fresh") && snapshot.Object("service").Number("preparingModels") > 0 &&
                managed.Text("state") is not ("recovering" or "listener_missing" or "managed_unresponsive"))
                ai = "Preparing model";
        }
        int? devices = snapshot.Flag("fresh") && snapshot["devices"] is JsonArray
            ? snapshot.Array("devices").Count(device => device.Text("state", "") is "active" or "recent") : null;
        return new(title, guidance, ai, devices, state is "stopped" or "unknown");
    }

    // Network traffic and pending approvals are not evidence of a trusted phone.
    public static bool HasTrustedDevice(JsonObject devices) =>
        devices.Array("items").OfType<JsonObject>().Any(item =>
            item["revoked"] is JsonValue status && status.TryGetValue<bool>(out var revoked) && !revoked &&
            !string.IsNullOrWhiteSpace(item.Text("device_id", "")) &&
            !string.IsNullOrWhiteSpace(item.Text("key_fingerprint", "")));

    public string DeviceLabel => RecentDevices is int count ? count.ToString() : "Unknown";

    public static string WorkerSummary(JsonObject snapshot)
    {
        var service = snapshot.Object("service");
        if (!snapshot.Flag("fresh") || !snapshot.Flag("managerFresh") || snapshot.Object("manager").Text("state") != "running" ||
            service.Number("activeWorkers") is not double active || service.Number("maxWorkers") is not double capacity ||
            service.Number("queuedWorkers") is not double queued || capacity <= 0 || active < 0 || active > capacity || queued < 0 ||
            !double.IsFinite(active + capacity + queued))
            return "Waiting for current worker activity.";
        return $"{active:0} of {capacity:0} workers busy · {queued:0} awaiting dispatch";
    }
}
