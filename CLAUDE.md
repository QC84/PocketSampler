# PocketSampler

Android app: keeps the last seconds of what the phone is playing, saves them, and
later cuts them into tagged samples. It brings scatch (QC84/sample-catcher) and scarve
(QC84/sample-carver) to the phone. Kotlin, Compose, Android 13+. See README.md for usage.

**This file is a draft that grows with the code.** Finding samples by tag doesn't exist yet.
A design decision is written here by the PR that codes it, once Quentin has
tried it, not before.

## Dev setup

```sh
./gradlew testDebugUnitTest --tests '*RingTest'   # one test class
./gradlew lintDebug testDebugUnitTest             # what CI runs; no phone needed
./gradlew assembleRelease                         # the APK to install
```

- An APK only installs over another one signed with the same key. That key,
  `app/pocketsampler-release.keystore` and its `.properties`, is kept out of git: this
  repository is public. Put both back before building an APK for Quentin's phone.
- Every APK for Quentin gets a new number, `version` in `app/build.gradle.kts`: patch for
  fixes, minor for new features, major when he says so. `release.yml` publishes it as a
  GitHub release when it reaches main, or when Quentin runs it by hand on a branch. The
  APK is always called `PocketSampler.apk`: the README's download link needs it.
- Tests cover the ring, the levels, the FLAC files, the markers, the zoom, the tags,
  how smoothly the play cursor moves, and what is played when the markers move. Capture, playback, fingers, permissions and the notification need checking on a phone.
- To check the FLAC files we write with another program: `FLAC_DIR=/some/folder ./gradlew testDebugUnitTest`.
  To check that we read those of another program: the same with `UNFLAC_DIR`.

## Architecture

`MainActivity.kt` asks for the permissions and the consent, then starts
`CatchService.kt`, which records into `Ring.kt` and shows the notification. `Levels.kt`
judges how loud it is, `Library.kt` saves, `Flac.kt` writes the format,
`CatchScreen.kt` draws. `CatchState.kt` is what the service tells the screen.

For cutting, `Carving.kt` holds the state and does the work, and `CarveScreen.kt` draws
and follows the fingers. `Unflac.kt` reads the format, `Recording.kt` unpacks the file and
measures the waves, `Marks.kt` holds the markers and the zoom, `Player.kt` plays
(its `Route` follows the markers when they move),
`Tags.kt` reads the typed tags and suggests those used before. How the
buttons feel is set by the constants at the top of `CarveScreen.kt`.

## Messages

In English and French (`values/` and `values-fr/`), in plain words. Technical detail
goes to logcat, with the tag `PocketSampler`.
