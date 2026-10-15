# WebView White Canvas — Root Causes & Fixes

**Symptom:** `WebView` loading `https://flicks.flamapp.live/vuvvqo` showed a blank white
screen on real devices (Samsung SM-A156E, MediaTek MT6835, Android 16, WebView
153.0.8010.57), even though logcat showed VP9 decode running and WebGPU/Dawn initializing.

Diagnosis required reading the actual page source, piercing the player's Shadow DOM, and
reading live pixel data back from its canvas via injected JavaScript (see
`buildDocumentStartScript` in `app/src/main/java/com/project/flicks/MainActivity.kt`).
Three independent, compounding bugs were found — all in the page/WebView, not in how the
app was embedding it.

## Issue 1 — Player collapses to 0×0

The player (`<vertex-player>`, a custom element) sizes itself with:

```css
html.ar vertex-player{
  width:min(100vw,calc(100dvh*var(--ar)))!important;
  height:auto!important;
  aspect-ratio:var(--ar);
}
```

`window.innerWidth`/`innerHeight` reported correctly (384×755) in this WebView, but this
specific `min() + calc() + aspect-ratio` combination still resolved to `0px`, collapsing
`<vertex-player>` and everything inside it (including its Shadow DOM) to zero size.

**Fix:** recompute the same aspect-ratio math in injected JS (`applySizeFix`) and set an
explicit pixel `width`/`height` via `style.setProperty(..., 'important')`. An inline
`!important` outranks a stylesheet `!important` in the cascade, so this reliably wins
regardless of why the page's own CSS fails.

## Issue 2 — Player mis-centered after resize

Once sized correctly, the player sat at `rect.y ≈ -height/2` — vertically shifted up by
half its own box, so only its bottom half landed in the viewport. Likely leftover
positioning logic computed against the page's original (broken, 0×0) layout.

**Fix:** also force `position:fixed; top:50%; left:50%; transform:translate(-50%,-50%)`
on the player element inside `applySizeFix`, bypassing whatever positioning logic produced
the offset.

## Issue 3 — Shadow DOM content never reaches the screen (the real bug)

Even after Issues 1–2 were fixed, the canvas area stayed blank. Diagnostics proved the
canvas *was* genuinely rendering: reading its pixels back from JS (`drawImage` onto an
off-screen canvas, and later `getImageData` directly) returned real, continuously changing
video frame data. Forcing the player onto its WebGL fallback (instead of WebGPU) made no
difference. A `Choreographer`-driven forced `invalidate()` loop made no difference.

The decisive test: a plain `<div style="background:red">` appended directly to
`document.body` **did** render on screen. A canvas created fresh and appended inside
`<vertex-player>`'s Shadow DOM did **not** — identical content, identical page, the only
difference being Shadow DOM vs. light DOM. This isolates it to a Shadow-DOM-specific
compositing bug in this WebView build: content inside an open shadow root is painted
correctly by Blink internally but never makes it into the Android-composited frame.

**Fix:** mirror the real canvas's frames onto a second canvas placed in the **light DOM**
(`document.body`), redrawn every `requestAnimationFrame` via `drawImage(realCanvas, 0, 0)`
and repositioned each frame to track the player's `getBoundingClientRect()`. This routes
around the broken code path entirely since light-DOM canvases composite normally.

## Secondary, unrelated finding

`[WASM] load failed — Invalid base URL` appears regardless of the above fixes and doesn't
affect playback (the player falls back to a JS demuxer and decodes fine). Likely a
UA-sniffing bug in the player's asset-base-URL resolution — worth a note to the web/creative
team, but not something fixable from the Android side.

## Recommended follow-ups

- **Web/creative team:** Issues 1 and 2 are bugs in the player's own CSS/positioning logic
  and would ideally be fixed at the source (simpler sizing math, avoiding
  `calc()`/`aspect-ratio` combinations that this WebView mishandles).
- **Platform bug report:** Issue 3 (Shadow DOM content not compositing) looks like a genuine
  WebView/Chromium bug on this device. Worth filing against `chromium.org` or the
  OEM (Samsung/MediaTek) with the repro details above: WebView 153.0.8010.57,
  SM-A156E, MT6835, Android 16.
- The `forceWebGlFallback` flag and the three fixes in `applySizeFix` /
  `startMirrorIfNeeded` can be removed once the underlying bugs are confirmed fixed
  upstream — until then they're required for the player to be visible at all on affected
  devices.
