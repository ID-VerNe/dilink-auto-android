# Windows Desktop Receiver (app-desktop)

## Overview

`:app-desktop` is the Windows receiver that plays the car app's role over the same wire protocol as `app-server`. One phone can therefore be mirrored to either endpoint; the protocol, deploy sequence and health detectors live in `:protocol-core` and are shared by all three process entry points (`app-desktop/build.gradle.kts:1-2`, `architecture.md` §"Receiver is replaceable").

Stack: Kotlin/JVM + JetBrains Compose Desktop, JVM target 17 (`app-desktop/build.gradle.kts:5-19`). The video surface itself is a Swing `JComponent` embedded through a Compose `SwingPanel`; Compose only owns the window shell (`app-desktop/build.gradle.kts:53-54`, `ui/DesktopWindow.kt:231-255`).

This document is the desktop-side counterpart to [server.md](./server.md) (car app) and [client.md](./client.md) (phone app). Every technical claim below is anchored to a source `file:line`; counts and dates are recorded as of the commit noted in the issue/PR that introduced this page.

## Module and Source Layout

Source root: `app-desktop/src/main/java/com/dilinkauto/desktop/`.

| Package / file | Role |
|---|---|
| `DesktopMain.kt` | Process entry point: argument parsing, config/log wiring, mode selection (`DesktopMain.kt:30-81`). |
| `DesktopApp.kt` | Window-mode composition root and session-generation owner. All lifecycle work is serialized on one dedicated thread; `stop()` is awaitable before the process exits (`DesktopApp.kt:55-62`, `:333`, `:339-495`, `:659-662`). |
| `DesktopConnectionService.kt` | Session state machine and connection orchestration: control connect → handshake → wait `VD_PORTS_BOUND` → open authenticated video/input channels; validates `APP_LIST`/`APP_UNINSTALLED` payloads. Does not touch decode or rendering (`DesktopConnectionService.kt:25`, `:123-195`, `:237-282`, `:299-315`). |
| `HandshakeFactory.kt` | Builds the `HandshakeRequest` from desktop config; owns sender-side even dimension alignment (`HandshakeFactory.kt:14-30`). |
| `ProbeRunner.kt` | Headless `--probe` assembly: builds a session, attaches callbacks, prints per-second video fps; no decode/render/keep-awake (`ProbeRunner.kt:17-23`, `:39-77`). |
| `config/DesktopSettings.kt` | Persisted settings data class and `config.json` key names; type-mismatched values fall back to defaults (`config/DesktopSettings.kt:13-33`, `:76-91`). |
| `config/DesktopSettingsStore.kt` | `config.json` load/save; atomic tmp + `ATOMIC_MOVE` write; corrupt file is rewritten from defaults (`config/DesktopSettingsStore.kt:25-49`, `:59-79`). |
| `config/JsonConfig.kt` | Minimal flat one-level JSON reader/writer; no nesting, arrays or comments (`config/JsonConfig.kt:6-15`). |
| `config/DesktopPaths.kt` | Data directory and file names; `DILINK_DESKTOP_HOME` override (`config/DesktopPaths.kt:14-33`). |
| `config/HostValidator.kt`, `config/PortReachabilityProbe.kt` | Host/IP validation and TCP reachability probe used by `ConnectionSetupView`. |
| `deploy/AdbDeployer.kt` | No-Shizuku ADB deploy path: `adb connect` → validate `sessionAuthToken` → optionally stage local `vd-server.jar` into `/data/local/tmp/dilink-auto/` (0700/0600) & verify SHA-256 → gracefully stop old engine → launch new one (`deploy/AdbDeployer.kt:90-236`, `:258-305`). |
| `deploy/AdbDeploy.kt` | Pure adb argv assembly plus peer-field whitelist validation (`checkAdbPort`, shell-private `sanitizeJarPath`, `checkJarSha256`, `plan`) (`deploy/AdbDeploy.kt:53-99`, `:147-185`). |
| `deploy/ProcessAdbRunner.kt` | Real `adb.exe` runner via `ProcessBuilder`; absolute-path resolution, reaping of timed-out processes, JVM shutdown-hook fallback (`deploy/ProcessAdbRunner.kt:29-31`, `:130-193`, `:216-223`). |
| `video/VideoDecodePipeline.kt` | Byte → image pipeline: `FeedGate` → `VideoStreamPipe` → `FFmpegFrameGrabber` → `BufferedImage`; rebuild with exponential backoff; hardware/software selection and black-screen detector hookup (`video/VideoDecodePipeline.kt:15-37`, `:295-390`). |
| `video/HardwareDecodeWatchdog.kt` | Pure state machine that judges "hardware started but produced zero frames" within a timeout window; injectable clock for tests (`video/HardwareDecodeWatchdog.kt:16-24`, `:37-55`). |
| `video/FeedGate.kt`, `video/VideoStreamPipe.kt` | Pre-CONFIG gate and pipe between feed thread and decode thread (`video/VideoDecodePipeline.kt:18-19`). |
| `video/FrameDumper.kt` | Debug hook: when `DILINK_DUMP_FRAME=<png path>` is set, dumps the Nth decoded frame (`DILINK_DUMP_FRAME_AT`, default 96); no behavior change when unset (`video/FrameDumper.kt:8-17`; wired at `DesktopApp.kt:403`). |
| `ui/DesktopWindow.kt` | Window shell: left nav rail + 4-page view (`SETUP`, `MIRROR`, `APPS`, `DISPLAY`), `LocalIndication` focus ring provider, and `F11` fullscreen shortcut; video `SwingPanel` is composed only in `MIRROR` + `LIVE_VIDEO` (`ui/DesktopWindow.kt:64`, `:196-255`, `:301-390`, `:456-459`). |
| `ui/ConnectionSetupView.kt` | First-run / setup page (`SETUP`): phone host input, reachability probe, dev-mode toggle, and connect action (`ui/DesktopWindow.kt:301-311`). |
| `ui/MirrorStateViews.kt` | Pure `MirrorSurfaceMode` resolver (`LOADING`, `LIVE_VIDEO`, `RECOVERY`, `SELF_HEAL_ALERT`), 4-step `StagedLoadingView`, `DisconnectRecoveryCard`, and `SelfHealRecoveryCard`. |
| `ui/SwingVideoView.kt` | Triple-buffered letterbox rendering with direct raster `System.arraycopy`, mouse gestures to normalized touch coordinates, keyboard pointer/nav bridge + focus reticle, and `AccessibleRole.CANVAS` (`ui/SwingVideoView.kt`). |
| `ui/DesktopFocusIndication.kt`, `ui/UiPrimitives.kt` | High-contrast 2dp `#FFFFFF` focus ring (`DesktopFocusIndication`, `Modifier.accessibleFocusRing`), `handleTabFocusTraversal` / `NumericTextField`, and shared accessible controls (`RailButton`, `AppTile`, `CheckRow`, `ActionButton`). |
| `ui/AppGridView.kt` | App launcher grid over the `APP_LIST` state flow with polite empty-state live region (`ui/DesktopWindow.kt:313-324`). |
| `ui/DisplaySettings.kt` | Display panel: fullscreen, target screen, DPI, hardware-decode toggle, keep-awake, phone black-mask switch, and live-region status announcements (`ui/DesktopWindow.kt:326-388`). |
| `input/InputSender.kt` | Encodes mouse gestures / nav commands into protocol frames on the 9639 input channel; transport injected by the session layer (`input/InputSender.kt:11-21`, `:31-38`). |
| `apps/AppCatalog.kt`, `apps/AppIconStore.kt` | Converge `APP_LIST` / `APP_UNINSTALLED` into a UI-ready state flow and decoded icons (`apps/AppCatalog.kt:35-62`). |
| `display/KeepAwake.kt` | Blocks Windows screen-off / sleep via `kernel32!SetThreadExecutionState` on a dedicated thread; no-op driver when unsupported (`display/KeepAwake.kt:24`, `:47-53`, `:91-96`). |
| `display/Screens.kt` | Enumerates monitors for the "move window to screen" action (`ui/DesktopWindow.kt:125`, `:326-388`). |
| `log/DesktopLog.kt` | Console echo + optional local file; line-level atomic writes; startup-only rotation at 2 MiB (`log/DesktopLog.kt:25-37`, `:45-56`, `:63-80`). |
| `SessionStatsLogger.kt` | Per-second session statistics line (`SessionStatsLogger.kt:21-37`). |

Test sources: `app-desktop/src/test/java/...` (35 test files on `HEAD`).

## Direct Link and Ports

The desktop receiver connects directly to the phone; the phone does not relay video, touch or audio. Port constants are single-sourced in `:protocol-core` (`protocol-core/src/main/java/com/dilinkauto/protocol/Ports.kt:12-19`):

| Port | Constant | Direction / responsibility |
|---|---|---|
| 9637 | `Ports.DEFAULT_PORT` | Control + data: receiver connects; handshake (returns per-session `sessionAuthToken`), `VD_PORTS_BOUND`, `APP_LIST`, `APP_UNINSTALLED`, disconnect (`Ports.kt:13`; `DesktopConnectionService.kt:123-195`, `:299-315`). |
| 9638 | `Ports.VIDEO_PORT` | Video, phone → receiver; authenticated via `Connection.connectAuthenticated(..., authToken, scope)` (`Ports.kt:14`; `DesktopConnectionService.kt:237`, `:273-282`). |
| 9639 | `Ports.INPUT_PORT` | Touch input + control commands, receiver → phone; authenticated via `Connection.connectAuthenticated(..., authToken, scope)` (`Ports.kt:15`; `DesktopConnectionService.kt:245`, `:273-282`; `input/InputSender.kt:18-21`). |
| 9640 | `Ports.AUDIO_PORT` | Audio, phone → receiver, AAC-LC (`Ports.kt:17`). **Not opened by `app-desktop`**: there is no audio-channel wiring in `app-desktop/src/main`; see [Known Limitations](#known-limitations). |
| 5555 | `Ports.ADB_PORT` | Standard TCP ADB port used only by the local-`adb.exe` deploy path (`Ports.kt:19`; `deploy/AdbDeploy.kt:53-59`). |
| 19647 | `Ports.LIFECYCLE_PORT` | VD server → phone loopback lifecycle channel; not touched by the desktop receiver (`Ports.kt:18`). |

Session state machine: `IDLE → CONNECTING → HANDSHAKING → WAITING_VD → STREAMING`, ending in `DISCONNECTED` (`DesktopConnectionService.kt:25`). After handshake, `DesktopConnectionService` requires a valid `response.sessionAuthToken` (fail-closed) before opening the authenticated video and input channels (`DesktopConnectionService.kt:135-138`, `:232-256`, `:273-282`). Inbound `APP_LIST` and `APP_UNINSTALLED` frames guard against `ProtocolDecodeException` (invalid package names or malformed frames are logged and ignored, `DesktopConnectionService.kt:299-315`).

Timeouts (code-defined):

- Single connection establish: 10 s (`DesktopConfig.kt:42`, `:48`).
- Wait for phone-side VD ready (`VD_PORTS_BOUND`): 30 s; the phone never reports a deploy failure, so this timeout converts to a readable `IOException` instead of hanging in `WAITING_VD` (`DesktopConnectionService.kt:188-195`, `:359`).
- Teardown join guard: 5 s (`DesktopConnectionService.kt:367`).
- Window-close stop budget: 20 s, covering decode-thread join + engine graceful exit + `-9` fallback + shell round-trips (`DesktopApp.kt:333`, `:659`).

## Deploy Split: Shizuku vs Local adb.exe

After the handshake, deployment of the on-device VD server depends on the phone's reported `connectionMethod` (`DesktopConnectionService.kt:145-152`):

- **Shizuku on the phone** — the phone deploys the engine itself; the desktop only consumes streams.
- **No Shizuku** — the desktop deploys the engine through a local `adb.exe`. This path is gated by the `dev_mode` setting: without it the session fails with an explicit error instead of silently touching the user's adb (which might be attached to another device) (`DesktopApp.kt:506-517`). In `--probe` mode the equivalent gate is the environment variable `DILINK_DEV_MODE=1`; the probe refuses to deploy otherwise (`ProbeRunner.kt:79-90`).

Deployment sequence (shared with the car receiver and the phone Shizuku path, single-sourced in `:protocol-core`):

1. Validate `sessionAuthToken` (fail-closed) and run `adb connect <host>:<adbPort>` (`deploy/AdbDeployer.kt:90-136`, `deploy/AdbDeploy.kt:53-59`).
2. Stage and verify `vd-server.jar` in shell-private `/data/local/tmp/dilink-auto/` (`VdDeploy.JAR_DIR_PATH`): when a local JAR file is supplied, push it to a temp path with `0700`/`0600` permissions, verify SHA-256, and atomically move into place; before launch, synchronously run `VdDeploy.verifyJarSha256Command` in the ADB shell (fail-closed on digest mismatch) (`deploy/AdbDeployer.kt:138-185`).
3. Gracefully stop any previous engine: stop-request sentinel → poll for real exit → `-9` fallback; waiting uses cancellable coroutine `delay`, not `Thread.sleep` (`deploy/AdbDeployer.kt:187-236`, `:258-305`; sequence in `protocol-core` `vdRunDeploySequence` / `vdStopEngine`).
4. Launch the new engine with `exec app_process`, `background = false`, forwarding `authToken` and `lifecycleTokenHex` into `AdbDeploy.plan` — the adb shell stream must stay attached for the engine's lifetime; `&` backgrounding would be reaped by adbd (`DesktopApp.kt:529-541`, `deploy/AdbDeploy.kt:147-185`).

Peer-supplied fields are whitelisted before any adb command is built (`DesktopApp.kt:523-525`, `deploy/AdbDeploy.kt:53-99`):

- `adbPort` must equal `Ports.ADB_PORT` (5555); anything else aborts the session (`checkAdbPort`, `:53-59`).
- `vdServerJarPath` must be empty (defaults to `VdDeploy.JAR_PATH`) or live under shell-private `/data/local/tmp/dilink-auto/`; `/sdcard/`, shared storage, and `..` traversal are rejected (`sanitizeJarPath`, `:73-84`).
- `vdServerJarSha256` must be a valid 64-char hex SHA-256 digest; empty or malformed digests abort the session (`checkJarSha256`, `:90-99`).
- Peer-supplied VD dimensions are clamped to `2..4096` after even-min-2 alignment (`clampVdDimension`; plan assembly `:147-185`).

### adb.exe Resolution

`adb.exe` is resolved to an absolute path before `ProcessBuilder` runs it, so a planted executable in the working directory cannot be picked up as a bare `adb` (`deploy/ProcessAdbRunner.kt:23-28`, `:130-139`), in order:

1. `DILINK_ADB` environment variable — must be an absolute path; relative values are rejected and logged (`:140-144`, `:155-169`).
2. Known SDK locations: `ANDROID_HOME` / `ANDROID_SDK_ROOT` `platform-tools/adb.exe`, `%LOCALAPPDATA%\Android\Sdk\...`, home-directory SDK paths (`:180-193`).
3. Bare `adb` via `PATH` as last resort; the resolved path is logged (`:175-176`, `:200`).

The held adb shell process **is** the device-side engine's liveness anchor: closing the deployer kills the anchor and truncates `PipelineServer.cleanup()`. Session close therefore runs graceful stop first, then releases the anchor (`DesktopApp.kt:468-495`; `deploy/AdbDeployer.kt:258-305`).

## UI: Four Pages

`DesktopView` has four pages (`ui/DesktopWindow.kt:64`, `:456-459`):

| Page | View | Contents |
|---|---|---|
| Connection Setup | `SETUP` | First-run / connection settings (`ConnectionSetupView`): phone IP/host input (`HostValidator`), port reachability probe (`PortReachabilityProbe`), ADB dev-mode toggle, and Connect button (`ui/DesktopWindow.kt:115`, `:301-311`). |
| Mirror | `MIRROR` | The video `SwingPanel` plus touch/mouse/keyboard injection. The AWT panel is composed **only** here and only in `MirrorSurfaceMode.LIVE_VIDEO`; on all other pages and states it is unmounted so AWT never draws over Compose overlays (`ui/DesktopWindow.kt:231-255`). |
| Apps | `APPS` | App launcher grid from `APP_LIST`; tapping a tile launches the app on the phone and switches back to Mirror (`ui/DesktopWindow.kt:313-324`). |
| Display | `DISPLAY` | Fullscreen toggle (F11 also toggles), move-to-screen, Startup DPI, hardware-decode toggle, keep-awake switch, phone black-mask switch, and "apply & reconnect" (`ui/DesktopWindow.kt:196-205`, `:326-388`). |

The left rail also carries Home / Back / Recents nav buttons; these go out on the 9639 input channel as `GO_HOME` / `GO_BACK` / `GO_RECENT` (`ui/DesktopWindow.kt:83`; `input/InputSender.kt:18-21`).

Staged loading & non-destructive recovery (`ui/MirrorStateViews.kt`, `ui/DesktopWindow.kt:231-298`, `DesktopApp.kt:455-465`): `resolveMirrorSurfaceMode` maps session state to `MirrorSurfaceMode` (`LOADING`, `LIVE_VIDEO`, `RECOVERY`, `SELF_HEAL_ALERT`). `SwingPanel` is mounted strictly in `LIVE_VIDEO` (`SessionState.STREAMING` + `firstFrameReceived == true` + no active `selfHealAlert`). During startup, `StagedLoadingView` renders a 4-step progress strip (`CONNECT → HANDSHAKE → VIRTUAL_DISPLAY → FIRST_FRAME`), target host, and elapsed time. On any startup failure or unexpected post-streaming disconnect, the window stays open at its current monitor and bounds, unmounts `SwingPanel`, and shows `DisconnectRecoveryCard` (streaming duration, disconnect reason, and Reconnect / Open Log / Display Settings actions).

Session-end cleanup is identity-guarded: only the generation not superseded by a newer one closes `adbDeployer` (`DesktopApp.kt:458-464`). Manual window close via the OS close button still runs `DesktopApp.stop()` cleanly and exits with code 0 (`DesktopMain.kt`).

### Video Rendering (`SwingVideoView`)

- **Triple-buffered lock-free swap** (`ui/SwingVideoView.kt`): maintains three buffers (`writeBuffer`, `readyBuffer`, `paintBuffer`) guarded by `writeLock` (off-`frameLock` pixel copy on the decode thread) and `frameLock` (O(1) pointer swap). The Swing EDT swaps `readyBuffer` ↔ `paintBuffer` in `frameForPainting()` and paints completely outside locks; `latestFrameSize` is `@Volatile` so mouse coordinate conversion never contends with frame delivery.
- **Direct raster copy** (`tryDirectRasterCopy`): copies matching single-bank, zero-offset, identical-`SampleModel` `DataBufferByte` / `DataBufferInt` rasters (such as `TYPE_3BYTE_BGR` from FFmpeg) via `System.arraycopy`, falling back to `Graphics2D` with `AlphaComposite.Src` for subimages or custom layouts.

### Accessibility & Keyboard Navigation

- **Focus indicators**: `DesktopFocusIndication` (`ui/DesktopFocusIndication.kt`) is installed via `LocalIndication` at the window root (`ui/DesktopWindow.kt:208`) to draw a 2 dp `#FFFFFF` focus ring; `Modifier.accessibleFocusRing(shape, showInnerGap)` (`ui/UiPrimitives.kt:80-121`) is applied to `RailButton`, `AppTile`, `CheckRow`, `ActionButton`, and `NumericTextField`.
- **Tab traversal**: `handleTabFocusTraversal` and `NumericTextField` (`ui/UiPrimitives.kt:129-173`) move focus forward/backward on `Tab` / `Shift+Tab` out of single-line numeric inputs.
- **`SwingVideoView` keyboard bridge** (`ui/SwingVideoView.kt:102-234`, `:275-319`): focusable canvas (`isFocusable = true`, `focusTraversalKeysEnabled = true`) exposing `AccessibleContext` with `AccessibleRole.CANVAS`. When focused, draws a 2 px white focus border and a black/white crosshair pointer reticle; supports Arrow keys (`0.05f` coarse step, `Shift+Arrow` `0.01f` fine step), `Enter` / `Space` tap, `PageUp` / `PageDown` vertical swipe (4 move steps), `Escape` back, `Alt+Home` home, and `F11` fullscreen.
- **`liveRegion` semantics**: `StagedLoadingView` header (`Polite`, with `liveRegionDescription` omitting the per-second elapsed timer), `DisconnectRecoveryCard` and `SelfHealRecoveryCard` headers (`Assertive`, keeping action buttons outside the live region), `LogNoticeBanner` (`Polite`), `DisplaySettings` decode status (`Polite`) and `phoneScreenHint` (`Assertive` on error / `Polite` on success), and `AppGridView` empty state (`Polite`).

## Decode: D3D11VA and Software Fallback

Pipeline: network thread `feed()` → `FeedGate` (wait for CONFIG, then IDR after rebuild) → `VideoStreamPipe` → decode thread `FFmpegFrameGrabber` (raw Annex B H.264, BGR24) → `onImage` `BufferedImage` (`video/VideoDecodePipeline.kt:17-19`, `:199-216`, `:314-325`).

- Hardware acceleration name for Windows: `"d3d11va"` (`video/VideoDecodePipeline.kt:407-408`). When enabled, `setVideoOption("hwaccel", hwaccel)` is passed to the grabber; no `hwaccel_output_format` is set so FFmpeg downloads to system memory as needed (`:320-324`).
- The fallback watchdog runs on an independent periodic thread (100 ms poll), not on the feed path: a stalled `start()` or a phone that stopped sending frames must still be judged (`:153-154`, `:179-196`, `:213-224`, `:444`).
- Judgment: if no frame at all is decoded within 3 s of stream start, hardware is declared unusable; for the rest of this run the pipeline falls back to software decode (`video/HardwareDecodeWatchdog.kt:17-18`, `:37-49`, `:59`; fallback action `video/VideoDecodePipeline.kt:232-250`). Hardware `start()` throwing the same run also triggers software fallback (`:327-333`).
- Decoder rebuild after `grab()` error or EOF (session still running): replay cached CONFIG, wait for the next IDR; backoff starts compact and doubles after the third rebuild, capped at 8 s (`:361-386`, `:396-404`, `:429-438`). After 30 consecutive rebuilds with no picture, the pipeline escalates once to the upper layer (`:75-82`, `:378-386`, `:441`).

### Black-Screen Self-Heal and Reconnect Budget

- Sustained-black detection reuses the shared `protocol-core` `BlackScreenDetector`; the desktop widens the sustain window to 10 s (the car uses the 3 s default), and gates escalation on "decoding still alive" so a legitimately dark VD (empty launcher, phone screen off) does not burn reconnects (`video/VideoDecodePipeline.kt:31-33`, `:110-125`, `:410-417`; `architecture.md` §Black screen self-heal).
- On sustained black, or on decode-stall escalation, the desktop rebuilds a session generation (the phone tears down and recreates the VD, which is what a wedged compositor needs) (`DesktopApp.kt`).
- The automatic-reconnect budget is process-global and shared by both triggers: at most **2** automatic reconnects; once exceeded, `DesktopApp` logs a warning and publishes `selfHealAlert` so `DesktopWindow` unmounts `SwingPanel` and presents an explicit recovery card with Reconnect, Open Log, and Continue Watching (`DesktopApp.kt`, `ui/MirrorStateViews.kt`).

## `--probe` Link Probe

Headless regression/link-check entry, no window, no decode, no render (`DesktopMain.kt:15-19`, `ProbeRunner.kt:17-23`):

```
app-desktop [phoneIP] [width=1280] [height=720] [--probe]
```

- Phone IP: command-line first, then `dev_phone_ip` from `config.json`; neither yields a usage message and exit (`DesktopMain.kt:47-57`).
- The probe assembles the same `DesktopConnectionService`, attaches state/handshake/frame/session callbacks, and prints a per-second `stats` line with video fps and frame total (`ProbeRunner.kt:39-61`).
- ADB deploy in probe mode additionally requires `DILINK_DEV_MODE=1`; deploy failure throws and ends the session rather than hanging at `fps=0` (`ProbeRunner.kt:86-106`).
- The held deployer is released only when the real session ends; graceful stop runs in the `finally` before the anchor is closed (`ProbeRunner.kt:68-74`).

## Packaging and Prerequisites

### Build / run prerequisites

- JDK 17; Kotlin/JVM target 17 (`app-desktop/build.gradle.kts:10-19`).
- Desktop OS: Windows 10/11 (per root README §System requirements; the JNA keep-awake driver is Windows-only and degrades to a no-op elsewhere, `display/KeepAwake.kt:91-96`).
- The local-`adb.exe` deploy path needs Android SDK Platform-Tools on the machine (or `DILINK_ADB` pointing at `adb.exe`); adb is **not** bundled into the app-image (`deploy/AdbDeployer.kt:29-30`; resolution above).

### jpackage app-image

Compose Desktop plugin owns the `run` / `createDistributable` tasks; the `application` plugin is deliberately not applied to avoid a clashing `run` task (`app-desktop/build.gradle.kts:21-24`).

```powershell
.\gradlew.bat :app-desktop:createDistributable
```

- Output: an app-image under `build/compose/binaries/main/app/DiLinkAuto/`; copy/extract that whole directory to a machine without a JDK and launch `DiLinkAuto.exe` (`app-desktop/build.gradle.kts:25-28`).
- `targetFormats(AppImage)`, package name `DiLinkAuto`, package version `1.0.0`, fixed `upgradeUuid` for future in-place upgrades (`:33-44`).
- Window build ships `console = false`; diagnostics go to the log file, not a console window (`:39-41`).

### Dependencies

- `:protocol-core`; kotlinx-coroutines-core 1.7.3; Compose Desktop current-OS (`app-desktop/build.gradle.kts:49-54`).
- JavaCV 1.5.10 + FFmpeg 6.1.1 + JavaCPP, Windows x86_64 natives only (`:59-61`). License note in the build file: the bundled FFmpeg is a GPL build; this project is MIT and currently self-only — public binary distribution would require an LGPL FFmpeg build or a Media Foundation path (`:56-58`).
- JNA 5.14.0, only for `SetThreadExecutionState` (`:63-65`).

## Configuration and Logs

### Directory and files

Default data directory: `%APPDATA%\DiLinkAuto\`; non-Windows or missing `APPDATA` falls back to `~/.DiLinkAuto/`. Environment variable `DILINK_DESKTOP_HOME` overrides the whole directory (portable mode and tests) (`config/DesktopPaths.kt:7-13`, `:22-28`).

| File | Contents |
|---|---|
| `config.json` | Flat key/value settings; created with defaults on first run (`DesktopMain.kt:34-40`; `config/DesktopSettingsStore.kt:33-49`). |
| `desktop.log` | Session log; write controlled by `log_enabled` (`config/DesktopPaths.kt:17`, `:32`; `log/DesktopLog.kt:25-31`). |

### config.json keys

Key names mirror the Android-side `SharedPreferences` keys (`config/DesktopSettings.kt:7-23`):

| Key | Meaning | Default |
|---|---|---|
| `dev_phone_ip` | Phone IP when no command-line IP is given | `""` |
| `dev_mode` | Allow the local-`adb.exe` deploy path | `false` |
| `startup_dpi` | Forced DPI (0 = auto; coerced into the protocol 120..480 range) | `0` |
| `startup_fps` | Target handshake fps; clamped to 5..60 | `VideoConfig.TARGET_FPS` |
| `startup_bitrate` | Target handshake bitrate; clamped to 500 000..50 000 000 | `VideoConfig.DEFAULT_BITRATE` |
| `startup_hwaccel` | Use D3D11VA hardware decode | `false` |
| `keep_awake` | Block local screen-off during the session | `true` |
| `log_enabled` | Write `desktop.log` | `true` |

Defaults and clamping: `config/DesktopSettings.kt:25-33`, `:67-68`, `:76-91`.

### Log line formats

- Every line: timestamp `yyyy-MM-dd HH:mm:ss.SSS`, level, tag, message (`log/DesktopLog.kt:45-56`, `:69`).
- Per-second statistics line, tag `stats`:

  ```
  decoded fps=<n> total=<n> rebuilds=<n> recv=<n> cfg=<n> hw=<true|false>
  ```

  `decoded`/`total`/`rebuilds`/`recv`/`cfg`/`hw` come from `VideoDecodePipeline` counters and the current hardware-in-use flag (`SessionStatsLogger.kt:26-32`).
- Handshake line, tag `handshake`: device name, accepted, display size, vdId, method, vdDpi, adbPort (`DesktopMain.kt:104-111`).
- Session/state/adb/video lines carry their own tags (`session`, `state`, `adb`, `video`, `app`, `probe`); see the call sites in `DesktopApp.kt`, `DesktopConnectionService.kt`, `ProbeRunner.kt`.

Rotation: on startup, if `desktop.log` exceeds 2 MiB it renames to `desktop.log.1` (overwriting the old backup); no runtime rotation (`log/DesktopLog.kt:18-20`, `:64`, `:71-79`).

## Known Limitations

- **No audio channel on the desktop receiver.** 9640 audio is negotiated and played by `app-server`; `app-desktop` has no audio connect/decode/playback wiring (grep of `app-desktop/src/main` finds no `AUDIO`/`audio`/`9640` reference). Mirroring to PC is video + touch + control only.
- **Local-`adb.exe` deploy path real-device status.** The historical open-items table lists this path as never exercised on a real device (`docs/progress.md:649`), while an older architecture note claims a 2026-10-10 MI 9 pass (`docs/architecture.md:226`). The two statements are inconsistent; this page does not re-judge them — reconciliation belongs to the PB documentation-alignment pass. [待复核]
- **FFmpeg licensing.** Public distribution of a bundled GPL FFmpeg build is not cleared; see the dependency note above (`app-desktop/build.gradle.kts:56-58`).
- **Single-decode-thread lifecycle.** A decode thread abandoned at `stop()` (native `av_read_frame` uninterruptible) leaks its native decoder/context; the leak is counted and warned, not killed around (`video/VideoDecodePipeline.kt:252-293`, `:70-73`, `:156-157`).
- **No multi-window / device-specific UI adaptation** beyond move-to-screen and letterbox; the panel layout targets a single mirror surface.
