# Latest PR audit recovery

The starting PR head was `77a477092c17e470a8aa2e2d169d475e6751b55c`. Existing implementations on that head remain in place.

- Revalidate saved claim batches against receipt freshness even when the plan identity is unchanged. A stopped process can outlive a mutable observation.
- Preserve corrupt legacy claim checkpoints and report typed IO failures for both writes and updates.
- Require commit-check and legacy-status identities to match the requested SHA before reporting a current result. Reject malformed feed fields.
- Feed wrapped research timeouts into the existing per-host recovery circuit.

Canonical fast validation passed 1,718 tests with 10 skips, plus regex and resource checks.

The scoped host JVM checks passed 19 check-summary tests and four checkpoint-storage tests. The storage tests use host stubs for Android, dependency injection and the vault. Source identities and limits are recorded in the adjacent evidence directory.

Android integration, process-death behavior, live providers, physical ASUS timing and Windows installation require their existing qualification gates. The 300-item architecture ledger retains its separate qualification states. No release or overall completion rate is established by the scoped tests.
