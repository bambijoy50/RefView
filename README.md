# RefView

A floating reference image board for Android 9 and later. Native Kotlin, no third-party libraries, no internet permission.

## Build

**Android Studio:** open this folder, let it sync, and press Run.

**GitHub, no computer setup needed:** push this folder to a repository. The *Build APK* action runs on each push. Open the finished run, download `RefView-apk`, unzip it and install the APK.

**Command line** (JDK 17 and the Android SDK): `./gradlew assembleDebug`

## Controls

Editor:

| Gesture | Result |
|---|---|
| Drag / pinch | Pan / zoom the board |
| Tap an image | Select it |
| Drag the selected image | Move it |
| Pinch on the selected image | Resize and rotate (sticks at right angles) |
| Long press and drag | Pick up any image |
| Double-tap | Focus an image; again to see everything |

**Crop:** select an image and tap *Crop*. Drag the corners, sides or middle of the box, and pinch to zoom in. The original is kept, so opening Crop again can widen it, and *Whole image* removes the crop.

Images can also be shared to RefView from other apps.

Floating window: drag the header to move it and the corner to resize it. The header buttons show everything in grey, change opacity (the current value is shown on the left), lock, edit, minimise and close.

**Lock** sends touches to the app underneath. Tap the padlock bubble to unlock. Android 12 and later only allow this for windows up to about 80% opaque, so a locked window becomes slightly see-through.

## Code

| File | Job |
|---|---|
| `Board.kt` | Items, camera and layout maths. No Android code, so it is unit tested |
| `Store.kt` | The board: undo, saving, importing, image cache |
| `BoardView.kt` | Drawing and gestures, used by both screens |
| `MainActivity.kt` | Full-screen editor |
| `FloatingService.kt` | Window over other apps, and the bubble |

`app/debug.keystore` is a shared debug key, so that new builds install over old ones. Create a private key before publishing.

## Ideas not built yet

Several boards, export or import of a board file, colour picker, text notes, multi-select, GIF playback.
