# TwoPartyPDF

A focused Android PDF reader for study material — organise PDFs into folders, keep your place in every
document, read over a custom background (wallpaper image or video), and back up your library to
Google Drive. A Windows desktop reader is also built by CI.

TwoPartyPDF is a small, ad-free reader: it uses the system document picker and stores its library in a
local SQLite database. Everything works offline — the network is only touched when you explicitly ask
for a Google Drive backup.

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
- **Google Drive backup** — sign in with Google and save your PDFs, folder structure, and reading progress
  to Drive, then restore them on another device.
- **No storage permissions** — documents are opened through the Storage Access Framework, so the app only
  sees the files you explicitly pick.

---

## Install

Android APKs and Windows desktop bundles are published as **GitHub Releases**:

1. Open the repository's **Releases** page.
2. Download `TwoPartyPDF-v1.0.0-debug.apk` or `TwoPartyPDF-v1.0.0-Windows-x64.zip`.
3. Open the APK on your device and allow "install from unknown sources" if Android asks.

The published APK is debug-signed and installs on **Android 8.0 (API 26)** and newer.
For Windows, extract the `TwoPartyPDF-v1.0.0-Windows-x64.zip` asset and launch `TwoPartyPDF.exe`.

### Windows desktop

The CI workflow also builds a Windows x64 desktop reader. Download the `TwoPartyPDF-Windows-x64`
artifact from a successful Actions run, extract it, and launch `TwoPartyPDF.exe`. Use **Open PDF**
(or `Ctrl+O`) to choose a document; pages can be turned with the on-screen controls or left/right
arrow keys. The desktop build currently opens local Windows files; Google Drive sync is available in
the Android app.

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
└── DriveSyncHelper.java    # Google Sign-In + Drive backup/restore of the library
desktop/src/main/kotlin/com/twoparty/pdfreader/desktop/
└── DesktopApp.kt           # Windows desktop PDF reader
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
| Cloud backup | Google Sign-In + `Identity.getAuthorizationClient` + Drive REST API (`drive.file` scope) |
| Build | Gradle 8.11.1; Android Gradle Plugin 8.9.2; Windows desktop packaged with `jpackage` |

---

## Google Drive backup

The cloud button in the app header opens the **Cloud backup** sheet. From there you can back up the
library to Drive or restore it.

What is stored in Google Drive:

- one `twopartypdf_library_backup.json` index with the folder tree and IDs of uploaded PDFs
- a separate Drive file for every PDF
- the reading progress (last page and timestamp of each document)

A backup uploads the original PDF contents and uses Google Drive storage. Restore downloads those
PDFs into the app's private storage and recreates the library, so documents remain available after a
reinstall or on a new device. Restoring replaces the current library and its local changes.
Backups created by older app versions contain only the library index; PDFs from those backups can
only be restored if their original files are still accessible on the device.

### One-time setup for a self-built APK

Sign-in needs an OAuth 2.0 client id registered for this app:

1. In the [Google Cloud console](https://console.cloud.google.com/), create (or pick) a project and
   enable the **Google Drive API**.
2. Configure the OAuth consent screen and add the scope `https://www.googleapis.com/auth/drive.file`.
3. Create an **Android** OAuth client with package name `com.twoparty.pdfreader` and the **SHA-1** of
   the keystore that signed the APK you install.
4. For a locally built debug APK, the SHA-1 comes from your own `~/.android/debug.keystore`
   (`keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey -storepass android`).

The installed APK's signing certificate must match the registered SHA-1. The generic CI debug APK is
signed by the runner, so Google sign-in requires a stable signing key configured for distribution;
otherwise build locally with the same key registered in Google Cloud. Without a matching Android
OAuth client, sign-in fails while offline reading remains available.

If sign-in reports **Google status 10 (DEVELOPER_ERROR)**, verify the OAuth client's package name and
SHA-1 against the APK you installed. `apksigner verify --print-certs <apk>` prints that APK's
certificate fingerprint. If the consent screen is in testing mode, also add the signing-in Google
account as a test user. Status 12501 indicates an actual sign-in cancellation.

---

## Privacy & permissions

- No storage permissions are declared — files are reached only through the system picker.
- The only declared permission is `INTERNET`, used for the optional Google Drive backup. Everything else
  works fully offline.
- Reading progress and the library index stay on the device unless you explicitly back them up.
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
