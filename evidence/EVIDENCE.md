> 这是什么：仓库实测台账，一条实测一行，15 列固定（PIPE-EVID-003）。
> 谁写：每次行为类 PR 的执行者；行为类 PR 至少新增一行，见 PIPE-EVID-009。
> 什么时候写：实测完成、结论确定时；否定结论当次入档，见 PIPE-EVID-006。
> 当前状态：L2 起启用；首行是管线 L1 接入后的独立回签检查（#308），不是运行时代码行为测试。

| date | issue | pr | commit | profile | device | samples | metric | expected | actual | deviation | scene | conclusion | evidence | agent |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| 2026-12-04 | #308 | #309 | a2c243d2 | ci | N/A/Windows 11/PowerShell 7.6.4/本机 | 1 | pipeline-check L1 不符合条数 | 0 条 | 0 条 | ±0 n=1 | 同 commit 单进程单次复跑，无冷启动 | pass | evidence/2026-12-04-308-pipeline-adopt/ | doubao-verifier/o_0009Kacb7OT/2026-12-04 |
| 2026-12-05 | #330 | #334 | b46c1d30 | ci-aligned local gate | N/A/Windows 11/PowerShell 7.6.4/本机 | app-client 180 + vd-server 395 | C-5/C-6/S-02 修复单测与 assembleDebug | 0 失败 | app-client 180/0/0、vd-server 395/0/0 | ±0 | base 先红后绿，同 worktree 单进程单次门禁 | pass | evidence/2026-12-05-330-install-and-router-hazards/ | doubao-implementer/s_000k3fUf7Ex/2026-12-05 |
| 2026-12-18 | #337 | #339 | 5b6b5592 | 真机E2E | Meizu 20/Android 15/Flyme 12/USB ADB | 3 | 车机文本直填手机VD（中文+emoji） | 落字中文测试🎉，TEXT_INPUT_STATE=1，mInputShown=false，关闭恢复wetype且快照删除 | 3/3 同左 | ±0 n=3 | 伪车机features=0x31，每次冷启动app与引擎 | pass | evidence/2026-12-18-337-ime-bridge/ | doubao-implementer/38461034261556226/2026-12-18 |
| 2026-12-18 | #337 | #339 | 5b6b5592 | 真机E2E | Redmi 22021211RC/Android 14/USB ADB | 3 | 车机文本直填手机VD（中文+emoji） | 落字中文测试🎉，TEXT_INPUT_STATE=1，mInputShown=false，关闭恢复wetype且快照删除 | 3/3 同左 | ±0 n=3 | 伪车机features=0x31，每次冷启动app与引擎 | pass | evidence/2026-12-18-337-ime-bridge/ | doubao-implementer/38461034261556226/2026-12-18 |
| 2026-12-18 | #337 | #339 | 5b6b5592 | 真机E2E | MI 9/Android 15/PixelOS/USB ADB | 3 | 车机文本直填手机VD（中文+emoji） | 落字中文测试🎉，TEXT_INPUT_STATE=1，关闭恢复AdbKeyboard且快照删除 | 3/3 同左 | ±0 n=3 | 伪车机features=0x31，每次冷启动app与引擎 | pass | evidence/2026-12-18-337-ime-bridge/ | doubao-implementer/38461034261556226/2026-12-18 |
| 2026-12-18 | #337 | #339 | 5b6b5592 | 真机E2E-boundary | Meizu 20/Android 15/Flyme 12/USB ADB | 1 | delete/action+异常文本帧拒绝 | 中文测试ok，坏UTF-8/空/超长被拒绝且进程存活 | 同左 | ±0 n=1 | 伪车机features=0x31 | pass | evidence/2026-12-18-337-ime-bridge/ | doubao-implementer/38461034261556226/2026-12-18 |
| 2026-12-18 | #337 | #339 | 5b6b5592 | 真机E2E-force-stop | Meizu 20/Android 15/Flyme 12/USB ADB | 1 | force-stop app 后原IME恢复 | 恢复wetype且快照删除 | 恢复wetype且快照删除 | ±0 n=1 | 伪车机features=0x31，vd-server运行中force-stop app | pass | evidence/2026-12-18-337-ime-bridge/ | doubao-implementer/38461034261556226/2026-12-18 |
| 2026-12-19 | #338 | #344 | 8fee8c21 | 真机E2E | Redmi 22021211RC/Android 14/HyperOS/TCP ADB → MI 9/Android 15/PixelOS/USB ADB | 1 | 连接后全屏黑遮罩全流程（自动遮罩/手势消费/车机开关/双击显示/通知与按钮隐藏/断连撤罩） | STREAMING 自动全屏黑遮罩，单击/上滑/返回不撤罩，车机开关双向，双击显示，通知与按钮隐藏，断连撤罩 | 同左（1 轮全通过） | ±0 n=1 | 冷启动实机 + 车机点相册进入真实镜像 STREAMING；测试后恢复白名单并关屏 | pass | evidence/2026-12-19-338-phone-screen-mask/ | MainAgent/38461034235180290/2026-12-19 |
