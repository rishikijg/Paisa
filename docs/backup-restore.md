# Phase 5: Backup & restore (v0.5.0)

Open the three-dot menu → Backup & restore.

## Portable backup
- Versioned authenticated .paisa file, AES-256-GCM, random 128-bit salt and 96-bit nonce, PBKDF2-HMAC-SHA256 (600,000 iterations). Header authenticated as additional data. Password of at least 10 characters; no password stored. Do not lose the password.
- Snapshot includes all six financial tables, archived records, SQLite ID high-water marks, Phase 3 insights settings and Phase 4 notification preferences. Delivery markers and device backup scheduling settings remain device-local. Restore rejects unsupported, malformed, oversized, or unauthenticated files.
- Use Android Storage Access Framework for chosen destinations. Maximum 32 MiB decoded payload, 200,000 records per table. No mandatory cloud, account, network or storage permission.
- CSV export is plain UTF-8 with BOM, currency-separated transactions, UTC dates, escaped text and formula-like text neutralization. CSV is not restorable and is not encrypted.

## Safe replacement
- Restore is replace-all, never merge. Inspect the authenticated preview and confirm explicitly.
- A verified encrypted pre-restore copy is mandatory. The database replacement is one Room transaction; record IDs and occurrence claims retained, and sequence high-water marks never decreased. Durable pending settings journal in Room v4 is replayed on startup before normal UI/automation runs. A failed SQL transaction rolls back.
- After restore, automated posting and notifications are held until the user reviews past transactions and resumes them in Alerts. Catch-up for previously enabled rules may then occur. Do not restore an old backup and resume automation blindly.
- The prior device data can be recovered using Before last restore. Each successful restore replaces that recovery copy with the preceding state.
- Migration 3→4 adds one metadata table only; prior migrations remain. Signing and app ID unchanged.

## Local backups
- Optional daily WorkManager job, approximately scheduled by Android, plus manual local backup. Two rotating device-encrypted copies and a separate pre-restore copy, stored privately using Android Keystore and AtomicFile.
- These device-bound backups do not survive uninstall, device loss or keystore loss. For disaster recovery, export a password-protected portable backup to a separate safe location.
- Actual file-provider and physical-device restore verification still required.
