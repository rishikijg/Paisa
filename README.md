# Paisa Premium — Native Android APK project

This is a native Android app project using Kotlin, Jetpack Compose and Room. It is **not** a website, PWA or Chrome shortcut.

## Build an APK from an Android phone using GitHub

1. Sign in to GitHub in Chrome.
2. Create a new repository named `PaisaPremium` (Public or Private).
3. Choose **Add file → Upload files**.
4. Upload the contents of this folder, preserving the folder structure. Include the hidden `.github` folder and its workflow file.
5. Commit the files to the `main` branch.
6. Open the repository's **Actions** tab. If asked, enable GitHub Actions.
7. Open **Build Paisa APK** and tap **Run workflow**. A push to `main` also starts a build.
8. Wait for the workflow to finish with a green check.
9. Open the completed run, scroll to **Artifacts**, and download `Paisa-Premium-debug-APK`.
10. Extract the downloaded ZIP and tap `app-debug.apk` to install. Android may ask you to allow installs from that browser/file manager.

## Included in this starter APK source
- Native Android app shell with Jetpack Compose.
- Local Room database (persists across app restarts).
- Pocket Money account preloaded with ₹3,000.
- Separate Side Income account.
- Add additional accounts with name, emoji and currency code.
- Add income and expense transactions.
- Account balances and transaction list.
- Starter dinner and hostel travel recurring-plan templates.
- No webview, no Chrome dependency, no external service credentials.

## Important limitations
This is a first native MVP, **not the full Cashew-equivalent feature set**. Editing categories, transfers, budgets, recurring scheduler/notifications, analytics, CSV/Excel export, multi-currency exchange conversion, backups, biometric lock, cloud integrations, SMS parsing, and receipt OCR are not implemented yet. The recurring plans are templates only and do not auto-deduct money. The source has not been built or tested in this environment; GitHub Actions will perform the first actual compile.

Use the debug APK for personal testing only. A production release needs more testing, database migrations, security review, and a properly signed release build.
