# issue #338 被控端连接后全屏黑遮罩（P1）真机 E2E 证据

## 1. 环境矩阵

| 设备 | 系统 | 连接 | 角色 | 被测 APK |
|---|---|---|---|---|
| Redmi 22021211RC（`84e7d229`） | Android 14 / HyperOS | TCP ADB `192.168.3.26:5555` | 被控端（phone/client） | `app-client-debug.apk`，`versionName=20261117-2247` |
| MI 9（`9e779dea`） | Android 15 / PixelOS | USB ADB `9e779dea` + Wi-Fi `192.168.3.19` | 控制端（car/server） | `app-server-debug.apk`，`versionName=20261117-2247` |

- 测试日期：2026-12-19 21:58–22:01（Asia/Shanghai）。
- 被测代码：worktree `.worktrees/wt-338`，分支 `fix/338-phone-screen-mask`（基于 `main` `b94bda2b`）；自测提交 `8fee8c21`，后续 PR #344 合并为 `3d0ed9e4`。
- 被测 APK SHA256：
  - `app-client-debug.apk`：`6FF636110CF1A3C499DBB0078FDFB6154AB823CCFB146E48E0F3F908A2A22C03`
  - `app-server-debug.apk`：`58121B445FBF79DFA4A752028108A28702288C6FDDE1BA8A5AB0F2DA4DFC5975`
- 测试夹具说明：Redmi 的 `dilinkauto_allowlist.xml` 原本为空白名单，测试前临时写入 `com.android.settings`、`com.miui.gallery` 让车机端能收到应用列表；测试结束后已恢复为原始备份（`allowlist_configured=true` + 空 `allowed_packages`）。两台设备测试结束后均关屏：`sender mScreenState=OFF mWakefulness=Asleep`，`receiver mScreenState=OFF mWakefulness=Dozing`，`stay_on_while_plugged_in=0`、`screen_off_timeout=120000`。

## 2. 被测对象

- 对应 issue：https://github.com/ID-VerNe/dilink-auto-android/issues/338 （CLOSED，`type/bug, sev/P1, st/verified`）。对应 PR：#344（已合并，merge commit `3d0ed9e4`，行为类 `Refs #338`）。被测提交 `8fee8c21`。
- 被测行为（MainActivity 全屏黑遮罩方案，替代原 `DisplayPowerController.powerOffPanel()` 深熄屏）：
  1. 被控端握手进入 `STREAMING` 默认隐藏手机屏，MainActivity 渲染全屏黑遮罩（沉浸式、`screenBrightness=0f`），不再主动深熄屏物理面板；
  2. 遮罩上单击 / 滑动 / 返回键被消费，不撤罩；
  3. 双击遮罩临时显示手机屏幕，MainScreen 出现 `Phone screen is visible` 卡片与 `Hide phone screen` 按钮（2 秒低亮度提示 `Phone screen hidden · Double-tap to show`）；
  4. 通知栏动态动作 / MainScreen 按钮可重新隐藏；
  5. 车机端 Home 新增 `Phone screen` 开关，经 `ControlMsg.SET_DISPLAY_POWER(0x32)` → vd-server `MSG_DISPLAY_POWER(0x16)` → client 切换遮罩；
  6. 断连 / 会话清理后遮罩自动消失，MainActivity 回到 `等待车机连接`。
- 涉及代码：`protocol-core/.../VdLifecycle.kt`（`MSG_DISPLAY_POWER=0x16` 编解码）、`protocol/.../ForegroundNotifier.kt`（动态通知动作）、`app-client/.../VirtualDisplayClient.kt`、`ConnectionService.kt`、`MainActivity.kt`、`ui/PhoneScreenMask.kt`、`ui/MainScreen.kt`、`vd-server/.../PipelineServer.kt`、`CarCommandRouter.kt`、`app-server/.../CarSessionCoordinator.kt`、`CarConnectionService.kt`、`ui/screen/HomeScreen.kt`、`app-desktop/.../DisplaySettings.kt`、`DesktopWindow.kt`、`docs/protocol.md`。

## 3. 方法

1. 重新构建并安装 `:app-client:assembleDebug` 与 `:app-server:assembleDebug` 的 debug APK；Redmi 临时写入测试白名单（测试后恢复）。
2. 执行真机脚本 `.worktrees/wt-338/.tmp/mask-test.sh redmi-to-mi9 84e7d229 Redmi-K40 PHONE 9e779dea MI-9 CAR`（临时脚本位于 `.tmp`，不入库）：
   - 清理两端进程与旧日志 → 解锁两机 → `op_launch_client` / `op_launch_server` → 等待 `all 3 connections ready`；
   - 等待客户端日志 `Phone screen mask: hidden=true (streaming_started)`；截 `mask-hint.png`、`mask-black.png` 并 dump UI；
   - 对遮罩执行单点、上滑、`KEYCODE_BACK`，统计 `Phone screen mask: hidden=false (phone_action)` 计数并截图 `mask-after-gestures.png`；
   - 车机端等待 Home 出现 `Phone screen` 卡片，点 Switch 显示手机 → 等 `hidden=false (vd_server)` 并截 `revealed-by-car.png`；再点 Switch 隐藏 → 等 `hidden=true (vd_server)` 并截 `mask-after-car-hide.png`；
   - 点车机 App 磁贴 `相册` 进入真实镜像 `CarConnectionService.State.STREAMING`，等 6 秒截 `mask-streaming.png` / `car-streaming.png`，读取 `Pipeline:` 帧数；
   - 在手机遮罩中心双击两次（脚本用 `input tap ... & sleep 0.15; input tap ...`）→ 等 `hidden=false (phone_action)`，截图 `revealed.png`；
   - 用显式 `am start --display 0 -a com.dilinkauto.client.action.HIDE_PHONE_SCREEN -n com.dilinkauto.client/.MainActivity` 模拟通知动作重新隐藏 → 截图 `mask-hint-after-hide.png`、`mask-after-notification-hide.png`；
   - 再次双击显示 → 从 UI dump 取 `Hide phone screen` 按钮 bounds `[323,963][758,1029]` 并点击 → 等 `hidden=true (phone_action)`，截图 `mask-after-button-hide.png`；
   - `am force-stop com.dilinkauto.server` 断开车机端控制侧，等 6 秒截 `after-disconnect.png`；再 `am start` 把 MainActivity 拉回前台截 `after-disconnect-client.png` 并 dump UI；
   - 结束时清理进程、拉取 `client.log` / `vd-server.log`，恢复 `stay_on_while_plugged_in=0` 并关屏。
3. 判定：客户端日志状态迁移 + 遮罩/显示态截图 + UI dump 文案 + `vd-server.log` 的 `Pipeline:` 帧数相互对齐。

## 4. 期望与实际

### 4.1 自动遮罩与手势消费

期望：进入 `STREAMING` 后默认遮罩；单击 / 滑动 / 返回键不显示手机屏幕、不离开遮罩；约 2 秒后变为纯黑。

实际（`run.log` / `client.log` / `vd-server.log` / 截图）：

```text
[21:59:16.687][I][ConnectionService] Phone screen mask: hidden=true (streaming_started)
[Pipeline] Phone screen mask: MainActivity brought to front (client masks on STREAMING)
[21:59:18] auto_mask_log=1
[21:59:38] GESTURES hidden_false_count before=0 after=0
  ui_texts=content-desc="Phone screen hidden. Double-tap to show the phone screen."
```

- `mask-black.png` 15580 B（SHA256 前 12 位 `C35BACDB98B5`，纯黑）；`mask-after-gestures.png` 同大小、同哈希，仍为纯黑。
- `mask-black.xml` 仅含节点 `content-desc="Phone screen hidden. Double-tap to show the phone screen."`；手势后 `mask-after-gestures.xml` 同内容，无 MainActivity 其他控件外泄。
- 2 秒提示证据：`mask-hint-after-hide.png` / `mask-after-car-hide.png` / `mask-after-button-hide.png` 24852 B（`DBDB6C67324D`），图中黑底低亮度文字 `Phone screen hidden · Double-tap to show`；2 秒后 `mask-after-notification-hide.png` 15580 B 回到纯黑。

### 4.2 车机端 Home 开关（显示 / 隐藏）

期望：车机 Home `Phone screen` Switch 可双向切换手机黑遮罩；开关文案同步变化；切换过程投屏链路不中断。

实际：

```text
[21:59:42.523][CarLog] Requested phone screen hidden=false
[21:59:42.527][CarLog] sendCommandToVd 0x32 sent (1B)
[21:59:42.531][I][ConnectionService] Phone screen mask: hidden=false (vd_server)
[21:59:47.922][CarLog] Requested phone screen hidden=true
[21:59:47.932][CarLog] sendCommandToVd 0x32 sent (1B)
[21:59:47.940][I][ConnectionService] Phone screen mask: hidden=true (vd_server)
[Pipeline] Phone screen mask: sent display power visible=true
[Pipeline] Phone screen mask -> VISIBLE
[Pipeline] Phone screen mask: sent display power visible=false
[Pipeline] Phone screen mask -> HIDDEN
```

- `run.log`：`CAR_SWITCH_SHOW car_text=text="Visible on phone — switch off to hide"`、`CAR_SWITCH_HIDE car_text=text="Hidden by black mask (mirroring continues)"`；车机 UI dump `car-after-switch-show.xml` / `car-after-switch-hide.xml` 对应 Switch `checked` 变化。
- 显示态截图 `revealed-by-car.png` 164880 B（`5073306C2500`），画面为 DiLink Auto MainScreen（无黑遮罩）；隐藏态 `mask-after-car-hide.png` 24852 B 为黑底提示态。

### 4.3 真实镜像 STREAMING 下遮罩保持 + 双击显示

期望：车机真正进入镜像 `STREAMING` 时，手机物理屏仍保持全黑遮罩；双击后显示 MainScreen（顶部 `Phone screen is visible` 卡片 + `Hide phone screen` 按钮）；投屏继续出帧。

实际：

```text
[21:59:55] car_state=STREAMING
[22:00:08] FRAMES streaming: [Pipeline] Pipeline: 157 frames 4Mbps keys=4 tex=7 cb=7 swapFails=0 q=0 sendDrops=0 maxW=0ms ... effFps=3.3 ...
[22:00:10] revealed_by_double_tap=1
[22:00:09.810][I][ConnectionService] Phone screen mask: hidden=false (phone_action)
```

- `mask-streaming.png` 15580 B（`C35BACDB98B5`，纯黑）；`car-streaming.png` 318900 B（`06F5D42804DC`）显示真实镜像的相册欢迎页 + 车机底栏。
- `revealed.png` 164351 B（`65BB39B1478B`），`revealed.xml` 文本含 `Phone screen is visible`、`Hide phone screen`、`Mirroring is active. Hiding only covers this screen; it does not end the session.`、`Hidden screens can be revealed by double-tapping the black screen.`。
- 双击显示后 `vd-server.log` 继续输出 `157 → 176 → 196 → 214 → 231 frames`，`swapFails=0`，剪贴板/键盘等输入未受影响。

### 4.4 重新隐藏（通知动作 / MainScreen 按钮）与断连撤罩

期望：通知动作与 MainScreen 按钮都能重新隐藏；断连后遮罩自动清除，不留持久黑屏。

实际：

```text
[22:00:16.387][I][ConnectionService] Phone screen mask: hidden=true (phone_action)   # 显式 ACTION_HIDE_PHONE_SCREEN
[22:00:24.741][I][ConnectionService] Phone screen mask: hidden=false (phone_action)  # 再次双击
[22:00:30.164][I][ConnectionService] Phone screen mask: hidden=true (phone_action)   # MainScreen Hide 按钮
[22:00:35.845][I][ConnectionService] Car disconnected (control)
[22:00:35.847][I][ConnectionService] cleanupSession: tearing down session #1
```

- 通知动作后 `mask-hint-after-hide.png`（24852 B）显示 2 秒提示、`mask-after-notification-hide.png`（15580 B，纯黑）为提示淡出后的遮罩；`mask-after-notification-hide.xml` 为遮罩语义节点。
- 按钮点击后 `mask-after-button-hide.png` 24852 B 为提示态，随后日志确认 `hidden=true`。
- 断连后 `after-disconnect-client.png` 125639 B（`E17F8752853D`）为 DiLink Auto MainScreen 的 `等待车机连接`；`after-disconnect-client.xml` 含 `等待车机连接`，无遮罩节点。
- 原始 `after-disconnect.png` 172682 B 显示的是被 VD 回收回迁到 display 0 的相册欢迎页（旧虚拟显示任务迁移行为），页面无黑遮罩；把 MainActivity 拉回前台后即 `after-disconnect-client.png`。

## 5. 偏差

- 通知动作真机验证用**显式 Intent 等价动作**：`am start --display 0 -a com.dilinkauto.client.action.HIDE_PHONE_SCREEN -n com.dilinkauto.client/.MainActivity`，日志与 UI 证实 `MainActivity.onNewIntent/onCreate` 消费 action 并切到 `hidden=true`。HyperOS `dumpsys notification --noredact` 未返回可 grep 的通知文本，未在通知栏真实点按 PendingIntent（该 PendingIntent 与显式 Intent 指向同一 Activity/action，见 `ForegroundNotifier.activityAction`）。
- `dumpsys window windows` 在本机未输出可 grep 的 `screenBrightness=` 字段，因此窗口亮度 `0f` 以代码评审 + 截图纯黑（`mask-black.png` 与 `mask-after-gestures.png` 同为 15580 B / 同哈希）佐证，未取到属性原始行。
- `mask-hint.png`（3107335 B，Hash `756AC1A37E49`）截到的是遮罩渲染前的桌面：从客户端日志 `hidden=true (streaming_started)`（21:59:16）到脚本 `wait_focus_client` 观测到 MainActivity 前台（21:59:24）存在约 3–8 秒的冷启动/切换窗口（`am start --display 0` 拉起 MainActivity 的耗时）；最终 `mask-black.png` 已全黑。该窗口为 Activity 启动延迟，记录为待观察偏差，不影响最终遮罩行为。
- 车机端截图 `mask-streaming.xml` 的 body 落到 `相册` 欢迎弹窗（虚拟显示上的权限弹窗被 `uiautomator` dump 到），不是手机物理屏上的弹窗；手机物理屏纯黑由 `mask-streaming.png`（`screencap` display 0）确认。
- 第一轮脚本沿用旧 `_tap_home_app_tile`，把车机 Home 新增 `PhoneScreenControl` 的 Switch 当成了 App 磁贴，导致每 10 秒误切一次显示/隐藏并让车机停在 `CONNECTED`；修复脚本（按 Switch bounds 显式点击、按 `设置/相册` 文本 bounds 点 App 磁贴）后本轮一遍通过。属于测试脚本夹具问题，不是产品缺陷。
- 通知栏 `dumpsys notification --noredact` 为空，未取得通知标题/动作文案原始 dump；通知动作链路通过 `ConnectionService` 日志 `hidden=true (phone_action)` 与代码路径确认。

## 6. 结论

- **pass（Redmi 22021211RC → MI 9，真机 1 轮完整链路）**。
- 实测覆盖：`STREAMING` 自动全屏黑遮罩、单击/上滑/返回键消费、车机 Home `Phone screen` 开关双向切换（`0x32 → 0x16`）、进入真实镜像 `STREAMING` 保持遮罩并继续出帧、双击显示并出现 MainScreen 卡片/隐藏按钮、显式通知动作重新隐藏、MainScreen 按钮重新隐藏、断连自动撤罩并回到 `等待车机连接`。与期望一致，偏差见第 5 节。
- issue #338 的症状（连接后不再自动熄屏/被控端常亮）在真机上已按新方案表现为「连接后自动黑遮罩，投屏持续」，不再依赖 `powerOffPanel()`；PR #344 已评审合并（`3d0ed9e4`），独立回签 pass，#338 已关闭（回签评论见 issue #338）。

## 7. 未覆盖与不确定

- 未做反向链路（MI 9 作为被控端 / Redmi 作为控制端）；未重测魅族 20 Inf（本轮 `192.168.3.20:5555` 离线，未在 3 台设备上全部覆盖）。
- 桌面端 `DisplaySettings` / `DesktopWindow` 开关仅通过 `:app-desktop:test` 与编译门禁，未在 Windows 桌面端做真机互联 E2E。
- 车机 `Phone screen` 开关当前放在车机 **Home** 页（按 issue #338 plan 评论「不放左栏，避免挤爆导航栏高度」），进入镜像 App 全屏页后不在镜像页常驻；回到 Home 才可操作。
- 未自动化验证：手机物理电源键（按设计不拦截）、系统 Home/Recents 离开遮罩后重进 App 自动恢复、锁屏/系统权限弹窗覆盖、进程被系统杀死后重启；手机本地双击/通知栏动作回传车机开关状态在 #338 当时为 v1 已知边界（#345 后续补 `PHONE_SCREEN_STATE` 回传）。
- 未覆盖网络抖动/重连期间连续切换显示隐藏的竞态；`MsgStream` 迟到帧策略仅有代码评审与单测 `DisplayPowerCodecTest` / `PhoneScreenMaskPolicyTest` 覆盖。

## 8. 证据清单

- 原始产物（出仓，按 PIPE-EVID-005 不入库）：`C:\Users\VerNe\Downloads\Documents\dilink-auto-android\.tmp\issue-338-phone-screen-mask\real\redmi-to-mi9\`
  - 日志：`run.log`、`client.log`、`vd-server.log`、`device-info.txt`
  - 关键截图：`mask-black.png`（15580 B `C35BACDB98B5`）、`mask-after-gestures.png`（同哈希）、`mask-after-notification-hide.png`（同哈希）、`mask-hint-after-hide.png` / `mask-after-button-hide.png` / `mask-after-car-hide.png`（24852 B `DBDB6C67324D`）、`revealed.png` / `revealed2.png`（164351 B `65BB39B1478B`）、`revealed-by-car.png`（164880 B `5073306C2500`）、`mask-streaming.png`（15580 B `C35BACDB98B5`）、`car-streaming.png`（318900 B `06F5D42804DC`）、`after-disconnect-client.png`（125639 B `E17F8752853D`）、`after-disconnect.png`（172682 B `BFEE6ADBF17F`）
  - UI dump：`mask-black.xml`、`mask-after-gestures.xml`、`revealed.xml`、`revealed2.xml`、`mask-after-notification-hide.xml`、`mask-after-button-hide.xml`、`car-home.xml`、`car-after-switch-show.xml`、`car-after-switch-hide.xml`、`after-disconnect-client.xml`
- 测试脚本（临时，不入库）：`C:\Users\VerNe\Downloads\Documents\dilink-auto-android\.worktrees\wt-338\.tmp\mask-test.sh`
- 本地门禁日志（前序）：`C:\Users\VerNe\AppData\Local\DoubaoWork\User Data\Default\.doubaowork\agent_mode\workspace\.sessions\38461034235180290\agents\m_0cwrBpUPYoS\gate-ci.log`（`:app-client:assembleDebug :app-client:testDebugUnitTest :vd-server:testDebugUnitTest` BUILD SUCCESSFUL）、`gate-other.log`（`:protocol-core:test :app-server:testDebugUnitTest :app-desktop:test` BUILD SUCCESSFUL）、`new-tests.log`、`baseline-test.log`
