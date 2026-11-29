# Architecture

This document describes the target architecture and marks what is already
implemented. Update it in the same commit as any change to modules, layers or
flows. The reasons behind each choice are in the [ADRs](decisions/README.md).

## Overview

```mermaid
flowchart LR
    subgraph Input
        F[PDF / EPUB file] --> I[Importer]
        G[Project Gutenberg catalogue] -->|HTTPS download, allowlisted| I
    end
    I -->|copy + SHA-256| S[(App storage)]
    I --> X{Extractor}
    X -->|EPUB| E[EPUB parser<br/>textkit]
    X -->|PDF text layer| P[PdfBox]
    X -->|scanned page| O[ML Kit OCR]
    P --> L[Layout lines]
    O --> L
    L --> C[Cleanup + chapters<br/>textkit]
    E --> N[Normalized book]
    C --> N
    N --> DB[(Room + chapter files)]
    DB --> R[Segment renderer]
    R -->|sentence audio| XP[ExoPlayer]
    XP --> FP[Facade player<br/>chapter timeline]
    FP --> MS[MediaSession]
    MS --> UI[Compose UI]
    MS --> LS[Lock screen / notification / headset]
```

The core idea: **text becomes audio one sentence at a time, and a standard
media player plays that audio.** The same player therefore works for any voice
engine, and Media3 provides background playback, lock-screen and headset
controls, audio focus, "becoming noisy" handling and pitch-preserving speed.
See [ADR 0003](decisions/0003-sentence-audio-rendering-with-media3.md).

## Modules

| Module | Kind | Responsibility | Status |
|--------|------|----------------|--------|
| `:textkit` | Pure Kotlin/JVM library | Book model, EPUB parsing, PDF/OCR text cleanup, chapter detection, sentence segmentation, speech normalization, progress and time estimates | implemented (format detection, model, EPUB, text, estimates, PDF/OCR layout cleanup) |
| `:app` | Android application | UI, import, PDF/OCR adapters, TTS engines, rendering, playback service, persistence | in progress (shell, library, import, voices, playback) |

`:app` depends on `:textkit`; `:textkit` never depends on Android. Anything
that can be pure Kotlin goes to `:textkit` so it is fast to test
([ADR 0004](decisions/0004-pure-jvm-textkit-module.md)).

## Build facts

- Gradle 9.9 (wrapper with pinned checksum), AGP 9.5 with built-in Kotlin,
  Kotlin 2.4, KSP, Hilt; versions live in `gradle/libs.versions.toml`.
- `compileSdk` 37.2 (required by current AndroidX), `targetSdk` 37
  ([ADR 0014](decisions/0014-target-android-17.md)), `minSdk` 26;
  Java/Kotlin bytecode target 17.
- APKs are split per ABI (`arm64-v8a` for phones, `x86_64` for the emulator)
  because ML Kit and the neural voices ship native code.
- sherpa-onnx and piper-phonemize (offline neural voices, ADR 0018) are
  published only on GitHub releases: the build downloads their AARs from the
  releases into `app/libs/` (not kept in git) and refuses any file that does
  not match its pinned SHA-256 (`fetchVendoredLibraries`,
  [app/libs/README.md](../app/libs/README.md)).
  Only the Portuguese espeak-ng data ships (`assets/espeak-pt/`), with the
  English, German, French and Polish dictionaries it can switch to; the
  library's data for every language is left out by `ignoreAssetsPattern`.
- The Gradle daemon runs on a provisioned Temurin JDK 21
  (`gradle/gradle-daemon-jvm.properties`).
- Quality gates in `./gradlew check`: unit tests, Android Lint (warnings
  reviewed, missing translations are errors), detekt (`config/detekt/`),
  Spotless + ktlint with Compose rules.

## `:app` packages

Base package: `com.giovannimartins.rreader`.

| Package | Responsibility | Status |
|---------|----------------|--------|
| `data` | Room database (`db`), book file storage (`files`), library repository (`library`), DataStore settings (`settings`: `SettingsRepository` with the listener's `Appearance`: `TextSize`, `ThemeChoice`, `ReadingFont`) and learned speaking rates | implemented |
| `importer` | `BookIntake` (picker/share/view URIs → signature check, size-limited copy, SHA-256 dedupe, book row), `ImportBookWorker` + `BookImportProcessor` (parse and persist; recognized pages deleted when the import ends), `BookParser` per format (`EpubBookParser`, `PdfBookParser`: text layer, then `PdfOcr` for scanned pages) taking a `ParseRequest` with an `ImportProgressListener`, `ImportJobs` (one unique WorkManager job per book: enqueue, cancel when the book is removed, observe progress), `ImportNotifications` (progress notification of the `dataSync` foreground service) | implemented |
| `pdf` | PdfBox text extraction (`PdfLayoutExtractor`: positioned lines, outline and document info within `PdfLimits`), `PdfRenderer` page rendering (`FirstPageCoverRenderer`: first page → JPEG cover; `PdfPageRasterizer`: pages → bitmaps for OCR within `OcrLimits`), text recognition behind `PageTextRecognizer` (`MlKitPageTextRecognizer`: bundled ML Kit Latin model → layout lines through textkit's `OcrPageLayout`), `PdfOcr` (recognizes the pictured pages without a usable text layer within `OcrLimits`, one page at a time app-wide through `OcrGate`, resumable through `OcrPageStore`), `NativeCallMarkers` (notes each call into native code while it runs, so a cover or page that crashes the process twice is skipped) | in progress (text-layer PDFs; OCR in Phase 4) |
| `tts` | `SpeechEngine` interface; `RoutingSpeechEngine`, the engine the app renders with (neural voices to `SherpaOnnxEngine`, the others to `SystemTtsEngine`, multi-engine Android TTS → WAV); `VoiceIds` (system, neural and "phone" voice ids), `AudioCache`, `WavInfo`, `PcmWav`, `SegmentRenderer` (segment → cached WAV, 300 MB LRU trim), `SpeakingRateTracker` (per-voice rate learned from rendered audio, kept across restarts through `SpeakingRateStore`), `RenderSpeeds` (the speeds a voice renders at), `RenderSpeedTracker` (per-voice render cost on this phone, kept through `RenderCostStore`) | implemented |
| `playback` | `PlaybackService` (`MediaSessionService`, trusted controllers only), `ReaderPlayer` facade (chapter playlist over an internal ExoPlayer), `SegmentFeeder` (render-ahead window), `Prerenderer` (`PrerenderJobs`/`PrerenderWorker`: slow voices rendered ahead while charging and nobody listens), `VoiceSelector`, `ChapterPlans`, `SeekTargets`, `PositionSaver`, `PlaybackRepository`, `ListeningStatus` (spoken segment, sleep timer and listening session), `ReaderCommands` (custom session commands), `SleepTimer` | implemented |
| `tts/neural` | Offline neural voices ([ADR 0018](decisions/0018-offline-neural-voices.md)): `NeuralVoices` (the nine voices, most recommended first, and their seven `VoicePackage`s pinned by size and SHA-256), `VoiceModelHttp` (the `HttpsClient` for `VoiceModelHosts`), `VoicePackageStore` (`filesDir/voices/{package}`, installed state), `VoicePackageDownloader` (space check, resumable download, SHA-256, `VoicePackageArchive` unpacking), `VoiceDownloads` (`WorkManagerVoiceDownloads`: one `VoiceDownloadWorker` job per package, Wi-Fi unless mobile data was accepted); `SherpaOnnxEngine` (the neural `SpeechEngine`) over `NeuralRuntime` (`SherpaOnnxRuntime`: piper-phonemize with the shipped Portuguese espeak-ng data, `EspeakData`, and sherpa-onnx models), with `NeuralText`, `KokoroPhonemes` and `NeuralAudio` preparing text, phonemes and audio, and `NeuralCallMarkers` noting each native call so one that killed the app twice is not made again | implemented |
| `nativecall` | `NativeCallNote`: the note on disk of the call into native code being made, under a key of ids and numbers only; the next process reads the note a crash left behind, and a call in which the process died twice in a row is skipped (SR-4). PDF imports use it through `NativeCallMarkers`, the neural voices through `NeuralCallMarkers` | implemented |
| `work` | Helpers shared by WorkManager jobs (`reportingProgress`: conflated progress publishing) | implemented |
| `net` | `HttpsClient`, the only way to the network: HTTPS GETs through an `HttpTransport` (`UrlConnectionTransport` on `HttpsURLConnection`), every address and redirect checked by the client's `HostAllowlist`, media type, size and redirect limits, and resuming an interrupted download from where it stopped (`Range`, HTTP 206) | implemented |
| `catalog` | Free public-domain catalogue (Project Gutenberg, [ADR 0017](decisions/0017-free-catalogue-from-project-gutenberg.md)): `CatalogHttp`, the `HttpsClient` for `CatalogHosts` with the `CatalogUserAgent`; `CuratedCatalog` (curated classics from an asset), `CatalogRepository` (OPDS search through `GutenbergEndpoints`, pages kept in memory by `SearchCache`), `CatalogDownloads` (`WorkManagerCatalogDownloads`: one unique `DownloadBookWorker` job per book, needing a connection) running `CatalogDownloader` (EPUB → temporary file → `BookIntake.importFile`), `NetworkStatus` (offline or not, from the system's default network) | implemented |
| `ui` | Compose screens, ViewModels, navigation (`TopDestination`: Biblioteca, Explorar, Vozes, Ajustes; `ShellNavigationBar`), theme and design system (`ui/theme`: both colour schemes, `RReaderTheme` with the text size, the reading fonts; `ui/components`: `ScreenSurface`, `FitOrScrollColumn`, and `AppAlertDialog`, `AppModalBottomSheet` and `AppDropdownMenu`, which keep the text size in their windows); `ui/settings`: Ajustes tab (`SettingsViewModel`, read by the app's root too, `SettingsScreen`); `ui/player`: `PlaybackConnection` (`MediaController` while the app is visible), mini player, full player with speed, chapters, time left and the sleep timer; `ui/library`: progress and time left (`LibraryTimeLeft`), "Add a book" opening `ui/importer`'s `ImportScreen` as a page of the tab; `ui/reader`: follow-along reader (`ReaderViewModel`, `ReaderChapter`); `ui/components`: `BookCover`, time-left text (`timeLeft`); `ui/explore`: Explore tab (`ExploreViewModel`: curated classics, search, downloads, offline state); `ui/voices`: Voices tab (`VoicesViewModel`: the nine neural voices with their emblems (`VoiceEmblem`, `VoiceLooks`), bundled samples (`VoiceSamplePlayer`), downloads, deletion, the phone's voice and its other voices named apart by `PhoneVoiceLabels`), `SystemSettings`; `ui/about`: About and licences (`AboutViewModel`, `AboutContent`, licence texts in `assets/licenses/`); `ui/player` also has the voice chooser (`VoiceChooserViewModel`, `VoiceChoices`, `VoiceChooserSheet`) | in progress (shell, library, explore, add book, voices, player, settings) |
| `di` | Hilt modules (dispatchers, application scope, database, WorkManager) | implemented |

## Layering rules

```mermaid
flowchart TB
    UI[ui: composables] --> VM[ui: ViewModels]
    VM --> REPO[data: repositories]
    VM --> PB[ui: PlaybackConnection]
    PB -->|MediaController| PS[playback: PlaybackService]
    REPO --> SRC[Room / files / DataStore]
    REPO --> TK[textkit]
    PS --> TTS[tts]
    PS --> REPO
    TTS --> TK
```

- Composables only render state and emit events.
- ViewModels expose immutable UI state as `StateFlow` and call repositories
  or `PlaybackControls` (implemented by `PlaybackConnection` over a
  `MediaController`).
- Repositories own data access and map errors to sealed types.
- The playback service is the only owner of the player; the UI talks to it
  through a `MediaController`. Commands Media3 has no name for ("read from
  here", the sleep timer) are custom session commands (`ReaderCommands`), and
  state it does not model (the segment being spoken, the sleep timer) reaches
  the UI through `ListeningStatus` (see [Spoken segment and app commands](#spoken-segment-and-app-commands)).

## Key flows

### Import

```mermaid
sequenceDiagram
    participant U as User
    participant A as App (Importer)
    participant W as Import job (WorkManager)
    participant T as textkit
    participant D as Room + files
    U->>A: pick / share a file (content:// URI)
    A->>A: validate type by signature, size limits
    A->>D: copy to filesDir/books/{id}/source, SHA-256 dedupe
    A->>W: enqueue import(bookId)
    W->>W: PDF: PdfBox text layer, then ML Kit for pages without one (stored page by page)
    W->>T: parse / clean / segment chapters
    T-->>W: normalized book
    W->>D: chapters as JSON, book row READY
    D-->>U: library shows the book
```

### Playback

```mermaid
sequenceDiagram
    participant U as Listener (app visible)
    participant C as PlaybackConnection
    participant S as PlaybackService + MediaSession
    participant P as ReaderPlayer (facade)
    participant F as SegmentFeeder
    participant R as SegmentRenderer + SpeechEngine
    participant X as Internal ExoPlayer
    U->>C: tap a book
    C->>S: setMediaItem(bookId), prepare(), play()
    S->>P: commands (foreground service starts now, ADR 0014)
    P->>P: load chapters, saved position, voice, speed
    P->>X: prepare() (audio focus requested)
    P->>F: restart at the saved position
    F->>R: render the segment holding it, then the next ones
    R-->>F: WAV files (cached), measured durations
    F->>X: append items (render-ahead window)
    X-->>P: item transitions, state, focus changes
    P-->>S: one item per chapter, position in chapter
    S-->>U: notification, lock screen, headset, UI
```

1. The UI connects a `MediaController` to `PlaybackService` while the app is
   visible and opens a book with `setMediaItem(bookId)`, `prepare()` and
   `play()`. The book resumes at the start of the segment that holds its
   saved reading position, a little earlier when it was left more than five
   minutes ago (see [Resume rewind](#resume-rewind)).
2. The `SegmentFeeder` plans each chapter with textkit's `SegmentPlanner`,
   applies `SpeechNormalizer` to each segment (skipping blank speech) and has
   the `SegmentRenderer` turn it into a WAV file in the audio cache. It keeps
   at least two minutes and four segments rendered ahead of the playing one,
   continuing into the next chapters. Neural voices render at the listening
   speed (`RenderSpeeds`) and the internal player stretches only what is left
   (`SegmentSpeed`), see [ADR 0022](decisions/0022-render-at-the-listening-speed.md).
3. Rendered segments are appended to the internal ExoPlayer's playlist; the
   pauses the voice leaves around sentences sound natural. If the internal
   player runs out of audio, the facade reports buffering and playback
   continues as soon as the next segment is queued. How fast each voice
   renders on the phone is measured (`RenderSpeedTracker`); the Voices tab
   marks the voices too slow there at the chosen speed.
4. The facade player exposes one item per chapter with a position and
   duration derived from characters and the voice's speaking rate (media
   time, ADR 0006). Seeks map to a reading position, then to the segment that
   holds it, and rebuild the internal playlist from there. ±15 s cross
   chapter boundaries and are clamped to the book; headset next/previous are
   ±15 s. The end of the book is `STATE_ENDED`.
5. The reading position is saved on every segment change, pause, stop and
   release, and (throttled) on seeks; the speed is saved in the settings.
6. The internal player handles audio focus (phone calls, other apps),
   "becoming noisy" (headphones unplugged) and a local wake lock; the facade
   mirrors the resulting pauses and suppressions.

### Spoken segment and app commands

```mermaid
flowchart LR
    P[ReaderPlayer] -->|publishSegment| LS[(ListeningStatus<br/>in-process singleton)]
    LS -->|StateFlow| VM[ViewModels]
    VM --> C[PlaybackConnection]
    C -->|custom session command| CB[ReaderSessionCallback]
    CB -->|validated ReaderCommand| P
```

- **State to the UI.** The facade publishes the segment being spoken
  (`SpokenSegment`: book, chapter, character range), the sleep timer
  (`SleepTimerState`) and the listening session (`ListeningSession`: the open
  book, its voice, whether it is being listened to, which the pre-render job
  also reads, and the voice the phone's voice replaces, if any) in
  `ListeningStatus`, a Hilt singleton that the player and the ViewModels
  share. It changes when the
  internal player moves to another segment and as soon as a seek or the start
  position is resolved (before its audio is rendered), and clears when a book
  closes or the player is released. This works because the playback service
  runs in the app's own process (see Threading); moving it to another process
  would require publishing the same values as session extras instead. The UI
  only reads it: every change to playback still goes through the
  `MediaController`.
- **Commands from the UI.** `ReaderCommands` encodes commands Media3 has no
  name for as custom session commands: `READ_FROM` carries a reading
  position (chapter, offset) and plays from the start of the segment that
  holds it; `SET_SLEEP_TIMER` carries a duration (up to 12 hours) or "end of
  chapter", and `CANCEL_SLEEP_TIMER` turns the timer off; `REFRESH_VOICE`
  says that the voice of the open book may have changed (see
  [Voice changes](#voice-changes)). `ReaderSessionCallback` grants them only to controllers that run
  as this app (same uid, which the system reports), except Media3's media
  notification controller, which relays notification actions that any app
  can send to the exported service; it validates the arguments and passes a
  typed `ReaderCommand` to `ReaderPlayer.handle`. Requests from any other
  controller get `ERROR_PERMISSION_DENIED`, invalid requests get
  `ERROR_BAD_VALUE`, requests that do not apply (no book open) get
  `ERROR_INVALID_STATE`. The session has a random id and the service hands it
  to trusted controllers only, so media buttons and notification actions that
  other apps send as start intents are ignored (SR-7).

### Voice changes

A voice chosen while a book is open takes effect at once, at the segment being
spoken, without reopening the book:

1. The UI saves the choice first: the default voice in the settings (Voices
   tab, or "for all books" in the player's voice chooser, which also makes the
   book follow the default), or the book's own voice (`books.voice_id`, "this
   book only"). Deleting a neural voice resets a default that named it.
2. It then sends `REFRESH_VOICE` through `PlaybackControls.refreshVoice`
   (only while a book is open).
3. `ReaderPlayer` asks `PlaybackContent.voiceFor(bookId)`, which applies
   `VoiceSelector` to the saved choices and the installed voices: the book's
   own voice, else the default voice, else the phone's voice (`phone`, the
   best offline Portuguese voice of the system engines), else any offline
   Portuguese voice. A voice that is not installed (a deleted neural voice)
   is skipped, so listening falls back to the default and then to the phone.
   The lookup is asynchronous, so a newer `REFRESH_VOICE` cancels the lookup
   of an older one that has not finished: the last choice wins.
4. When the voice differs, the player re-anchors at the current position and
   restarts the feeder from the start of the segment that holds it with the
   new voice (a playing book keeps playing, a paused one renders ahead), and
   adopts the new voice's speaking rate for chapter durations. A failure the
   old voice caused (`NO_VOICE`, `SPEECH_FAILED`) is cleared, so listening
   continues; with no voice left at all, the player fails with `NO_VOICE`.

A neural voice that cannot start (`ENGINE_UNAVAILABLE`: a model or library
that does not load, memory running out, or a start that killed the app twice)
does not leave the book without a voice. The feeder tries the segment once
more, since the engine released what it had loaded; when it fails again, the
player falls back to the phone's voice (`PlaybackContent.phoneVoice`) for the
rest of the session, the player's life: listening goes on from the start of
the segment being spoken, and `REFRESH_VOICE` or a book opened later that
names that voice get the phone's voice instead. The listening session names
the replaced voice (`ListeningSession.replacedVoice`), and the full player
says it ("Não foi possível usar a voz Dora. O livro continua com a voz do
celular.", a polite live region for TalkBack). Choosing another voice ends the
notice. Without a phone voice, or when the phone's voice itself cannot start,
the player fails with `NO_VOICE` as before.

### Follow-along reader

```mermaid
sequenceDiagram
    participant P as ReaderPlayer
    participant L as ListeningStatus
    participant V as ReaderViewModel
    participant R as ReaderScreen
    participant C as PlaybackConnection
    P->>L: spoken segment (book, chapter, range)
    L-->>V: StateFlow
    V->>V: chapter text (PlaybackContent) → ReaderChapter on Default
    V-->>R: paragraphs, highlight, following
    R->>V: drag (stop following), "Back to the reading", tap (paragraph, offset)
    V->>C: readFrom(chapter, segment start)
    C->>P: READ_FROM custom command
```

- The full player's "Text" button opens the reader over the player; back
  returns to the player. It shows the chapter being read: the spoken
  segment's chapter, else the player's current chapter.
- `ReaderChapter` splits the chapter text into paragraphs
  (`Chapter.paragraphRangesOf`) and plans its segments with the same
  `SegmentPlanner` as the player, on the `Default` dispatcher. The text is a
  `LazyColumn` with one item per paragraph, so long chapters scroll smoothly;
  only the paragraph being read carries an `AnnotatedString` highlight of the
  spoken segment (primary colour behind it).
- **Auto-follow**: while following, the highlighted line is kept between 10 %
  and 80 % of the screen and otherwise scrolled to 25 % (a far paragraph is
  jumped to first). A drag by the listener stops following (programmatic
  scrolls do not count); "Back to the reading" follows again and scrolls
  back. While not following, the chapter shown stays put even when the
  voice moves on to the next chapter.
- **Read from here**: a tap maps the character under the finger to the
  segment that holds it (or the next one between sentences) and sends
  `readFrom` with that segment's start, which plays from there. TalkBack
  users get "Read from here" on each paragraph (its first sentence). After
  reading from a chapter left behind, the reader stays on it until the voice
  gets there.
- **Text size**: A− and A+ step through 0.85×–2× (`ReaderTextScale`), saved
  as `readerTextScale` in the settings; sizes are in sp, so the app's text
  size and the system font scale apply on top (see [Appearance](#appearance)).
- **Reading font**: the text is in the listener's reading font
  (`ReadingFont`, from the settings with the text size: Atkinson Hyperlegible
  Next or Literata, `readingTextStyle`); everything else on the screen stays
  in the app's typeface.

### Appearance

The listener chooses how every screen looks in the Ajustes tab: the text
size, the theme and the reading font.

```mermaid
flowchart LR
    S[(DataStore settings)] --> R[SettingsRepository.appearance]
    R --> VM[SettingsViewModel<br/>StateFlow, activity scope]
    VM --> M[MainActivity: launch screen,<br/>system bar icons]
    VM --> T[RReaderTheme<br/>colour scheme, font scale]
    T --> UI[Every screen]
    T -->|App dialogs, sheets, menus| W[Their own windows]
    A[Ajustes tab] -->|setTextSize, setTheme, setReadingFont| VM
```

- **One source.** `SettingsRepository.appearance` reads the three choices
  from DataStore (keys `text_size`, `theme`, `reading_font`, saved as stable
  words rather than code names); a missing, unknown or damaged value gives its
  default (`NORMAL`, `DARK`, `ATKINSON`), as does any value of another type.
  `SettingsViewModel` holds it as a `StateFlow` in the activity's scope; the
  Ajustes tab gets the same instance and saves changes through it, so a
  change reaches every screen at once, without a restart.
- **Root.** `MainActivity` keeps the launch screen until the appearance is
  read (null until then), so the first screen already has the listener's
  theme and text size, then draws `RReaderApp` inside
  `RReaderTheme(darkTheme, textSize)`. `ThemeChoice.isDark()` turns "the
  phone's choice" into the phone's dark theme setting. The status and
  navigation bar icons follow the theme (`SystemBarStyle.auto` with the
  theme's darkness); the launch screen stays night blue.
- **Text size.** `RReaderTheme` provides `LocalDensity` with the phone's font
  scale times the step (1, 1.15, 1.3 or 1.5), so every size in sp grows, with
  Compose's non-linear scaling of large text. Dialogs, sheets and menus open
  in windows of their own whose content gets the phone's density back, so
  screens use `AppAlertDialog`, `AppModalBottomSheet` and `AppDropdownMenu`
  (`ui/components/AppWindows.kt`), which read the density where they open and
  apply it again inside; the dialog's text also scrolls. Screens scroll when
  they get taller than the screen; the player keeps `FitOrScrollColumn`, and
  its cover gives way when no room is left. The tab labels take the largest
  size, up to the listener's, at which the longest fits its tab on one line,
  never less than at the phone's normal size (`ShellNavigationBar`).
- **Theme.** `colorSchemeFor(darkTheme)` picks `RReaderDarkColorScheme` or
  `RReaderLightColorScheme` (docs/design/brand.md); screens use theme roles
  only, so both apply everywhere.

### Resume rewind

After a long pause the listener has lost the thread, so listening resumes a
little before where it stopped (`ResumeRewind`):

- A pause is long when it lasted more than 5 minutes. `PauseClock` notes when
  listening stopped (pause, stop, failure, a focus loss, or the start of an
  interruption such as a phone call) on the facade's clock, which keeps
  counting while the phone sleeps.
- On resume after a long pause (play, or the end of a long interruption),
  the facade restarts the feeder with a rewind: the start is one segment
  earlier or 10 seconds of text (media time at 1.0×) earlier, whichever is
  the smaller rewind, and then, as always, the start of the segment that
  holds that point. It crosses chapter boundaries and never goes before the
  start of the book, so the first segment of a book just starts again.
- A book opened again (for example after the app was closed) applies the same
  rule to the time since its position was saved (`PlaybackBook.pausedFor`,
  from the position's `updated_at`), unless a chapter was asked for.
- Seeks, chapter jumps, "read from here" and opening another book forget the
  pause: listening then starts exactly where it was sent.

### Sleep timer

The `SleepTimer` lives in the facade player, inside the `mediaPlayback`
foreground service, so it works with the screen off and is allowed to change
the volume on Android 17 ([ADR 0014](decisions/0014-target-android-17.md)).

- **After a duration** (the player offers 5, 10, 15, 30, 45 and 60 minutes):
  the time runs only while audio plays (`isPlaying`), so pauses, phone calls
  and waits for rendered audio do not use it up. During the last 10 seconds
  the internal player's volume falls linearly to zero in 100 ms steps; then
  the facade pauses (saving the position) and only afterwards restores the
  full volume, so the next play starts at normal volume.
- **End of chapter**: the fade follows the audio left in the chapter being
  played (queued segment durations ÷ speed), known once the chapter's last
  segment is queued. Listening pauses when the internal player moves on to
  the next chapter, or when it runs out of rendered audio right at the end of
  a chapter. The end of the book turns the timer off.
- The timer is a listening-session setting: it keeps running when another
  book is opened, ends with the player, and is not persisted. Its state is
  published in `ListeningStatus` (the countdown in whole seconds).
- It is scheduled with Media3's `Clock`, which the facade receives
  (`Clock.DEFAULT` in the app), so tests drive it with a `FakeClock`.

### Voice packages

The neural voices ([ADR 0018](decisions/0018-offline-neural-voices.md)) are
downloaded on demand from the official sherpa-onnx releases, one package per
model: one Kokoro archive (132 MB) holds Dora, Alex and Santa, and each Piper
voice has its own (67 MB).

```mermaid
sequenceDiagram
    participant U as Listener
    participant J as Voice download job (WorkManager)
    participant H as VoiceModelHttp
    participant G as github.com + release asset host
    participant S as VoicePackageStore
    U->>J: Download (Wi-Fi, or mobile data once accepted)
    J->>S: room for the archive and the unpacked files?
    J->>H: GET the release archive (Range when resuming)
    H->>G: HTTPS, allowlisted host
    G-->>H: 302 to release-assets.githubusercontent.com
    H->>G: HTTPS, redirect checked against the allowlist
    G-->>H: 200 (or 206 with the rest), at most the pinned size
    H-->>J: voices/.downloads/{package}-{pin}.part
    J->>J: size and SHA-256 must match the pinned values
    J->>S: unpack the kept files into voices/.staging, move to voices/{package}
    S-->>U: the voice can be used
```

- **Catalogue.** `NeuralVoices` lists the voices in the order they are
  recommended and pins each package: archive name, size, SHA-256 and the
  files kept (name in the archive, name on the phone, exact size).
- **Download.** `WorkManagerVoiceDownloads` queues one unique job per package
  that needs a Wi-Fi (unmetered) connection, or any connection after the
  listener accepted mobile data; a waiting job is replaced by a new choice, a
  running one is left alone. `VoicePackageDownloader` checks the free space,
  then fetches through `VoiceModelHttp`, resuming a partial archive with an
  HTTP range and starting over once when the server will not resume. The
  partial archive is named after the first 16 hex digits of the pinned
  SHA-256, so a pin that changes starts over instead of resuming old bytes
  into the new archive (those are deleted). A failure that may pass (a lost
  connection, a busy server) keeps the partial file, and the job tries again,
  each attempt waiting 30 seconds longer than the one before. It gives up
  after six attempts in a row that received nothing new (counted in
  `{package}-{pin}.stalls` next to the partial archive), not after a number
  of attempts: WorkManager's attempt count also grows each time the system
  stops the job (the Wi-Fi was lost, background work's ten-minute limit),
  which a long download meets several times, and doubling waits would soon
  reach hours. Cancelling waits until WorkManager
  has cancelled the job, so no attempt starts afterwards, then deletes what
  arrived. It also removes a download that failed: WorkManager keeps a failed
  job failed when it is cancelled, so the job is first replaced by an untagged
  placeholder that would not start for a year, and the placeholder is
  cancelled. When the app opens (`MainActivity`, which runs only in the app's
  own process), `VoiceDownloads.discardLeftovers` deletes what no waiting or
  running job will finish: the partial archives and unpacking folders of
  downloads that failed or were cancelled, of earlier pins and of earlier
  versions of the app.
- **Moving to a new phone.** Device transfer leaves `files/voices` out
  (`data_extraction_rules.xml`): voices are downloaded again there, checked
  against their pins, instead of copying about half a gigabyte trusted by
  file sizes alone. A default voice that is not installed falls back to the
  phone's voice (see [Voice changes](#voice-changes)).
- **Deletion.** `NeuralVoiceLibrary.delete` deletes a package's files under
  the engine's lock (`SherpaOnnxEngine.deleting`): the render in progress
  ends first, the package's model is released, and the renders that were
  waiting find the package gone (`VOICE_UNAVAILABLE`) instead of loading a
  model whose files are being deleted.
- **Verification and installation.** The archive must have the pinned size
  and SHA-256; it is then unpacked by `VoicePackageArchive`, which keeps only
  the expected entries under the catalogue's names (regular files of their
  pinned sizes, each flushed to the disk once written), and the staging folder
  is moved into place. A package is installed when every kept file is there with
  its exact size; a download that finds its package installed deletes what an
  earlier one left (a process that died between moving the package into place
  and deleting the archive).

### Voices tab

The owner's device test asked for pictures on the voices and found that the
phone's voices all had the same name. The tab now shows:

- **The nine neural voices**, most recommended first, each on a card with its
  own emblem (an abstract mark: a shape of its own in a brand colour,
  `VoiceEmblem`, never a face), its name, a short description ("Feminina ·
  mais natural"), "Ouvir", which plays the sample bundled with the app at
  once, and one main action: "Baixar · 132 MB", the download's progress with
  "Cancelar", "Usar esta voz", or "Em uso" (a border and the words, never
  colour alone). A download that failed says why, with "Tentar de novo",
  which resumes it, and "Remover", which deletes what it received and offers
  "Baixar" again. A ready voice can be deleted after a confirmation that says
  how much space it frees and which voices share its file. No licence text
  appears on the cards.
- **Downloads.** On Wi-Fi (or offline) a download waits for Wi-Fi; on mobile
  data the tab first asks whether to download now or wait for Wi-Fi
  (`ConnectionCheck`).
- **The phone's voice** ("Voz do celular"), the `phone` choice, with its own
  emblem and a sample spoken by the phone's best offline Portuguese voice.
- **Other phone voices**, folded away, named by engine and number
  (`PhoneVoiceLabels`: "Google · Voz 1", "Samsung · Voz 1"), never twice the
  same; engines with the same short name keep their full system label. The
  toggle tells TalkBack whether they are shown ("Expandido", "Recolhido")
  and offers the matching expand or collapse action.
- **About and licences** at the end of the list (outside the main flow).

Choosing a voice makes it the default and sends `REFRESH_VOICE`, so a book
that follows the default continues with it at once (see
[Voice changes](#voice-changes)); deleting the voice in use falls back to the
phone's voice the same way. Samples play with ExoPlayer as media, so a book
being listened to pauses while a sample plays; they stop when the tab is
left. The player's "Voz" button opens a compact chooser with the same emblems
and names (the installed neural voices and the phone's voice), which asks
whether the choice is for this book only or for every book.

### About and licences

`AboutScreen`, a full screen over the app opened from the Voices tab, shows
the app's version, the address of the source code (selectable, and "Abrir no
navegador"), why the installed app is under the GPL 3.0 (it includes
piper-phonemize and espeak-ng, ADR 0018), every component with its licence,
and the terms of the voice models. Licence texts ship in `assets/licenses/`
(GPL 3.0, Apache 2.0 with the PdfBox and Apache Commons notices, MIT for the
app, ONNX Runtime, jsoup and Bouncy Castle, the OFL of each font) and open in a
full-screen reader, paragraph by paragraph; terms published on the web (ML
Kit, the Creative Commons licences of the Piper voices) open in the browser.

### Neural speech

`SherpaOnnxEngine` renders a segment for a neural voice into the same WAV
cache as the phone's voices, so playback does not change (ADR 0003):

1. **Text.** `NeuralText` trims the segment and turns its dialogue dashes into
   300 ms pauses (read as a symbol a dash can become a spurious vowel): a dash
   at the start is a pause before the speech, and a dash that opens a new line
   of dialogue inside a segment of merged sentences (after the end of a
   sentence or a colon, as in ". — Não.") splits it into parts spoken one after
   the other with the pause between them. A dash after a word ("Uma noite —
   disse ele — fria") is left to the voice.
2. **Phonemes.** sherpa-onnx 2.x no longer phonemizes text, so
   `SherpaOnnxRuntime` asks piper-phonemize (espeak-ng, voice `pt-br`, for
   every voice: Kokoro's default is English) for one array of IPA code points
   per sentence. espeak-ng reads the Portuguese data shipped in
   `assets/espeak-pt` (with the English, German, French and Polish
   dictionaries it can switch to), copied once to `noBackupFilesDir/espeak-ng-data/`
   (`EspeakData`), each file synced to disk before a `.complete` marker is
   written, so a crash or power cut never leaves a marked copy with a file
   cut short. `PhonemizerText` first turns letters of other alphabets
   into spaces, since their dictionaries are not shipped. For Kokoro, `KokoroPhonemes` merges `tʃ dʒ aɪ eɪ` into
   Kokoro's single symbols `ʧ ʤ I A`, as its reference front end does.
3. **Model.** The voice's model speaks the phonemes as its speaker (Kokoro:
   Dora 42, Alex 43, Santa 44; Piper: 0) on up to four CPU threads, with the
   model's own pauses (silence scale 1). The model of the last package used
   stays loaded; another package's voice replaces it. A model takes up to
   142 MB of native memory, so it is released after two minutes without
   renders (`SherpaOnnxEngine.IDLE_RELEASE`), when the system asks the app for
   memory while no voice speaks (`RReaderApplication.onTrimMemory`: in the
   background or with memory running low, not when only the screen is
   hidden), and before its package is deleted; the next render loads it
   again. A render cancelled while the model speaks stops after the current
   sentence.
4. **Audio.** For Kokoro, `NeuralAudio` first notches out the narrow tones
   its int8 model leaves at 4.8 and 9.6 kHz (`ModelFamily.artifactTones`: a
   thin metallic whistle on headphones; Q 60, two passes per tone, the sound
   around them changes by less than 0.1 dB). It then removes the DC offset with
   a 20 Hz high-pass,
   trims silence at both ends of each part to 40 ms, joins the parts with the
   dialogue pause, applies the voice's gain (measured in
   the evaluation so every voice is about as loud, never past 0.98 of full
   scale) and adds a 250 ms pause after the speech; `PcmWav` writes 16-bit
   mono PCM at the model's rate (24 kHz Kokoro, 22.05 or 16 kHz Piper).

Failures are typed: a missing package is `VOICE_UNAVAILABLE`; a library or
model that does not load, a missing native method (`LinkageError`) or memory
running out (`OutOfMemoryError`) is `ENGINE_UNAVAILABLE`, with the model
released; anything else the native code throws is `RENDER_ERROR`. Text without
phonemes becomes a short pause.

**Crashes in native code** (SR-4). espeak-ng and ONNX Runtime can crash the
process on some input, which nothing can catch: the playback service dies, and
without care every resume would render the same segment and die again, and
WorkManager would run the pre-render job into it again and again. So, as PDF
imports do (`NativeCallNote`), `NeuralCallMarkers` notes each call into native
code in `noBackupFilesDir/neural.inflight` from just before it starts until it
returns: starting espeak-ng (`phonemizer`, once per process), loading a model
(`load <package>`) and speaking a segment (`speak <voice> <hash>`: the first 16
hex digits of the SHA-256 of the segment's text; never the text). Renders run
one at a time, so one note serves the whole app; each process reads the note
the previous one left behind before its first call.

- A segment whose speech killed the app twice in a row becomes a short pause
  (250 ms, after the dialogue pause if it starts with one), which the
  renderer caches like any audio, so listening and the pre-render job go past
  it and do not try it again while it is cached. One death alone loses nothing.
- A phonemizer or a model that killed the app twice in a row as it started is
  not started again: the voice fails with `ENGINE_UNAVAILABLE` before any
  native call, which keeps the note, so the next process refuses it too, until
  another neural call succeeds or the package is deleted.

### Catalogue

The Explore tab offers free public-domain books from Project Gutenberg
([ADR 0017](decisions/0017-free-catalogue-from-project-gutenberg.md)).

- **Curated classics.** `CuratedCatalog` reads
  `assets/catalog/curated.json`: 26 classics in Portuguese, each a Gutenberg
  ebook number with its title, author and a short description. Showing them
  needs no network.
- **Search.** `CatalogRepository.search` asks Gutenberg's OPDS search feed
  for one page (25 books) of `<words> l.pt`, the filter for books in
  Portuguese, through `CatalogHttp` (`application/atom+xml`, at most 1 MiB);
  textkit's `GutenbergFeedParser` reads it. The next page is asked for only
  when the listener wants more results, through the feed's `next` link once
  `CatalogHosts` accepts it. Pages stay in memory for 15 minutes
  (`SearchCache`, 20 pages). A missing or broken connection is `OFFLINE`; any
  other failure, `UNAVAILABLE`.
- **Download.** "Download" queues a unique `DownloadBookWorker` job for the
  ebook (`WorkManagerCatalogDownloads`) that runs only with a connection, so a
  book asked for offline downloads once the phone is back online.
  `CatalogDownloader` fetches the EPUB 3 into a temporary file in private
  storage and hands it to `BookIntake.importFile`, the intake of shared files:
  signature check, 300 MB limit, SHA-256 duplicate check (an already imported
  book is reported as such), book row and import job. When the site answers
  5xx or 429 or cannot be reached, the book is asked from Gutenberg's
  official mirror (ADR 0019). A failure that may pass is tried again after
  15 seconds within the same job, but no new try starts two minutes after the
  first (`DownloadRetryPolicy`, ADR 0020). The job publishes whether it is
  receiving the book from the site (with its percentage) or the mirror, or
  waiting to try again, and ends with the book's id or a `DownloadFailure`,
  read back by ebook number as a `DownloadState` for the books the screen
  shows; "Cancel" cancels the job. Jobs are
  found by their unique names and carry no tag naming their book, since
  WorkManager logs tags (SR-8).
- **License.** The EPUB parser drops Gutenberg's header, credits and license
  (`GutenbergBoilerplate`), so listening starts with the book itself.
- **Screen.** `ExploreViewModel` combines the curated classics, the search
  (`SearchUiState`), the downloads by ebook number, leaving out books removed
  from the library since so they can be downloaded again, and
  `NetworkStatus`, which says when the phone is offline. Each book has one
  large "Download" button that becomes the download's progress, "Open in the
  library" or the reason it failed with "Try again". Showing the tab makes
  no request.

```mermaid
sequenceDiagram
    participant U as Listener
    participant J as Download job (WorkManager)
    participant H as CatalogHttp
    participant G as www.gutenberg.org
    participant M as gutenberg.pglaf.org (mirror)
    participant I as BookIntake + import job
    U->>J: Download (queued until there is a connection)
    J->>H: GET /ebooks/{id}.epub3.images
    H->>G: HTTPS, allowlisted host
    G-->>H: 302 to /cache/epub/{id}/pg{id}-images-3.epub
    H->>G: HTTPS, redirect checked against the allowlist
    G-->>H: 200 application/epub+zip (at most 100 MB)
    opt the site answers 5xx or 429, or cannot be reached
        J->>H: GET /cache/epub/{id}/pg{id}-images-3.epub
        H->>M: HTTPS, allowlisted host
        M-->>H: 200 application/octet-stream
    end
    H-->>J: temporary file in private storage
    J->>I: importFile: signature, size, SHA-256 dedupe, book row
    I-->>U: the library shows the book being prepared
```

## Persistence

| What | Where | Notes |
|------|-------|-------|
| Books, chapters metadata, reading positions, per-book voice | Room (`rreader.db`) | Schema versioned; exported to `app/schemas/` for migration tests |
| Settings (default voice, speed, reader text size, appearance) | DataStore (`settings`) | `notifications_asked` (`NotificationPromptStore`) records that the app asked once for notifications (ADR 0025). The default voice is a phone voice, a neural voice (`neural:<key>`) or `phone`, the phone's own voice; nothing chosen means `phone`. The appearance is `text_size` (`normal`, `large`, `larger`, `largest`), `theme` (`dark`, `light`, `phone`) and `reading_font` (`atkinson`, `literata`); a value that is missing, unknown or of another type reads as the default |
| Voice samples | `assets/voices/samples/{voice}.ogg` | Bundled, about 7–10 s of each neural voice (Ogg Opus, 290 KB in all), played before any download (`scripts/make_voice_samples.py`) |
| Learned render costs per voice (`render:<voice id>`, seconds of rendering per second of speech) | DataStore (`speaking_rates`, `RenderCostPreferences`) | Measured on this phone; loaded when the app starts, saved right after a change, then at most every 30 s |
| Learned speaking rates per voice, last voice that read | DataStore (`speaking_rates`, `SpeakingRatePreferences`) | Apart from the settings because they are measured, not chosen. Restored before the first book plays (`PlaybackRepository.load`) and for the library's time left; saved right after a change, then at most every 30 s |
| Original file | `filesDir/books/{bookId}/source.{pdf,epub}` | Private app storage |
| Normalized chapters | `filesDir/books/{bookId}/chapters/{index}.txt` | UTF-8 text, immutable after import |
| Covers | `filesDir/books/{bookId}/cover` | Raw image bytes as extracted or rendered |
| Recognized pages | `filesDir/books/{bookId}/ocr/{page}.json` | Lines text recognition read on a page and the time it took (versioned JSON); written as each page is read so a stopped import resumes, deleted when the import ends (ADR 0015) |
| Neural native call marker | `noBackupFilesDir/neural.inflight` | The call into native code a neural voice is making (`phonemizer`, `load <package>` or `speak <voice> <text hash>`), written before the call and deleted after it; read by the next process, so a call it died in twice in a row is not made again (SR-4) |
| Native call marker | `filesDir/books/{bookId}/native.inflight` | The call into native code (cover, opening for recognition, a page) the import is making, written before the call and deleted after it; one left behind tells the next run where the process died, and a call it died in twice in a row is skipped (SR-4); deleted when the import ends |
| Catalogue download in progress | `filesDir/imports/{uuid}.part` | The EPUB being received; deleted once the intake copied it into the book's folder, or when the download fails |
| Catalogue search pages | Memory only (`SearchCache`) | At most 20 pages, each for 15 minutes; search words are never written to disk |
| Voice packages | `filesDir/voices/{package}/` (`model.onnx`, `tokens.txt` and, for Kokoro, `voices.bin`) | Only the files the catalogue names, at their pinned sizes; a download in progress is `voices/.downloads/{package}.part` (kept to resume), an installation being unpacked `voices/.staging/{package}/`; deleted from the Voices tab |
| Rendered audio | `cacheDir/tts/{bookId}/{voiceHash}/{chapter}-{start}-{end}[@x{speed × 100}].wav` (the suffix for audio rendered at another speed than 1.0×) | `voiceHash` hashes the voice's id and its render version (`Voice.audioKey`; for the neural voices the espeak-ng data version and a speech revision, `NEURAL_RENDER_VERSION`), so audio rendered before the voice changed how it speaks is not reused; trimmed to 300 MB, least recently used first, keeping the render-ahead window; safe to delete |

## Invariants

- A **reading position** is `(chapterIndex, charOffset)` into the normalized
  chapter text ([ADR 0006](decisions/0006-reading-position-as-chapter-and-char-offset.md)).
  Times and percentages are estimates derived from it.
- **Normalized text is immutable after import.** If the normalization
  algorithm changes, existing books keep their text (or a migration re-maps
  positions explicitly).
- **Untrusted input never escapes validation:** archive entry names are never
  used as file paths, XML is parsed without DTDs, parsing runs with limits.
- **No network access** happens without an explicit user action, and only
  through an `HttpsClient`, over HTTPS to the hosts of its `HostAllowlist`
  (`CatalogHosts` for the catalogue), mirrored by the network security config,
  which trusts no other host.

## Threading

- Coroutines with injected dispatchers: `IO` for files and database,
  `Default` for parsing and segmentation, `Main` for UI.
- Imports, OCR, catalogue and voice downloads and long pre-rendering run in
  WorkManager so they survive process death; downloads also wait for a
  connection (`NetworkType.CONNECTED`, or `UNMETERED` for a voice package
  waiting for Wi-Fi). The render-ahead window of the playing book runs inside
  the playback service instead.
- **Rendering ahead.** While a book whose voice may be slower
  than real time (`Voice.slowToRender`: the Kokoro voices) is open but not
  being listened to (just opened, paused, stopped), the player asks
  `PrerenderJobs` to render it ahead: when it opens or its voice changes
  that way, and each time listening stops. One WorkManager job for the whole
  app (`prerender`; no tag names the book) runs, on battery too, while the
  battery is not low and storage is enough, in WorkManager's `dataSync`
  foreground service with a silent progress notification
  (`PrerenderNotifications`; an ordinary job when the platform refuses it),
  see [ADR 0024](decisions/0024-render-ahead-on-battery.md). Asking
  again for the book and voice asked for last keeps the job as it is
  (`ExistingWorkPolicy.KEEP`: a running job goes on, and the count of its
  runs stays); another book or voice replaces it. The last request is kept
  in memory only, so the first one after the app starts replaces the job.
  `Prerenderer` renders from the book's saved position, with the same
  segments, speech text and cache files as the `SegmentFeeder`, up to an hour
  of audio (about 170 MB, within the 300 MB cache), so listening later finds
  the audio ready. It never competes with listening, which the voice serves
  one render at a time: it reads the listening session (`ListeningStatus`)
  and does not start, or stops after the sentence being spoken, while a book
  is listened to (playing, or waiting for audio) or while the open book is
  read by a neural voice of another package, whose model it would replace
  (Kokoro is 142 MB, a Piper model about 63 MB); and its renders are
  background renders, which wait before each segment while the player fills
  its render-ahead window (`SegmentRenderer.inForeground`). Each render
  writes its own temporary file, deleted if the render stops half-way, so the
  player and the job never write into each other's file. WorkManager runs a job again
  when the process died in it, so a job started three times without ending is
  given up (`PrerenderWorker.MAX_RUN_ATTEMPTS`); a segment that crashes the
  native code is skipped after two deaths anyway (see [Neural speech](#neural-speech)).
- While text recognition runs, the import job asks WorkManager to run it in
  its foreground service with the `dataSync` type and a progress
  notification; if the platform refuses (the job started in the background),
  it goes on as a normal job, which the system may stop and WorkManager runs
  again, resuming from the stored pages (ADR 0015). Progress goes through
  WorkManager (`setProgress`), observed through `ImportJobs`. One page at a
  time is drawn and recognized in the whole app (`OcrGate`).
- Parsing a book blocks, so `BookImportProcessor` runs it with
  `runInterruptible`: a cancelled import interrupts the thread, and the PDF
  extractor, which checks between pages and glyphs, and the EPUB parser,
  which checks at every element, stop. Anything else a parser or the storage
  throws ends the import as failed (out of memory or stack: "too complex";
  database or file errors: "could not be saved"; the rest: "damaged"), so a
  book never stays "being prepared" because of it. An import started ten
  times without ending, because the system kept stopping it or its process
  kept dying in it, is given up as too complex (`ImportBookWorker`).
- The playback service runs in the main process as a foreground service of
  type `mediaPlayback`. The facade and the internal ExoPlayer live on the
  main looper; chapter text is read on `IO`, planned on `Default`, and
  rendering results are applied back on the main looper.

## Security

See [security.md](security.md) for the threat model, trust boundaries and the
security requirements each component must meet.
