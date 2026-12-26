# Car Server App (app-server)

## Overview

The car server app runs on the BYD DiLink infotainment system. It uses a **parallel connection model** with WiFi (4 dedicated connections: control/data, video, touch, audio) and USB tracks running simultaneously:

1. Track A (WiFi): gateway IP + mDNS discovery, control connect (9637), handshake with phone (including `FEATURE_AUDIO` negotiation)
2. After handshake: video (9638) + input (9639) + audio (9640, if negotiated) connections opened in parallel
3. Track B (USB): scan devices, USB ADB connect (with logSink diagnostics), launch phone app
4. `checkAndAdvance()` evaluates state when any prerequisite changes
5. Receives H.264 video and renders on car display via SurfaceView
6. Receives AAC-LC audio and plays via `AudioPlayer` (150ms jitter buffer) and `AudioTrack`
7. Captures touch events and sends to phone via input connection for VD input injection

States: IDLE → CONNECTING → CONNECTED → STREAMING

Car APK is embedded in the phone APK. The phone installs the car app via dadb on demand (onboarding "Car setup" step or the main-screen "Install on Car" button).

### Two-Mode UI

The car app separates the connection flow from the streaming experience into two distinct modes, matching the phone app's approach:

- **Launch mode** (`CarLaunchScreen`): Full-screen, connection-focused. Shows branding, step-by-step connection instructions, a focused `ConnectionStatusCard` (status indicator, reconnect / cancel-connect actions, wireless-mode badge, and a settings summary entry), and manual IP entry (`ManualConnectBox`). Startup and display settings live in an on-demand `LaunchSettingsDrawer` (modal right-side drawer on wide `>= 480dp` screens, Material3 `ModalBottomSheet` on narrow screens, PR #453) instead of crowding the main connection card. No navigation bar — the entire screen is dedicated to getting connected. Shown when the car app starts and remains until app icons are received from the phone via the control connection.

- **Streaming mode** (`CarShell` with `PersistentNavBar`): The layout with left navigation bar (landscape) or bottom bar (portrait) — `Home / Back / Recent / [Input] / Eject` in the left rail, reversed in portrait so the destructive `Eject` button stays isolated at the end (#417) — plus adaptive quick-launch app shortcuts (#428) and the content area (compact 44dp utility header + app grid + slim 52dp dockable media bar on `Screen.HOME`, mirror view + persistent collapsible mini-player overlay on `Screen.APP`, #421/#435). Shown once `appList` is non-empty and the state is CONNECTED or STREAMING. During a mid-stream rotation re-handshake, `onCarViewportChanged` sets state to CONNECTING and tears down the VD, but the streaming-layout gate also accepts `state == CONNECTING && appList.isNotEmpty()` so the layout stays put and a "waiting for video" overlay covers the ~2s redeploy gap instead of flashing back to `CarLaunchScreen` (which would destroy the SurfaceView's surface and block decoder restart).

The transition trigger: when the phone sends `APP_LIST` via the control connection and the connection state reaches CONNECTED/STREAMING, the UI switches from launch mode to streaming mode.

## Components

### CarConnectionService

Foreground service managing the connection lifecycle with a parallel prerequisite state machine and 4 dedicated connections (`service/CarConnectionService.kt`, ~602 lines). Delegates session/network coordination, ADB tracking, app-list parsing, VD deployment, media session, audio focus/decoding, and ambient info providers to dedicated collaborators (Refs #87, #92).

**4-Connection Architecture:**
- `controlConnection`: handshake, feature negotiation, heartbeat, app commands, DATA channel (app list, media metadata, car logs)
- `videoConnection`: H.264 video frames only (phone → car, port 9638)
- `inputConnection`: touch events only (car → phone, port 9639)
- `audioConnection`: AAC-LC audio frames only (phone → car, port 9640, when `isAudioNegotiated`)
- Heartbeat/watchdog on control connection only; video, input, and audio have no heartbeat overhead
- Any critical connection dying cascades → full session teardown; audio failure degrades gracefully without killing video

**Parallel Track Architecture & Collaborators (Refs #87, #92):**
- Delegated to `CarSessionCoordinator`, `CarAdbTracker`, `CarAppListReceiver`, `VdServerDeployer`, `CarMediaSessionManager`, `AudioPlayer`, and `CarAudioFocusManager`.
- Reconnect backoff utilizes `BackoffPolicy` from `:protocol-core` rather than ad-hoc calculations.
- Decoder health monitored via `DecodeLivenessTracker`.
- `connectionScope`: parent Job for all discovery coroutines, cancelled on disconnect; `gatewayPollJob`, `discoveryJob`, and `connectJob` are tracked under `withWifiTrackLock` so gateway polling and mDNS discovery never leak or preempt an in-flight TCP handshake to the same `host:port` (#440)
- Track A and Track B run simultaneously
- `checkAndAdvance()` evaluates overall state when any prerequisite changes
- User disconnect: stays IDLE, no auto-reconnect (persisted to SharedPreferences)
- Reconnect loop stops after 3 consecutive ADB failures (`noAdbCount >= 3`); TCP ADB auto-reconnects on phone IP change and auto-falls back to TCP ADB when USB unavailable
- `handleDisconnect()` runs at most once per session generation (`teardownGuard`): an intentional teardown clears the disconnect listeners, and any re-entry is refused, so one teardown can no longer fan out into 2–4 concurrent reconnect coroutines that each overwrite the previous one's `connectionScope`/`connectJob` (audit S-05)

**Track A — WiFi:**
- Discovery: gateway IP (hotspot/LAN via `WifiGatewayProbe`, retries every 3s under a tracked `gatewayPollJob`, #440) → mDNS (`Discovery`, using `NsdManager.ServiceInfoCallback` on API 34+, #466) → manual IP. Automatic hits on the currently connecting `ConnectTarget(host, port)` are skipped while `connectJob` is active, preventing the 3s gateway poll from aborting an in-flight 10s TCP handshake; explicit user actions (`force = true`) or a different target preempt immediately.
- Control connection: NIO non-blocking SocketChannel connect to phone TCP:9637
- Handshake (built via `HandshakeFactory.buildHandshakeRequest`): sends viewport dimensions + DPI + appVersionCode + appVersionName + targetFps + `dpiOverride` + `bitrate` + `vdAreaTier` → receives phone info + `vdServerJarPath` + `vdServerJarSha256` + `sessionAuthToken` + `handshakeLifecycleToken` + connectionMethod + adjusted VD DPI (`handshakeVdDpi`) + `handshakeAllowedPackages`
- On handshake response: waits for `VD_PORTS_BOUND`, then opens video (9638) + input (9639) + audio (9640, when negotiated) connections in parallel, sets `wifiReady = true` after all required channels are established
- Video: receives H.264 frames via video connection, dispatches to `VideoDecoder`. CONFIG (SPS/PPS) and the most recent IDR are cached inside `VideoDecoder` so the codec can be (re)started at any time; the decoder is NOT started on an offscreen `SurfaceTexture(0)` — decoded frames with no consumer would waste hardware-decode bandwidth and a temporary gralloc allocation. The decoder starts when `MirrorScreen`'s real `SurfaceView` surface becomes available.
- Touch: delegated to `CarTouchSender` (single-thread executor) via `sendTouchEvent()` / `sendTouchBatch()`
- Heartbeat: 3s interval, 10s watchdog timeout (control connection only)
- Reconnect backoff: `CarConnectionService.reconnectBackoffMs(failures)` (companion pure function) — 500ms on the first failure, doubling per failure, capped at 8000ms with the shift clamped. The formula used to be inlined at the call site and never tested (6d25390 extracted both this and the icon budget so the tests exercise the real constants).

**Track B — USB:**
- Registers `BroadcastReceiver` for `USB_DEVICE_ATTACHED` / `USB_DEVICE_DETACHED` (plus the permission-prompt action) via `ContextCompat.registerReceiver(..., ContextCompat.RECEIVER_NOT_EXPORTED)` (#468), and unpacks `UsbDevice` extras via `IntentCompat.getParcelableExtra` (#468). A device that attaches after the one-shot scan re-arms the USB track (audit S-M7).
- `MainActivity` forwards USB intents to the service (`onUsbDeviceFromActivity`), caching the device when the service is not yet bound and delivering exactly once on bind.
- Scan USB devices for ADB interface
- USB ADB connect via `UsbAdbConnection` (in protocol/ module), with `logSink` routing all ADB auth logs to `CarLogWriter`
- A mid-session USB detach ends the live session through the same teardown path a real disconnect uses (audit S-M7): the session is half-dead — UI still says STREAMING but every later rotation re-handshake would fail — so it returns to IDLE and reconnects cleanly.
- Launches phone app via `am start -n` using the shared `AppTargets.PHONE_MAIN_ACTIVITY` constant (issue #345: vd-server's black-mask host launch uses the same single source)
- Dev mode: TCP ADB path uses `RemoteAdbController` instead of `UsbAdbConnection`, auto-reconnects on phone IP change, and shares `CarAdbTracker.runTcpAdbBackoffAttempts` (driven by `TcpAdbReconnectPolicy`, #456) across both `startTcpAdbTrack` and post-reset reconnects (`scheduleTcpAdbReconnect`).

**State Flows:**
- `_state`, `_phoneName`, `_appList`, `_mediaMetadata`, `_playbackState`: primary state exposed to UI
- `_videoReady`: true when first non-config video frame arrives
- `_statusMessage`: human-readable status for UI display
- `_vdStackEmpty` (SharedFlow): emitted when phone reports VD has no activities (triggers navigation to home)

**VD Server Deploy:**
- Delegated to `VdServerDeployer.deploy()` (or `deployDirect()` for the dev-mode TCP-ADB path). The deployer owns the retry counter and the TCP-ADB fallback policy (retries twice on transient "no ADB", then falls back to TCP ADB using the phone-host IP if known), assembles the plan with `VdDeploy.buildDeployPlan`, and runs the kill → wait-for-exit → launch sequence through `vdRunDeploySequence` — the orchestration in protocol-core that the phone's Shizuku path and the desktop adb.exe path also call, so the "wait for a real exit" rule cannot drift between deploy sites again.
- Launch runs with `background = false` (`shellBackground` on the TCP transport keeps the ADB stream open). A `&`-backgrounded launch exits the shell immediately, which closes the car-side `TcpAdbConnection` stream and kills the engine it just started.
- Args: `W H DPI PORT EW EH FPS` — `targetFps` from `VideoConfig.TARGET_FPS` (20), `bitrate` from `carPrefs.startupBitrate` (`VideoConfig.DEFAULT_BITRATE`, 4 Mbps)

**Rotation Re-Handshake:**
- `onCarViewportChanged(widthPx, heightPx, dpi)` is called by `MainActivity.onConfigurationChanged` when the car panel rotates. If the viewport dims changed and the state is STREAMING or CONNECTED, the service cancels discovery loops and calls `rehandshakeOnExistingControl`, which tears down video/input (clearing their disconnect listeners so `handleDisconnect` is not invoked for the intentional teardown), clears `wifiReady`/`vdServerStarted`/`handshakeDone`, sets state to CONNECTING, and re-sends `HANDSHAKE_REQUEST` on the existing control connection with the new dims + current `startupDpi` — leaving the decoder running (see the Black Screen Re-Handshake section for why stopping it would black the screen). The phone tears down the old VD server, deploys a fresh one at the new dims, re-binds 9638/9639, and sends `VD_PORTS_BOUND` again — same flow as the initial connect, just without re-establishing the control TCP connection.
- Peer-reported viewport dims from the handshake response are clamped through `sanitizePeerDimension` (2..4096, falling back to the car's own viewport) before they reach `MediaFormat` or the rotation guard (audit S-M4).

**Black Screen Re-Handshake:**
- `videoDecoder.onSustainedBlackScreen` is wired in `onCreate` to call `rehandshakeForBlackScreen()`, which rebuilds the phone-side VD at the *current* dimensions (no viewport change — the engine is wedged, not the display). The gate is a live session (`STREAMING`/`CONNECTED` + `handshakeDone`) plus `!reHandshakeInFlight`, `!blackScreenRecoveryInFlight` and a per-session rebuild budget of `MAX_BLACK_SCREEN_REBUILDS` (2, reset by `startConnection()`). The old gate also required `vdServerStarted`, which Shizuku mode never sets and which the recovery itself clears — so the primary path got no self-heal at all, and a per-session counter is what actually bounds the storm that originally leaked VDs (audit S-M1).
- `rehandshakeOnExistingControl(ctrl, newVpW, newVpH, dpi)` — shared by the rotation and black-screen paths. It tears down video/input, re-arms the black-screen detector, clears `wifiReady`/`vdServerStarted`/`handshakeDone`, sets state to CONNECTING and sends `HANDSHAKE_REQUEST` on the existing control connection. It deliberately does **not** stop the decoder (audit S-03): `CarShell` keeps the streaming layout mounted while state is CONNECTING, the SurfaceView is never destroyed and `surfaceCreated` never fires again — so stopping the codec left the screen black for the rest of the session, the exact symptom this recovery exists to prevent. Discovery loops are cancelled for the window and `reHandshakeInFlight` keeps a callback that lands inside it from closing the very control connection carrying the re-handshake (audit S-04).

**Car Log Routing:**
- `CarLogWriter` routes all car-side logs through the DATA channel (`DataMsg.CAR_LOG`) to the phone. Callers do a non-blocking `send` (logcat + queue) that hands the entry to a bounded `AsyncLogQueue` (1024); a dedicated coroutine on `Dispatchers.IO` drains it, formats each line (`LogLine.bracketed`) and ships it, so no caller ever blocks on the network. When the control connection is down, lines are buffered in a bounded `ConcurrentLinkedQueue` (10k cap, `AtomicInteger` counter for O(1) cap check) and flushed ahead of the next live line. `beginSession()` drops the previous session's buffer at each `startConnection`, and `shutdown()` closes the queue and drops the buffer so a dead writer cannot pin them for the rest of the process (audit S-L4). `videoDecoder.logSink`, `CarCrashHandler.logSink`, and `adb.setLogSink()` all wire through `carLogSend` so every log path reaches the phone. All logs visible in phone's `/sdcard/DiLinkAuto/client.log`. Logging defaults to `BuildConfig.DEBUG` (off in release); the phone toggles it via `LOG_TOGGLE`.

### CarSessionCoordinator

Manages multi-channel network connections (`service/CarSessionCoordinator.kt`), separating connection orchestration from Android Service lifecycle:
- Manages four dedicated TCP channels: control (9637), video (9638), input (9639), and audio (9640).
- Tracks `gatewayPollJob`, `discoveryJob`, and `connectJob` under `withWifiTrackLock`, cancelling prior loops cleanly on reconnect/disconnect and skipping duplicate automatic connect attempts while a TCP connect to the same `ConnectTarget(host, port)` is already in flight (#440).
- Performs initial handshake with `HandshakeFactory`, evaluating `FEATURE_AUDIO` via `isAudioNegotiated`, and receives per-session auth tokens (`sessionAuthToken`, `handshakeLifecycleToken`) and the expected `vd-server.jar` SHA-256 digest (#414, #420).
- Orchestrates mid-stream rotation re-handshake and black-screen re-handshake on the existing control connection.
- Dispatches received video to `VideoDecoder`, audio to `AudioPlayer`, app events to `CarAppListReceiver`, and playback state updates to `CarMediaSessionManager` (#423).
- Defers shipping pending crash reports (`flushPendingCrashReport`) until after handshake completion via `CarLogWriter.sendUnconditional` tagged with `CarCrashHandler.LOG_MARKER` so crash reports are not lost when no phone is connected at `onCreate` (#415).

### CarAdbTracker

Manages USB ADB and TCP ADB connection tracks (`service/CarAdbTracker.kt`):
- Registers USB broadcasts with `ContextCompat.registerReceiver(..., ContextCompat.RECEIVER_NOT_EXPORTED)` and unpacks `UsbDevice` extras with `IntentCompat.getParcelableExtra` (#468).
- Handles USB device enumeration, authentication, non-ADB USB detach filtering, and background phone-app launching.
- Maintains TCP ADB fallback logic, monitors consecutive ADB failures (`noAdbCount >= 3`), and shares one backoff loop (`runTcpAdbBackoffAttempts` using `TcpAdbReconnectPolicy`) between `startTcpAdbTrack` and `scheduleTcpAdbReconnect` (#456).
- Executes synchronous shell commands fail-closed across both USB and TCP ADB (`executeAdb`, `executeAdbWithInput`, `evaluateSyncOutput`): because ADB v1 shell does not return exit codes, the TCP branch now reads stdout via `RemoteAdbController.shellWithOutput` / `shellWithInput` and requires explicit trailing `VD_VERIFY_OK` / `VD_STAGE_OK` / probe markers instead of treating stream closure as success (#471).
- Tracks ADB state transitions independently of the Wi-Fi streaming state.

### CarAppListReceiver

Processes app lists and launcher metadata (`service/CarAppListReceiver.kt`):
- Decodes incoming app lists and validates icon sizes against `AppIconLimits` (`MAX_ICON_DIM`, `MAX_ICON_BYTES`) to prevent memory exhaustion on low-RAM head units.
- Manages icon cache population and updates the reactive app list state.

### AudioPlayer, CarAudioFocusManager & CarMediaSessionManager

Manages AAC-LC audio stream decoding, car audio focus, and framework media-key routing (#423):
- **`AudioPlayer`** (`decoder/AudioPlayer.kt`): Configures `MediaCodec` for AAC-LC audio decoding from `AudioPayload.CONFIG` (`csd-0`), maintains a 150ms jitter buffer (configurable 60–200ms) outputting PCM to low-latency `AudioTrack`, and logs periodic silence metrics (`silenceFrames`/`totalFrames`, issue #84).
- **`CarAudioFocusManager`** (`decoder/CarAudioFocusManager.kt`, `decoder/AudioFocusPolicy.kt`): Requests and abandons API 26+ `AudioFocusRequest` (`AUDIOFOCUS_GAIN`, `USAGE_MEDIA` / `CONTENT_TYPE_MOVIE`, delayed focus supported) through `AudioFocusStateMachine`. Applies volume ducking/muting via `onGainChanged` and dispatches `MediaAction` callbacks on focus loss; all framework calls are wrapped in `try/catch` so audio-focus faults never disrupt video streaming.
- **`CarMediaSessionManager`** (`service/CarMediaSessionManager.kt`, `service/MediaSessionPolicy.kt`): Creates and activates a framework `android.media.session.MediaSession` (`DiLinkAutoMediaSession`) during `STREAMING` and releases it on disconnect/destroy. Syncs `CarSessionCoordinator.playbackState` into the session's `PlaybackState` so DiLink steering-wheel and hardware media buttons route to the car app, mapping `onPlay`/`onPause`/`onSkipToNext`/`onSkipToPrevious`/`onMediaButtonEvent` (and `MainActivity.onKeyDown`/`onKeyUp` fallback) to phone `MediaAction` commands. All framework calls are exception-isolated.

### HandshakeFactory

Builds the car's `HandshakeRequest` to the phone (`service/HandshakeFactory.kt`). Populates `deviceName` (`DiLink-${Build.MODEL}`), viewport dims, DPI, `appVersionCode`/`appVersionName`, `targetFps`, `dpiOverride`, and `bitrate`. The same builder is used at both call sites — initial WiFi connect and mid-stream rotation re-handshake — so only the viewport dims and DPI differ between the two sites; callers compute those from the current display state. Extracted from `CarConnectionService` to remove duplication between `connectToPhone` and `onCarViewportChanged`.

### VdServerDeployer

Owns deployment of the vd-server (`PipelineServer`) onto the phone from the car, via whichever ADB transport is currently available (USB or TCP), plus the retry/fallback policy (`service/VdServerDeployer.kt`). Two entry points:

- `deploy()` — runs the availability check, retry, and TCP-ADB fallback. Called from the state machine when both tracks are ready or after a USB-ADB connection completes post-handshake.
- `deployDirect(controller)` — for the dev-mode TCP-ADB path, which already has a fresh `RemoteAdbController` in hand and bypasses the availability probe.

Reads viewport dims + DPI from the host (which owns the display) via `CarViewport.size`, and reports status through the host's message sink. DPI comes from `handshakeVdDpi` (clamped by `VdDeployerDpiPolicy` / `maxSafeDpi` against the final car viewport) or `VideoConfig.calculateOptimalDpi` otherwise. Uses `VdDeploy.buildDeployPlan` for the launch command; the stop side is owned by `VdDeploy.gracefulStopCommand` inside the shared sequence (stop is not part of the plan).

**JAR staging, SHA-256 verification & per-session auth (#407, #414, #420, #471):**
- **Shell-private classpath**: `resolveDeployTarget` enforces that the JAR path stays inside the shell-private directory `VdDeploy.JAR_DIR_PATH` (`/data/local/tmp/dilink-auto/`, default `VdDeploy.JAR_PATH`) and rejects `/sdcard/` or path traversal, and validates a 64-char hex SHA-256 digest (fail-closed).
- **Embedded JAR ADB stdin staging (`service/VdJarStaging.kt`, #471)**: Before launching, `jarStaging.ensureVerified(jarPath, expectedSha256)` runs `VdDeploy.verifyJarSha256Command` inside the privileged ADB shell. If the phone has no Shizuku (so the JAR is absent or stale), it reads the car APK's embedded `assets/vd-server.jar` (built single-source by `:vd-server:packageVdServerJar`), checks that its SHA-256 matches the phone's handshake digest (refusing to stage on version mismatch), streams it over ADB shell stdin via `VdDeploy.stageJarFromStdinCommand` (verifying `sha256sum` + atomic `mv` + `VD_STAGE_OK` marker), and re-verifies fail-closed. The launch command itself re-verifies SHA-256 immediately before `exec app_process` to close TOCTOU.
- **Per-session auth**: `buildPlan` fails closed if `sessionCoordinator.sessionAuthToken` fails `VdSessionAuth.isValidAuthToken`, passing both `authToken` and `lifecycleTokenHex` into `VdDeploy.buildDeployPlan`.

**Stopping the old engine**: Stop is a **cooperative sentinel protocol**, not a signal. Measured on MI 9 (2026-10-10): on ART, a bare `SIGTERM` terminates `app_process` immediately and **never runs the JVM shutdown hook**, so `PipelineServer.cleanup()` is skipped — the old `SIGTERM → SIGKILL` two-stage stop was silently equivalent to a force kill. Instead `vdRunDeploySequence` first writes `/sdcard/DiLinkAuto/stop-request` (`VdDeploy.gracefulStopCommand`, must return instantly — the desktop transport has a 5s deadline). The engine's watchdog polls that file, consumes it, and flips `running=false` + unparks every wait point, so `run()` unwinds through its natural exit path and the full `cleanup()` runs. `vdRunDeploySequence` then waits for exit: it polls the phone over ADB with `VdDeploy.probeExitCodeCommand` (exit 0 = alive, exit 1 = gone) for up to 12s (`VdDeploySequence.GRACEFUL_EXIT_TIMEOUT_MS`, polling every 150ms; the measured sentinel→exit latency on MI 9 is **6.1~6.3s**, so the earlier 6s/10s budgets were both too tight) and needs **two consecutive GONE** probes before accepting the exit — a transient false on a transport hiccup must not green-light a launch that races a still-live engine. A probe that could not run at all (`VdProbeResult.UNKNOWN`, transport dead) is accepted immediately so the deploy never stalls. On graceful timeout a force kill (`VdDeploy.killCommandForce`) is issued and the wait retried once with the short 3s (`EXIT_WAIT_TIMEOUT_MS`) budget. Two live engines race for the same VirtualDisplay / DTA / 9638-9639 binds and the loser never runs `cleanup()` — one leaked VD per reconnect, which is what turns the car screen black after a few cycles. The engine additionally deletes a stale sentinel at startup so a request that was never consumed cannot kill the replacement instance. The orchestration itself lives in protocol-core (`VdDeploySequence.kt`) because the car, phone-Shizuku and desktop sites had already drifted into three different "wait for exit" rules.

### CarLogWriter

Car → phone log relay (`service/CarLogWriter.kt`). Callers do a non-blocking `send` (logcat + offer onto a bounded `AsyncLogQueue`, 1024) and a dedicated coroutine on `Dispatchers.IO` drains it, formats each line as a `DataMsg.CAR_LOG` frame (`LogLine.bracketed`) on the control connection. When the control connection is down, lines are buffered in a bounded `ConcurrentLinkedQueue` (10k cap, `AtomicInteger` counter) and flushed ahead of the next live line, so diagnostic context around disconnects/crashes is preserved. `beginSession()` drops the previous session's buffer on each `startConnection`, and `shutdown()` closes the queue and drops the buffer so the writer's entries are not pinned for the rest of the process (audit S-L4). `carLogEnabled` defaults to `BuildConfig.DEBUG`; the phone toggles via `LOG_TOGGLE`. Extracted from `CarConnectionService` to isolate the log machinery from the connection state machine.

### CarTouchSender

Encodes and sends touch events from the car to the phone's VD server on the input connection (port 9639, `service/CarTouchSender.kt`). A dedicated single-thread executor keeps touch encoding off the UI thread and serializes sends so the input channel's frame ordering stays stable. Drop/send counters gate log spam through one shared predicate: the first 5 sends and first 3 drops, then every 100th event. `resetCounters()` is called on disconnect so the next session's log starts fresh. Extracted from `CarConnectionService`.

### VideoDecoder

H.264 decoder using `MediaCodec` with Surface output (GPU-direct rendering). Integrates `DecodeLivenessTracker` for unified decode vitality tracking and baseline tracking, and uses `BackoffPolicy` for exponential backoff during decoder resets.

- Codec creation: `MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)` only. `REGULAR_CODECS` lists hardware decoders first, so this resolves to `OMX.qcom.video.decoder.avc` on the BYD without asking. The speculative `findHardwareAvcDecoder` + `createByCodecName` picker was removed because it called `MediaCodecInfo.isHardwareAccelerated()`, an API 29+ method that threw `NoSuchMethodError` on the API-28 BYD head unit and killed the process.
- `fps` is clamped once at `start()` by the pure `coerceFps(fps)` into `VideoConfig.MIN_FPS..MAX_FPS` (10..60). The value arrives from a persisted preference and is used twice as a divisor (`1000L / fps`) and as `KEY_OPERATING_RATE`, so a legacy or hand-edited `0` raised `ArithmeticException` inside the feed thread and killed decoding with no recovery (audit S-L2).
- Peer-supplied width/height reach `MediaFormat.createVideoFormat` and the rotation guard. Zero/negative/absurd values crash the codec or suppress rotation recovery forever, so the service clamps them through `sanitizePeerDimension` (2..4096, falling back to the car's own viewport) before they get here (audit S-M4).
- Codec lifecycle (create / configure / start / stop) runs on the service's single `decoderExecutor`, never on the main thread that delivers `surfaceCreated`/`surfaceDestroyed`; serial execution also keeps a queued stop from interleaving with a start (audit S-M3).
- `start()` / `stop()` are whole critical sections under `lifecycleLock`, and the feed thread owns the release of the codec instance it captured — releasing it from `stop()` while the thread is parked in a native `dequeueOutputBuffer` is the documented SIGSEGV pattern (audit S-07/S-08).
- Frame queue: `VideoDecoder.FRAME_QUEUE_CAPACITY` = 8 frames — sized to `FeedBurst.MAX_FRAMES_PER_ROUND`, drop-oldest on overflow (issue #163: the old 4-slot queue dropped a frame on every burst)
- `onFrameReceived()`: queues frames even before `start()` is called; CONFIG and keyframes are cached separately
- `start()`: feeds cached CONFIG first, then the cached IDR keyframe (so the codec has a reference frame immediately), then drains the queue
- Drop-oldest on queue full: prefers dropping P-frames, evicts queued P-frames for keyframes/CONFIG
- `KEY_LOW_LATENCY = 1`, `KEY_PRIORITY = 0`, `KEY_OPERATING_RATE = fps` for minimum decode delay
- CONFIG (SPS/PPS) cached and replayed on decoder restart; a fresh CONFIG also discards the stale cached keyframe
- Post-flush IDR resync: after 10+ consecutive `dequeueInputBuffer` drops the codec is flushed, CONFIG re-fed, and `seekingKeyFrame` set; the feed loop drains P-frames until the next IDR arrives before resuming normal feeding
- `isRunning` property for early-start coordination
- `switchSurface(newSurface)` uses `MediaCodec.setOutputSurface()` to re-attach a new surface without stop/start (eliminates the keyframe-drop storm that happens with stop()+start())
- `invalidateSurface()` gates `releaseOutputBuffer`'s render flag off so frames aren't pushed to a destroyed surface during navigation hide/show
- `outputSurfaceValid` gate prevents rendering to a destroyed surface across navigation hide/show
- `logSink` callback routes all decoder logs to phone via `carLogSend`
- Stall grading (issue #200): `StallEscalationPolicy` watches the feed loop's clock, not the render counter, so a silent link is visible **while** it happens. At 1.5 s it logs `LINK GAP … ctrlSilent=…`, calls `noteGap()` (pre-arming resync; the IDR request still goes through `SyncRequestGate`) and at 3 s it logs `STALLED …`. `ctrlSilent` is `Connection.msSinceLastFrameReceived()` on the control channel, which separates a dead link (control frames stop too) from an encoder stall (control frames keep flowing). The existing `STALL` line keeps its role as the post-recovery summary. While `ResyncPolicy` is awaiting an IDR, incoming P-frames are dropped at the receive boundary instead of filling the 8-slot queue — that backlog flush is what produced 88 drops and a second reference-chain break in the field (issue #200). Both `LINK GAP` and the escalated `STALLED` line go through `VideoDecoder.diagSink` → `CarLogWriter.sendUnconditional()`, so they survive a release build where `CarLogWriter.setEnabled(BuildConfig.DEBUG)` is false; grep them when re-verifying #200 on a real car.
- `debugFrameStats` flag (toggled by `LOG_TOGGLE`): per-30-frame log includes cumulative decode time and queue depth
- Feed thread runs at `Process.THREAD_PRIORITY_URGENT_DISPLAY` (8x A53 has no big cores; tell the scheduler this is latency-critical)

**Black screen self-heal:**

The judgement no longer lives in this file: `protocol-core`'s `BlackScreenDetector` owns it (e1674f8), so the car decoder and the Windows receiver apply one definition of "black stream" and the state machine is unit-testable without `MediaCodec`. The car injects `SystemClock.elapsedRealtime()` as its clock; the desktop side uses the default `nanoTime` divider.

- `onSustainedBlackScreen: (() -> Unit)?` — callback fired when the stream has been persistently black for `BLACK_SCREEN_SUSTAIN_MS` (3000ms, defined in `BlackScreenDetector`). A handful of tiny I-frames right after start is normal (the VD can briefly composite nothing before the first app frame lands), and re-handshaking on that would cause reconnect loops — the very thing that leaked VDs. Requiring a sustained window means we only escalate on a genuinely stuck stream.
- `tinyKeyframeStreak` / `alerted` — alert state inside the detector: after 3 consecutive tiny keyframes (<2048 bytes), `isAlerted()` flips and the car logs "Suspected BLACK SCREEN". The alert is log-only; it never triggers a recovery.
- `blackSinceMs` / `recoveryFired` — the detector's sustain window, tracked as a nullable start rather than a `0L` sentinel. `0L` both ate a black run that happens to start at clock 0 and, on a process-relative clock, made the very next tiny frame read as "already 3s ago" — a real bug in the inline version (the desktop logged "1 tiny keyframe, 10000ms" and burned both self-heal budgets on a healthy stream). `onSustainedBlackScreen` fires once per armed window; a normal-sized I-frame clears the streak, nulls the start and re-arms the escalation.
- `resetBlackScreenState()` — re-arms the detector at each `start()` and `stop()`, and explicitly before a re-handshake, which no longer stops the decoder.

### AppIconCache

Car-side icon cache that decodes and resizes icons once, then serves them instantly during scroll.

- `putSource(packageName, pngBytes)`: Stores high-resolution (192x192) source PNG received from phone via app list. Persists to disk as `{packageName}_src.png`.
- `prepareAll(apps, sizePx)`: Decodes and resizes all icons in parallel on background threads, bounded by `Semaphore(4)` (8 A53 cores; cap parallelism to bound native heap churn). Increments `preparedVersion` to trigger UI recomposition. Intermediates recycled.
- `getPrepared(packageName)`: Synchronous O(1) `ConcurrentHashMap` lookup — zero coroutines, zero I/O, zero decoding during scroll. Returns ready-to-render `ImageBitmap`.
- `get(packageName, sizePx)`: Full decode+resize path (used by NavBar for few icons). Returns `Bitmap` at requested pixel size. Does not pollute the grid-size `prepared` cache.
- `evict(packageName)`: Removes cached data for uninstalled apps.
- `clear()`: Clears all in-memory and on-disk icon caches. Called on disconnect — the phone resends icons on the next `APP_LIST`, so retaining them across sessions just wastes ~5-9MB of heap on a 4GB device and grows the eMMC cache unbounded.
- The APP_LIST path in `CarConnectionService` bounds what reaches this cache at all: a per-icon byte cap (`MAX_ICON_PNG_BYTES`, 1MB) plus an `inJustDecodeBounds` dimension cap (`MAX_ICON_DIMENSION`, 512px) so a decompression bomb never reaches `BitmapFactory`, and an aggregate `MAX_APP_LIST_ICON_BYTES` budget (64MB, checked by the pure `iconBudgetAccepts`) so one APP_LIST cannot pin hundreds of MB of source PNGs on a 4GB head unit (audit S-M5).

### ServerApp

Application class. Creates notification channel `dilinkauto_car_service` with `IMPORTANCE_LOW`. Initializes `AppIconCache` at `filesDir/icons`. Installs `CarCrashHandler` and logs device info on create.

### CarCrashHandler

Uncaught exception handler for the car app (`CarCrashHandler.kt`). On crash: saves a crash report with stack trace and device info to `filesDir/crash-pending.log`. The report is sent to the phone on the next successful connection via `carLogSend` (`CarConnectionService.onCreate` calls `consumePendingCrash()` and echoes it back through the log channel between `─── PREVIOUS CRASH REPORT ───` markers). `consumePendingCrash()` returns and archives the pending report as `crash-sent-<ts>.log` so it isn't re-sent on every connection; the archive is pruned to the newest 5 files, otherwise a crash-looping app fills the car's storage (audit S-L5). The TCP flush is bounded at `LOG_FLUSH_WAIT_MS` (300ms) rather than a fixed `Thread.sleep(1500)` inside `uncaughtException` — that wait runs on the thread that is about to die, so a long one delays the crash dialog the user sees and the next process start.

Report and device-info formatting live in `CarCrashReport` (audit R3-SRP-19), split out of the handler, which keeps only delivery: `CarCrashReport.build(thread, throwable)` emits a `=== DiLink Auto Car Crash Report <yyyy-MM-dd HH:mm:ss.SSS> ===` header, `thread=`, the stack trace and a `── Process State ──` section with `pid=`/`uid=`; `CarCrashReport.deviceInfo(context)` extends the shared `DeviceInfo.buildDeviceInfoBlock` with a Memory section and a `memThreshold` line. The phone consumes this text line by line, so the section labels are a contract — `CarCrashReportTest` (7 cases) locks the header, the US timestamp format, the thread name, the stack-frame marker, the cause chain, the `Suppressed:` section and the determinism of the body.

### RemoteAdbController

Direct ADB client using a persistent TCP ADB connection (`adb/RemoteAdbController.kt`). Uses `TcpAdbConnection` which keeps a single socket open for all commands. Provides `shell`, `shellWithOutput`, `shellWithInput` (writes stdin bytes and captures stdout for fail-closed marker checks in #471), `shellBackground` (keeps ADB stream open — prevents `app_process` from being killed by a non-interactive shell exit), `shellNoWait`, and `disconnect`. Used by the dev-mode TCP-ADB path and by `VdServerDeployer.deployDirect`.

### CarShell

Top-level car shell: streaming layout (mirror + nav bar) or launch screen (`ui/screen/CarShell.kt`). Extracted from `MainActivity` so the Activity holds only its lifecycle concerns (service binding, USB intent forwarding, immersive mode, rotation re-handshake) and this file owns the Compose tree and screen-state routing.

- `showStreamingMode = hasApps && (isConnected || state == CONNECTING)` — the CONNECTING branch keeps the streaming layout visible during a mid-stream rotation redeploy so the video-wait overlay covers the gap instead of flashing `CarLaunchScreen`.
- **Leaf-scoped state collection & stable callbacks (#464)**: `CarShell` root only collects low-frequency `state` and `appList`. High-frequency or localized flows are pushed down to dedicated leaf hosts — `InfoChipHost` (time, weather, phone battery, AC), `AppInfoDialogHost` (`appInfoData`), `AcControlSheetHost` (`acState`, only collected while the dialog is open), `VideoWaitOverlay` (`videoReady`, `statusMessage`), `TextInputStateSync` + `@Stable TextInputUiHolder` (`phoneTextInputSupported`, `textInputState`), `StreamingLeftNavBar` / `StreamingBottomNavBar`, and `CarContentArea` (`mediaMetadata`, `playbackState`) — with `remember`-stabilized callbacks so periodic updates do not recompose the shell root or mirror subtree.
- **Disconnect confirmation (#417)**: Tapping the isolated `Eject` button opens a confirmation `AlertDialog` (`showDisconnectConfirm`, 48dp min-height buttons) rather than disconnecting on an accidental tap; the dialog auto-dismisses if the session disconnects remotely.
- `CarContentArea`: shared content area for both landscape (Row) and portrait (Column) layouts — renders `MirrorContent`, `VideoWaitOverlay` (with `LiveRegionMode.Polite` semantics, #438) when the stream isn't ready, `HomeContent` + docked `NowPlayingBar` / `NowPlayingCollapsedChip` on `Screen.HOME`, and the collapsible `NowPlayingOverlay` on `Screen.APP` (#421, #435). The two layout branches differ only in nav-bar placement.
- `vdStackEmpty` collected → switches to HOME screen.

### MainActivity

Car-side launcher Activity (`MainActivity.kt`). Owns only process-level concerns:

- Service bind / unbind and forwarding the USB-attach intent (`ACTION_USB_DEVICE_ATTACHED`), extracting `UsbDevice` via `IntentCompat.getParcelableExtra` (#468).
- Immersive mode via AndroidX Core Compat (#468): `WindowCompat.setDecorFitsSystemWindows(window, false)` and `WindowCompat.getInsetsController` (`BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE`, hiding `WindowInsetsCompat.Type.systemBars()`).
- Hardware media-key fallback (#423): `onKeyDown` / `onKeyUp` forward supported media key codes to `CarConnectionService.handleMediaKeyEvent` during `STREAMING`.
- Rotation re-handshake: `onConfigurationChanged` pushes the new viewport dims into `CarConnectionService.onCarViewportChanged` so the phone recreates the VD at the new orientation without tearing down the bound service. `configChanges` in the manifest (`orientation|screenSize|smallestScreenSize|screenLayout|keyboardHidden`) lets the Activity receive `onConfigurationChanged` instead of being recreated.
- No `screenOrientation` lock — the car screen may be a rotatable panel.

The Compose tree (streaming vs launch screen, nav bar, app-info dialog) lives in `CarShell`.

### CarLaunchScreen

Full-screen connection-focused composable shown before the phone connection is established — no nav bar, no app grid (`ui/screen/CarLaunchScreen.kt`).

- DiLink Auto branding (`BrandingSection`: icon, `ScreenTitle`, tagline) and responsive two-column (`maxWidth >= 480.dp`) / single-column layout (`AdaptiveScrollColumn` for 200% font scaling).
- Focused `ConnectionStatusCard` (#453) with colored indicator dot, live status text (`LiveRegionMode.Polite` with merged descendants, #438), optional `WirelessModeBadge` when `devMode` is on, explicit **Reconnect** button when `IDLE` (distinct copy when `disconnectedByUser`), **Cancel connect** `OutlinedButton` when `CONNECTING`, and a single secondary entry row showing a live summary of audio / scale / FPS that opens the settings drawer.
- **On-demand `LaunchSettingsDrawer` (#453)**: Opens as a modal right-side drawer on wide landscape displays (`>= 480.dp`) or a Material3 `ModalBottomSheet` on narrow displays, and auto-closes upon entering `CONNECTED`/`STREAMING`. Houses:
  - Day/night theme mode selector (`CarThemeMode`: `AUTO` / `LIGHT` / `DARK`, #454)
  - Dev mode toggle (TCP ADB instead of USB)
  - Audio mirroring toggle (disabled when phone does not report `phoneAudioSupported`)
  - Startup settings (`ui/screen/CarLaunchSettings.kt`, shared with phone via `SettingsFormat`, with `LiveRegionMode.Polite` validation/effective-value notes, #438): `startup_dpi` (0 = Auto → `VideoConfig.calculateOptimalDpi`; [120, 480] override coerced via `SettingsFormat.coerceDpi`, displaying effective VD DPI / safe max DPI), bitrate (presets 2 / 2.5 / 3 / 4 / 6 Mbps, `SettingsFormat.coerceBitrate`), FPS (20 / 24 / 30 / 60, `SettingsFormat.coerceFps`, displaying `measuredFps`), and `vdAreaTier` (`AUTO` / `COMPAT_2560`).
  - DPI, bitrate, and `vdAreaTier` are read at handshake construction time (next connect or rotation re-handshake); FPS goes through `CarConnectionService.setStartupFps` to update live `targetFps` immediately.
  - Manual inputs commit on **Done** or **focus loss** (audit UX-02), seed from `SettingsFormat.manualSeed`, filter to 3 ASCII digits, use high-contrast selected chips (`onPrimary`), and wrap in `FlowRow`.
- "How to connect" instructions: 4 numbered steps
- Manual IP entry (`ManualConnectBox`)
- Replaced by streaming mode layout when `appList` becomes non-empty and state reaches CONNECTED/STREAMING

### ConnectionStatusScreen

Connection-status panel shown inside `HomeContent` when the link is not yet streaming (`ui/screen/ConnectionStatusScreen.kt`), with `LiveRegionMode.Polite` status/error announcements (#438). Distinct from `CarLaunchScreen` (the full pre-streaming screen) — this composable shares `ManualConnectBox` with it. Persists the last-used IP and pre-fills with the WiFi gateway when no saved IP exists.

The gateway lookup itself is `adb/WifiGatewayProbe.kt` — migrated from deprecated `WifiManager.dhcpInfo` to `ConnectivityManager.getLinkProperties` on the active `TRANSPORT_WIFI` network (`isDefaultIpv4Gateway`, API 26+ compatible without `RouteInfo.hasGateway`, #466). It survives devices where WiFi is unavailable, `CONNECTIVITY_SERVICE` returns null, or the framework is stubbed under test, returning null or a fallback (DRY-7). Manual-connect persistence lives in `data/ManualConnectState`.

### NowPlayingBar & NowPlayingOverlay

Shell-level media controls (`ui/screen/NowPlayingBar.kt`), shown only when connected and `MediaMetadata` is non-null (`shouldShowNowPlaying`), with `>= 48dp` touch targets for car use (#421, #435):

- **Docked slim bar on `Screen.HOME` (#435)**: `NowPlayingBar` with `showProgress = false` renders a slim 52dp bar (`HomeLayoutBudget.NOW_PLAYING_BAR_HEIGHT_DP = 52`) that can collapse to a 48dp-min-height `NowPlayingCollapsedChip` at the bottom-end to reclaim vertical space for the app grid.
- **Persistent collapsible mini-player overlay on `Screen.APP` (#421)**: `NowPlayingOverlay` renders over `MirrorContent` at `zIndex(2f)` without resizing the VirtualDisplay or triggering a viewport re-handshake. Supports three `MiniPlayerMode` states:
  - `COLLAPSED`: bottom-end edge tab (`CollapsedMiniPlayerTab`) maximizing map/app visibility.
  - `COMPACT`: bottom-center floating bar with track summary, play/pause, next, expand, and collapse.
  - `EXPANDED`: full `NowPlayingBar` with artist/album subtitle, previous/play-pause/next, interpolated playback position, and seek `Slider`.
  - Uses `consumeOverlayPointers()` on `PointerEventPass.Main` so taps/drags on empty overlay space never bleed through to `MirrorScreen`.

### InfoBar Chips, Ambient Providers & AC Control

The streaming layout's persistent info bar (`ui/InfoBar.kt`, hosted by `InfoChipHost` in `CarShell.kt`) renders chips wrapped in `@Immutable InfoChipList` that stay resident in the left rail (landscape, `InfoChipColumn`) or top bar (portrait / launch screen, `InfoBar`): **time** (`ClockProvider`, registered via `ContextCompat.registerReceiver(..., RECEIVER_NOT_EXPORTED)`, #468), **weather** (`WeatherProvider` + `CityResolver`), **phone battery** (from `PHONE_STATUS`; text via protocol-core `BatteryFormat`), and the clickable **AC chip**. The altitude chip was removed (issue #50: the car GPS reports no trustworthy vertical accuracy); `AltitudeProvider` still collects its diagnostic log only, so a trustworthy source can be restored later.

- **Log privacy in `CityResolver` / `WeatherProvider` (#411)**: Both HTTP clients pass URLs through `CityFormat.redactUrlForLog(url)` before logging warnings and log only `e.javaClass.simpleName` (never raw exception messages), preventing Amap API keys (`amapKey`), GPS coordinates, or tokens in custom `weatherApiBaseUrl` values from leaking into logs.
- **44dp AC chip & compact landscape dialog (#425)**: In the landscape left rail, `InfoChipColumn` renders the clickable AC chip via `ClickableInfoChip` with `minHeight = 44.dp` inside a 48dp-minimum `Role.Button` touch container (48dp in portrait `InfoBar`), showing the set temperature (`24°`) or "off" (hidden when no valid state exists). Tapping it refreshes full AC state and opens `AcControlSheet` (`ui/screen/AcControlSheet.kt`) — a compact custom `Dialog` (`usePlatformDefaultWidth = false`) that switches to a two-column layout on screens `>= 480dp` (`AcControlLayout.TWO_COLUMN_MIN_WIDTH_DP`, estimated ~257dp tall so it fits cleanly inside a 333dp landscape viewport without clipping) and a scrollable single-column layout below `480dp`. Temperature and wind readouts use `LiveRegionMode.Polite` debounced by `AC_READOUT_DEBOUNCE_MS` (400ms) to avoid TalkBack queue buildup during rapid stepping or 5s polling (#438).
- **Reflection read/write layer** (`service/AcSettingsProvider.kt`, issue #278): full reflection (`Class.forName`, no compile-time framework dependency) for reading AC state and writing settings, with post-write read-back confirmation and failure rollback; the service owns only the `acState` flow and `start`/`stop` lifecycle. A failed write surfaces a toast through `service.acWriteFailed`.
- **`probe/BydVehicleProbe.kt`** is a temporary diagnostic probe (issue #188): `ENABLED = BuildConfig.DEBUG || BuildConfig.PROBE_FORCE` (`-Pprobe.force=true`), off in release unless the force flag is set; it is not a shipped control surface.

### PersistentNavBar / PersistentBottomNavBar

Landscape (left rail, `PersistentNavBar`) and portrait (bottom bar, `PersistentBottomNavBar`) navigation bars (`ui/nav/PersistentNavBar.kt`, `ui/nav/NavBarLayout.kt`) — **only shown in streaming mode**.

- **Action order & isolated Eject (#417)**: Left rail renders `Home / Back / Recent / [Input] / Eject` top-to-bottom (`NavBarLayout.actions`); portrait bottom bar renders the exact reverse (`Eject / [Input] / Recent / Back / Home`) so rotating keeps each button on the same physical side while isolating the destructive `Eject` button at the end of the bar. `Input` appears only when the car text-input bridge is ready on `Screen.APP` (issue #341).
- **Recent gating (#428)**: `NavBarLayout.isEnabled(NavAction.Recent, connected)` disables `Recent` during re-handshake, and `CarShell.onRecent` further gates navigation through `NavBarLayout.canNavigateToRecent(videoReady, hasPriorApp)` so tapping `Recent` when video is not ready or no app has been launched yet in the session does not trap the driver on the video-wait overlay.
- **Adaptive quick-launch app shortcuts (#428)**: Renders up to `NavBarLayout.MAX_SHORTCUT_SLOTS` (3) `DockAppShortcut` icons selected by `NavBarLayout.selectShortcuts` (pinned apps first alphabetically, then session recent apps). `maxRailShortcutSlots` and `maxBottomBarShortcutSlots` dynamically clip visible shortcuts based on available height/width so every system button and shortcut keeps its `48dp` minimum touch target without clipping.
- **Compact rail geometry**: 76dp bar (`CarViewport.NAV_BAR_TARGET_DP = 76f`, width rounded up via `CarViewport.navBarWidthPx` to keep the remaining encoder viewport even). When a `< 360dp` landscape screen shows 5 actions plus a clickable 44dp AC chip (`NavBarLayout.useCompactRailButtons`), rail buttons shrink to 44dp with 2dp spacing so the bottom action never clips.

### HomeScreen / HomeContent / AppGrid / AppTile

The live composables formerly in `LauncherScreen.kt` now live in `HomeScreen.kt`.

- **Compact 44dp utility header (#435)**: `HomeUtilityHeader` (`HomeLayoutBudget.UTILITY_HEADER_HEIGHT_DP = 44`) integrates the phone-screen-mask toggle capsule and an expandable inline search bar (all interactive controls enforce 48dp minimum touch targets). Combined with the 52dp slim `NowPlayingBar` (96dp total), this leaves 237dp on a 1280×800@2.4dpi (533×333dp) display for two full rows of app tiles.
- `HomeContent`: main content area when streaming mode is active. Shows `AppGrid` when connected (`CONNECTED` or `STREAMING`, avoiding first-frame surface deadlock) with apps, an explanatory empty state when connected with an empty allowlist, or `ConnectionStatus` otherwise.
- `AppGrid`: 64dp app icons in dynamically calculated fixed grid columns (3-12: `max(3, maxWidth / 100.dp)`), with stable `key` and `contentType` so tiles keep their identity across list updates. Alphabetical sort (lowercase sort key computed once per app), pinned apps first. `windowSoftInputMode="adjustResize"` in manifest.
- Uninstall from the tile menu goes through a confirmation `AlertDialog` first (audit UX-01). A search that matches nothing shows "no apps match" with a 400ms debounced `LiveRegionMode.Polite` announcement (#438) plus a clear-search action (UX-09).
- `AppTileData` (`@Immutable`): stable wrapper for `AppTile` inputs excluding `iconPng` so `AppTile` stays skippable.
- `AppTile`: displays a visible top-end **pin badge** (22dp dark circle with amber `PushPin` icon, #435) on pinned apps, exposes `stateDescription` and `customActions` (Pin/Unpin, Uninstall, App Info) for TalkBack/switch-access users, and opens a lazily composed `DropdownMenu` on long-press. Pin state is hoisted to `CarShell` via `data/PinnedAppsRepository` (`dilinkauto_pinned`) so `AppGrid` and `PersistentNavBar` share one source of truth. App uninstall sends `APP_UNINSTALL` via control channel; `AppInfoDataMessage` displays app info in `ui/screen/AppInfoDialog.kt`.

### MirrorScreen

Mirror content — `SurfaceView` for video + touch forwarding (`ui/screen/MirrorScreen.kt`). SurfaceView (not TextureView) so the decoder's output goes through a hardware overlay instead of an extra per-frame GL composite pass. On the Adreno 505 the TextureView composite cost (~2-5ms/frame at 1280x800) is a meaningful slice of the 50ms budget at 20fps; SurfaceView bypasses it entirely.

Tradeoff: SurfaceView destroys its surface when the view goes INVISIBLE, where TextureView kept it alive. Navigation HOME<->APP toggles `visible`, so `surfaceCreated`/`surfaceDestroyed` fire on each switch. The decoder is NOT stopped on `surfaceDestroyed` — it stays running, and `VideoDecoder.invalidateSurface()` gates the render flag off so frames aren't dropped to a destroyed surface. `surfaceCreated` calls `switchSurface` (`setOutputSurface`) to re-attach, restoring rendering with zero keyframe loss. `handleDisconnect`/`shutdown` owns the final decoder stop.

Both `SurfaceHolder.Callback` bodies are deliberately thin: they forward to `CarConnectionService.onMirrorSurfaceCreated/Destroyed`, which hand the work to a service-side single-thread executor so `MediaCodec` create/configure never runs on the main thread that delivers them (audit S-M3).

The persistent nav bar is a sibling (not overlapping) this composable in both landscape and portrait layouts (`CarShell`), so SurfaceView's default z-order — surface below the window hierarchy — renders the nav bar above the video correctly.

Touch forwarding: `ACTION_DOWN`/`ACTION_POINTER_DOWN`/`ACTION_UP`/`ACTION_POINTER_UP` send single-pointer `TouchEvent`s; `ACTION_MOVE` batches all active pointers into one `TouchMoveBatch` (reduces syscalls for multi-touch); `ACTION_CANCEL` releases all pointers to prevent ghost fingers. Coordinates are normalized to `[0,1]` by dividing by view dimensions.

### NavBarComponents

Individual nav bar widget composables (`ui/nav/NavBarComponents.kt`): `NavActionButton` (40dp icon, 36dp in compact rail mode, 48dp minimum touch width, label exposed as `contentDescription` only, audit UX-11) and `DockShortcutButton` (adaptive quick-launch app shortcut icon, #428). `ClockDisplay`, `NetworkInfo`, the recents-rail `RecentAppIcon`, and `NotificationsButton` were deleted along with the features they backed; the single previous-app **Recent** action button added in issue #152-PA is a separate control, not the old recents rail.

### CarTheme

Material3 semantic day/night color schemes (`CarDark` and `CarLight`, #454) driven by `CarThemeMode` (`AUTO` / `LIGHT` / `DARK`, persisted in `CarPrefs.themeMode`) and `CarExtendedColors` (`LocalCarColors` / `MaterialTheme.carColors`), with category-specific app tile colors: Navigation (green), Music (pink), Communication (blue), Other (gray). Colors come from protocol-core's WCAG-checked `UiPalette` tokens (#437), and the semantic extended tokens (`navBarBackground`, `chipUnselected`, `cardElevated`, `outlineBorder`, `divider`, `success`, `warning`, `info`, `pinned`) adapt dynamically across light and dark modes. `CarTypography` (audit UX-07) is one hand-set scale — 12 / 14 / 16 / 18 / 20 / 22 / 24 / 32sp, nothing below 12sp — defining explicit slots (`titleSmall`, `bodySmall`, `headlineSmall`, `labelMedium`) instead of falling through to Material defaults.

### Car Display Info

Tested on BYD DiLink 4.0 (Qin PLUS DM-i 2023 Champion 55KM Leading trim — low-spec):
- SoC: Snapdragon 439 (8x Cortex-A53, Adreno 505), 4GB RAM, 16GB eMMC
- Screen: 1280x800 @ 240dpi, 2.4GHz-only WiFi, Android 9 / API 28
- H.264 hardware decode capped at 1080p

## Unit Tests

`app-server/src/test/` — 95 test files (~566 `@Test` cases) using JUnit 4 (`unitTests.isReturnDefaultValues = true`, `unitTests.isIncludeAndroidResources = true`) with hand-written fakes for pure JVM policy/state tests plus Robolectric for Compose accessibility/layout UI tests (`AccessibleLayoutUiTest`). Coverage spans:

- **Connection, ADB & VD deployment**: `CarSessionCoordinatorConnectTest`, `CarSessionWifiTrackGuardTest` (#440), `CarSessionRotationTest`, `CarSessionUserDisconnectTest`, `CarSessionAutoReconnectGuardTest`, `CarAdbTrackerTest` (#471), `CarAdbTrackerDetachTest`, `CarAdbTrackerReconnectGuardTest` (#456), `RemoteAdbControllerTransportFailureTest`, `VdJarStagingTest` (#471), `VdServerDeployerPlanTest` (#414), `VdServerDeployerSecurityTest` (#420), `WifiGatewayProbeTest` (#466), `CarConnectionServicePolicyTest`, `CarConnectionValidationTest`, `CarViewportTest`, `HandshakeFactoryTest`.
- **Video, audio & media**: `VideoDecoder*Test`, `AudioPlayer*Test`, `AudioFocusPolicyTest` (#423), `MediaSessionPolicyTest` (#423), `CarSessionMediaDisconnectTest`, `NowPlayingUiStateTest` (#421).
- **UI, layout, theme & accessibility**: `CarLaunchDrawerContractTest` (#453), `HomeScreenLayoutTest` (#435), `NavBarLayoutTest` (#417), `NavDockShortcutTest` (#428), `AcChipSourceContractTest` & `AcControlSheetContractTest` (#425), `CarShellRecompositionScopeTest` (#464), `LiveRegionSemanticsTest` (#438), `CarThemeModeTest` (#454), `AccessibleLayoutUiTest`, `ServerAccessibilityTest`, `ServerAccessibilityContractTest`.
- **Crash reporting, logging & icons**: `CarCrashReportTest`, `CarCrashHandlerArchiveTest`, `CarLogWriterOfflineDrainTest`, `CarLogWriterPacedFlushTest`, `AppIconCacheTest`, `CarAppListReceiverTest`, `UsbPendingIntentTest`, `MainActivityAdversarialTest`.

## DiLink 4.0 Low-Spec Performance

Nine fixes target the Snapdragon 439 / Adreno 505 / 4GB RAM head unit:

1. Encode dims capped to 1920x1080 (decoupled from VD dims via `EW EH` args; VD stays scaled-up to preserve the IME-crop fix, encode uses car-reported dims clamped to 1080p). Without this, >1080p phones trigger software decode on the 439 → single-digit fps.
2. Bitrate 8 Mbps → 4 Mbps; adaptive fallback tightened (floor 1.5 Mbps, 2s recovery window, 0.5 Mbps steps — was 2 Mbps / 5s / 1 Mbps).
3. Framerate 30 → 20 fps (`VideoConfig.TARGET_FPS = 20`). Per-frame budget 33ms → 50ms, -33% WiFi/GPU/allocation. (Was 24 fps before issue #71.)
4. MirrorScreen TextureView → SurfaceView (bypass Adreno 505 per-frame GL composite; `outputSurfaceValid` gate prevents rendering to destroyed surface across navigation hide/show).
5. Thread priorities: `THREAD_PRIORITY_URGENT_DISPLAY` on encode/decode/socket-drain threads; `THREAD_PRIORITY_BACKGROUND` on LifeWriter. A53 has no big cores.
6. `carLogEnabled` defaults to `BuildConfig.DEBUG` (was true); `ConcurrentLinkedQueue.size()` (O(n)) → `AtomicInteger`.
7. `AppIconCache.clear()` on disconnect (frees ~5-9MB heap + eMMC PNGs); `prepareAll` parallelized with `Semaphore(4)`, intermediates recycled.
8. `Debug.getPss()` removed from startup (deprecated binder call, 100-500ms on A53).
9. `@Immutable AppTileData` wrapper so the icon grid skips recomposition on `appList` reassignment.

## API 28 Car Compatibility

- `MediaCodecInfo.isHardwareAccelerated()` (API 29+) threw `NoSuchMethodError` on the BYD API-28 head unit, killing the process. Fix: removed the speculative hardware-decoder picker; `VideoDecoder.start()` calls `MediaCodec.createDecoderByType` directly.
- app-server `minSdk` 24 → 26; protocol `minSdk` 24 → 26 (re-arms NewApi lint gate).
- `am display move-stack` (API 29+) gated on `SDK_INT >= 29` with log on older levels (was silently masking shell failure as success).
- `cmd display power-reset` / `power-off` shell fallback is API 29+ (no `power-on` subcommand exists); on API 26-28 a DisplayControl reflection failure means the physical panel is not restored — now logged, was silent.

## Rotation Black-Screen Fix

`onCarViewportChanged` sets state to CONNECTING and tears down the VD for redeploy, but the streaming-layout gate used `isConnected` (false during the ~2s redeploy) → `CarShell` flipped to `CarLaunchScreen` → SurfaceView removed → new surface couldn't restart the decoder. Gate now also accepts `state == CONNECTING && appList.isNotEmpty()`. See `CarShell.showStreamingMode`.

The same layout-mounting fact was the root of the second half of that bug (35d7821, S-03): because the layout now stays mounted, `surfaceCreated` never fires again during a re-handshake, so anything that stops the decoder in the recovery path leaves the screen black for the rest of the session. `rehandshakeOnExistingControl` therefore tears down video/input and re-arms the black-screen detector but leaves the codec running, and `CarShell` covers the gap with the "waiting for video" overlay.

## Module Structure

```
app-server/
├── service/        CarConnectionService, CarSessionCoordinator, CarAdbTracker, CarAppListReceiver, HandshakeFactory, VdServerDeployer, VdJarStaging, CarMediaSessionManager, MediaSessionPolicy, CarLogWriter, CarTouchSender, CarPrefs, CarViewport, AcSettingsProvider, AcControlState, ClockProvider, WeatherProvider, CityResolver, PhoneStatusProvider, AltitudeProvider, TcpAdbReconnectPolicy, AutoReconnectPolicy, ...
├── decoder/        VideoDecoder, AudioPlayer, CarAudioFocusManager, AudioFocusPolicy, AudioPlayerPolicy, DecodeLiveness, StallEscalationPolicy, ResyncPolicy, ...
├── adb/            RemoteAdbController, WifiGatewayProbe
├── data/           ManualConnectState, PinnedAppsRepository
├── probe/          BydVehicleProbe
├── ui/             InfoBar, AccessiblePrimitives, LabeledControls
├── ui/screen/      CarShell, ShellChrome, CarLaunchScreen, CarLaunchSettings, HomeScreen, MirrorScreen, MirrorTouchGate, ConnectionStatusScreen, NowPlayingBar, AppInfoDialog, AcControlSheet, CarTextInputOverlay, CarTextInputUiState, VdDpiHintText
├── ui/nav/         PersistentNavBar, NavBarLayout, NavBarComponents
├── ui/theme/       CarTheme
├── AppIconCache.kt
├── ServerApp.kt
├── CarCrashHandler.kt
├── CarCrashReport.kt
└── MainActivity.kt
```

minSdk 26, compileSdk 34, Kotlin 1.9.22, Android Gradle 8.2.2, JDK 17.

## Dependencies

- Jetpack Compose (BOM 2023.10.01) + Material 3 + material-icons-extended
- Protocol module (shared with phone app): a thin Android-side layer (`UsbAdbConnection`, `AdbProtocol`, `TcpAdbConnection`, `DeviceInfo`, `Discovery`) that `api`-depends on `:protocol-core`, so the pure protocol surface is visible through it — `VideoConfig`, `VdDeploy`, `VdDeployArgs`, `VdDeploySequence`, `AppPrefs`, `WifiGatewayIp`, `DimAlign`, `UiPalette`
- From protocol-core (shared with the desktop receiver and tested there without Android): `BlackScreenDetector` (sustained black-screen policy), `H264NalParser` (IDR detection), `SettingsFormat` (settings coercion + manual-entry seeding), `AsyncLogQueue` (bounded log queue), `LogLine`
- `TcpAdbConnection` (in protocol/) for TCP ADB fallback

See [architecture.md](./architecture.md) for the cross-module diagram, [protocol.md](./protocol.md) for the wire format and port assignments, and [client.md](./client.md) for the phone-side orchestrator. Download from [Releases](https://github.com/ID-VerNe/dilink-auto-android/releases/latest).
