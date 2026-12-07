# Claude Finances — AMOLED SMS & Email Expense Tracker (Android)

**Claude Finances** is a privacy-first Android app (Kotlin) styled with a pure AMOLED black background (`#000000`), warm terracotta-orange accents (`#D97757`), editorial serif headings, and minimalist starburst iconography.

## What It Does
- **Automatic SMS Tracking:** Scans the last 90 days of bank/UPI/card SMS alerts on-device and captures new incoming alerts automatically via a background `BroadcastReceiver`.
- **Email Alert Import:** Share any transaction email directly from Gmail into **Claude Finances** (`Share -> Claude Finances`), or paste alert text in **Import / Add**.
- **Weekly & Monthly Breakdown:** Switch between **This Week**, **This Month**, and **All Time**, view spending by category with terracotta progress bars, and tap any transaction to recategorize or delete.
- **100% On-Device Privacy:** All parsing and SQLite storage stays strictly on your phone.

## How to Get the `.apk` File (Easiest — Free via GitHub, No PC Required)
1. Create a free account on GitHub and create a new **Private** repository (e.g. `claude-finances`).
2. Unzip `ClaudeFinances-Android-Project.zip` and upload all files (including `.github/workflows/build-apk.yml`) to the repository.
3. Open the **Actions** tab in your repository and click **Build Claude Finances APK** (it triggers automatically on upload, or click **Run workflow**).
4. Wait ~2–3 minutes for the build to complete, scroll down to **Artifacts**, and download **`ClaudeFinances-debug-apk`**.
5. Unzip it on your phone and tap `app-debug.apk` to install (allow *Install unknown apps* if prompted).

## Alternative: Build Locally in Android Studio
1. Open the unzipped `ClaudeFinances` folder in Android Studio.
2. Let Gradle Sync finish, then select **Build -> Build Bundle(s) / APK(s) -> Build APK(s)**.
3. Install `app/build/outputs/apk/debug/app-debug.apk` on your phone.

## Optional: Automatic Background Gmail Sync
Because Google requires per-app OAuth 2.0 credentials to read Gmail automatically:
1. Create a project in Google Cloud Console, enable the **Gmail API**, and create an **Android OAuth 2.0 Client ID** for package `com.claudefinances.app` using your SHA-1 fingerprint.
2. Add `com.google.android.gms:play-services-auth` and `com.google.api-client:google-api-client-android` to `app/build.gradle.kts`, query messages matching `debited OR spent OR "transaction alert"`, and pass each message body into `TransactionParser.parse(..., source = "EMAIL")`.
