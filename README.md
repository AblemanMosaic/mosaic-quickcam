# Mosaic QuickCam

**[⬇ Download Mosaic QuickCam for Android](https://github.com/AblemanMosaic/mosaic-quickcam/releases/latest/download/MosaicQuickCam.apk)**

Mosaic QuickCam is a small Android camera app focused on a fast path from launch to capture. On Android 10 or later, open the downloaded APK and follow Android's prompt to allow installation from the browser or Files app.

The app offers single photos, Burst, Interval, Stop Motion, Merged Burst, video recording, a Now/Gallery/Kept roll, and project and photo review. Interval mode shows its effective spacing and planned first-to-last span for the selected shot count. Captures remain in the phone's media library. Backup to a folder chosen through Android's system picker is optional; provider support, including MEGA, must be checked on the phone. See [privacy and storage](docs/PRIVACY.md).

## Source and builds

The Android camera implementation is in [`app/`](app/). The maintained Mosaic Calima policy and Tessera HLIR are in [`mosaic/`](mosaic/); the Mosaic UI declaration is in [`integration/mosaic-ui-application.json`](integration/mosaic-ui-application.json). These model shared decisions and controls while Android performs camera and storage effects.

To build a debug APK, install JDK 17 and Android SDK Platform 36, then run:

```sh
./gradlew :app:checkCore :app:lintDebug :app:assembleDebug
```

On Windows, use `gradlew.bat`. The result is `app/build/outputs/apk/debug/app-debug.apk`. Release builds require a persistent signing key; see [release instructions](docs/RELEASING.md). The code is licensed under [Apache License 2.0](LICENSE).
