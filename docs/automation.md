# Paisa Phase 4 automation

- All migrated and new recurring rules default to reminder-only. The automatic-recording switch is explicit per rule; it never initiates a real payment.
- Fixed amounts, active accounts, matching currency, supported cadence and valid due date are required.
- Automatic occurrences are claimed in the Room database with a composite key (rule ID and local due day) in the same transaction as the entry and next due date. Deleting an entry does not delete its occurrence claim.
- Opting in or resuming skips past dates; already enabled schedules catch up in batches of 31 occurrences per rule. Reminder-only schedules advance when the user marks an occurrence handled; variable amounts require manual entry. Legacy schedules with no due date need editing.
- WorkManager runs approximately hourly plus on app startup or Check now; Android can delay jobs and notifications. Alerts are opt-in, with private content by default. Weekly/monthly summaries cover completed periods and use separate currency totals.
- Database version 3 adds only two columns and the occurrence ledger. Never use destructive migration. Phase 5 backup must include the ledger, recurring rules, Phase 3 insights preferences and Phase 4 automation preferences. Notification delivery markers are local to the device.
- Signing config and app ID unchanged. Device validation still required after CI passes.
