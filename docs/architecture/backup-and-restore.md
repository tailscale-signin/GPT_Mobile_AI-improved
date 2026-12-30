# Backup and restore

`CompleteBackupManager` writes one archive with a manifest, a portable SQLite copy and the selected
files. The same code previews and restores it. All older formats stay readable: plain and gzip user
backups, `GPTBKUP` 1 and 2, `GPTFULL1` (password), `GPTFULL2` (device key), `GPTFULL3` (recovery key)
and unencrypted ZIP files.

## Rules

1. **What can be saved can be restored.** The app's encrypted database grows its read window until a row
   fits. Android's SQLite, which opens the portable copy, stops at about 2 MB. `BackupRows` measures rows
   first, reads pages of at most 1 MB and moves a larger row in pieces. Do not read whole
   values from a backup copy with a plain `SELECT`. Use `BackupRows.copy` or `BackupRows.text`.
2. **Optional parts never decide about the chats.** Benchmark results, statistics, research evidence,
   plugin packages, imported health data, GitHub drafts, attachments and model files are checked one by
   one before anything changes. Research counters that are newer on the device are never rolled back. `RestoreSkips` keeps a part that cannot be used as it is on the device
   and names it. Chats, profiles, settings and credentials remain one atomic transaction.
3. **Debug Mode does not change a backup.** It saves the messages and tools of every request again, as
   `debug_request` records. New backups leave them out. A record in an older backup is still restored. The restored settings never change the device's own Debug Mode switch.
4. **Problems appear when the backup is made.** An export runs the database checks of a restore on its
   copy before it writes the file. Records whose chat no longer exists are removed from the copy and counted.
5. **Nothing depends on Debug Mode to be understood.** The preview lists the parts that would stay as they
   are, the result lists the same parts, and a general failure names the step where it stopped. These texts are
   fixed and contain no saved data.
6. **Only an outside party can stall.** The three-minute limit applies to a document provider or another
   database writer. Extracting, converting and checking on the device may be quiet for up to 15 minutes, and the
   user can cancel at any time before data is applied.

After the commit, a benchmark import that fails is reported and dropped. It must not turn a saved
restore into a failure or block the next backup, restore or start of the app.

## Evidence

`RestoreIndependenceTest` covers these rules on Android's SQLite with its real window limit, including
all four combinations of Debug Mode at backup and at restore. `DebugOffRestoreScenario` runs the same
restore with a 5 MB record on the host and, as an instrumented test, on the installed SQLCipher engine.
The device check `restoreWithDebugOff` in `docs/release-device-checks.md` is still open.
