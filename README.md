# TwoPartyPDF

Cross-device PDF reader with Google Drive sync for Android and Windows.

## Downloads

### Android
- Latest signed APK: https://github.com/Opboltejshshskidhdbd/TwoPartyPDF/releases/latest
- Asset: `TwoPartyPDF-v1.0.0.apk`
- Installs on Android 8+ (minSdk 26)

### Windows
- Latest bundle: `TwoPartyPDF-Windows-x64.zip` from the latest release
- Extract the ZIP, then run `TwoPartyPDF/TwoPartyPDF.exe` (keep the folder intact — do not move the EXE alone)

## Setup

### Google Drive (Android + Windows)
1. Install the APK / run the Windows EXE
2. Sign in with Google (OAuth)
3. Your PDFs and last-read page sync across devices via Google Drive

## Build

Signed release builds use a persistent keystore stored in GitHub Actions secrets (`ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`). The signing SHA-1 is stable across releases.

## OAuth Clients (Google Cloud Console)
- Android: package `com.twoparty.pdfreader`, SHA-1 `E5:11:98:98:3D:55:AF:C4:2D:5A:0E:A4:F8:C1:CA:70:4C:6A:42:E6`
- Desktop (Windows): Client ID set as `GOOGLE_DESKTOP_CLIENT_ID` Actions variable

---
TwoPartyPDF — PDF reading, synced everywhere.