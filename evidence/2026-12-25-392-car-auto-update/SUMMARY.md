# issue #392 握手发现车机版本落后时自动推送内嵌车机包 验证记录（2026-12-25）

## 1. 环境矩阵

| 项 | 值 |
|---|---|
| 主机 | 本机 Windows 11（PowerShell 7.6.4，非 WSL / 非 bash） |
| 构建 | Gradle wrapper（`gradlew.bat`）：`:app-client:assembleDebug :app-client:testDebugUnitTest :vd-server:testDebugUnitTest` |
| 手机端（新客户端） | Redmi 22021211RC / Android 14 / HyperOS，USB ADB 直连 PC，WiFi `192.168.3.26`；debug `com.dilinkauto.client` `20261225-2359`（wt-392 构建，含本 issue 改动） |
| 车机端（旧服务端模拟） | MI 9 / Android 15 / PixelOS，USB ADB 直连 PC，WiFi `192.168.3.19`，TCP ADB `5555`；debug `com.dilinkauto.server` `20260101-0000`（旧版） |
| 基线 | `origin/main @ 5efdf2e1`（PR #397 合并前），合并 `origin/main@af16420e` 后 `8b9284a2` |
| worktree / 分支 | `.worktrees/wt-392`，`feat/392-car-auto-update`；代码 commit `a054d8dd` |
| 样本口径 | 真机 E2E n=1 轮（同一对设备、一次冷启动、一次触发）；变异红 n=3（A/B/C 各 1 次）；不外推到其它机型 / 真实车机 |

## 2. 被测对象

- 对应 issue：https://github.com/ID-VerNe/dilink-auto-android/issues/392
- PR：#399
- 改动（`app-client` / `protocol-core` / docs）：
  - 新增 `service/CarAutoUpdatePolicy.kt`：纯函数 `decide(enabled, streaming, phoneVersionName, carVersionName, embeddedApkExists, installInFlight, nowMs, lastAttemptAtMs)` → `CarAutoUpdateDecision { DISABLED, STREAMING, CAR_VERSION_UNKNOWN, CAR_CURRENT, APK_MISSING, IN_FLIGHT, COOLDOWN, TRIGGER }`；`FAILURE_COOLDOWN_MS = 5 * 60 * 1000L`（只看「是否够旧」，字符串比较用既有 `compareVersions`）。
  - `protocol-core/.../AppPrefs.kt`：新增开关键 `CAR_AUTO_UPDATE = "car_auto_update"`。
  - `service/ConnectionService.kt`：`handleHandshake` 在 `requireSupportedProtocolVersion` / `val conn = controlConnection ?: return` 之后、建 VD 之前调用 `handleCarAutoUpdate(request, conn)`；`TRIGGER` 时先记 `carAutoUpdateLastAttemptAtMs` 再调 `carAppInstallHost.installCarApp(carIp)`（`carIp = conn.remoteAddress`，复用 `CarInstallCoordinator` 的 ADB 推装与版本复查，受 `installInFlight` 单飞护栏约束），随后 `serviceScope.launch(Dispatchers.Main) { cleanupSession() }` 断开当前会话让车机重连；不发握手响应、不建 VD、不恢复旧 `UPDATING_CAR` 控制帧（协议不变）。
  - `docs/FLAGS.md`：登记 `car_auto_update | ID-VerNe | #392 | 2027-02-23 | off | active`（PIPE-FLAG-001，默认关）。
  - `docs/client.md`：Handshake 段的 car-app auto push 说明 + `CarAppInstallHost` 说明。
  - 单测：`CarAutoUpdatePolicyTest`（6 用例）、`CarAutoUpdateWiringTest`（5 用例，源码钉子 + FLAGS 行格式）。

## 3. 方法

1. 在 wt-392 构建 debug 包：`.\gradlew.bat :app-server:assembleDebug "-Papp.versionName=20260101-0000"`（旧车机包）与 `.\gradlew.bat :app-client:assembleDebug "-Papp.versionName=20261225-2359"`（含 #392 的新客户端；`embedServerApk` 内嵌同版本车机包）；分别 `adb install -r -d` 到 MI 9（旧服务端）与 Redmi（新客户端）。
2. 在 Redmi 上 `run-as com.dilinkauto.client` 写 `shared_prefs/dilinkauto.xml`，加 `<boolean name="car_auto_update" value="true" />`（只对测试设备开开关；代码默认仍是 `false`）。
3. 启动 Redmi 新客户端（`monkey -p com.dilinkauto.client -c android.intent.category.LAUNCHER 1`，日志 `Listening for car connection on port 9637...`，WiFi `192.168.3.26`），再启动 MI 9 旧车机 App（`am start -n com.dilinkauto.server/.MainActivity`）；车机通过 mDNS 发现手机并连 `192.168.3.26:9637`。
4. 观察 Redmi `logcat` / `/sdcard/DiLinkAuto/client.log` 的 `ConnectionService`、`CarInstall`、`CarAppInstaller` 行；MI 9 端在弹出「允许 USB 调试吗？」时点「一律允许」+「允许」（PixelOS 首次接受手机端 Dadb 密钥的 RSA 指纹），随后检查 `dumpsys package com.dilinkauto.server` 版本变化、车机重连后的握手与后续会话。
5. 角色说明：曾先尝试 MI 9 做手机 / Redmi 做车机；MI 9 端 22:17:11 已正确触发 `Car app outdated ... auto push to 192.168.3.26 via ADB`，但 Redmi（HyperOS）对来自手机的 ADB 授权弹窗无法用 `input tap` 点确认（`INJECT_EVENTS` 被拒），于是对调角色：Redmi 做手机、MI 9 做车机（MI 9 的 `input tap` 可用，已在 22:17/22:22 接受过授权弹窗）。
6. 变异红（PIPE-CI-002）：A 把 `compareVersions(phone, car)` 比较从 `<= 0` 改为 `< 0`（同版本不再算 `CAR_CURRENT`）；B 删掉冷却分支（`lastAttemptAtMs > 0 && now - lastAttemptAtMs < FAILURE_COOLDOWN_MS` 改恒 false）；C 把开关读取默认值 `false` 改成 `true`。每处各跑一次对应测试类取红，还原后复跑全套门禁取绿。
7. 原始产物落仓库外 `.tmp/e2e392/`、`.tmp/mut392/`（PIPE-EVID-005），§8 记 SHA256。

## 4. 期望与实际

| 场景 | 期望 | 实际（原始签名） |
|---|---|---|
| 真机：握手发现车机落后 | 新客户端（`20261225-2359`）收到旧车机（`20260101-0000`）握手后立即 TRIGGER：发 `Car app outdated` 日志、连车机 ADB 推嵌包、断会话；车机装完重启并重连后为 `CAR_CURRENT`，会话恢复 | **通过（n=1）**：Redmi 客户端 22:22:46.595 `ConnectionService: Car app outdated (car=20260101-0000, phone=20261225-2359) — auto push to 192.168.3.19 via ADB`；22:22:46.606 `CarInstall: Connecting to car ADB at 192.168.3.19:5555`；22:22:46.784 `CarInstall: Dadb.create() succeeded`（手机端 `cleanupSession` 断原会话） |
| 真机：ADB 推装与结果 | `Car app: installed=20260101-0000, embedded=20261225-2359` → 推送成功 → `Install result: Success` → 车机包版本变为 `20261225-2359` | 22:23:09.692 `CarInstall: Car app: installed=20260101-0000, embedded=20261225-2359`；22:23:14.990 `CarAppInstaller: Car APK pushed (14538202 bytes)`；22:23:19.442 `CarAppInstaller: Install result: Success`；22:23:19.482 `CarInstall: Install result: Success`；MI 9 `dumpsys package com.dilinkauto.server` → `versionName=20261225-2359`、`lastUpdateTime=2026-12-25 22:23:20` |
| 真机：装完重连不再重复推送 | 车机重启重连，握手携带新版本 `20261225-2359` → `CAR_CURRENT`，不二次推送；会话恢复正常 | 22:23:20.919 会话 #3 `Car connected`；22:23:20.956 `Handshake from car: DiLink-MI 9 1080x2130`；22:23:20.960 `Car auto update skipped: CAR_CURRENT (car=20261225-2359, phone=20261225-2359)`；22:23:20.986 `Handshake response sent`。之后至 22:25:59 持续收到 `[VideoDecoder] onFrameReceived`、`[AudioPlayer] decoded=6374` 等镜像帧（≥2m40s 稳定），无第二次安装 |
| 真机：安装进行中的重连（单飞护栏） | 安装未完成前再收到旧版本握手 → `IN_FLIGHT` 跳过，不并发安装 | 22:22:48.466 会话 #2（旧车机进程自动重连，car 仍 `20260101-0000`）→ 22:22:48.490 `Car auto update skipped: IN_FLIGHT (car=20260101-0000, phone=20261225-2359)`，未再次触发 |
| 角色对调前的触发（MI 9 手机 / Redmi 车机） | 同样应触发并对 `192.168.3.26:5555` 推装 | 22:17:11.262 `ConnectionService: Car app outdated (car=20260101-0000, phone=20261225-2359) — auto push to 192.168.3.26 via ADB`；22:17:11.270 `CarInstall: Connecting to car ADB at 192.168.3.26:5555`；22:17:11.278 `Dadb.create() succeeded`（后续 Redmi 端授权弹窗无法点击，改用对调角色完成全链路） |
| 变异 A（`<= 0` → `< 0`） | `CarAutoUpdatePolicyTest` 同版本用例红 | `only a strictly older car triggers FAILED`；`AssertionError: expected:<CAR_CURRENT> but was:<TRIGGER>`；6 tests 1 failed；`BUILD FAILED`（`red-A-policy.xml`、`red-A-console.txt`） |
| 变异 B（删冷却分支） | `CarAutoUpdatePolicyTest` 冷却用例红 | `cooldown blocks retry loop within five minutes FAILED`；`AssertionError: expected:<COOLDOWN> but was:<TRIGGER>`；6 tests 1 failed；`BUILD FAILED`（`red-B-policy.xml`、`red-B-console.txt`） |
| 变异 C（开关默认值 `false` → `true`） | `CarAutoUpdateWiringTest` 默认关用例红 | `switch is read with default off and registered in FLAGS FAILED`；`AssertionError: 开关必须从 prefs 读取且默认 false（PIPE-FLAG-001）`；5 tests 1 failed；`BUILD FAILED`（`red-C-wiring.xml`、`red-C-console.txt`） |
| 还原后绿档（门禁） | 全套门禁绿 | `BUILD SUCCESSFUL in 55s`，`120 actionable tasks: 45 executed, 75 up-to-date`；app-client **38 suites / 233 tests / 0 failures**（`CarAutoUpdatePolicyTest` 6、`CarAutoUpdateWiringTest` 5），vd-server 65 suites / 430 tests / 0 failures（评审整改后按 JUnit XML 聚合复核，见 §8 `gate-console-final.txt`） |

## 5. 偏差

- 真机 E2E 为 n=1（单轮全通过），不是 n=3 连续复跑；功能/连通性类证据按单轮记录，不外推。
- 「车机」用第二台手机（MI 9 / Android 15 / PixelOS）装 debug `app-server` 旧版模拟，连接方式为 WiFi + TCP ADB（`192.168.3.19:5555`）；**非真实 BYD 车机、非 USB ADB**。
- 手机与车机版本均来自本机临时 `-Papp.versionName` 覆盖（`20261225-2359` / `20260101-0000`），非 release 正式签名包，也非 CI 现算版本；`-Papp.versionName` 不写回 `gradle.properties`。
- 开关 `car_auto_update` 只在测试设备 Redmi 上通过 `run-as` 写共享 prefs 置 `true`；代码默认 `false` 未改。
- 安装前 MI 9（PixelOS adbd）弹出了「允许 USB 调试吗？」RSA 指纹确认，测试时由人点了「一律允许」+「允许」；真实车机 adbd 若已预授权或为开放端口则无此步。这属于目标设备环境前提，不改代码。
- 触发时手机端 `cleanupSession()` 断开会话；旧车机进程随即自动重连（会话 #2，旧版本）命中的是安装中单飞护栏 `IN_FLIGHT`（符合预期，不重复推送），真正的「装完后重连」是会话 #3（`CAR_CURRENT`）。
- 冷却（5 分钟）路径与 `STREAMING` / `DISABLED` / `APK_MISSING` / 安装失败路径未在真机逐项造现场，分别由 `CarAutoUpdatePolicyTest` 单测与 `CarAutoUpdateWiringTest` 源码钉子覆盖（冷却另有变异 B 红档）。

## 6. 结论

**pass**。真机 E2E 1 轮全通过：手机端握手读到旧车机 `20260101-0000` 后自动触发 ADB 推装内嵌 `app-server.apk`（`20261225-2359`），`Install result: Success`，车机包版本升级为 `20261225-2359`，车机重连后 `CAR_CURRENT` 不再重推并恢复镜像会话；安装期间旧车机重连命中 `IN_FLIGHT` 单飞护栏；变异 A/B/C 红档与还原绿档齐全。待独立评审与合并后的独立回签。

## 7. 未覆盖与不确定

- 真实 BYD 车机（USB ADB）与单机双角色（前后台冻结/焦点问题）未验证；本记录只覆盖「另一台 Android 手机模拟车机 + TCP ADB」。
- 未验证真机 `STREAMING` 中途收到握手时是否被 `STREAMING` 分支挡住（仅单测 `CarAutoUpdatePolicyTest` 覆盖）。
- 未在真机验证「安装失败（Dadb 连不上 / 授权被拒 / pm install 失败）后 5 分钟冷却不重试」与「冷却到期后可再试」的时间路径；仅单测覆盖冷却逻辑。
- 未验证 `car_auto_update` 在设置页 UI 的开关入口是否存在（本 issue 只加开关键与握手消费，未加设置项 UI；需产品决定是否暴露）。
- `docs/client.md` 行号锚点未纳入自动化门禁，仅本机核对。

## 8. 证据清单

- 代码 commit `a054d8dd`（`feat(app-client): #392 握手发现车机版本落后时自动推送内嵌车机包`）；本证据台账 commit 见 PR #399 后续提交。
- 真机 E2E 原始产物（仓库外 `.tmp/e2e392/`，SHA256 小写）：
  - `.tmp/e2e392/redmi-client.log` — `a5e0ad570176149184370111ee40a3a924c864243a6230be10fee68f02797460`（22:22:46 触发段的客户端落盘日志）
  - `.tmp/e2e392/redmi-client-fresh.log` — `d7b05e4901161648a11355c6ad369a32b32965d0bff8746cbe490f75af369597`（补拉到 22:25:59，含装完后会话 #3 持续收帧）
  - `.tmp/e2e392/redmi-client-logcat.txt` — `be579efa04d23b6a42aedc5f8cd9a80ea27c87d9210c7c7b10ea219470909508`（Redmi logcat 过滤 `ConnectionService|CarInstall|CarAppInstaller`）
  - `.tmp/e2e392/mi9-server-logcat.txt` — `740c5de498afb4af533b2be83fd68ebd08c26780bd970825b483b8c46b04cbac`（MI 9 logcat 过滤 `CarConnectionService` / adbd 授权 / 包更新）
  - `.tmp/e2e392/device-state.txt` — `b4a408c1272e753b301341bddaf33edc7f2db3fe83c28d852ea512dc3ddfa266`（事后 MI 9 包版本 `20261225-2359` / Redmi prefs / 会话摘要）
  - `.tmp/e2e392/gate-console.txt` — `5793f88cf04c5563e333c2da7bcc48469a83cc0b46b6097c8a483e776daee17d`（还原后门禁原始输出 `BUILD SUCCESSFUL in 55s`）
  - `.tmp/e2e392/gate-console-final.txt` — `af63cad5a06e1d3b77cd9aa67722cfafa4e98de7a14755373c164c31f3a04818`（评审整改后复跑门禁原始输出 `BUILD SUCCESSFUL in 1m 6s`，`120 actionable tasks: 15 executed, 105 up-to-date`；JUnit XML 聚合：app-client 38 suites / 233 tests / 0 failures，vd-server 65 suites / 430 tests / 0 failures）
- 变异红 / 绿档（仓库外 `.tmp/mut392/`，SHA256 小写）：
  - `.tmp/mut392/red-A-policy.xml` — `e4e5643c817ff0898fa7e5429896865ef20dd33642c1f91d1af5f22705a2c9ec`（变异 A 红档）
  - `.tmp/mut392/red-A-console.txt` — `ff53a05017278bfca7961ef55482047924494225c96f086714d9090e428d9886`
  - `.tmp/mut392/red-B-policy.xml` — `3182f394395e67b3b27806933ece97fecc53169e32605001a385f64cf6da436b`（变异 B 红档）
  - `.tmp/mut392/red-B-console.txt` — `df35d6c7abd6a50cab4d6f4d883226f1115cffd50aa5b9af961a53067e392447`
  - `.tmp/mut392/red-C-wiring.xml` — `b215ffaeeeb82069c5cc9ec6928a466925835c9f2ed72ae498cc4a82da42639d`（变异 C 红档）
  - `.tmp/mut392/red-C-console.txt` — `9a5bbdf33692fc77b607f0eff96a2e096dde6960093cc9b9f20cd2ce2368d714`
  - `.tmp/mut392/green-TEST-CarAutoUpdatePolicyTest.xml` — `e7161a7bb29ffdb0f6c2b65b962054aef40b0ac15b79fbb111d3cbef9f77de69`（还原绿档）
  - `.tmp/mut392/green-TEST-CarAutoUpdateWiringTest.xml` — `f065c33f875a76c82011c1a37e54f2a508b9fd1dea2bdc79866f8cd5bd96dbcf`
  - `.tmp/mut392/green-console.txt` — `52d867846d20b6c62354f2d89d4577d17a9a0c9aa02dc61ff12f7bc7b30975e5`
- 原 issue 复现命令（`git grep -n "appVersionName" -- app-client/src/main app-server/src/main`）在改动前仅命中 `app-server/.../HandshakeFactory.kt:52`，改动后新增 `app-client/.../ConnectionService.kt` 的 `request.appVersionName` 读取（见 plan 评论）。
