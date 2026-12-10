<img src="art/icon-512.png" width="96" alt="Pressed icon">

# Pressed

An Android app that turns anything you share into a PDF. Share a photo, a
few photos, a text file, some text, a PDF or a web link to **Pressed**, tap
**Create PDF**, and choose where to save it.

## What it handles

| Shared | Result |
| --- | --- |
| Photos (one or many) | One page per photo, fitted to the page, landscape pages for landscape photos |
| Text or text files | Wrapped into pages |
| A single PDF | Saved as an exact copy |
| PDFs mixed with other things | Combined into one PDF (pages are converted to images) |
| A web link | Opens Android's print screen, where you pick **Save as PDF** |
| Word, Excel, PowerPoint | Not supported yet; Pressed explains how to print them from a document app |

Page size is Letter or A4, set on the home screen or the share screen.

When you share more than one file, Pressed asks whether to sort them first.
The sorting screen shows each file with a thumbnail and up/down arrows, plus
**Sort by name** and **Reverse**. You can also tap **Sort pages** any time
before creating the PDF, and turn the question off on the home screen.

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

- `ShareInput.kt` reads what was shared and sorts it into photos, PDFs and text.
- `PdfBuilder.kt` draws everything into one PDF with Android's built-in PDF tools.
- `ShareActivity.kt` is the screen that opens from the share menu.
- `MainActivity.kt` is the home screen with the page size and a file picker.
