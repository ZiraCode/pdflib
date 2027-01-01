<div align="center">

<img src="docs/logo.svg" width="112" alt="pdflib">

# pdflib

**Read PDFs on Android with Kotlin.**<br>
Add links, bookmarks, text search and selection to Android’s <code>PdfRenderer</code>.

![Android](https://img.shields.io/badge/Android-7.0%2B-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.2-7F52FF?logo=kotlin&logoColor=white)
![Permissions](https://img.shields.io/badge/Permissions-0-0F7B5F)
[![License](https://img.shields.io/badge/License-Apache--2.0-0F7B5F)](LICENSE)

**English** · [Español](README.es.md)

</div>

---

Android draws the pages. pdflib reads the document structure and tells you where each link and search match appears. You can use the parser on its own, add highlights to your own reader, or embed the optional viewer.

## Find text in a PDF

Run this on a background thread. Search is lazy, ignores case and accents, and can match a phrase across lines.

```kotlin
import io.github.ziracode.pdflib.PdfDocument
import java.io.File

fun findMatches(file: File, query: String) {
    PdfDocument.open(file).use { doc ->
        for (hit in doc.search(query).take(10)) {
            println("${hit.pageIndex + 1} → ${hit.rects}")
        }
    }
}
```

Page indices start at zero. Rectangles use points measured from the top left of the displayed page, after cropping and rotation. Use `doc.links(i)` for links, `doc.outline()` for the bookmark tree and `doc.text(i)` for lines with character bounds.

## Installation

For a local build, check out pdflib next to your app and add `includeBuild("../pdflib")` to the app’s `settings.gradle.kts`. Enable `google()` and `mavenCentral()`. Choose the modules you need in `build.gradle.kts`.

```kotlin
dependencies {
    implementation("io.github.ziracode:pdf-core:0.1.0")
    implementation("io.github.ziracode:pdf-android:0.1.0")
    implementation("io.github.ziracode:pdf-view:0.1.0")
}
```

Once 0.1.0 is available on Maven Central, remove `includeBuild` to use the published artifacts.

| Module | Use it for |
|---|---|
| `pdf-core` | Read files, byte arrays or random-access sources on the JVM or Android. Only requires the Kotlin standard library. |
| `pdf-android` | Open seekable Android file descriptors and content URIs. Includes `pdf-core`. |
| `pdf-view` | Embed an Android viewer. Includes `pdf-core` and uses AndroidX RecyclerView. |

For a content URI, pass `ParcelFileDescriptorSource.open(contentResolver, uri)` to `PdfDocument.open`. The adapter lives in `io.github.ziracode.pdflib.android`.

## Android viewer

Pinch to zoom up to 5×, double tap to toggle between 2.5× and fit width, or drag in any direction. Long press a word and move the handles to adjust the selection with a magnifier. Selection and copying work within one page.

Open the same file with `PdfRenderer` and `PdfDocument` on a single-thread executor. Create `PdfRendererSource(renderer, document)` there and bind it on the UI thread.

```kotlin
val viewer = PdfView(this)
setContentView(viewer)
viewer.onLink = { action ->
    if (action is PdfAction.GoTo) viewer.goToDestination(action.destination)
}
viewer.bind(source, source.pageSizes, worker)
```

Call `viewer.unbind()` before closing both readers on the same executor. The [sample](sample/src/main/kotlin/io/github/ziracode/pdflib/sample/MainActivity.kt) shows the full lifecycle, internal links and search highlights.

## Privacy and limitations

- Read-only, with no network access, permissions or bundled native libraries. The parser limits resource use and ignores scripts and launch actions. Validate external URIs in your app before opening them.
- Text extraction requires a text layer. Existing OCR text is searchable. Image-only scans need separate OCR.
- The parser supports standard RC4 and AES-128/256 encryption. On `PdfException.Code.ENCRYPTED`, retry with `PdfDocument.open(file, password)`. An incorrect password returns `WRONG_PASSWORD`. The app decides how to enforce `doc.permissions`. Rendering encrypted documents depends on the platform renderer.

## Build and test

Use JDK 17 and Android SDK 36. The Gradle wrapper runs unit tests, parser fuzzing, lint and the API 24 compatibility check.

```sh
./gradlew build
./gradlew :sample:installDebug
```

On Windows, use `gradlew.bat`.

## Support and security

Support is best effort. For bugs, include the library version, Android version and a minimal example free of personal data. For vulnerabilities, use **Security → Report a vulnerability** on GitHub. Keep sensitive PDFs out of public issues. Security fixes target the latest release. We aim to acknowledge private reports within two weeks.

## License

pdflib is licensed under [Apache 2.0](LICENSE). The viewer includes code adapted from docreader under the [MIT license](pdf-view/src/main/resources/META-INF/LICENSE-docreader.txt).

ZiraCode releases the [test documents](corpus/) and their [sources](corpus/sources/) under [CC0](https://creativecommons.org/publicdomain/zero/1.0/). They were generated with Chromium, LibreOffice Writer and pdfTeX with hyperref. The encrypted variants use LibreOffice or qpdf.

---

<div align="center">
<sub>Made by <a href="https://ziracode.github.io">ZiraCode</a></sub>
</div>
