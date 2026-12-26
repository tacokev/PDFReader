# PDF Reader

An Android app that reads documents aloud with voices that run entirely on the phone.

- **Import:** PDF (including scanned pages), EPUB, DOCX, HTML, Markdown, text, photos, pasted text and web links
- **Voices:** 10 voices and 31 languages, using [Supertonic 3](https://github.com/supertone-inc/supertonic) through [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx)
- **Reading:** sentence and word highlighting; start from any sentence, chapter or PDF page
- **Marks:** bookmark the sentence being read; press and hold text to highlight it in one of four colours, also shown on the PDF's own pages
- **Print:** print a PDF page with its highlights
- **Edit:** delete PDF pages, or change the text of a page; what you write is shown on the page and read aloud (the original file isn't changed)
- **Playback:** 0.5–3x speed, sleep timer, background playback, lock screen controls
- **Save audio:** save a whole document or the current chapter as an `.m4a` file in `Music/PDF Reader`, to play in any app
- **Updates:** checks this repository's releases once a day (can be turned off in Settings) and installs new versions from inside the app

Speech is generated on the device. On first launch the app downloads the voice files once (145 MB, checksum verified) from Hugging Face; after that, reading works offline. It also uses the network to fetch links you add; ML Kit, used for scanned text, may send usage metrics to Google.

## Build

Needs Android SDK 37 and an arm64 phone running Android 10 or later. Gradle fetches the voice engine from the sherpa-onnx releases.

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

For a signed release, create `keystore.properties` in the project root (it is ignored by git), then run `./gradlew :app:assembleRelease`:

```properties
storeFile=/path/to/release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

## Third-party components

| Component | Licence |
|---|---|
| Supertonic 3 voice model | See `app/src/main/assets/licenses/Supertonic-LICENSE.txt` |
| sherpa-onnx | Apache 2.0 |
| PdfBox-Android | Apache 2.0 |
| jsoup | MIT |
| Inter typeface | SIL OFL 1.1, see `app/src/main/assets/licenses` |
| ML Kit text recognition | Google ML Kit terms |
