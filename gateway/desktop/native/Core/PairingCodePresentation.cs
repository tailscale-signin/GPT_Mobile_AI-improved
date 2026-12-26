using System.Text.Json.Nodes;

namespace Gateway.Desktop.Core;

public static class PairingCodePresentation
{
    public static int Remaining(JsonObject reply, long now)
    {
        string code = reply.Text("code", "");
        if (code.Length != 4 || code.Any(character => !"ABCDEFGHJKLMNPQRSTUVWXYZ23456789".Contains(character)) ||
            reply.Number("seconds_left") is not double lifetime || lifetime is <= 0 or > 180 ||
            reply.Number("expires_at") is not double expiry || !double.IsFinite(expiry + lifetime) ||
            expiry != Math.Truncate(expiry) || lifetime != Math.Truncate(lifetime)) return 0;
        return (int)Math.Clamp(expiry - now, 0, lifetime);
    }
}
