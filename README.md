# PocketSampler

Keeps the last seconds, up to a minute, of whatever your phone is playing in memory. When you
hear something worth keeping, press **Save**: the sound becomes a FLAC file.

Then cut samples from it with your fingers, and save them with a name and tags.

It brings [scatch](https://github.com/QC84/sample-catcher) and
[scarve](https://github.com/QC84/sample-carver) to Android. Finding samples by tag comes later.

Made for a Google Pixel 4 XL with Android 13. It needs Android 13 or later.

Written by an AI (Claude), directed and tested by a human (Quentin).

## Install

Turn on *USB debugging* in the phone's developer options, plug it into the computer, then:

```sh
curl -fL -o ~/Downloads/PocketSampler.apk https://github.com/QC84/PocketSampler/releases/latest/download/PocketSampler.apk
adb install -r ~/Downloads/PocketSampler.apk
```

The same two commands update the app: the link always gives the latest version. All
versions are on the [Releases page](https://github.com/QC84/PocketSampler/releases).

Opening the APK on the phone may work too, but it failed on the phone used for testing
(Pixel 4 XL, Android 13): Google Play Protect doesn't know the app, and its scan got in the way.

## Use

1. Choose the buffer length, from 5 to 60 seconds, and press **Start**.
2. Android asks for the *microphone* permission, then whether PocketSampler may
   *record the screen*. Both are the only way to hear other apps: the microphone
   isn't used, and no picture is recorded. The second question comes back at
   every start.
3. Listen to your music or radio in any app.
4. Press **Save**, in PocketSampler or in its notification, which also works on the
   lock screen. You keep listening, and it keeps catching.
5. The file is saved at once as `catch-<date>-<time>.flac`. To give it a name, use the
   field that appears in the app, or **Rename** in the notification.

The files are in `Music/PocketSampler/Raw`: 24-bit, stereo, 48 kHz. An existing file is
never replaced: if a name is taken, `-2` is added. Spaces become `-`, like in scarve.

**Stop** empties the buffer, so PocketSampler asks first. A save that has begun goes to its end.

The meters work like those of `scatch monitor`: up at once, then down at 20 dB per
second. The white marker shows the latest peak, and **CLIP** stays red for 2 seconds
after the loudest level a file can hold.

### Cutting samples

Press **Cut samples**, at the top, then a capture. **Raw** lists what you caught, and **Sliced**
the samples you cut, with their tags. Tick a raw recording when you have taken what you wanted
from it: it is only a reminder, forgotten if you uninstall the app.

**Open a file** opens any other FLAC file,
mono or stereo. You need it for captures made before the app was last reinstalled:
Android no longer shows them to PocketSampler, but they are still on the phone.

The strip at the top is the whole recording, with a frame around the part shown below.

| Do this | To |
|---|---|
| Drag the **Start** or **End** line | Move that marker. The orange one is selected. It stays in the first third of the screen (End: the last third) and the sound slides under it, so you see what matters |
| Drag anywhere else, or on the strip | Scroll |
| Double-tap | Zoom in there. Keep the second tap down and slide it to zoom in (down) or out (up) |
| Tap with two fingers | Zoom out |
| Pinch | Zoom |
| **Shift**, then tap between the markers | Put the play cursor there, the white line with a triangle |
| Tap or hold **◀ ▶** | Move the selected marker a little. The further you zoom in, the finer it is |
| Tap or hold **− +** | Zoom around the selected marker, down to single values of the sound |
| Tap **Start** or **End** under the waves | Select that marker, and go to it |
| Slide a finger on **Start** or **End** under the waves | Lock that marker, so that it can't move, or unlock it. A padlock shows it |
| **Play** | Listen to the sample, from Start |
| **Shift** | Hold it, or tap it to keep it on: **Play** starts from the cursor, and **◀ ▶ − +** go faster |
| **Loop** | Play it again and again. Works while it plays too |
| **↺**, at the top | Put both markers back at the ends, unlocked. It asks first |
| **Save this sample** | Choose a name, add tags if you like, and save |

- **Tags** are single words, always in lowercase: a space ends one, so write `lo-fi`. Tap a tag to
  remove it, or one of those used before to add it. They are written inside the sample as its
  genre, like in scarve. Once it is saved, the tags shown are those read back from the file.
- The markers can move while it plays: you hear it about a quarter of a second later, a little
  more with Bluetooth. The screen stays on. The sound stops when you
  leave the app, when the phone rings, or when the headphones are unplugged.
- Other apps make a pause while you listen, except while catching: that would leave a
  hole in the buffer. What you play in PocketSampler is never caught.
- The samples are in `Music/PocketSampler/Sliced`, as 24-bit FLAC files with exactly
  the sound you heard: no fade, and the markers never snap. The capture isn't changed.
  Those cut before version 0.5.0 are still in `Music/PocketSampler/Samples`: use **Open a file**.
- Closing a recording forgets its markers.
- An open recording is unpacked in temporary storage, not in memory. That takes about
  17 MB per minute, given back when you close it. It can last 3 hours at most.

### Which apps can be recorded

Each app decides, and Android gives no way around it. An app that refuses is
silent for PocketSampler, which then says **Nothing to hear** after 5 seconds.

| App | |
|---|---|
| Deezer, YouTube, YouTube Music, Apple Music, Amazon Music | Should work, [according to RootlessJamesDSP](https://github.com/timschneeb/RootlessJamesDSP), which listens in the same way |
| Spotify, SoundCloud | Refuse, according to the same list |
| Radio France, Firefox, Chrome | Tried on the Pixel 4 XL |

### When something goes wrong

- **Android ends the recording**, for example because another app starts recording
  the screen: what was caught before is kept, and can still be saved.
- **A save fails**, for example because the phone is full: no half-written file is
  left, and the sound is still in memory. Try again.
- **The phone is locked**, on newer versions of Android than 13: they end the recording by
  themselves then. The Pixel 4 XL, with Android 13, isn't concerned.
- **Android closes PocketSampler**, or the phone restarts: the sound in memory is lost.

### Memory

1 MB for 5 seconds, 16 MB for 60. While it runs, the screen shows what the
whole app really uses, also in percent of the phone's memory.

### Leaving it on for hours

The memory doesn't grow: the oldest sound is dropped as the new one comes in, and
nothing is written on the phone until you press **Save**. What to know:

- it uses some battery, even when nothing plays, because the phone can't fully sleep;
- Android may close it if memory runs short, and the buffer is then lost. So save
  soon after hearing something good.

## How it works

```
other apps ──► CatchService ──► Ring (the last seconds, in memory)
Save       ──► Ring.snapshot() ──► Flac ──► Music/PocketSampler/Raw

a capture  ──► Unflac ──► Recording (a temporary file, and a summary to draw)
Play       ──► the slice ──► Player
Save       ──► the slice ──► Flac ──► Music/PocketSampler/Sliced
```

The code in `app/src/main/kotlin/` is commented for learning. Start with
`CatchService.kt` for catching, and `Carving.kt` for cutting.

## Build it yourself

You need Java 21 and the Android SDK ([Android Studio](https://developer.android.com/studio)
installs both). Android refuses an update that is signed with another key: your own build
doesn't install over a downloaded one, or over one built on another computer. Uninstall
that one first. Your recordings stay on the phone.

```sh
./gradlew lintDebug testDebugUnitTest   # the checks that GitHub runs
./gradlew assembleRelease               # app/build/outputs/apk/release/app-release.apk
```
