# GitHub App credentials for engineering schedules

The optional profile is limited to one GitHub.com repository. A host operator chooses which of five existing schedule types can run. This change covers AB02, AC02, AC03 and AC05 in the scheduled reader. Interactive GitHub accounts and general engineering writes keep their existing authentication paths.

## Host setup

Start the Gateway once to initialize its installation identity. From the Gateway package directory, use the Python environment and Windows account that run the service. Keep import inputs outside any repository and restrict them to that account. On POSIX use owner-only files. The following example uses fictional identifiers.

```json
{
  "app_id": 31,
  "client_id": "Iv1.example",
  "installation_id": 72,
  "account_id": 7,
  "repository": "example/private-repository",
  "repository_id": 11,
  "key_file": "C:\\Private\\app.pem",
  "operations": ["pull"]
}
```

Use the numeric installation owner ID for account_id. Use absolute paths for the JSON, RSA key and new output file. Import locally with the Gateway root containing the data directory.

```powershell
python -m v14.scheduled_app --root C:\Gateway --source C:\Private\input.json --output C:\Private\schedule.sealed
$env:GATEWAY_SCHEDULE_GITHUB_APP = 'C:\Private\schedule.sealed'
```

The import leaves the source files untouched. Protect the originals offline and remove the runtime account's access to plaintext copies after import. The sealed file uses the installation's engineering encryption key and authenticated installation identity. Windows also protects the private key under the importing account with DPAPI. Secure the Gateway data directory, its key file and the profile using host permissions. Set the environment variable on the actual Gateway process before launch. The example only sets the current shell environment.

Recreate existing schedules after switching authentication modes. Switching modes cannot silently substitute a personal token or App credential. To rotate a key, import to a fresh destination, replace the approved profile between runs and revoke the old key at the provider. A change during a read stops that occurrence. The desktop suspension control blocks further use locally. It cannot recall a request already sent to GitHub.

## Permissions and observations

Each token request specifies the approved repository ID and read-only metadata plus the following grants.

| Operation | Additional read permissions |
| --- | --- |
| pull | pull_requests |
| health | contents, checks, statuses |
| issues | contents, issues |
| security | contents, pull_requests, vulnerability_alerts, security_events, secret_scanning_alerts |
| validation | contents |

The service checks the App, installation owner, suspension state, returned permissions, lifetime and single-repository inventory before repository access. The validation operation verifies the source of a separately authorized local suite. An installation token grants no local command authority. Schedule receipts record the authentication POST separately from repository reads. A rejected bearer stops the occurrence. Renewal within two minutes of expiry checks the same identity and permissions again.

## Verification boundary

The [host results](evidence/gateway20-schedule-app-2026-12-12/host.json) cover 13 cases with ephemeral keys, real RSA signature verification, SQLite and controlled HTTP responses. Reproduce from the repository root with the following command on a POSIX host.

```sh
PYTHONPATH=gateway:gateway/tests python -m unittest test_gateway_scheduled_app test_gateway_scheduled_engineering
```

These results do not establish installed Windows DPAPI behavior, a live App grant, container execution, Android recovery or release readiness.
