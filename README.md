# Swish Quest V2 for Android

This experimental version uses the live Swish Quest site and the two vision models from build 52. The debug build installs separately as **Swish Quest V2** (`com.houseofswish.swishvision.v2debug`). It uses its own local storage. Signing into the same account still connects to the same live session data. Use a test account or discard practice sessions during testing.

## Build and test

Use JDK 17 and Android SDK platform 36. Set `ANDROID_HOME` or set `sdk.dir` in an untracked `local.properties` file. The included wrapper downloads Gradle 8.13.

```sh
./gradlew :shared-core:test :app:assembleDebug
```

In Windows PowerShell run `.\gradlew.bat :shared-core:test :app:assembleDebug`. The output is `app/build/outputs/apk/debug/app-debug.apk`. The workflow on `v2-rebuild` runs the same checks and uploads the APK as an Actions artifact after success. It does not publish releases or deploy the website. Separate CI runners may use different temporary debug keys.

Debug builds use Android's default debug signing. Release builds are unsigned by default. To sign a release, supply `-Pplay` and set `PLAY_KEYSTORE_FILE` to an absolute path outside the checkout, `PLAY_KEYSTORE_PASSWORD`, `PLAY_KEY_ALIAS` (default `upload`) and optionally `PLAY_KEY_PASSWORD` (defaults to the store password). Use a secure signing key and choose an appropriate release version code before distribution.

## What to test on a phone

- Confirm the V2 icon opens independently of build 52.
- Launch the camera and check the preview with camera access both granted and denied.
- Set and adjust the rim, then compare automatic results to a manual count. Try undo, flip, and the shot chart.
- Verify that discarding a test session does not log shots. Test saving against a test account.

## Project structure

- `shared-core` contains JVM tracking, scoring, announcer logic, trajectory estimates, and replay tests.
- `app` contains the Android WebView, CameraX integration, LiteRT models, sound clips, and Compose overlays.
- Arc measurements are estimates from one camera. The audio detector checks for existing microphone permission. The tracker does not prompt for it. Audio confidence alone does not change a make or miss.
