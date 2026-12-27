namespace Gateway.Desktop.Core;

// The signal only wakes the authenticated local bridge. It never names a phone,
// carries approval data, or authorizes a decision.
internal sealed class PhoneApprovalSignals(string root, Func<long>? clock = null)
{
    private readonly string listener = Path.Combine(root, "data", "phone-approval-listening.json");
    private readonly string signal = Path.Combine(root, "data", "phone-approval-ready.json");
    private long nextHeartbeat;
    private volatile bool stopped;

    public string? Observe(bool bridgeBusy = false)
    {
        if (stopped) return null;
        long now = clock?.Invoke() ?? Environment.TickCount64;
        if (now >= nextHeartbeat)
        {
            if (File.Exists(listener)) File.SetLastWriteTimeUtc(listener, DateTime.UtcNow);
            else File.WriteAllText(listener, "{}");
            nextHeartbeat = now + 5000;
            if (stopped) { Stop(); return null; }
        }
        // The supervisor may spend up to 50 seconds on one command. Refresh
        // the 15-second listener lease even then, leaving the wake-up unread.
        if (bridgeBusy) return null;
        var info = new FileInfo(signal);
        return info.Exists && info.Length is > 0 and < 512 ? File.ReadAllText(signal) : "";
    }

    public void Stop()
    {
        stopped = true;
        try { File.Delete(listener); }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException) { /* Expires automatically. */ }
    }
}
