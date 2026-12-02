# reYAMF2

Run Android apps in resizable freeform windows on phones and tablets, without the desktop
mode that the system normally requires.

A fork of [YAMF](https://github.com/kaii-lb/YAMFsquared) (which is itself a fork of the
original work by duzhaokun123), rebuilt for current Android with a smaller window chrome.

## Disclaimer

This software is provided as-is, without any warranty. The author does not claim
responsibility for any damage, data loss, instability, or other harm that may result
from using this module on your device or software system. Use at your own risk.

## Requirements

- Android 13+ (API 33)
- A hook manager: **LSPosed** for the legacy flavor, **Vector 2.1+** for the vector flavor
- The accessibility service, enabled after install

## Which APK to install

The module is built for both hook platforms from the same sources. Install **exactly one**:

| APK | Hook platform | Registration |
| --- | --- | --- |
| `reYAMF2-<version>-vector.apk` | Vector 2.1+ | `META-INF/xposed/` (libxposed API 101) |
| `reYAMF2-<version>-legacy.apk` | LSPosed / classic Xposed | `assets/xposed_init` |

Both have the same features. If your hook manager is not Vector, take the legacy APK.

## Install

1. Download the APK that matches your hook manager from the releases page.
2. Install it and enable the module in the hook manager.
3. Open the app, then enable the **reYAMF2 accessibility service** in system settings.
4. Reboot. Existing windows are only safe to keep if the module version did not change.

## What this build changes

### Window chrome

- The window is a **Compose surface whose top edge is a solid black band with a notch cut into
  it**, in the style of a camera cut-out: the band hosts the three-dot handle and reads as part of
  the frame. Tap anywhere on the band to open the controls, drag it to move the window, double-tap
  it to close the window.
- The four actions (minimize, fullscreen, collapse, close) open in a **floating One UI-style
  pill** over the window's top edge, centred on the notch. It floats over the app without dimming
  or blurring the window; a tap anywhere else closes it.
- **The outline is the resize grip.** Dragging the right border changes the width, the bottom
  border changes the height, and the 30 dp grip at the bottom-right corner changes both at once.
  A thicker border is therefore a bigger, easier target: *Settings → Details → window border
  width*, default 6 dp. At 0 the outline disappears and only the corner grip resizes.
- The hosted display changes resolution while you drag, so apps reflow instead of being scaled.

### Keyboard

- The tablet's own, full-size keyboard stays up for an app running in a floating window, and the
  window stands clear of it. Back closes the keyboard before the app sees it, a tap outside the
  field closes it, and so do the keyboard's Go / Search / Send / Done keys, including in apps that
  navigate away on a submit without ever asking the system to hide it. A field that keeps the
  focus (a chat box that is cleared and kept ready) keeps the keyboard.
- The window **glides** out of the keyboard's way over 180 ms instead of jumping, a new keyboard
  event takes over from wherever the window is, and a drag made while the keyboard is up survives
  its close. *Settings → Details → Animate Window on Keyboard* turns the glide off.
- The window's top edge is clamped below the status bar on keyboard moves as well as drags and
  flings, so the notch can always be reached to pull the window back down.

### Performance

- Chrome visibility is no longer polled. Every open window used to run a 500 ms loop that
  rewrote four visibilities; each write invalidated the whole window, so the chrome redrew twice
  a second. Measured on a Galaxy Tab S6 Lite (P613), an **idle open window cost `system_server`
  about 27% CPU**, nearly all of it in its `RenderThread`. With the state-driven update the same
  idle window sits at **about 2%**.
- Per-window memory was measured at **~12 MB RSS** in `system_server`, dominated by the virtual
  display's graphics buffers rather than by the window's own views.
- The release APKs are minified and resource-shrunk, keep only the English and Chinese locales and
  drop the bundled library licence texts: **29.7 MB → 3.6 MB**.

### Under the hood

- One source tree, two hook flavors (`legacy`, `vector`), split by source set.
- Reflection, window registration and density maths moved into shared helpers with unit tests.
- The manager app, quick settings tiles and sidebar follow the same service surface.

## Build

```bash
./gradlew :app:assembleVectorRelease    # Vector 2.1+
./gradlew :app:assembleLegacyRelease    # LSPosed / classic Xposed
```

APKs are written to `app/build/outputs/apk/<flavor>/<buildType>/`. Release builds are unsigned,
so sign them with your own key before installing. `./scripts/build-dist.sh` builds, aligns and
signs both flavours with the release key into `app/build/dist`. Useful tasks:

```bash
./gradlew :app:testVectorDebugUnitTest   # unit tests
./gradlew :app:assembleVectorDebug       # debuggable build for testing a device
```

## API

- Broadcast `com.mja.reyamf.action.CURRENT_TO_WINDOW` to float the currently visible app.
- Broadcast `com.mja.reyamf.action.OPEN_APP` with `componentName`, `userId` (and optionally
  `taskId`) to open a given activity in a window.
- Broadcast `com.mja.reyamf.action.RESET_ALL_WINDOW` to close every window.

## Known issues

- The system can crash if the installed module version differs from the injected one; reboot
  after every module update.
- Some apps refuse to launch in small windows or scale abnormally at certain sizes.
- Some apps restart while being resized.
- After collapsing a window to its app icon, tapping the icon does not always restore it; the
  minimize state does restore.
- Navigation buttons acts on the background application even when the foreground window is focused

## Changelog

### 1.1.9

- The window and the manager were rebuilt on the upstream Compose tree: the notch and the solid
  black top band are one drag/tap handle, the window actions open in a floating One UI-style pill
  without dimming the window, and the nav bar keys follow the window in use.
- The tablet keyboard is kept for the window and closed by back, by a tap outside the field and by
  the Go / Search / Send / Done keys, including in apps that navigate away on a submit.
- The window glides out of the keyboard's way (180 ms, can be turned off) instead of jumping, a
  drag made while the keyboard is up survives its close, and the top edge is clamped below the
  status bar.
- The outline is the resize grip: the right border changes the width, the bottom border the
  height, a thicker border is a bigger target, and the default is 6 dp.
- The release APK went from 29.7 MB to 3.6 MB: minified, resource-shrunk, English and Chinese only.

### 1.1.6

- The tablet's own, full-size keyboard now stays up for an app running in a floating window on
  Android 16 and later, where the framework cancelled the request as soon as the keyboard had
  been drawn and left the window with none. Back closes the keyboard before it reaches the app,
  and a tap on the window brings it back.
- Typing in a window costs no more than before: a show request that repeats one already in force
  is answered without work, and the display lookups behind it are cached. On a Galaxy Tab S6
  Lite, an open window with the keyboard up cost 168 ms of `system_server` CPU per tap with the
  fix, against 183 ms for the same keyboard drawn with the fix idled, inside the 12-19 ms
  run-to-run spread.
- "Keyboard in window" is a real choice on every supported release again; the forced in-window
  keyboard and its notice are gone.

### 1.1.4

- Opening an app that is already shown in a window now raises that window instead of creating
  a duplicate; the first window no longer ends up mirroring the system UI.
- Back, Home and Recents act on the focused floating window: Back is sent to the window's app,
  Home minimises it, and Recents opens the module's app switcher.
- The three-dot handle is transparent and sits in a padded band, so it no longer covers app
  content, and the window actions open in a floating bubble over the handle. Tapping outside the
  bubble closes it.
- The window can no longer be dragged under the top bar, where the handle was unreachable; when
  the three dots leave the screen sideways the window minimises instead of being stranded
  off-screen.
- The minimise-to-icon animation is smoother: it scales the content instead of relaying out the
  embedded surface on every frame.
- The version is kept in `app/build.gradle.kts` (`baseVersionName` / `versionCode`), and
  `scripts/build-dist.sh` builds and signs both flavours into `app/build/dist`.

Earlier releases are listed on the releases page.

## Credits

- [duzhaokun123](https://github.com/duzhaokun123) and [kaii-lb](https://github.com/kaii-lb/YAMFsquared)
  for the original YAMF / YAMFsquared, and [JuanArton](https://github.com/JuanArton) for the
  fork this one started from.
- [AOSP](https://source.android.com/), [LSPosed](https://github.com/LSPosed/LSPosed),
  [EzXHelper](https://github.com/KyuubiRan/EzXHelper), [Mi-FreeForm](https://github.com/sunshine0523/Mi-FreeForm),
  [QAuxiliary](https://github.com/cinit/QAuxiliary), [FlexboxLayout](https://github.com/google/flexbox-layout),
  [Hide-My-Applist](https://github.com/Dr-TSNG/Hide-My-Applist),
  [ViewBindingUtil](https://github.com/matsudamper/ViewBindingUtil), [gson](https://github.com/google/gson),
  [Material](https://material.io/).
