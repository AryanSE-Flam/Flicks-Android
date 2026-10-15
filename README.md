# Flicks

An Android app that renders the Flicks web creative/player
(`https://flicks.flamapp.live/...`) inside a native `WebView`, wrapped with Jetpack Compose
via `AndroidView`.

## Stack

- Kotlin + Jetpack Compose (Material 3)
- `android.webkit.WebView` + `androidx.webkit` (for document-start JS injection)
- Min SDK 24, target/compile SDK 37

## Project structure

- `app/src/main/java/com/project/flicks/MainActivity.kt` — the `WebView` host
  (`FlicksWebView` composable), WebView settings, and a document-start JS patch that works
  around several real bugs found in the hosted player on some WebView builds (see below).
- `docs/webview-white-canvas-fix.md` — root-cause writeup for a white-canvas rendering bug
  encountered on real devices and the fixes applied.

## Building

```bash
./gradlew :app:installDebug
```

Requires a connected device or emulator (`adb devices`).

## Known WebView workarounds

`MainActivity.kt` injects a small JS patch before the hosted page runs, to work around:

1. The player's own responsive-sizing CSS collapsing to `0×0` on some WebView builds.
2. The player ending up vertically mis-centered as a result.
3. A Shadow-DOM-specific compositing bug where the player's canvas renders correctly
   internally but never reaches the composited screen — worked around by mirroring its
   frames onto a canvas in the light DOM.

Details, evidence, and recommended follow-ups (for the web team and as a potential
WebView/Chromium bug report) are in [`docs/webview-white-canvas-fix.md`](docs/webview-white-canvas-fix.md).
