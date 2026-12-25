# issue #396 自更新评审非阻塞项（OBS-1~4）修复验证记录（2026-12-25）

## 1. 环境矩阵

| 项 | 值 |
|---|---|
| 主机 | 本机 Windows 11（PowerShell 7.6.4，非 WSL / 非 bash） |
| 构建 | Gradle wrapper（`gradlew.bat`）：`:app-client:assembleDebug :app-client:testDebugUnitTest :vd-server:testDebugUnitTest` |
| 真机 | MI 9（PixelOS / Android 15，USB ADB 直连，序列号已脱敏），debug 包 + `run-as com.dilinkauto.client` 造现场 |
| 基线 | `origin/main @ 5efdf2e1f96fd5a69d70bcb3ea05648ac796d19d`（PR #395 合并后） |
| worktree | `.worktrees/wt-396`，分支 `chore/396-update-review-followups` |
| 样本口径 | 真机恢复观察 n=3（同机、每次 force-stop + 冷启动），变异红 n=5（首轮 A/B + 评审整改轮 D/E/F；每处变异 1 次）；不外推到其它机型 / 版本 |

## 2. 被测对象

- 对应 issue：https://github.com/ID-VerNe/dilink-auto-android/issues/396
- 修复对象（`app-client`）：
  - `service/UpdateState.kt`：`UpdateState.Error(message, retry, version)` + `UpdateRetry`；`startCheck` 拒绝 `Error(REINSTALL)`；`installFailed` 默认 `REINSTALL`；`startRetryInstall`；`PendingUpdateMeta` + `UpdatePendingPolicy.restore(meta, apkExists, apkSize, apkSha256, installedVersion)`——评审整改轮加入「已装版本仍低于待安装版本」条件（`compareVersions(installed, pending) >= 0` 按无效残留清理，收口「系统安装器成功 → 进程重启」路径）。
  - `service/UpdateManager.kt`：`init()` 只删 `.tmp`，按落盘元数据（`update_pending_version/_size/_sha256`）校验 `filesDir/update.apk` 后恢复 `ReadyToInstall`，不一致则删包清元数据；下载校验通过后 `persistPendingMeta`，`markInstalled` / 包缺失时 `clearPendingMeta`；`installUpdate()` 接受 `Error(REINSTALL)` 直接重进 `Installing`；`recordCheckAttempt` 在成功 / 失败 / 版本为空分支都写 `update_last_check_ms`；系统安装器兜底按 `SystemInstallResult` 分流。
  - `service/ApkInstaller.kt`：`launchSystemInstaller` 先查 `canRequestPackageInstalls()`，未授权则 `openUnknownSourcesSettings`（`Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES`）并返回 `UnknownSourcesSettingsOpened`。
  - `ui/UpdateUi.kt`：`Error` 的「重试」按 `Error.retry` 分流（`REINSTALL → installUpdate()`，`RECHECK → checkForUpdate(force = true)`）。
  - `res/values*/strings.xml` × 10：新增 `update_unknown_sources_required`（10 个 locale 各 1 条，总数 186 → 187）。
  - 单测：`UpdatePendingPolicyTest`（3 → 4）、`UpdateStateMachineTest`（7 → 9）、`UpdateWiringTest`（4 → 5）。
  - 文档：`docs/client.md` Self-update 小节（恢复条件补「已装版本仍低于待安装版本」，系统安装器成功后的对账收口说明）、`docs/FLAGS.md` 两条 `update_auto_*` 锚点行号（`UpdateManager.kt:161-162,195-200` 与 `:168-169,224`，整改后重核）。

## 3. 方法

1. 在 `main@5efdf2e1` 的 worktree 上构建 debug 包（`:app-client:assembleDebug`），MI 9 卸载旧 release 包（`v20261225-2007`）后 `adb install -r`。
2. 用 `run-as` 写 `files/update.apk`（65536 B，全 0）与 `shared_prefs/dilinkauto.xml` 的 `update_last_check_ms=1798202890967`（当下，6h 冷却内）、`dilinkauto_onboarding.xml` 的 `has_completed_onboarding=true`，模拟「已下载到准备安装」后进程被杀。
3. 跑 issue 复现命令（加设备序列号参数，本机 MI 9 序列号已脱敏）：`am force-stop` → `monkey` 启动 → `Start-Sleep 10` → `logcat -d -t 300 | Select-String UpdateManager`，截屏；检查 `run-as ls -l files`。
4. 应用修复后重建 debug 包并 `install -r`（保留数据），写 `update_pending_*` 元数据三元组（version `20261225-2007`、size 65536、sha256 `de2f2560…cc31`），连续 3 次 force-stop + 冷启动观察 logcat / 文件 / 截图。
5. 负例：把 `files/update.apk` 截断为 32768 B（与元数据 size 不符），启动看是否删包、清元数据、回 `Idle`。
6. 变异红（PIPE-CI-002）：变异 A 把 `init()` 的 `restorePendingPackage(app, p, apk)` 改为固定 `null`；变异 B 把 `startCheck` 的 `Error` 分支改为无条件 `Checking`；各跑一次对应测试类取红，还原后复跑全套门禁取绿。
7. 原始日志 / XML / 截图落仓库外 `.tmp/mut396/`、`.tmp/repro396/`（PIPE-EVID-005），§8 记 SHA256。
8. 评审整改轮（响应 PR #397 独立评审 request changes）：① `UpdatePendingPolicy.restore` 增加 `installedVersion` 对账（已装版本 >= 待安装版本不恢复，删包清元数据回 `Idle`），`UpdateManager` 传入 `BuildConfig.VERSION_NAME`，补单测 + 变异 D；② 补 OBS-3/OBS-4 变异红（E 去掉未知来源权限守卫、F 去掉失败分支的时间戳记录）；③ 本文件与 PR 正文脱敏设备序列号；④ 同步 `docs/client.md`、`docs/FLAGS.md` 锚点并复跑全部门禁。

复现命令（issue 原文口径，设备序列号已脱敏）：

```powershell
adb -s <MI9-USB-序列号> shell am force-stop com.dilinkauto.client; adb -s <MI9-USB-序列号> shell monkey -p com.dilinkauto.client -c android.intent.category.LAUNCHER 1; Start-Sleep -Seconds 10; adb -s <MI9-USB-序列号> logcat -d -t 300 | Select-String -Pattern 'UpdateManager'
```

## 4. 期望与实际

| 场景 | 期望 | 实际（原始签名） |
|---|---|---|
| base 复现（OBS-1） | 主界面无横幅、`update.apk` 被删、logcat 无 `Checking for update` | logcat `UpdateManager` 0 行；`files/` 仅 `app-server.apk` + `profileInstalled`（update.apk 消失）；截图 `base-after-restart-awake.png` 无「准备安装」横幅 —— 复现成功 |
| OBS-4 代码路径对照 | 成功检查写 `update_last_check_ms`、失败不写 | 成功分支 prefs 出现 `update_last_check_ms=1798202952608`；catch 分支（`UpdateManager.kt:159-166` 原文）无 `putLong` |
| 修复后重启恢复（n=3） | 3/3 恢复 `ReadyToInstall`、包保留、主界面有横幅 | 3/3：`I UpdateManager: Restored pending update 20261225-2007: /data/user/0/com.dilinkauto.client/files/update.apk (65536 bytes)`（21:00:05 / 21:00:20 / 21:00:35）；`update.apk present: True` ×3；截图 `fixed-after-restart-awake.png` 出现「准备安装 · 手机端：v20261225-2007 已就绪 + 安装更新」 |
| 修复后负例（包截断） | 判丢弃：无 Restored 行、删 `update.apk`、清 `update_pending_*` | logcat 无 `Restored` 行；`files/` 仅 `app-server.apk` + `profileInstalled`；prefs 无 `update_pending_*` 键 |
| 变异 A（`init()` 不再调 `restorePendingPackage`） | `UpdateWiringTest` OBS-1 用例红 | `OBS-1 init restores verified pending apk instead of deleting it unconditionally FAILED`；`AssertionError: init() 必须走 restorePendingPackage 判定后再决定删不删包`；`4 tests completed, 1 failed`；`BUILD FAILED`（`red-A-wiring.xml`） |
| 变异 B（`startCheck` 无条件接受 `Error`） | `UpdateStateMachineTest` 重试用例红 | `startCheck is blocked by an install failure awaiting retry FAILED`；`AssertionError: expected null, but was:<Checking>`；`9 tests completed, 1 failed`；`BUILD FAILED`（`red-B-statemachine.xml`） |
| 还原后绿档（首轮） | 全套门禁绿 | `BUILD SUCCESSFUL in 22s`，`120 actionable tasks: 14 executed, 106 up-to-date`；app-client 36 suites / 220 tests / 0 failures（`UpdatePendingPolicyTest` 3、`UpdateStateMachineTest` 9、`UpdateWiringTest` 4） |
| 评审整改：已装版本对账（单测） | 已装版本 == 待安装版本 / 更新 → 判丢弃；仍落后 → 恢复 | `UpdatePendingPolicyTest` 4 tests 0 failures（新增 `discards when the installed version already reached the pending version`：同版本 `20261225-2007`、更新 `20261226-0100` 均 null，旧版本 `20261117-2247` / `1.0.3` 恢复 `ReadyToInstall(20261225-2007)`） |
| 变异 D（去掉 `installedVersion` 对账） | `UpdatePendingPolicyTest` 新用例红 | `discards when the installed version already reached the pending version FAILED`；`AssertionError: expected null, but was:<ReadyToInstall(version=20261225-2007)>`；`BUILD FAILED`（`red-D-pending.xml`） |
| 变异 E（去掉 OBS-3 `canRequestPackageInstalls()` 守卫及其 KDoc 提及） | `UpdateWiringTest` OBS-3 用例红 | `OBS-3 system installer checks unknown-sources permission and guides to settings FAILED`；`AssertionError: 拉起系统安装器前必须查 canRequestPackageInstalls()`；`BUILD FAILED`（`red-E-wiring.xml`） |
| 变异 F（删掉失败分支的 `recordCheckAttempt(p)`） | `UpdateWiringTest` OBS-4 用例红 | `OBS-4 check failure also records the cooldown timestamp FAILED`；`AssertionError: checkForUpdate 的成功/失败/版本为空分支都要记录检查时间戳，现有 3 处（应为 4）`；`BUILD FAILED`（`red-F-wiring.xml`） |
| 还原后绿档（整改轮） | 全套门禁绿 | `BUILD SUCCESSFUL in 24s`，`120 actionable tasks: 15 executed, 105 up-to-date`；app-client 36 suites / 222 tests / 0 failures（`UpdatePendingPolicyTest` 4、`UpdateStateMachineTest` 9、`UpdateWiringTest` 5） |

## 5. 偏差

- 真机恢复观察 n=3，3/3 一致，`±0 n=3`（功能/连通性类，PIPE-MERGE-010 连续 3 次全通过口径）。
- 真机用 debug 包 + `run-as` 造「准备安装」现场（`files/update.apk` 为 64 KiB 全 0 占位，不是真实 APK）：本项只验证 `init()` 的元数据/包一致性判定与状态恢复，不验证下载校验与真实安装链路（后者属 #391 回签）。
- 复现时 debug 包版本为 `20261117-2247`、线上 Latest 为 `20261225-2007`，检查成功但因签名不一致下载校验失败（`更新包签名与当前应用不一致`）—— 与 OBS-4 的失败分支无关，仅用于取得成功路径时间戳对照。
- 设备上有 Clash VPN（tun0），关 Wi-Fi/数据与设置无效系统代理都未能让清单请求失败，故 OBS-4 的「失败也记冷却」用源码钉子 + 变异红覆盖，未在真机取失败现场。
- 评审整改轮新增的「系统安装器成功 → 进程重启」已装版本对账仅由纯逻辑单测 + 变异 D 覆盖，未在真机实跑系统安装器成功分支；OBS-3 变异 E 为源码钉子变红（`canRequestPackageInstalls()` 守卫与 KDoc 提及一并去掉）。

## 6. 结论

**pass**。OBS-1 在真机上「复现 → 修复后 3/3 恢复」、负例按预期丢弃；OBS-2 / OBS-3 由 `UpdateStateMachineTest` / `UpdateWiringTest` 与变异红钉住；OBS-4 由 `UpdateWiringTest.OBS-4` 源码钉子 + 变异 F 钉住；评审整改轮补齐「已装版本 >= 待安装版本不恢复」对账（单测 4/4 + 变异 D 红）。待独立复审与合并后的独立回签。

## 7. 未覆盖与不确定

- OBS-2（安装失败后「重试」直连 `installUpdate()`）与 OBS-3（未知来源授权引导页）未在真机实跑：OBS-2 需真实安装失败现场（Shizuku/dadb 均不可用且系统安装器失败），OBS-3 需撤销 `REQUEST_INSTALL_PACKAGES` 授权；两者以纯逻辑单测 + 源码钉子 + 变异红覆盖，真机交互留给后续真机窗口。
- OBS-4 未取真机失败现场（原因见 §5）。
- 系统安装器拉起成功 → 覆盖安装 → 进程重启 的已装版本对账未真机实跑（需要完成一次真实的系统安装器安装），以 `UpdatePendingPolicyTest` + 变异 D 覆盖，建议在 #396 独立回签窗口顺带验证。
- 未验证多 locale 文案在真机切换语言后的排版；10 个 locale 仅核对了键数量（186 → 187，一致）。
- `docs/client.md` / `docs/FLAGS.md` 行号锚点仅本机核对，未纳入自动化门禁。

## 8. 证据清单

- 首轮代码 commit `a1971e36`、首轮台账 commit `fc68ce4b`；评审整改代码 commit `5f93f2a5`
- plan 评论：https://github.com/ID-VerNe/dilink-auto-android/issues/396#issuecomment-8066728004
- 原始产物（仓库外，SHA256 小写）：
  - `.tmp/mut396/red-A-wiring.xml` — `54008f9f7342086c82dab4ed252b612825e5f233f34d68f59c6e3b12757b58a6`（变异 A 红档）
  - `.tmp/mut396/red-A-console.txt` — `eefc357b1e9235a670c3a4929e17901ee01cb964fc460a2618bd7ef036d0167c`
  - `.tmp/mut396/red-B-statemachine.xml` — `a2d5cb495c3ff71541594e8df5c7a78dbf6c42a1f18ce9fec07a5b4991281840`（变异 B 红档）
  - `.tmp/mut396/red-B-console.txt` — `78d5d31bbdc346ef67fe5ba117cbc91780ee7ca6560acb3b72e1894fe5d278d6`
  - `.tmp/mut396/green-TEST-com.dilinkauto.client.service.UpdateWiringTest.xml` — `fe0784b4b08cc31f0a38cae887c9319c8b31b2241858c373dd5f54f0675642e5`（还原绿档）
  - `.tmp/mut396/green-TEST-com.dilinkauto.client.service.UpdateStateMachineTest.xml` — `304ba0f40f15b85b81c7b28cadbab897caf84a2b0fff0cb1c84168cc25cc6247`
  - `.tmp/mut396/green-TEST-com.dilinkauto.client.service.UpdatePendingPolicyTest.xml` — `f7cf127d0d1e8a65519cfbbecf4182cb2cbccad1a9fb4d7b80451535d5660022`
  - `.tmp/mut396/green-console.txt` — `efdd27fd4f1d9c7d7fb244a140a3527fd402275791c1bace78014ed9fa62359f`
  - `.tmp/repro396/base-after-restart-awake.png` — `134b5388deb98fce7b1940d9eda2278a1e0d7b8add2adbb91cdfb31e7b39460d`（base 复现截图）
  - `.tmp/repro396/fixed-after-restart-awake.png` — `49bd02d6f397b381937ab34dcd5c59f59c38d571acbe407dca4c0b1a1beaf0de`（修复后恢复横幅截图）
  - `.tmp/repro396/device-396-evidence.txt` — `24a20eb61509547d0c56db6da2da04f71a2cd36f4ada2a409da1701d0bd9dc4f`
  - `.tmp/repro396/update-64k.apk` — `de2f256064a0af797747c2b97505dc0b9f3df0de4f489eac731c23ae9ca9cc31`（造现场用的 64 KiB 占位包）
- 评审整改轮新增原始产物（仓库外，SHA256 小写）：
  - `.tmp/mut396/red-D-pending.xml` — `d480bc38d66d3be5831ea5f49b074aba0428f4ae280b2a5abe220317d39852ca`（变异 D 红档）
  - `.tmp/mut396/red-D-console.txt` — `8fba3761d3628357416f3a949952c1d66dac800d93c61cdd3bde7ad9c71c79c7`（变异 D 控制台）
  - `.tmp/mut396/red-E-wiring.xml` — `ff96a6d6050742bcdd920c3980cc70e2736068f019a394a131c10d8d8879d191`（变异 E 红档）
  - `.tmp/mut396/red-E-console.txt` — `60e071b532e3a469473ba74d879bb4cb3fc5f3840d6da574ed592727dbae8cb0`
  - `.tmp/mut396/red-F-wiring.xml` — `5a29eb83eea38f20ad3dd17992b13cd1b257e4024b18b3360955d11f3a5a250e`（变异 F 红档）
  - `.tmp/mut396/red-F-console.txt` — `a745d7e9413e9a6f68f2f053912033597a08b5ddb3b332b628386270c40f2103`
  - `.tmp/mut396/green-r2-TEST-com.dilinkauto.client.service.UpdatePendingPolicyTest.xml` — `4c93f0c7da23afd04b260e434c10f4b8031ba52af74acb9054439da9b3b8552d`（整改轮绿档）
  - `.tmp/mut396/green-r2-TEST-com.dilinkauto.client.service.UpdateStateMachineTest.xml` — `49689ad456acd54bea72b0dc7f897cf930ca835688046d80593641c495accbf0`
  - `.tmp/mut396/green-r2-TEST-com.dilinkauto.client.service.UpdateWiringTest.xml` — `b4f1c408809006834408d802a4d322c6f1a98eb313d1cf88fdcd08c73c4b35ff`
  - `.tmp/mut396/green-r2-console.txt` — `adc36baa9f0507f08596cfda02c528084be13bb6268030704b824ae7a30fe847`
- 评审评论：https://github.com/ID-VerNe/dilink-auto-android/pull/397#issuecomment-8067939576（request changes）；复审见 PR #397 后续评论。
