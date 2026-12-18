# TwoPartyPDF

A focused Android PDF reader for study material — organise PDFs into folders, keep your place in every
document, and read over a custom background (wallpaper image or video).

TwoPartyPDF is a small, ad-free, offline reader: it uses the system document picker, stores its library
in a local SQLite database, and never uploads anything.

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
- **No storage permissions** — documents are opened through the Storage Access Framework, so the app only
  sees the files you explicitly pick.

---

## Install

Pre-built APKs are published as **GitHub Releases** (not as workflow artifacts):

1. Open the repository's **Releases** page.
2. Download the latest `TwoPartyPDF-v1.0.0-buildN-debug.apk` asset (built by CI from `main`).
3. Open the APK on your device and allow "install from unknown sources" if Android asks.

The published APK is debug-signed and installs on **Android 8.0 (API 26)** and newer.

---

## Build it yourself

Requirements: **JDK 17**, **Android SDK 35** (platform + build-tools), and the Gradle wrapper that ships
with the repository.

```bash
git clone https://github.com/Opboltejshshskidhdbd/TwoPartyPDF.git
cd TwoPartyPDF
chmod +x gradlew

./gradlew :app:assembleDebug          # debug APK -> app/build/outputs/apk/debug/
./gradlew :app:testDebugUnitTest      # unit tests
```

### Continuous integration

| Workflow | Trigger | What it does |
| --- | --- | --- |
| `.github/workflows/ci.yml` | pull request & pushes to `main` | Builds the debug APK and runs the unit tests. |
| `.github/workflows/release.yml` | pushes to `main` & manual dispatch | Builds the APK and publishes it as a **GitHub Release** with the APK attached. |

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
└── ThumbnailUtils.java     # async first-page thumbnails with an LRU cache
```

UI resources live in `app/src/main/res` (Material 3 layouts, a `values-night` palette, and vector icons).
Design tokens and component rules are documented in [DESIGN.md](DESIGN.md).

---

## Tech stack

| Layer | Choice |
| --- | --- |
| Language | Java 17 |
| UI | AndroidX (AppCompat, ConstraintLayout, RecyclerView, Activity) + Material Components 3 |
| PDF rendering | `com.github.mhiew:android-pdf-viewer` (Pdfium based, `com.github.barteksc.pdfviewer` package) |
| Storage | SQLite (`DBHelper`) + Storage Access Framework for file access |
| Build | Gradle 8.11.1, Android Gradle Plugin 8.9.2, `compileSdk` 35, `minSdk` 26, `targetSdk` 35 |

---

## Privacy & permissions

- No storage permissions are declared — files are reached only through the system picker.
- No network permission is declared, the app works fully offline.
- Reading progress and the library index stay on the device.

---

## Contributing

1. Fork the repository and create a branch.
2. Make your change (keep the design tokens in `DESIGN.md` in sync).
3. Open a pull request — CI builds the APK and runs the unit tests automatically.
4. Merging to `main` publishes a new GitHub Release with the APK.

## License

This project is currently unlicensed — add a `LICENSE` file before distributing it publicly.
