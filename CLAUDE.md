# PocketSampler

Android app: keeps the last minutes of what the phone is playing, saves them, and
later cuts them into tagged samples. It brings scatch (QC84/sample-catcher) and scarve
(QC84/sample-carver) to the phone. Kotlin, Compose, Android 13+. See README.md for usage.

**This file is a draft that grows with the code.** Only catching exists.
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
- Every APK for Quentin is published as a GitHub release, with a new number each time, in
  `version` at the top of `app/build.gradle.kts`: patch for fixes, minor for new features,
  major when he says so. Build it with the key above, tag the commit `v0.2.0`, and attach
  the APK as `PocketSampler.apk`, always that name: the README's download link needs it.
  Don't mark it as a pre-release, or the link skips it. Never replace a published APK.
- Tests cover the ring, the levels and the FLAC files. Capture, permissions and the
  notification need checking on a phone.
- To check the FLAC files with another program: `FLAC_DIR=/some/folder ./gradlew testDebugUnitTest`.

## Architecture

`MainActivity.kt` asks for the permissions and the consent, then starts
`CatchService.kt`, which records into `Ring.kt` and shows the notification. `Levels.kt`
judges how loud it is, `Library.kt` saves, `Flac.kt` writes the format,
`CatchScreen.kt` draws. `CatchState.kt` is what the service tells the screen.

## Messages

In English and French (`values/` and `values-fr/`), in plain words. Technical detail
goes to logcat, with the tag `PocketSampler`.
