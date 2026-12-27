namespace Gateway.Desktop.Core;

// The signal only wakes the authenticated local bridge. It never names a phone,
// carries approval data, or authorizes a decision.
internal sealed class PhoneApprovalSignals(string root)
{
    private readonly string listener = Path.Combine(root, "data", "phone-approval-listening.json");
    private readonly string signal = Path.Combine(root, "data", "phone-approval-ready.json");
    private long nextHeartbeat;

    public string Observe()
    {
        if (Environment.TickCount64 >= nextHeartbeat)
        {
            if (File.Exists(listener)) File.SetLastWriteTimeUtc(listener, DateTime.UtcNow);
            else File.WriteAllText(listener, "{}");
            nextHeartbeat = Environment.TickCount64 + 5000;
        }
        var info = new FileInfo(signal);
        return info.Exists && info.Length is > 0 and < 512 ? File.ReadAllText(signal) : "";
    }

    public void Stop()
    {
        try { File.Delete(listener); }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException) { /* Expires automatically. */ }
    }
}
