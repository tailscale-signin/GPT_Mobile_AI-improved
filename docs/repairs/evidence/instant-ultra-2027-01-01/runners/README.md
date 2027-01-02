# Archived diagnostic runners

These are the exact runner bytes used by the scoped host receipts in the parent directory. They are evidence artifacts, not additional production validation gates. Their `--repo`, `--dependencies`, `--seed` (photo only), and `--out` arguments make the positive checks reproducible against matching source/dependency hashes.

The photo runner’s optional `--negative-control` flag belongs to the earlier pre-callback test API. It is not a supported current-head replay recipe after `onPhotoAttempt` was introduced. The historical page/photo negative-control receipts retain their actual source hashes and expected regression failures; they must not be presented as newly executed current-head checks.

Full Android/Compose, Room persistence, provider transport and physical-device qualification remain outside these runners.
