# PcViewer ("Viewer")

Default viewer for images, SVG, PDFs, text, audio and video on LineageOS for PCs (`lineage_pc_x86_64`), the
counterpart of Googlebook's Viewer. A normal (non-privileged) Kotlin + Jetpack Compose + Material 3 app,
package `org.lineageos.pcviewer`.

| Part | Where | What |
|---|---|---|
| `PcViewer` | `src/`, `res/` | the Compose app (`android_app`, `product_specific`, `sdk_version: "current"`) |
| `PcViewerCore` | `core/` | the viewer's logic in plain Kotlin, tested on the host |
| `PcTextEditorCore` | `packages/apps/PcTextEditor/core` | text decoding (encoding and line breaks), shared with the text editor |

## What it does

- **Look**: the content sits on a dark canvas; the file name and the actions float over it as rounded bars, and a
  zoom bar (rotate, page, zoom, fit) floats at the bottom. Over an image, PDF or video the bars fade out after three
  seconds and return on any pointer move or key. Dialogs, states and the editor panel use the same rounded cards as
  the other PC apps (`ui/Design.kt`).
- **Opens** `VIEW` and `QUICK_VIEW` of `image/*`, `application/pdf`, `text/plain`, `audio/*`, `video/*` and
  `application/ogg`, and `EDIT` of `image/*` (`content` and `file` URIs). Each file gets its own window
  (`documentLaunchMode="intoExisting"`, `taskAffinity=""`). From the launcher it shows a welcome with "Open file".
- **Images** (everything `ImageDecoder` reads): fit on open, never enlarged past actual size; zoom with the bar,
  Ctrl+Plus/Minus, the mouse wheel or a pinch, around the pointer; drag to pan within the image edges; double click
  for fit or actual size; Ctrl+0 fits; rotate the view with Ctrl+R / Ctrl+Shift+R. **Animated** GIF, WebP and
  other sequences play (`AnimatedImageDrawable`). Images over 32 megapixels are decoded subsampled.
- **SVG** is drawn by our own renderer: `core/.../SvgParser.kt` reads paths (all commands, arcs turned into
  cubic curves), rect, circle, ellipse, line, polyline, polygon, groups with transforms, inherited fill and
  stroke with opacity, linear and radial gradients, `<use>`, `<symbol>` and plain `<text>`; `SvgRenderer` draws
  them with `android.graphics`. External DTDs and entities are never read.
- **Edit** (Ctrl+E) for still images and SVG: crop by dragging the box (free, original, square, 16:9, 4:3,
  3:2), rotate, flip horizontally or vertically, brightness and contrast, previewed live. **Save** writes back
  when the format can be written (PNG, JPEG, WebP), **Save as** makes a copy through the picker. Photos are
  decoded again at full quality for saving and keep their **EXIF** data (date, camera, exposure, GPS) through
  androidx ExifInterface, with the orientation reset because the pixels are already turned. Leaving with
  changes asks first. The share sheet's Edit button lands here (see `config_preferredSystemImageEditor`).
- **Crop for other apps**: `com.android.camera.action.CROP` (the avatar picker of Settings > Users, contacts) opens
  the image straight in the editor, in the calling app's task (`CropActivity`), with the box held to the proportion
  asked for (`aspectX`, `aspectY`). Save writes the crop to `EXTRA_OUTPUT`, scaled to `outputX` by `outputY`, and
  returns it to the app; Cancel returns nothing.
- **PDF** through `android.graphics.pdf.PdfRenderer`: pages rendered only while in view, zoom relative to the
  window width (bar, Ctrl+wheel), page indicator. **Password** entry for protected files (`LoadParams`).
  **Find in PDF** (Ctrl+F) across all pages (`Page.searchText`), with highlights, "3 / 12" and previous/next.
  **Links**: web links open in the browser, page links scroll to the page (`getLinkContents`, `getGotoLinks`).
- **Fill, mark up and sign PDFs**, all through the platform's own PdfRenderer editing APIs (framework-pdf in the
  MediaProvider module, backed by `external/pdfium`; no third-party PDF engine). `PdfDocument` wraps the calls,
  `PdfEditor` holds the state, `PdfMarkup` turns marks into platform objects, `core/.../PdfMarks.kt` has the
  geometry and the undo history.
  - **Forms** (AcroForm): fields are tinted; a click on a check box, radio button or push button clicks it, a
    text field opens a box to type in (multi-line and length limits respected), a combo or list box offers its
    options (several for multiple choice lists, a typed answer for editable combos), a signature field asks for
    a signature and fits it in the field (`getFormWidgetInfos`, `applyEdit` with `FormEditRecord`). Pages are
    drawn with `RenderParams` that include form content and markup.
  - **Text selection**: a mouse drag selects text on a page (`selectContent`); Ctrl+C or Copy puts it on the
    clipboard, and the bar over the selection can also highlight or underline it. A finger still scrolls.
  - **Mark up and sign** (pen button in the top bar) opens the tools at the bottom: Select, Highlight (drag over
    text, a `HighlightAnnotation`), Underline and Draw (vector paths in a `StampAnnotation`, four pen colours),
    Note (a `FreeTextAnnotation`), Sign and Erase. Undo (Ctrl+Z) takes back marks and erasures.
  - **Signatures** are drawn with the mouse, a pen or a finger, or typed and set in a handwriting style font, in
    black or blue. A click places the signature at a default size, a drag sets its width; a faint preview follows
    the pointer. The signature goes into the page content as an image (`PdfPageImageObject`), so every viewer and
    printer shows it; it stays erasable until the file is saved.
  - **Save** (Ctrl+S, or the Save button that appears once there are changes) writes the PDF
    (`PdfRenderer.write`) through a copy in the cache over the file and reopens it at the same page; when the
    file can't be written (a read-only grant) it asks where to save a copy. **Save as** (More options) always
    asks. Leaving the file with unsaved changes asks first; printing prints the unsaved changes too.
- **Text**: read-only, monospace, selectable, decoded with the editor's detection; "Edit file" hands it to a
  text editor with `ACTION_EDIT`.
- **Audio and video** with `MediaPlayer` and our own controls: play/pause (Space), seek bar with times, back
  and forward 10 s, speed (0.5x to 2x), mute. Playback pauses when the window leaves the screen.
- **Previous / next in the folder**: DocumentsUI's quick view sends the folder's files as clip items with
  `EXTRA_INDEX`. A file opened on its own (plain `VIEW`) finds its folder too: photos, videos and audio through
  MediaStore (same `RELATIVE_PATH`) once the media permission is allowed; other files on shared storage through
  a folder the user allows once (`ACTION_OPEN_DOCUMENT_TREE` started at the file's folder; the grant is kept). A
  banner offers whichever applies. Files are ordered by name, numbers by value.
- **Rename** (F2) through `DocumentsContract.renameDocument` or MediaStore (asking for write consent when the
  file belongs to another app). **Move to trash** (Delete) through the MediaStore trash (kept 30 days);
  files that are not on shared storage can only be deleted, after a question. **Print** (Ctrl+P): images
  through androidx `PrintHelper`, PDFs as they are, text paginated in a monospace font.
- **File info**: name, type, size, date modified, and dimensions, page count or duration.
- **Select text** (Ctrl+T, or the text button over a still image): offline text recognition with Tesseract (LSTM engine,
  `jni/ocr_jni.cpp`, linked statically with `external/tesseract` and `external/leptonica`). The words found are drawn
  over the picture; drag across them to select in reading order, click a word to select it, right-click for Copy,
  Copy all text and Select all; Ctrl+C copies, Ctrl+A selects all, Escape leaves. Zoom and rotation keep working
  (`core/.../OcrText.kt`: `ImageMapping`). Small pictures (screenshots) are read at twice their size, very large
  ones shrunk (`OcrScale`). Nothing happens until the person asks: the first time, a question offers the English and
  Portuguese language files of [tessdata_fast](https://github.com/tesseract-ocr/tessdata_fast) (about 6 MB, pinned
  to a commit and checked by size and SHA-256, `OcrLanguages`), kept per user in the app's no-backup folder and
  removed with "Remove language files" in the menu. That download is the only use of the `INTERNET` permission.
  `org.lineageos.pcviewer.action.SELECT_TEXT` with an image URI opens it straight in Select text (for the
  screenshot's "Copy text" action). Without the native library in the build (`OcrNative.isAvailable`) the action is
  not shown.
- Texts in English (`res/values`) and Brazilian Portuguese (`res/values-pt`).

Googlebook's Viewer was used only as a layout reference (welcome screen, top bar actions, round previous/next
buttons, page indicator, editor tools and aspect presets, details fields). No code, images, fonts or icons were
taken from it; the launcher icon is our own vector and the UI icons come from the Material icons library.

## Tests

```sh
core/run_tests.sh                       # 109 JUnit tests of the core, with external/kotlinc and JUnit from prebuilts
python3 -m unittest discover -s tests   # UI strings: both languages, same placeholders, no em dash
tools/typecheck.sh                      # compiles core + PcTextEditorCore + Compose UI against the prebuilts and the public SDK
```

`tools/typecheck.sh` needs `packages/apps/PcTextEditor` in the tree and the coroutines jar of a previous build in
`out/soong/.intermediates`; it builds no APK. In Soong the core tests are `PcViewerCoreTests`.

## Build integration

- `device.mk`: `PRODUCT_PACKAGES += PcViewer PcTextEditor` (the viewer links `PcTextEditorCore`)
- Select text needs `external/tesseract` and `external/leptonica` (our forks, branch `lineage-24.0`, each with an
  `Android.bp`) in the manifest: `libpcviewer_ocr_jni` links `libtesseract` and `libleptonica` (NDK variant,
  `c++_static`) and goes inside the APK (`use_embedded_native_libs`), so a patch only replaces `PcViewer.apk`.
- local manifest: `<project path="packages/apps/PcViewer" name="android_packages_apps_PcViewer" remote="pc" revision="lineage-24.0" />`
- framework overlay: `config_preferredSystemImageEditor` =
  `org.lineageos.pcviewer/org.lineageos.pcviewer.MainActivity`. The share sheet (IntentResolver's
  `ImageEditorActionFactory`) resolves `ACTION_EDIT` of the shared image against that component and shows an
  Edit button.
- DocumentsUI overlay: `trusted_quick_viewer_package` = `org.lineageos.pcviewer`, so the file manager opens files
  with quick view and hands over the folder.

## Limits

- Never built with Soong or run on a device: only the host tests and the host typecheck have run.
- Audio and video use the platform's `MediaPlayer`, so only the platform's codecs and containers play.
  `external/exoplayer` exists but its modules are `visibility: ["//packages/providers/MediaProvider:__subpackages__"]`
  (the core one is private), so an app outside MediaProvider can't link it.
- Android refuses folder grants for the storage root and `Download`, so a document there (not a photo, video
  or song) opened on its own has no neighbours; media there are found through MediaStore.
- Edits of images over 32 megapixels are saved at the subsampled size. Animations are not edited (a save
  would keep one frame).
- SVG: clipping, masks, filters, patterns, embedded images and CSS style sheets are not drawn.
- PDF: no digital signature with a certificate yet (pdfium can read signatures but not create them; it needs
  our own incremental save with a `/ByteRange` and a CMS signature made with a key from `KeyChain`). XFA forms
  are not filled (only AcroForm). The platform draws only highlight, stamp, free text and text (sticky note)
  annotations, so ink, underline or shape annotations made by other apps are not shown. Selection works within
  one page. Form edits are not undone by Undo (edit the field again). Markup annotations carry no print flag, so
  some printers or viewers may leave them out when printing; signatures are page content and always print.
- Select text: English and Portuguese only; still images only (not animations, PDFs or videos); handwriting and
  stylized fonts are read poorly. The code of this feature was written without compiling it (the build machine was
  reserved): the first build checks it.

## Screenshots

Taken in QEMU/KVM at 1920x1080 from the live ISO.

![Viewer before a file is opened.](docs/screenshots/13-viewer.png)

Viewer before a file is opened.

## License

Apache License 2.0, see [LICENSE](LICENSE). Copyright 2026 Mateus Seiboth. Third-party code keeps its own
license (see Credits).

## Credits

This app is part of LineageOS for PCs and builds on:

- [LineageOS](https://lineageos.org) ([GitHub](https://github.com/LineageOS)): the platform and build tree.
- [The Android Open Source Project](https://source.android.com): the framework (PdfRenderer, ImageDecoder,
  MediaPlayer, MediaStore, DocumentsUI's quick view contract), the Kotlin compiler and the Jetpack Compose and
  AndroidX prebuilts (including ExifInterface and Print).
- [Tesseract OCR](https://github.com/tesseract-ocr/tesseract) (Apache-2.0): the text recognition engine.
- [Leptonica](http://www.leptonica.org) ([GitHub](https://github.com/DanBloomberg/leptonica), BSD-2-Clause): the
  image library Tesseract uses.
- [tessdata_fast](https://github.com/tesseract-ocr/tessdata_fast) (Apache-2.0): the English and Portuguese language
  files, downloaded by the app when the person agrees.

Thanks to everyone behind these projects. Files taken from them keep their original licenses and copyright notices.
