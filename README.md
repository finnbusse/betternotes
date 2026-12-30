# BetterNotes

Handwriting-first notes for Android tablets: notebooks, infinite whiteboards and PDF annotation
with audio-synced ink and full text search. Material 3 Expressive UI ("ink & paper") on a native
Rust ink engine.

One idea decides where everything goes: whoever searches shall find it, whoever does not need it is never
confronted with it (`docs/DESIGN.md`).

## Features

- **Notebooks** with page formats and paper templates (blank, ruled, squared, dotted, Cornell,
  graph, isometric, music staves – each with or without margin where it applies), paper colours,
  a PDF of one's own as paper (letter paper with a logo, for example)
  and page management (add, duplicate, reorder, delete, bookmarks, move or copy pages to another
  notebook) in a page panel beside the page; pull past the last page for a new one.
- **Whiteboards** on an infinite canvas.
- **Library** with nested folders that lie among the notebooks (drag things into them), tags,
  pinned notebooks, trash, multi-tab
  editing, and two notebooks at once inside the editor on tablets, side by side or one above the
  other.
- **Ink**: fountain pen, ballpoint and felt tip with pressure and tilt, highlighter that stays
  behind text and lies on the printed lines of a PDF, stroke and pixel eraser, lasso (move, scale,
  rotate, recolour, duplicate), shape recognition (hold to snap, or the shape tool), laser pointer,
  palm rejection.
- **PDF**: import, annotate, tappable links, export that keeps the original pages, links and
  outline and adds ink as vectors; PNG export.
- **In class**: a worksheet or a photo shared from another app lies behind the page that was open
  with one tap, and the pages of today can be shared alone, with the date in the name of the file.
- **Images, stickers, emoji and rich text boxes** (sticky notes, lists, formatting); scan
  worksheets with the camera straight into the notebook.
- **Audio notes** recorded in the background; ink is linked to the recording by time.
- **Search** across titles, typed text, PDF text and (with the on-device model downloaded)
  recognised handwriting.
- **Backup and restore** of the whole library as one file, automatically into a folder or to a
  WebDAV server (IServ, Nextcloud), incrementally and safe against interruption.
- **Import from GoodNotes** (its PDF export, as a zip or a folder, with the folder structure).
- **Data safety**: every finished stroke is written to a log on the disk at once, pages are written
  atomically with their previous version kept, damaged files are detected, kept and restored,
  failing saves are retried and reported. Deleted pages and recordings go to a trash for 30 days,
  a page can go back to its earlier states, a damaged database is rebuilt from the pages, and a
  copy of the library in the tablet's documents folder survives uninstalling the app
  (`docs/DATA-SAFETY.md`).
- English and German.

## Project layout

| Path | Contents |
| --- | --- |
| `app/` | Android app (Kotlin, Jetpack Compose, Room) |
| `engine/crates/bn-core` | ink engine: model, storage, stroke geometry, tile renderer, editing |
| `engine/crates/bn-pdf` | PDF toolkit: links, text, export composition |
| `engine/crates/bn-jni` | JNI surface (`libbetternotes_engine.so`) |
| `docs/ARCHITECTURE.md` | structure, contracts, conventions |
| `docs/DESIGN.md` | design language and the rendered reference specimen |
| `docs/SHAPES.md` | shapes: how they are recognised, catch each other and are edited (from 1.5) |

## Building

Requirements: JDK 21, Android SDK (platform 37.2, build-tools 37) and NDK 29.0.14206865, Rust
with the targets `aarch64-linux-android`, `armv7-linux-androideabi`, `x86_64-linux-android`, and
[`cargo-ndk`](https://github.com/bbqsrc/cargo-ndk). Gradle builds the Rust engine itself.

```bash
./gradlew :app:assembleDebug
```

```bash
./gradlew :app:testDebugUnitTest
```

```bash
cd engine && cargo test --workspace
```

Unit tests run on the JVM (Robolectric) against a host build of the engine; screenshot tests
write their images to `app/build/outputs/roborazzi/`.

### Release signing

Create `keystore.properties` in the project root (it is git-ignored, never commit a key):

```properties
storeFile=signing/your-release.jks
storePassword=…
keyAlias=…
keyPassword=…
```

```bash
./gradlew :app:assembleRelease
```

Without `keystore.properties` the release build is signed with the debug key. An update can only
be installed over an existing installation when both were signed with the same key.

`app/src/main/baseline-prof.txt` names the code that Android should compile ahead (the editor, the
library and what they stand on), and the build packages it. For an app from a store that is enough.
One that is installed by hand would only be compiled some night later, so as a last step

```bash
scripts/embed-profile.sh app/build/outputs/apk/release/app-release.apk BetterNotes.apk
```

puts the same profile where Android 15 and later looks for it while installing. The script aligns
the APK and signs it again with the key from `keystore.properties`, and writes the new file only
when signature, certificate, alignment and every other entry of the APK are what they were. It
needs Python 3, the build tools and the command line tools of the Android SDK (`ANDROID_HOME`).

### Preview

`./gradlew :app:assemblePreview` builds the same app as "BN Vorschau" with the application id
`de.finnbusse.betternotes.preview`. It is installed beside the real one, with its own library and its own
folder for the copy on the device, so new things can be tried without a risk for real notebooks. It is
signed with the debug key.

## Licences

The bundled fonts Google Sans Flex and Newsreader are licensed under the SIL Open Font License
(see `licenses/`). Icons are Material Symbols (Apache 2.0). All libraries and their licences are
listed in `licenses/THIRD-PARTY.md` and in the app under Settings › About › Licences.
