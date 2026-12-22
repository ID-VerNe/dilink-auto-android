# issue #345 真机验证摘要（2026-12-20）

## 1. 环境矩阵

| 设备 | 系统 | 连接 | 角色 | 被测 APK |
|---|---|---|---|---|
| Redmi 22021211RC（`84e7d229`） | Android 14 / HyperOS | TCP ADB 无线调试 | 被控端（phone/client） | 本 PR debug APK（重装） |
| MI 9（`9e779dea`） | Android 15 / PixelOS | USB ADB | 控制端（car/server） | 本 PR debug APK（重装） |

- 测试日期：2026-12-20（Asia/Shanghai）。
- 被测代码：worktree `.worktrees/wt-345`，实施提交 `6eab254b`（基于 `main` `3d0ed9e4`）。
- 原始产物：仓库外 `.tmp/issue-345-e2e/real/round2/`（39 个文件，1,696,337 B；脚本 `.tmp/issue-345-e2e/mask-test-345.sh`）。
- 测量口径：单轮完整流程，n=1；**主证据为 round2**（round1 因测试脚本按钮只匹配英文 `Hide phone screen` 漏点中文按钮「隐藏手机屏幕」，已修脚本后重跑；round1 记录的首帧 869 ms 与 round2 的 679 ms 同为脚本轮询检测后的截图往返口径，不代表遮罩出现时延）。

## 2. 被测对象

- 对应 issue：https://github.com/ID-VerNe/dilink-auto-android/issues/345
- 对应 PR：#346（`chore/345-phone-mask-followups`）；被测提交 `6eab254b`。
- 被测行为：黑遮罩首帧截图观察，以及手机 ↔ 车机的黑遮罩实际状态回报同步——初始 hidden 回报、车机 Home 开关双向切换、手机本地双击显示、通知动作隐藏、MainScreen 按钮隐藏，以及真实镜像 STREAMING 下投屏持续与断连撤罩。

## 3. 方法

1. 两台设备重装本 PR debug APK；按脚本 `.tmp/issue-345-e2e/mask-test-345.sh` 拉起 client 与 server，等待真实连接进入 STREAMING。
2. 等待客户端日志 `Phone screen mask: hidden=true (streaming_started)`，截取 `launch-1.png`、`mask-*` 截图并 dump UI。
3. 车机端 Home 开关分别执行显示 / 隐藏，观察 `hidden=false/true (vd_server)` 回报与 Home XML `switch=checked`、文案同步。
4. 手机本地双击黑屏显示；用显式 Intent `HIDE_PHONE_SCREEN` 模拟通知动作隐藏；双击显示后点「隐藏手机屏幕」按钮隐藏。
5. 进入相册应用真实镜像 STREAMING，读取 `Pipeline:` 帧数与 `swapFails`；强停车机端控制侧，检查被控端回到 MainScreen「等待车机连接」、无遮罩节点与遗留黑屏。
6. 结束时清理进程、拉取 `client.log` / `vd-server.log`，恢复 Redmi 白名单为空名单并关屏。
7. 判定：客户端日志状态迁移 + 遮罩/显示态截图 + UI dump 文案 + `vd-server.log` 的 `Pipeline:` 帧数相互对齐。样本次数：n=1（单轮完整流程，不外推到其它机型或版本）。

## 4. 期望与实际

期望：STREAMING 后 1s 内出现黑遮罩；初始 hidden 与车机 show/hide、手机双击显示、通知隐藏、按钮隐藏均回传车机并同步 Home 开关；投屏持续 `swapFails=0`。

实际（round2 关键结果表）：

| 项 | 观察 | 关键证据 |
|---|---|---|
| 首帧截图（非冷启动时延口径） | `streaming_started` 事件 `08:20:02.330`（`client.log:83`）；脚本每 0.2s 轮询检测到该日志行后取时刻，`BLACK_VISIBLE_AT_MS=679` 为检测时刻到首张合格截图（`launch-1.png` 25,903 B，黑底+2s 提示；`mask-hint.png` 15,580 B 纯黑）的间隔，实质是 screencap 往返耗时，**不是**遮罩出现时延；事件到首张黑图约 `2.4s`，仅为上界。round2 预热 `am start` 为 no-op（`round2/vd-server.log:44,45,48`：顶层已是 `com.dilinkauto.client/.MainActivity`，`delivered to currently running top-most instance`），**round2 并非冷启动**；#338 的 3–8 秒是 `hidden=true` 到观测 MainActivity 前台，两者口径不同，不做直接比较 | `launch-timeline.log`、`run.log` `BLACK_VISIBLE_AT_MS=679`、`client.log:83`、`round2/vd-server.log:44,45,48` |
| 预热时序 | `vd-server.log`：`Display ready sent` → `moveTopApp` → `Phone screen mask: MainActivity prelaunched for cold-start warm-up` → `Car connected` → `Phone screen mask: MainActivity brought to front`。round1 里 `moveTopApp` 成功把用户原 launcher（`self=false`）迁入 VD 后再预热；round2 顶层已是 client（`self=true`）时同样正常 | `run.log` `VD_ORDER:`、`vd-server.log` |
| 初始状态回报 | 手机进入 STREAMING 后车机日志 `Phone screen state=hidden`（08:20:02.547，rx=-36ms） | `client.log` |
| 车机开关 → 手机 | 车机 Home 点开：`hidden=false (vd_server)`（08:20:28.869）→ 车机 `Phone screen state=visible`（08:20:28.954），XML `switch=checked="true"`、文案「手机屏幕可见 — 关闭开关可隐藏」；再点关：`hidden=true (vd_server)`（08:20:34.827）→ `Phone screen state=hidden`（08:20:34.916），`checked="false"` | `run.log` `CAR_SWITCH_SHOW/HIDE`、`car-after-switch-show/hide.xml` |
| 手机本地双击 → 车机 | 手机双击黑屏显示：`hidden=false (phone_action)`（08:20:41.291）→ 车机 `Phone screen state=visible`（08:20:41.383，rx=14ms）；车机 Home XML `switch=checked="true"`、出现「手机屏幕可见 — 关闭开关可隐藏」 | `run.log` `LOCAL_REVEAL_CAR_SYNC`、`car-after-local-reveal.xml` |
| 通知动作隐藏 → 车机 | 显式 Intent `HIDE_PHONE_SCREEN`：`hidden=true (phone_action)`（08:20:52.263）→ 车机 `Phone screen state=hidden`（08:20:52.356，rx=-6ms）；XML `switch=checked="false"` | `run.log` `LOCAL_HIDE_CAR_SYNC`、`car-after-local-hide.xml` |
| MainScreen 按钮隐藏 → 车机 | 双击显示后点「隐藏手机屏幕」（bounds `[393,920][687,986]`）：`hidden=true (phone_action)`（08:21:10.601）→ 车机 `Phone screen state=hidden`（08:21:10.693，rx=-10ms）；XML `switch=checked="false"` | `run.log` `LOCAL_BUTTON_HIDE_CAR_SYNC`、`car-after-local-hide-button.xml` |
| 投屏持续 | 进入相册应用真实镜像：`Pipeline: 318 frames 4Mbps keys=7 tex=36 cb=36 swapFails=0 q=0 sendDrops=0` | `run.log` `FRAMES streaming`、`car-streaming.png` |
| 断连撤罩 | 强停车机端后被控端回到 MainScreen「等待车机连接」，无遮罩节点，无遗留黑屏 | `run.log` `AFTER_DISCONNECT_CLIENT`、`after-disconnect-client.xml` |
| 清理 | 两机 `mWakefulness=Asleep/Dozing`，`stay_on_while_plugged_in=0`，`screen_off_timeout=120000`；Redmi `dilinkauto_allowlist.xml` 恢复原始空名单（`allowlist_configured=true`, `<set name="allowed_packages" />`） | cleanup 命令输出 |

哈希（round2 关键截图）：

| 文件 | 大小 (B) | SHA-256 前 12 位 |
|---|---|---|
| `launch-1.png` | 25,903 | `FA970458F6AB` |
| `mask-black.png` | 15,580 | `C35BACDB98B5` |
| `revealed-by-car.png` | 167,559 | `2BC4792EA4F5` |
| `car-streaming.png` | 318,048 | `47F0E2491574` |

## 5. 偏差

- 样本数 n=1（单轮完整流程，不外推）；round1 因测试脚本按钮只匹配英文 `Hide phone screen` 漏点中文按钮「隐藏手机屏幕」，修脚本后重跑。round1 记录的首帧 869ms 与 round2 的 679ms 同为脚本轮询检测到 `hidden=true` 后到首张截图的往返耗时，不是遮罩出现时延；round1 是 `moveTopApp` 时顶层为 launcher（`self=false`）、由 `am start` 把 MainActivity 带到前台的一轮，round2 顶层已是 client（`self=true`），预热 `am start` 为 no-op（`delivered to currently running top-most instance`），round2 并非冷启动。#338 的 3–8 秒是 `hidden=true` 到观测 MainActivity 前台，两者口径不同，未做直接比较。
- 原始日志（`client.log`、`vd-server.log`）保留在仓库外 `.tmp/issue-345-e2e/real/round2/`，未入库；本文件只保存关键事实与哈希。
- 两轮测试均未修改系统物理面板电源路径；`mScreenState=ON` 为黑遮罩方案预期。

## 6. 结论

- **pass（Redmi 22021211RC → MI 9，真机 1 轮完整链路）**。
- 实测覆盖：STREAMING 自动黑遮罩、初始 hidden 回报、车机 Home 开关双向切换与 Home 开关/文案同步、手机双击显示、通知动作隐藏、MainScreen 按钮隐藏、真实镜像 STREAMING 投屏持续（318 frames，`swapFails=0`）、断连自动撤罩。与期望一致，偏差见第 5 节。
- 本轮为 #345 followups 真机证据；#338/#345 的遮罩实现结论不受本条证据结构调整影响。

## 7. 未覆盖与不确定

- 车机开关文案已验证中文界面；英文界面文案沿用 #338 已有字符串资源，本轮未在英文界面真机复核。
- 手机端物理电源键按设计不拦截；桌面端开关状态回传不在 #345 范围。
- 未覆盖网络抖动/重连期间连续切换显示隐藏的竞态；更多机型、版本与场景未在本轮跑过。

## 8. 证据清单

- 原始产物（出仓，按 PIPE-EVID-005 不入库）：`.tmp/issue-345-e2e/real/round2/`（39 个文件，1,696,337 B）
  - 日志：`run.log`、`client.log`、`vd-server.log`、`launch-timeline.log`、`device-info.txt`
  - 关键截图：`launch-1.png`（25,903 B `FA970458F6AB`）、`mask-black.png`（15,580 B `C35BACDB98B5`）、`revealed-by-car.png`（167,559 B `2BC4792EA4F5`）、`car-streaming.png`（318,048 B `47F0E2491574`），以及 `mask-hint.png`、`mask-after-button-hide.png`、`mask-after-car-hide.png`、`mask-after-gestures.png`、`mask-after-notification-hide.png`、`mask-hint-after-hide.png`、`mask-streaming.png`、`revealed.png`、`revealed2.png`、`after-disconnect.png`、`after-disconnect-client.png`、`car-home.png`、`car-home-or-mirror.xml` 对应 UI dump
  - UI dump：`mask-black.xml`、`mask-hint.xml`、`mask-after-gestures.xml`、`mask-after-button-hide.xml`、`mask-after-car-hide.xml`、`mask-after-notification-hide.xml`、`mask-streaming.xml`、`revealed.xml`、`revealed2.xml`、`car-home.xml`、`car-after-switch-show.xml`、`car-after-switch-hide.xml`、`car-after-local-reveal.xml`、`car-after-local-hide.xml`、`car-after-local-hide-button.xml`、`after-disconnect.xml`、`after-disconnect-client.xml`
- 测试脚本（临时，不入库）：`.tmp/issue-345-e2e/mask-test-345.sh`
- 单测与门禁（同一被测提交 `6eab254b`）：
  - `.\gradlew.bat :protocol-core:test :app-server:testDebugUnitTest :vd-server:testDebugUnitTest :app-client:testDebugUnitTest :app-desktop:test` → `BUILD SUCCESSFUL in 2m 39s`，116 tasks；各模块 0 failures / 0 errors（`protocol-core` 490、`app-server` 401、`app-client` 196、`vd-server` 409、`app-desktop` 181）。
  - 新增/修改：`PhoneScreenStateTest` 7/7、`CarSessionPhoneScreenStateTest` 2/2、`DisplayPowerCodecTest` 5/5 通过。
  - `.\gradlew.bat :app-client:assembleDebug :app-server:assembleDebug :app-client:lintDebug` → `BUILD SUCCESSFUL in 1m 17s`，130 tasks。
