# issue #337 车机侧输入法直填手机 VD（P1）真机 E2E 证据

## 1. 环境矩阵

| 设备 | 系统 | 连接 | 默认 IME（测试前/后） | 角色 |
|---|---|---|---|---|
| Meizu 20（`392QBFDR222L5`） | Android 15 / Flyme 12 | USB ADB + `adb forward` 19637-19639→9637-9639 | `com.tencent.wetype/.plugin.hld.WxHldService` → 测试中 headless → 恢复 wetype | 被控端（主验证机） |
| Redmi 22021211RC（`84e7d229`） | Android 14 | USB ADB + 同端口映射 | `com.tencent.wetype/.plugin.hld.WxHldService` → headless → 恢复 wetype | 被控端 |
| MI 9（`9e779dea`） | Android 15（PixelOS） | USB ADB + 同端口映射 | `com.github.uiautomator2/.AdbKeyboard` → headless → 恢复 AdbKeyboard | 被控端 |
| Windows 主机 | Windows 11 / PowerShell 7.6.4 / Python 3.13 | 本机 | — | 伪车机 `fake_car_text.py`（控制 19637 / 视频 19638 / 输入 19639） |

- 测试日期：2026-12-18；被测分支 `feat/337-ime-bridge`，被测提交 `5b6b5592e368bb4e0b24455be4293b6c9db6cdda`（基于 `045a667a`）。
- 伪车机握手参数：1204×660 @160dpi，`features=0x31`（VIDEO|NAV|TEXT_INPUT）；VD 1926×1054 @234dpi、24fps、4Mbps。

## 2. 被测对象

- 对应 issue：#337；对应 PR：#339。
- 被测行为：app-client 无 UI IME（`com.dilinkauto.client/.ime.HeadlessImeService`）绑定 VD 编辑器；车机文本帧经 9639→vd-server→19647→app-client→`InputConnection` 落进 VD 内 `TestEditorActivity`（debug 入口，写 `/sdcard/DiLinkAuto/test-editor.txt`）；IME 状态经 `ControlMsg.TEXT_INPUT_STATE(0x35)` 回传车机；会话结束/异常退出恢复原 IME。
- 被测产物 SHA256：
  - `app-client-debug.apk`：`57FE28B28B7333D31177D186DE785F738D9667DB02AB50C308830949F2D13734`
  - `app-client/src/main/assets/vd-server.jar`：`F690DCE849324E74A0AB930168963778345E1F6A4CE419AB5BA89C47D105A85C`

## 3. 方法

1. 安装新 debug APK，`appops set com.dilinkauto.client MANAGE_EXTERNAL_STORAGE allow`，`am start -n com.dilinkauto.client/.MainActivity` 启动监听 9637；设置 `adb -s <serial> forward tcp:19637 tcp:9637` 等三条端口映射。
2. 电脑运行 `python .tmp/ime-test-matrix/fake_car_text.py <cmds.txt>` 作为伪车机（握手声明 `FEATURE_TEXT_INPUT`）；手机启动 `CLASSPATH=/sdcard/DiLinkAuto/vd-server.jar exec app_process / com.dilinkauto.vdserver.PipelineServer 1926 1054 234 127.0.0.1 1204 660 24 4000000 127.0.0.1 - - auto`。
3. 待 app 日志出现 `VD server lifecycle connected (displayId=N)` 后，在 VD display 上启动 `com.dilinkauto.client/.debug.TestEditorActivity` 获得焦点；通过命令文件发送 `commit 5Lit5paH5rWL6K+V8J+OiQ==`（即「中文测试🎉」，16 字节 UTF-8）。
4. 读取 `/sdcard/DiLinkAuto/test-editor.txt`、`dumpsys input_method` 的 `mCurMethodId/mInputShown/mIsInputViewShown`、伪车机日志收到的 `TEXT_INPUT_STATE`；发送 `close` 后检查 `settings get secure default_input_method` 与快照 `/sdcard/DiLinkAuto/vd-server.ime` 是否清理。
5. 样本：三机型各连续 3 次独立会话（每次 force-stop app 冷启动、重启伪车机/引擎）；Meizu 额外 1 次完整异常帧与 delete/action 用例、1 次 `am force-stop com.dilinkauto.client` 恢复用例。功能连通性判定为「落字字节完全一致且状态=1 且 IME 恢复」。

## 4. 期望与实际

### 4.1 三机型主链路（每机型连续 3 次）

期望原始输出（关键行）：

```text
HANDSHAKE_RESPONSE {... 'vd_dpi': 234, 'vd_w': 1926, 'vd_h': 1054, 'features': 35}
TEXT_INPUT_STATE state=1 raw=01
sent INPUT type=0x20 len=16
/sdcard/DiLinkAuto/test-editor.txt = 中文测试🎉
mCurMethodId=com.dilinkauto.client/.ime.HeadlessImeService
mInputShown=false
mIsInputViewShown=false
关闭后 default_input_method=原值；/sdcard/DiLinkAuto/vd-server.ime 不存在
```

实际原始输出（按机型/样本）：

- **Meizu 20**（`.tmp/ime-test-matrix/e2e-meizu2/`；run1 为初始目录、run2 目录、run6-clean 目录）：
  - 握手：`HANDSHAKE_RESPONSE {'version': 1, 'accepted': True, 'name': 'MEIZU 20 Inf', ..., 'features': 35}`；
  - `[3.46] TEXT_INPUT_STATE state=1 raw=01`、`[4.26] TEXT_INPUT_STATE state=1 raw=01`、`[4.29] TEXT_INPUT_STATE state=1 raw=01`；
  - 3/3 次 `/sdcard/DiLinkAuto/test-editor.txt` 读出 `中文测试🎉`（16 字节，UTF-8）；`dumpsys input_method` 实测非空显示 `mCurMethodId=com.dilinkauto.client/.ime.HeadlessImeService`、`mInputShown=false`、`mIsInputViewShown=false`；
  - 关闭后 `com.tencent.wetype/.plugin.hld.WxHldService`，快照已删除；引擎日志 `Restored original IME: com.tencent.wetype/.plugin.hld.WxHldService`、`Cleanup complete`。
- **Redmi 22021211RC**（`.tmp/ime-test-matrix/e2e-redmi/`；根目录 / run2 / run3）：
  - 握手 `'name': '22021211RC', ..., 'features': 35`；三次状态行 `[4.39]`、`[7.53]`、`[4.54] TEXT_INPUT_STATE state=1 raw=01`；
  - 3/3 次落字 `中文测试🎉`，VD 期间 `mCurMethodId=com.dilinkauto.client/.ime.HeadlessImeService`、`mInputShown=false`、`mIsInputViewShown=false`；关闭后恢复 wetype、快照删除。
- **MI 9**（`.tmp/ime-test-matrix/e2e-mi9/run1..run3`）：
  - 握手 `'name': 'MI 9', ..., 'features': 35`；三次状态行 `[4.26]`、`[4.58]`、`[4.12] TEXT_INPUT_STATE state=1 raw=01`；
  - 3/3 次落字 `中文测试🎉`，关闭后恢复 `com.github.uiautomator2/.AdbKeyboard`、快照删除。

### 4.2 Meizu 额外边界用例（`.tmp/ime-test-matrix/e2e-meizu2/`）

- 首次写入「中文测试🎉」后追加 `delete 2`、`action 6`、`bad_utf8`、`empty_commit`、`oversize`、`commit b2s=`（"ok"）：
  - 编辑器最终文件 `中文测试ok`（14 字节）：`delete 2` 删除 emoji 的 2 个 UTF-16 code unit；`action` 与后续 `ok` 生效；坏 UTF-8/空/8193B 帧未改变文本且进程存活（`pidof com.dilinkauto.client` 返回 PID）；
  - vd-server stderr 原文：
    ```text
    [Pipeline] TextCommit rejected: invalid UTF-8 in text commit
    [Pipeline] TextCommit rejected: empty text commit
    [Pipeline] TextCommit rejected: text commit too large: 8193 > 8192
    ```
  - app-client 日志对应 `Text commit bytes=16 ok=true`、`Text delete count=2 ok=true`、`Text editor action=6 ok=true`、`Text commit bytes=2 ok=true`。
- `am force-stop com.dilinkauto.client`（vd-server 仍在运行，`run5-force-stop-app`）：
  - 强制停止前 `default_input_method=com.dilinkauto.client/.ime.HeadlessImeService`、快照内容 `com.tencent.wetype/.plugin.hld.WxHldService`；
  - 强制停止后 vd-server 日志出现 `Restored original IME: com.tencent.wetype/.plugin.hld.WxHldService` 与 `Cleanup complete`；`settings get secure default_input_method` 回到 wetype，快照文件删除。

### 4.3 E2E 过程中修复的真实缺陷

- `LifecycleWriter { running }` 尾随 lambda 绑定到 `writeBuffer` 导致 19647 写线程不落线；修复前伪车机收不到任何 `TEXT_INPUT_STATE`，app `client.log` 在 `Command relay started` 后无文本日志；修复后立即出现 `TEXT_INPUT_STATE state=1` 与落字（修复见提交 `5b6b5592`）。
- Meizu Flyme `ime set` 后回读异步：轮询回读修复后日志出现 `Enabled headless IME: ... (restore to wetype)` 与 `Headless IME state=1`。

## 5. 偏差

- 主链路结果与期望一致：三机型各 3/3 通过，偏差 `±0 n=3`（每机型连续三次冷启动会话）。
- 时序偏差（非功能失败）：Redmi 首次启动无 UI IME 绑定慢于 Meizu，固定等待 3 秒时曾出现 `Text commit bytes=16 ok=false`（`TEXT_INPUT_STATE state=2`）；改为等待 app 日志出现 `HeadlessIme onStartInput inputType=1` 后发送，后续 3/3 通过。该现象是测试脚本等待窗口问题，已记录为偏差而非代码缺陷。
- 端口映射偏差：`adb forward tcp:19637` 在主机侧为单实例端口，换设备测试时未清理旧 forward 曾导致伪车机连到上一台设备；清理并只保留当前设备映射后复测通过（非产品行为）。
- Flyme 异常双杀路径：`kill -9` vd-server 后再 `am force-stop` app，Flyme 会把默认输入法切到另一已启用 IME（测试机为 `com.google.android.tts/...VoiceInputMethodService`）而非停留在 headless；因此 app 端「启动检测残留 headless」分支在本 ROM 未被触发，仅由协议单测覆盖，vd-server 快照恢复路径由 `DisplayPowerControllerRestoreTest` 与正常关闭/force-stop app 路径覆盖。测试后已手动恢复 wetype。

## 6. 结论

- **pass（三机型功能连通性均 3/3）**。被测提交 `5b6b5592`：Meizu 20 / Redmi 22021211RC / MI 9 均能把「中文测试🎉」从伪车机经文本桥落进 VD 编辑器，`TEXT_INPUT_STATE=1`、`mInputShown=false`、关闭后原 IME 恢复且快照清理；Meizu 额外验证 delete/action、异常帧拒绝与 force-stop app 后 vd-server 恢复原 IME。
- 关联 PR：#339（`Refs #337`）。

## 7. 未覆盖与不确定

- app-server 车机端 `CarTextInputOverlay`/输入条实车 UI 交互未在真车验证，仅完成单测与 debug 编译（`TextInputUiStateTest` 等）；实车 UI 验收待后续真车环境回签。
- Flyme 上的「vd-server 与 app 双杀」路径未停留在 headless（系统自动切 fallback IME），`restoreStaleHeadlessIme()` 的 Shizuku 分支与无 Shizuku headless 残留分支仅有单测覆盖。
- 未做 10 分钟导航并发/性能横评（设计 §9/P2 明确不做）；19647 生命周期通道 token/HMAC 加固按 P2 不做。
- 测试设备上 `com.dilinkauto.server` 曾在 Meizu/MI 9 上被 disable-user 以避免旧车机端后台抢占连接，测试结束恢复原状态；不涉及仓库代码。

## 8. 证据清单

- 原始日志（本机工作路径，不入库，符合 PIPE-EVID-005）：
  - `C:\Users\VerNe\Downloads\Documents\dilink-auto-android\.tmp\ime-test-matrix\e2e-meizu2\`：`fake-car.log`、`vdserver-stdout.log`、`vdserver-stderr.log`；子目录 `run2\`、`run6-clean\`、`run5-force-stop-app\`。
  - `C:\Users\VerNe\Downloads\Documents\dilink-auto-android\.tmp\ime-test-matrix\e2e-redmi\`：根目录（run1）与 `run2\`、`run3\`。
  - `C:\Users\VerNe\Downloads\Documents\dilink-auto-android\.tmp\ime-test-matrix\e2e-mi9\run1\`、`run2\`、`run3\`。
  - 伪车机脚本：`.tmp\ime-test-matrix\fake_car_text.py`（临时验证脚本，不入库）。
- 构建门禁原始输出：`.tmp\ime-test-matrix\final-gradle-gate.txt`（`BUILD SUCCESSFUL in 12s`，protocol-core 478、vd-server 409、app-client 193、app-server 395 全部 0 失败）。
- 设备日志：各机型 `/sdcard/DiLinkAuto/client.log`（取关键行后归档于上面的本机工作路径）。
