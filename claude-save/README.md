# Claude Save

A personal Android app. Share a reel or article to it from Instagram or Chrome. It saves the link, transcribes video, writes a summary, core idea and category, and keeps everything searchable.

## How it works

- A native Android shell (Java) hosts a WebView that loads `web/` from the app assets.
- There is no server. The app calls the Claude API directly for analysis, scripts and the Ask chat, and the Gemini API only to transcribe audio.
- Keys are pasted in Settings and stay on the phone.
- Data lives in IndexedDB on the device. Export and restore are in Settings.

## Build

```
cd android
ANDROID_HOME=/opt/android-sdk gradle assembleDebug
```

The APK is written to `android/app/build/outputs/apk/debug/app-debug.apk`.

## Design assets

The look follows the Claude Launcher. Its fonts and Clawd poses are not stored in this public repository. To use them, copy these into `web/private/` before building:

- `sans.ttf` and `serif.ttf` from the launcher's `assets/fonts/`
- `clawd.json` from the launcher's `assets/`

Without them the app falls back to Source Serif 4 and a simple drawn Clawd.

## Sharing

The app registers for text, video and audio shares, plus a direct share shortcut. In Instagram: reel, paper plane, Share to, Claude Save. Settings has "Allow in Android" and "Try the share menu".
