# issue #470 车机内嵌 vd-server.jar 经 ADB stdin 暂存与 TCP 校验 fail-closed 验证记录（2026-12-26）

## 1. 环境矩阵

| 项 | 值 |
|---|---|
| 主机 | 本机 Windows 11（PowerShell 7.6.4 / Git Bash） |
| 构建 | Gradle wrapper（`gradlew.bat`），JDK 17，Android SDK（`local.properties` 复制自本地，已 gitignore） |
| 基线 | `origin/main @ cf3227b7`（`test: avoid counter race in CarTouchSenderTest`） |
| 基线探针 worktree | `.worktrees/wt-470-base-probe`（detached @ `cf3227b7`，仅放入临时探针与新增测试，不入库） |
| 修复 worktree | `.worktrees/wt-470`，分支 `fix/470-car-stage-vd-jar`（基于 `origin/main`） |
| 代码提交 | `fda1a376`（16 文件，+1119/-105）；`52e09326`（文档与评审豁免）；`b11037bd`（临时变异，看红用）；`e99e1d59`（revert 变异）；PR #471 |
| CI 基线/看红 | 变异 run https://github.com/ID-VerNe/dilink-auto-android/actions/runs/51942888805 （head `b11037bd`）；还原 run https://github.com/ID-VerNe/dilink-auto-android/actions/runs/51943604142 （head `e99e1d59`） |
| 设备 | 手机 MEIZU 20（序列号脱敏 `392Q***L5`，Android 15/Flyme，无 Shizuku） + 车机 MI 9（序列号脱敏 `9e7***ea`，Android 15/PixelOS），均已装 Release `20261226-0815` |
| 样本口径 | 基线探针 1 例（红）+ 新增测试在 base 的编译红 3 模块；补丁后同一探针 1 例（绿）；CI 变异看红 1 次 + 还原 1 次；真机修复后验证延期合并后（见 §5、§7） |

## 2. 被测对象

对应 issue：https://github.com/ID-VerNe/dilink-auto-android/issues/470 （`bug(车机): 无 Shizuku 时车机 ADB 部署 vd-server 必败，且 TCP 校验 fail-open`，标签 `type/bug`、`sev/P0`）。

- `vd-server/build.gradle.kts:112`：新增 `packageVdServerJar`，作为 `vd-server.jar` 单一打包来源（d8 + 固定 1980-01-01 ZipEntry 时间戳，重复构建字节一致）。
- `app-client/build.gradle.kts:164`：`buildVdServer` 改为依赖 `:vd-server:packageVdServerJar` 并只复制产物；`app-server/build.gradle.kts:163,188`：新增 `buildVdServerJar` 并挂到 `preBuild`，复制同一产物到 `app-server/src/main/assets/vd-server.jar`。
- `protocol-core/src/main/java/com/dilinkauto/protocol/VdDeploy.kt:194`：`stageJarFromStdinCommand` 新增 `exactBytes`（`head -c N` 读满即退出），保留 `umask 077`、`0600`、`sha256sum` 比对、原子 `mv -f`、回显 `VD_STAGE_OK`（`:96`）与失败清理。
- `protocol/src/main/java/com/dilinkauto/protocol/adb/TcpAdbConnection.kt:212`：新增 `shellWithInput`（`sendInputChunks` `:248` 按 `maxPayload` 分块 + 每块等一个 `A_OKAY` 许可，`pumpStreamOutput` `:271` 收集输出，提前 `A_CLSE`/超时/异常返回 -1）。
- `protocol/src/main/java/com/dilinkauto/protocol/adb/UsbAdbConnection.java:232`：补齐 `shellWithInput` 同等实现。
- `app-server/src/main/java/com/dilinkauto/server/adb/RemoteAdbController.kt:74-105`：新增 `shellWithOutput` / `shellWithInput` 返回 stdout，传输失败返回 null 并清 `isConnected`。
- `app-server/src/main/java/com/dilinkauto/server/service/CarAdbTracker.kt:435-505`：TCP 分支改用 `shellWithOutput` 并按输出尾部 marker 判定（`evaluateSyncOutput` `:476`）；新增 `executeAdbWithInput` `:496` 必须看到 `VD_STAGE_OK`。
- `app-server/src/main/java/com/dilinkauto/server/service/VdJarStaging.kt:28`（新增）：`ensureVerified` = 校验 → 缺失/不符时核对内嵌摘要一致后经 ADB stdin 暂存 → 再校验，任一失败 fail-closed。
- `app-server/src/main/java/com/dilinkauto/server/service/VdServerDeployer.kt:53,155`：`runSequence` 调用 `jarStaging.ensureVerified(target.jarPath, target.sha256)`，失败即 `status_vd_failed` 并中止。
- 测试：`VdJarStagingTest.kt`（新增 7 例）、`TcpAdbConnectionTest.kt`（伪 ADB 服务端覆盖分块/流控/提前 `A_CLSE`）、`CarAdbTrackerTest.kt`（TCP marker、探针、传输失败、withInput）、`RemoteAdbControllerTransportFailureTest.kt`、`VdDeployConstantsTest.kt`。

## 3. 方法

1. issue #470 分诊（`type/bug`、`sev/P0`、`st/intake`），plan 评论含复现命令与基线原始输出；Owner 选定方案 A（车机内嵌 JAR）并按 PIPE-WIP-004 批准 PIPE-WIP-002 例外（记录于 `.pipeline/manifest.yaml`）。
2. 修复前真机复现：issue 原命令 `scripts/e2e.sh dual --scenario S01 --skip-build --yes --retry 0`，两机 Release `20261226-0815`、手机无 Shizuku，采集 `summary.txt`、`sequence.jsonl` 与两机 logcat。
3. 基线红（本机）：`git worktree add --detach .worktrees/wt-470-base-probe cf3227b7`，加入只在 base 可编译的探针 `BaseProbe470Test.kt`（临时，不入库）复现 TCP fail-open；再把修复提交的 5 个新增/修改测试文件复制到 base 跑三模块测试，取编译红签名。
4. 补丁绿（本机）：同一探针复制到 `.worktrees/wt-470` 跑同一命令；完整六模块门禁、detekt、四模块 lint、`assembleDebug` 全绿；核对 `vd-server.jar` 三处与 APK 内资产摘要一致。
5. 改坏看红（CI）：在 PR 分支临时提交 `b11037bd` 把 `VdJarStaging.embeddedJarMatches` 改为恒 `true`，推送触发 CI run 51942888805 取红色 `build-and-test` 原始失败行；随后 `git revert` 得 `e99e1d59` 推送还原，取绿色 run 51943604142。
6. 评审整改：按 Reviewer 意见补文档（`AGENTS.md`、`README.md`、`docs/architecture.md`、`docs/setup.md`、`docs/client.md`）、PR 正文脱敏与段首「为何不可拆」、登记 PIPE-ROLE-003/004 豁免、非阻塞项转新 issue。
7. 真机修复后验证因两机已装 Release 且 debug APK 被 `INSTALL_FAILED_VERSION_DOWNGRADE` 拒绝、合并后新 Release 才可装，经 Owner 书面批准（issue #470 评论 8092017479）延期到合并后 `needs-live-verify` 阶段，由独立回签 Agent 执行。

## 4. 期望与实际

| 场景 | 期望 | 实际（原始签名） |
|---|---|---|
| 修复前真机复现（`run-20261226-085528`，手机无 Shizuku） | 复现部署必败 | `summary.txt`：`S01 P0 pass FAIL(setup) 378`；`sequence.jsonl`：`{"t":"09:00:25","sid":"S01","op":"connect","rc":1,"elapsed_s":244}`；`freeze-S01-setup/logcat-car.txt:1443`、`logcat-phone.txt:3997`：`VD server JAR SHA-256 verification failed at /data/local/tmp/dilink-auto/vd-server.jar — aborting deploy (fail-closed)`；`logcat-car.txt:535/2099/4318`：TCP 分支误报 `VD server started, waiting for video`（fail-open） |
| 基线红探针（base `cf3227b7`，`.\gradlew.bat :app-server:testDebugUnitTest --tests "com.dilinkauto.server.service.BaseProbe470Test" --console=plain`） | TCP 缺 marker 断言失败（fail-open） | `com.dilinkauto.server.service.BaseProbe470Test > tcpVerifyWithoutMarker_mustFailClosed FAILED` / `java.lang.AssertionError at BaseProbe470Test.kt:50` / `1 test completed, 1 failed` / `BUILD FAILED in 1m 59s` |
| 基线红（base 上编译修复提交的新增测试，`.\gradlew.bat :protocol-core:test :protocol:testDebugUnitTest :app-server:testDebugUnitTest --continue --console=plain`） | 新增能力在 base 不存在 | `TcpAdbConnectionTest.kt:375:26 Unresolved reference: shellWithInput`；`VdDeployConstantsTest.kt:92:63 Cannot find a parameter with this name: exactBytes`；`VdJarStagingTest.kt:38:84 Unresolved reference: VdJarStaging`；`CarAdbTrackerTest.kt:272:63 Unresolved reference: executeAdbWithInput`；`RemoteAdbControllerTransportFailureTest.kt:135:42 Unresolved reference: shellWithOutput`；`BUILD FAILED in 14s` |
| 补丁绿（wt-470，同一探针同一命令） | 通过 | `BUILD SUCCESSFUL in 39s`（`> Task :app-server:testDebugUnitTest`） |
| 改坏看红 CI（run 51942888805，head `b11037bd`，`embeddedJarMatches` 恒 `true`） | `build-and-test` 红，失败落在新增用例 | `VdJarStagingTest > embeddedJarMatches ignores hex case and whitespace FAILED` / `AssertionError at VdJarStagingTest.kt:128`；`VdJarStagingTest > embedded jar sha mismatch fails closed without staging FAILED` / `AssertionError at VdJarStagingTest.kt:81`；`566 tests completed, 2 failed`；`BUILD FAILED in 2m 3s`（lint 同 run 因变异导致 detekt `Analysis failed with 3 weighted issues`） |
| 还原后 CI（run 51943604142，head `e99e1d59`） | 全绿 | 见 §6 结论与 PR #471 检查列表（`gh pr checks 471`） |
| 完整六模块门禁（wt-470） | 全绿 | `BUILD SUCCESSFUL in 1m 49s`，204 actionable tasks: 88 executed, 10 from cache, 106 up-to-date |
| 内嵌 JAR 一致性（三处 + APK 资产） | 摘要一致 | 四处均 `6ca66d9b73f1cc183b0d8ec891dcb012064872d234f45054d00b9fe2b4bebf62` |
| 修复后真机（S01×3 + 25 场景） | 部署成功并出现 `VD_STAGE_OK` / `VD_VERIFY_OK` | 未执行：两机已装 Release `20261226-0815`，debug 包被拒（`INSTALL_FAILED_VERSION_DOWNGRADE`），经 Owner 批准延期到合并后 `needs-live-verify` |

## 5. 偏差

- 修复后真机验证未在 PR 阶段完成：需合并触发新 Release 才能装到两机；已按 Owner 书面批准（issue #470 评论 https://github.com/ID-VerNe/dilink-auto-android/issues/470#issuecomment-8092017479 ）延期，合并后立即贴 `needs-live-verify` 并由独立 Verifier 执行 `S01×3` + 25 场景，回签不通过不得关 issue。
- 基线红探针 `BaseProbe470Test.kt` 为临时文件，仅存在于探针 worktree 与补丁后对照运行中，未入库；base 上新增测试的红色签名为编译期 `Unresolved reference`（能力缺失），运行时 fail-open 由探针用例单独证明。
- 变异提交 `b11037bd` 进入 PR 分支历史后已由 `e99e1d59` revert，最终 diff 不含变异；采用 revert 而非 force-push 以保留看红 run 与被测提交的可追溯对应关系。
- USB 传输层 `shellWithInput` 无传输层单测、`UsbAdbConnection` 建流失败分支未清 `streamOkays`、`docs/` 多处 `/sdcard` 陈旧描述、`VdDeploy.kt:439` KDoc 过时均转新 issue，不在本 PR 处理。

## 6. 结论

pass（单测/构建/CI 看红维度）：基线红（探针断言失败 + base 编译红）→ 补丁绿；CI 变异看红 run 51942888805 失败签名落在新增 `VdJarStagingTest` 两例，还原 run 51943604142 全绿；完整六模块门禁与内嵌 JAR 摘要一致。修复后真机维度按 Owner 批准延期到合并后 `needs-live-verify`，合并后由独立 Verifier 回签（出现 3/3 通过为通过）。

## 7. 未覆盖与不确定

- 修复后真机全链路（无 Shizuku → 暂存 → 再校验 → 启动 → 投屏）未在 PR 阶段实测，仅由单测与构建证据覆盖；真机需在合并后新 Release 上复跑。
- USB 路径的 `shellWithInput` 传输层行为（分块/流控/提前关流）未在真实 USB ADB 上验证，仅有调用方 fake 覆盖（转新 issue 补单测）。
- `TcpAdbConnectionTest` 使用进程内伪 ADB 服务端，不等价于真实手机 `adbd` 时序；真实 TCP ADB 行为依赖合并后真机验证。
- 未在 CI 环境本地复刻；桌面端 `AdbDeployer` 未传 `localJarFile` 的既有路径不在本 issue 范围。

## 8. 证据清单

| 项 | 位置 / 说明 |
|---|---|
| 修复前真机现场 | `debug-logs/e2e/run-20261226-085528/dual/summary.txt`、`sequence.jsonl`、`freeze-S01-setup/logcat-car.txt:1443,535,2099,4318`、`logcat-phone.txt:3997`（序列号已脱敏） |
| 基线红探针输出 | base `BaseProbe470Test` 1 failed（`BaseProbe470Test.kt:50`）；补丁后同命令 `BUILD SUCCESSFUL in 39s`（控制台输出，未入库） |
| 基线编译红输出 | 三模块 `Unresolved reference` 清单（见 §4，控制台输出，未入库） |
| 改坏看红 CI | run 51942888805（head `b11037bd`），`build-and-test` job 160597259893 日志 `VdJarStagingTest.kt:128` / `:81`、`566 tests completed, 2 failed` |
| 还原后 CI | run 51943604142（head `e99e1d59`），`gh pr checks 471` 全绿（GitHub Actions 日志，未入库） |
| 完整门禁与摘要 | `BUILD SUCCESSFUL in 1m 49s`；`vd-server.jar` 四处摘要 `6ca66d9b…bf62`（控制台输出，未入库） |
| 代码提交 | `fda1a376`、`52e09326`、`e99e1d59`（worktree `.worktrees/wt-470`，分支 `fix/470-car-stage-vd-jar`），PR #471 |
| 评审豁免 | `.pipeline/manifest.yaml`：PIPE-WIP-002（P0 超额）、PIPE-ROLE-003/004（Owner 2026-12-26 书面指示，到期 2026-12-31） |
| 证据台账 | `evidence/EVIDENCE.md` 本日 #470 行 |
