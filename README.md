<img src="art/icon-512.png" width="96" alt="Pressed icon">

# Pressed

An Android app that turns anything you share into a PDF. Share a photo, a
few photos, a text file, some text, a PDF or a web link to **Pressed**, tap
**Create PDF**, and choose where to save it.

## What it does

Share photos, PDFs, text or a web link to **Pressed** (or pick them from the
home screen). A sheet slides up over the app you shared from:

1. **Arrange the pages.** Every photo and every page of a shared PDF shows as
   a thumbnail. Long-press and drag to reorder, or use **By name** and
   **Reverse**. Rotate or remove any page. (Screen reader users get "Move
   earlier / later" actions.)
2. **Rename it** and set **Page options**: Letter or A4, whole photo or fill
   page, 1, 2 or 4 photos per page, margins, **Smaller file**, and an
   optional **password**.
3. **Create PDF.** Progress shows page by page, with a Cancel button.
4. **Preview** the finished pages, then **Save** (one tap if a quick save
   folder is set) or **Save as…**
5. **Open** or **Share** the saved PDF. It's also listed under **Recent PDFs**
   on the home screen.

If you share several files without rearranging them, Pressed asks whether to
check the order first. You can turn that off.

| Shared | Result |
| --- | --- |
| Photos | Compressed as JPEG, fitted or cropped to the page, landscape pages for landscape photos |
| PDFs | Pages copied in as they are, so text stays sharp. A lone PDF you don't change is saved exactly as it was |
| Text or text files | Wrapped onto pages |
| A web link | Loads the page and turns it straight into PDF pages in the editor (falls back to Android's print screen on phones that don't allow that) |
| Word, Excel, PowerPoint | **Open in document app** hands the file to Word, Docs or similar, where you can print to PDF |

## Print to Pressed

Pressed also shows up as a printer. In any app's **Print** menu, tap the
printer name at the top and choose **Pressed**, then tap the print button.
The PDF is saved to your quick save folder (or **Downloads/Pressed**), and a
notification lets you open it, **Edit pages** in Pressed, or share it. Allow
notifications from the home screen to get that notification; otherwise a
short message says where the PDF went. If Pressed isn't listed, check
**Settings › Connected devices › Printing** (the home screen has a shortcut).

The app uses Material 3 and takes its colors from your wallpaper on
Android 12 and newer.

## Install it on your phone

Every push to `main` builds the app and publishes it as the **latest**
release.

1. On your phone, open this repo's **Releases** page and download
   `Pressed.apk` from **Pressed (latest build)**.
2. Open the downloaded file. The first time, Android asks you to allow
   installs from your browser or Files app; allow it and go back.
3. Tap **Install** (or **Update** for later builds).

Builds from other branches are under the **Actions** tab, in each run's
**Artifacts** section (as a zip containing `Pressed.apk`).

Every build is signed with the same key (`app/debug.keystore`), so new
builds install over old ones. That key is a public debug key, fine for
personal use; publishing to the Play Store would need a private release key.

## Building it yourself

Open the folder in Android Studio, or run:

```
./gradlew assembleDebug
```

Needs JDK 17 and the Android SDK. Minimum Android version: 8.0.

## Code layout

- `Importer.kt` reads what was shared and turns it into a list of pages.
- `PdfMaker.kt` builds the PDF with [PdfBox-Android](https://github.com/TomRoush/PdfBox-Android) and adds passwords.
- `PagesAdapter.kt` is the drag-to-reorder page grid; `ThumbLoader.kt` draws the thumbnails.
- `ShareActivity.kt` is the bottom sheet that opens from the share menu.
- `PressedPrintService.kt` is the Pressed printer; `Saver.kt` saves its PDFs and posts the notification.
- `android/print/PdfPrinter.kt` turns a loaded web page into a PDF without the print screen.
- `MainActivity.kt` is the home screen: pickers, recent PDFs and settings.
