using System.Globalization;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace Gateway.Desktop.Core;

internal sealed record PhoneApproval(
    string Id, string Name, string Match, string Fingerprint, long Expires, bool ByCode, JsonObject Scope)
{
    public static PhoneApproval? Read(JsonObject row, long now)
    {
        string id = row.Text("pairing_id", "");
        string match = row.Text("approval_match", "");
        string key = row.Text("key_fingerprint", "");
        bool byCode = row.Flag("code_claimed");
        if (row.Text("state") != "awaiting_confirmation" || row.Text("role") != "owner" ||
            byCode == row.Flag("phone_request") ||
            !Regex.IsMatch(id, @"\A[A-Za-z0-9_-]{1,128}\z") ||
            !Regex.IsMatch(match, @"\A[0-9A-F]{4} [0-9A-F]{4} [0-9A-F]{4}\z") ||
            !Regex.IsMatch(key, @"\A[0-9a-f]{64}\z") ||
            row.Number("expires_at") is not double expiry || !double.IsFinite(expiry) ||
            expiry != Math.Truncate(expiry) || expiry <= now || expiry > now + 180)
            return null;

        string name = row.Text("device_name", "").Trim();
        if (name.Length is 0 or > 200 || name.Any(c => char.GetUnicodeCategory(c) is
            UnicodeCategory.Control or UnicodeCategory.Format or UnicodeCategory.LineSeparator or UnicodeCategory.ParagraphSeparator))
            name = "Android phone";
        return new(id, name, match, key, (long)expiry, byCode, row);
    }

    public bool Trusted(JsonObject device) =>
        device["revoked"] is JsonValue revoked && revoked.TryGetValue<bool>(out var value) && !value &&
        device.Text("key_fingerprint") == Fingerprint && Scope.Text("device_id", "") is { Length: > 0 } deviceId &&
        device.Text("device_id") == deviceId;

    // A lost bridge receipt is ambiguous. Only the same request, phone, expiry
    // and grants can resolve it. A status read must never resubmit the decision.
    public string? Reconcile(JsonObject reply, long now)
    {
        if (now >= Expires) return null;
        var rows = reply.Array("items").OfType<JsonObject>()
            .Where(row => row.Text("pairing_id") == Id).Take(2).ToArray();
        if (rows.Length != 1) return null;
        var original = rows[0].DeepClone().AsObject();
        original["state"] = "awaiting_confirmation";
        return JsonNode.DeepEquals(Scope, original) ? rows[0].Text("state", "") : null;
    }

    public JsonObject Decision(bool approve, long now) =>
        now < Expires
            ? new JsonObject { ["pairing_id"] = Id, ["approved"] = approve }
            : throw new InvalidOperationException("This request expired. Send another from your phone.");

    public bool Confirmed(JsonObject receipt, bool approved) =>
        receipt.Text("pairing_id") == Id && receipt.Text("state") == (approved ? "approved" : "denied");
}

// A dismissal silences just that request. It remains available under Devices until it
// expires or the supervisor confirms a decision. Never infer consent from dismissal.
internal sealed class PhoneApprovalQueue
{
    private readonly HashSet<string> displayed = [];
    public PhoneApproval[] Pending { get; private set; } = [];

    public void Update(JsonObject reply, long now)
    {
        Pending = reply.Array("items").OfType<JsonObject>()
            .Select(row => PhoneApproval.Read(row, now)).OfType<PhoneApproval>()
            .DistinctBy(item => item.Id).ToArray();
        displayed.IntersectWith(Pending.Select(item => item.Id));
    }

    public bool Contains(PhoneApproval current, long now) =>
        now < current.Expires && Pending.Any(item => item.Id == current.Id && JsonNode.DeepEquals(item.Scope, current.Scope));

    public PhoneApproval? Next(long now) =>
        Pending.FirstOrDefault(item => item.Expires > now && displayed.Add(item.Id));
}
