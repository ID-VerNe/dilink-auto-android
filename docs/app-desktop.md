# Windows Desktop Receiver (app-desktop)

## Overview

`:app-desktop` is the Windows receiver that plays the car app's role over the same wire protocol as `app-server`. One phone can therefore be mirrored to either endpoint; the protocol, deploy sequence and health detectors live in `:protocol-core` and are shared by all three process entry points (`app-desktop/build.gradle.kts:1-2`, `architecture.md` §"Receiver is replaceable").

Stack: Kotlin/JVM + JetBrains Compose Desktop, JVM target 17 (`app-desktop/build.gradle.kts:5-19`). The video surface itself is a Swing `JComponent` embedded through a Compose `SwingPanel`; Compose only owns the window shell (`app-desktop/build.gradle.kts:53-54`, `ui/DesktopWindow.kt:224-229`).

This document is the desktop-side counterpart to [server.md](./server.md) (car app) and [client.md](./client.md) (phone app). Every technical claim below is anchored to a source `file:line`; counts and dates are recorded as of the commit noted in the issue/PR that introduced this page.

## Module and Source Layout

Source root: `app-desktop/src/main/java/com/dilinkauto/desktop/`.

| Package / file | Role |
|---|---|
| `DesktopMain.kt` | Process entry point: argument parsing, config/log wiring, mode selection (`DesktopMain.kt:30-81`). |
| `DesktopApp.kt` | Window-mode composition root and session-generation owner. All lifecycle work is serialized on one dedicated thread; `stop()` is awaitable before the process exits (`DesktopApp.kt:57-62`, `:121-124`, `:181-193`). |
| `DesktopConnectionService.kt` | Session state machine and connection orchestration: control connect → handshake → wait `VD_PORTS_BOUND` → open video/input. Does not touch decode or rendering (`DesktopConnectionService.kt:20-32`, `:103-145`). |
| `HandshakeFactory.kt` | Builds the `HandshakeRequest` from desktop config; owns sender-side even dimension alignment (`HandshakeFactory.kt:14-30`). |
| `ProbeRunner.kt` | Headless `--probe` assembly: builds a session, attaches callbacks, prints per-second video fps; no decode/render/keep-awake (`ProbeRunner.kt:17-23`, `:39-77`). |
| `config/DesktopSettings.kt` | Persisted settings data class and `config.json` key names; type-mismatched values fall back to defaults (`config/DesktopSettings.kt:13-33`, `:76-91`). |
| `config/DesktopSettingsStore.kt` | `config.json` load/save; atomic tmp + `ATOMIC_MOVE` write; corrupt file is rewritten from defaults (`config/DesktopSettingsStore.kt:25-49`, `:59-79`). |
| `config/JsonConfig.kt` | Minimal flat one-level JSON reader/writer; no nesting, arrays or comments (`config/JsonConfig.kt:6-15`). |
| `config/DesktopPaths.kt` | Data directory and file names; `DILINK_DESKTOP_HOME` override (`config/DesktopPaths.kt:14-33`). |
| `deploy/AdbDeployer.kt` | No-Shizuku ADB deploy path: `adb connect` → gracefully stop the old engine → launch the new one; shared deploy/stop sequences from `:protocol-core` (`deploy/AdbDeployer.kt:86-139`, `:161-205`). |
| `deploy/AdbDeploy.kt` | Pure adb argv assembly plus peer-field whitelist validation (`deploy/AdbDeploy.kt:23-36`, `:52-59`, `:77-88`, `:132-158`). |
| `deploy/ProcessAdbRunner.kt` | Real `adb.exe` runner via `ProcessBuilder`; absolute-path resolution, reaping of timed-out processes, JVM shutdown-hook fallback (`deploy/ProcessAdbRunner.kt:29-31`, `:130-193`, `:216-223`). |
| `video/VideoDecodePipeline.kt` | Byte → image pipeline: `FeedGate` → `VideoStreamPipe` → `FFmpegFrameGrabber` → `BufferedImage`; rebuild with exponential backoff; hardware/software selection and black-screen detector hookup (`video/VideoDecodePipeline.kt:15-37`, `:295-390`). |
| `video/HardwareDecodeWatchdog.kt` | Pure state machine that judges "hardware started but produced zero frames" within a timeout window; injectable clock for tests (`video/HardwareDecodeWatchdog.kt:16-24`, `:37-55`). |
| `video/FeedGate.kt`, `video/VideoStreamPipe.kt` | Pre-CONFIG gate and pipe between feed thread and decode thread (`video/VideoDecodePipeline.kt:18-19`). |
| `video/FrameDumper.kt` | Debug hook: when `DILINK_DUMP_FRAME=<png path>` is set, dumps the Nth decoded frame (`DILINK_DUMP_FRAME_AT`, default 96); no behavior change when unset (`video/FrameDumper.kt:8-17`; wired at `DesktopApp.kt:244`). |
| `ui/DesktopWindow.kt` | Window shell: left nav rail + main view; video `SwingPanel` is composed only on the mirror page (`ui/DesktopWindow.kt:51-72`, `:193-230`, `:339-368`). |
| `ui/SwingVideoView.kt` | Letterbox rendering of the latest frame; mouse gestures converted to normalized touch coordinates; copies the reused `BufferedImage` before EDT paint (`ui/SwingVideoView.kt:14-25`, `:26-39`). |
| `ui/AppGridView.kt` | App launcher grid over the `APP_LIST` state flow (`ui/DesktopWindow.kt:234-245`). |
| `ui/DisplaySettings.kt` | Display panel: fullscreen, target screen, DPI, hardware-decode toggle, keep-awake, phone black-mask switch (`ui/DesktopWindow.kt:247-294`). |
| `input/InputSender.kt` | Encodes mouse gestures / nav commands into protocol frames on the 9639 input channel; transport injected by the session layer (`input/InputSender.kt:11-21`, `:31-38`). |
| `apps/AppCatalog.kt`, `apps/AppIconStore.kt` | Converge `APP_LIST` / `APP_UNINSTALLED` into a UI-ready state flow and decoded icons (`apps/AppCatalog.kt:35-62`). |
| `display/KeepAwake.kt` | Blocks Windows screen-off / sleep via `kernel32!SetThreadExecutionState` on a dedicated thread; no-op driver when unsupported (`display/KeepAwake.kt:24`, `:47-53`, `:91-96`). |
| `display/Screens.kt` | Enumerates monitors for the "move window to screen" action (`ui/DesktopWindow.kt:95`, `:261-277`). |
| `log/DesktopLog.kt` | Console echo + optional local file; line-level atomic writes; startup-only rotation at 2 MiB (`log/DesktopLog.kt:25-37`, `:45-56`, `:63-80`). |
| `SessionStatsLogger.kt` | Per-second session statistics line (`SessionStatsLogger.kt:21-37`). |

Test sources: `app-desktop/src/test/java/...` (24 test files per the 2026-12-05 static count in `docs/README.md` §「全模块单元测试」; not executed in bulk).

## Direct Link and Ports

The desktop receiver connects directly to the phone; the phone does not relay video, touch or audio. Port constants are single-sourced in `:protocol-core` (`protocol-core/src/main/java/com/dilinkauto/protocol/Ports.kt:12-19`):

| Port | Constant | Direction / responsibility |
|---|---|---|
| 9637 | `Ports.DEFAULT_PORT` | Control + data: receiver connects; handshake, `VD_PORTS_BOUND`, `APP_LIST`, disconnect (`Ports.kt:13`; `DesktopConnectionService.kt:192-202`). |
| 9638 | `Ports.VIDEO_PORT` | Video, phone → receiver (`Ports.kt:14`; `DesktopConnectionService.kt:204-211`). |
| 9639 | `Ports.INPUT_PORT` | Touch input + control commands, receiver → phone (`Ports.kt:15`; `DesktopConnectionService.kt:213-223`; `input/InputSender.kt:18-21`). |
| 9640 | `Ports.AUDIO_PORT` | Audio, phone → receiver, AAC-LC (`Ports.kt:17`). **Not opened by `app-desktop`**: there is no audio-channel wiring in `app-desktop/src/main`; see [Known Limitations](#known-limitations). |
| 5555 | `Ports.ADB_PORT` | Standard TCP ADB port used only by the local-`adb.exe` deploy path (`Ports.kt:19`; `deploy/AdbDeploy.kt:36`, `:52-59`). |
| 19647 | `Ports.LIFECYCLE_PORT` | VD server → phone loopback lifecycle channel; not touched by the desktop receiver (`Ports.kt:18`). |

Session state machine: `IDLE → CONNECTING → HANDSHAKING → WAITING_VD → STREAMING`, ending in `DISCONNECTED` (`DesktopConnectionService.kt:21`).

Timeouts (code-defined):

- Single connection establish: 10 s (`DesktopConfig.kt:42`, `:48`).
- Wait for phone-side VD ready (`VD_PORTS_BOUND`): 30 s; the phone never reports a deploy failure, so this timeout converts to a readable `IOException` instead of hanging in `WAITING_VD` (`DesktopConnectionService.kt:158-169`, `:304`).
- Teardown join guard: 5 s (`DesktopConnectionService.kt:312`).
- Window-close stop budget: 20 s, covering decode-thread join + engine graceful exit + `-9` fallback + shell round-trips (`DesktopApp.kt:469-480`).

## Deploy Split: Shizuku vs Local adb.exe

After the handshake, deployment of the on-device VD server depends on the phone's reported `connectionMethod` (`DesktopConnectionService.kt:118-124`):

- **Shizuku on the phone** — the phone deploys the engine itself; the desktop only consumes streams.
- **No Shizuku** — the desktop deploys the engine through a local `adb.exe`. This path is gated by the `dev_mode` setting: without it the session fails with an explicit error instead of silently touching the user's adb (which might be attached to another device) (`DesktopApp.kt:343-359`). In `--probe` mode the equivalent gate is the environment variable `DILINK_DEV_MODE=1`; the probe refuses to deploy otherwise (`ProbeRunner.kt:79-90`).

Deployment sequence (shared with the car receiver and the phone Shizuku path, single-sourced in `:protocol-core`):

1. `adb connect <host>:<adbPort>` (`deploy/AdbDeployer.kt:102-113`, `deploy/AdbDeploy.kt:91-92`).
2. Gracefully stop any previous engine: stop-request sentinel → poll for real exit → `-9` fallback; waiting uses cancellable coroutine `delay`, not `Thread.sleep` (`deploy/AdbDeployer.kt:115-129`, `:161-205`; sequence in `protocol-core` `vdRunDeploySequence` / `vdStopEngine`).
3. Launch the new engine with `exec app_process`, `background = false` — the adb shell stream must stay attached for the engine's lifetime; `&` backgrounding would be reaped by adbd (`deploy/AdbDeploy.kt:119-123`, `:156`).

Peer-supplied fields are whitelisted before any adb command is built (`deploy/AdbDeploy.kt:38-88`):

- `adbPort` must equal `Ports.ADB_PORT` (5555); anything else aborts the session (`checkAdbPort`, `:52-59`).
- `vdServerJarPath` must be empty (falls back to the local JAR) or live under `/sdcard/DiLinkAuto/`; `..` traversal is excluded (`sanitizeJarPath`, `:77-88`).
- Peer-supplied VD dimensions are clamped to `2..4096` after even-min-2 alignment (`clampVdDimension`, `:106-107`; plan assembly `:132-145`).

### adb.exe Resolution

`adb.exe` is resolved to an absolute path before `ProcessBuilder` runs it, so a planted executable in the working directory cannot be picked up as a bare `adb` (`deploy/ProcessAdbRunner.kt:23-28`, `:130-139`), in order:

1. `DILINK_ADB` environment variable — must be an absolute path; relative values are rejected and logged (`:140-144`, `:155-169`).
2. Known SDK locations: `ANDROID_HOME` / `ANDROID_SDK_ROOT` `platform-tools/adb.exe`, `%LOCALAPPDATA%\Android\Sdk\...`, home-directory SDK paths (`:180-193`).
3. Bare `adb` via `PATH` as last resort; the resolved path is logged (`:175-176`, `:200`).

The held adb shell process **is** the device-side engine's liveness anchor: closing the deployer kills the anchor and truncates `PipelineServer.cleanup()`. Session close therefore runs graceful stop first, then releases the anchor (`DesktopApp.kt:313-340`; `deploy/AdbDeployer.kt:141-159`, `:232-236`).

## UI: Three Pages

`DesktopView` has three pages (`ui/DesktopWindow.kt:52`):

| Page | View | Contents |
|---|---|---|
| Mirror | `MIRROR` | The video `SwingPanel` plus touch/mouse injection. The AWT panel is composed **only** here; on the other two pages it is not mounted at all, because AWT components always draw above Compose content (`ui/DesktopWindow.kt:193-230`). |
| Apps | `APPS` | App launcher grid from `APP_LIST`; tapping a tile launches the app on the phone and switches back to Mirror (`ui/DesktopWindow.kt:234-245`). |
| Display | `DISPLAY` | Fullscreen toggle (F11 also toggles), move-to-screen, Startup DPI, hardware-decode toggle, keep-awake switch, phone black-mask switch, and "apply & reconnect" (`ui/DesktopWindow.kt:166-173`, `:247-294`). |

The left rail also carries Home / Back / Recents nav buttons; these go out on the 9639 input channel as `GO_HOME` / `GO_BACK` / `GO_RECENT` (`ui/DesktopWindow.kt:364-366`; `input/InputSender.kt:18-21`).

Staged loading & recovery card: `SwingPanel` is mounted only once `SessionState.STREAMING` is reached and `firstFrameReceived` becomes `true` (and no self-heal alert is active). During `IDLE → CONNECTING → HANDSHAKING → WAITING_VD → first frame`, the mirror view renders a staged Compose progress card showing the active phase, target host, and elapsed time. On any startup failure or unexpected post-streaming disconnect, the window stays open at its current monitor and bounds, unmounts `SwingPanel`, and shows a centered recovery card with the disconnect reason and actions for Reconnect, Open Log, and Display Settings (`ui/MirrorStateViews.kt`, `ui/DesktopWindow.kt`, `DesktopApp.kt`).

Session-end cleanup is identity-guarded: only the generation not superseded by a newer one closes `adbDeployer` (`DesktopApp.kt`). Manual window close via the OS close button still runs `DesktopApp.stop()` cleanly and exits with code 0 (`DesktopMain.kt`).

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
