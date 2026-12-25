# Diagnostic bundle 338d74cb: findings

Source: partial diagnostic bundle for session `338d74cb-dfaf-412e-a769-43e0f86b6d40`
(app `0.9.66.19`, versionCode 153, commit `0621207fe043385fd76b021c086668ccb5d06aaa`,
debug variant, Android 16 / SDK 36 on an ASUS device). The bundle is partial
(`captureCompleted: false`, `shareComplete: false`). Both archive parts match their
manifest SHA-256 values. Runtime incidents and crash envelopes are empty in this
capture, so no application crash is recorded.

## Changed in this PR

- **Database journal mode pinned to WAL.** `DatabaseModule` now sets
  `RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING` explicitly instead of relying on
  Room's `AUTOMATIC` default. On devices that are not low-RAM, Room's default already
  selects WAL, so this should not change behavior on the reporting device. It makes
  the mode explicit. It does not, by itself, explain the lock contention below.
  `PRAGMA journal_mode=DELETE` in `EncryptedChatDatabase.migrate` runs only during the
  one-time plaintext-to-encrypted migration, not during normal use.

## Documented only (no code change)

- **MCP discovery `CONNECT_TIMEOUT` (retryable).** Two discovery attempts timed out
  against private-network MCP endpoints (ports 8090, 8101 and 8102) after roughly
  5 to 8 seconds, with retries. The endpoints were unreachable from the device when
  the log was captured. `PlatformTimeout.kt` sets a 5 s connect timeout for local
  connections, and `McpFailurePresentation.kt` tells the user to retry after the
  recovery delay. The retry timing is unchanged; whether it should change is a product
  decision.
- **SQLCipher pool contention.** Repeated "Long monitor contention" warnings on
  `SQLiteConnectionPool.waitForConnection`. The journal-mode pin above is the only
  change made. Further tuning (connection pool size, transaction length) needs
  profiling on a device.
- **`asus_leak_detect_proj` `SecurityException`.** Thrown from `Settings$System`
  during finalization on the ASUS vendor layer. It is not app code and needs no app
  change.
- **WorkManager job warnings.** `setImportantWhileForeground` ignored for jobs, and
  `onNetworkChanged()` not implemented in `SystemJobService`. Both are messages from
  the WorkManager library. The app sets `RUN_AS_NON_EXPEDITED_WORK_REQUEST` in
  `LocalModelRepositoryImpl`, and no app code sets the foreground flag.
