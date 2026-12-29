# TwoPartyPDF

A focused Android PDF reader for study material — organise PDFs into folders, keep your place in every
document, read over a custom background (wallpaper image or video), and sync your library through
Google Drive between Android and Windows.

TwoPartyPDF is a small, ad-free reader: it uses the system document picker and stores its library in a
local SQLite database. Reading works offline; when Drive sync is enabled, changes sync while the app
is open and connected to the internet.

---

## Features

- **Library with folders** — group PDFs into nested folders, rename or delete items, browse with breadcrumbs.
- **Recently read** — a separate section for the last documents you opened, with the page you stopped at.
- **Reading progress** — every document reopens on the page you left, per document.
- **Custom backgrounds** — pick a wallpaper image or a video and read your PDFs over it (Anime Dusk, Aurora,
  Ocean, Clean, or your own pick).
- **Search** — filter documents and folders by name as you type.
- **Thumbnails** — first-page previews are rendered off the main thread and cached.
- **Day & night** — a light/dark palette that follows the system theme.
- **Single-page reading** — turn pages horizontally, use the page controls, and keep your place automatically.
- **Google Drive sync** — keep PDFs, folders, and the last-read page aligned between Android and Windows.
  Offline edits are queued locally and synced when the app is open and internet returns.
- **No storage permissions** — documents are opened through the Storage Access Framework, so the app only
  sees the files you explicitly pick.

---

## Install

Android APKs and Windows desktop bundles are published as **GitHub Releases**:

1. Open the repository's **Releases** page.
2. Download `TwoPartyPDF-v1.0.0.apk` or `TwoPartyPDF-v1.0.0-Windows-x64.zip`.
3. Open the APK on your device and allow "install from unknown sources" if Android asks.

The published APK is signed with the project's release key and installs on **Android 8.0 (API 26)** and newer.
For Windows, extract the `TwoPartyPDF-v1.0.0-Windows-x64.zip` asset and launch `TwoPartyPDF.exe`.

### Windows desktop

The CI workflow also builds a Windows x64 desktop reader. Download the `TwoPartyPDF-Windows-x64`
artifact from a successful Actions run, extract it, and launch `TwoPartyPDF.exe`. Use **Open PDF**
or `Ctrl+O`) to choose a document; pages can be turned with the on-screen controls or left/right
arrow keys. The desktop app can sync with the same Google Drive library as Android. Use **Sync with Drive** to sign
in, and **Synced PDFs** to open PDFs available from your phone. PDFs opened from the PC are added to the
shared library too.

---

## Build it yourself

Requirements: **JDK 17** and the Gradle wrapper that ships with the repository. Android builds also
require **Android SDK 35** (platform + build-tools); the desktop reader can be built with JDK 17 alone.

```bash
git clone https://github.com/Opboltejshshskidhdbd/TwoPartyPDF.git
cd TwoPartyPDF
chmod +x gradlew

./gradlew :app:assembleDebug          # debug APK -> app/build/outputs/apk/debug/
./gradlew :app:testDebugUnitTest      # unit tests
./gradlew --configure-on-demand :desktop:fatJar # runnable desktop JAR
```

### Continuous integration

| Workflow | Trigger | What it does |
| --- | --- | --- |
| `.github/workflows/ci.yml` | pull request & pushes to `main` | Builds/tests the Android APK and packages the Windows desktop app as an artifact. |
| `.github/workflows/release.yml` | pushes to `main` & manual dispatch | Builds and publishes Android APK and Windows desktop bundles as a **GitHub Release**. |

---

## Project layout

```
app/src/main/java/com/twoparty/pdfreader/
├── MainActivity.java       # library screen, search, folders, dialogs, wallpaper picking
├── PdfViewActivity.java    # reader screen (PDFView), page chip, progress restore
├── StudyAdapter.java       # grid/list adapter for folders + PDFs
├── RecentAdapter.java      # "Recently Read" adapter
├── StudyItem.java          # model (id, name, path, parent folder, last page)
├── DBHelper.java           # SQLite library + reading-progress store
├── BackgroundUtils.java    # reader wallpaper handling (image / video / theme presets)
├── ThumbnailUtils.java     # async first-page thumbnails with an LRU cache
└── DriveSyncHelper.java    # Google Sign-In + Drive backup/restore and sync
desktop/src/main/kotlin/com/twoparty/pdfreader/desktop/
├── DesktopApp.kt           # Windows desktop PDF reader
└── DesktopDriveSync.kt     # Desktop OAuth + Google Drive synchronization
sync-core/src/main/kotlin/com/twoparty/pdfreader/sync/
└── SyncManifest.kt         # Shared manifest format and conflict resolution
```

UI resources live in `app/src/main/res` (Material 3 layouts, a `values-night` palette, and vector icons).
Design tokens and component rules are documented in [DESIGN.md](DESIGN.md).

---

## Tech stack

| Layer | Choice |
| --- | --- |
| Language | Java 17 (Android), Kotlin/JVM 17 (desktop) |
| UI | Android: AndroidX + Material Components 3; desktop: Swing |
| PDF rendering | Android: Pdfium-based Android PDF Viewer; desktop: Apache PDFBox |
| Storage | Android: SQLite + Storage Access Framework; desktop: open files directly from Windows |
| Cloud sync | Android Google Sign-In / Windows Desktop OAuth + Drive REST API (`drive.file` scope) |
| Build | Gradle 8.11.1; Android Gradle Plugin 8.9.2; Windows desktop packaged with `jpackage` |

---

## Google Drive sync

The Android cloud button and the Windows **Sync with Drive** button sync through the same Google account.
The apps reconcile changes while open, and retry after internet returns. Each device keeps a local copy
of PDFs and reading progress so reading still works offline.

What is stored in Google Drive:

- a per-device `twopartypdf_sync_<device-id>.json` manifest with stable item IDs, folder links, and
  conflict timestamps
- a separate Drive file for every PDF
- the reading progress (last page and timestamp of each document)

New items receive stable IDs so additions on both devices can merge. The most recently changed item or
reading position wins; deletion markers are retained so deleted items do not reappear from stale devices.
The older `twopartypdf_library_backup.json` file is read during migration.

### One-time Google Cloud setup

Use one Google Cloud project for both OAuth clients:

1. In the [Google Cloud console](https://console.cloud.google.com/), create (or pick) a project.
2. Enable the **Google Drive API**, configure the consent screen as **External**, and add the
   `https://www.googleapis.com/auth/drive.file` scope.
3. Create an **Android** OAuth client for package `com.twoparty.pdfreader`. Its SHA-1 must match the
   APK's signing certificate. For the currently published `v1.0.0-build12` APK, the fingerprint is
   `AB:C2:99:7B:62:94:D6:85:3E:6A:97:97:D7:69:A3:3F:83:79:5F:DB`.
4. Create a separate OAuth client of type **Desktop app**. Add its client ID as the repository
   Actions variable `GOOGLE_DESKTOP_CLIENT_ID` so Windows releases include the correct public client ID.
   The desktop app uses PKCE and a local browser callback; do not commit a client secret.
5. While the consent screen is in **Testing**, add each account that will test sync as a test user.
   Public distribution requires publishing the consent screen and completing any Google verification
   required for the Drive scope.

The previously published debug APK uses the SHA-1 above. New releases use a persistent signing key and
therefore need a separate Android OAuth client for this fingerprint:
`E5:11:98:98:3D:55:AF:C4:2D:5A:0E:A4:F8:C1:CA:70:4C:6A:42:E6`.
Keep the old Android client for the old APK. The release workflow reads the signing keystore from the
`ANDROID_KEYSTORE_BASE64` and `ANDROID_KEYSTORE_PASSWORD` repository Actions secrets; never commit the
keystore or its password. Without matching OAuth clients, offline reading still works but Drive sync does not.

---

## Privacy & permissions

- No storage permissions are declared — files are reached only through the system picker.
- The only declared permission is `INTERNET`, used for the optional Google Drive backup. Everything else
  works fully offline.
- Reading progress and the library stay on the device until Drive sync is enabled.
- The backup uses the narrow `drive.file` scope: it can access the index and PDF files created by this
  app, not the rest of your Drive.

---

## Contributing

1. Fork the repository and create a branch.
2. Make your change (keep the design tokens in `DESIGN.md` in sync).
3. Open a pull request — CI builds/tests the Android app and packages the Windows desktop reader.
4. Merging to `main` publishes a new GitHub Release with the APK.

## License

This project is currently unlicensed — add a `LICENSE` file before distributing it publicly.