# issue #472 CI 偶发失败测试稳定性修复验证记录（2026-12-26）

## 1. 环境矩阵

| 项 | 值 |
|---|---|
| 主机 | 本机 Windows 11（PowerShell 7.6.4 / Git Bash） |
| 构建 | Gradle wrapper（`gradlew.bat`），JDK 17，Android SDK（`local.properties` 复制自本地，已 gitignore） |
| 基线 | `origin/main @ cf3227b7`（`test: avoid counter race in CarTouchSenderTest`） |
| worktree | `.worktrees/wt-472`，分支 `fix/472-stabilize-flaky-tests`（基于 `origin/main`） |
| 代码提交 | `884b4caf`（3 文件，+19/-3）；PR #474 |
| CI 基线红 | run https://github.com/ID-VerNe/dilink-auto-android/actions/runs/51877342648 job 160388298665 / 160389713901 / 160390803952 |
| 样本口径 | 本机基线按 issue 复现命令（带 `--rerun`）80 次：CarTouchSenderTest 10 次 + ConnectionBackpressureTest 70 次（10 + 40 + 10 + 10），合计 80；补丁后两用例各 `--rerun` 连续 10 次；偶发/时序类按 PIPE-MERGE-010 取 10 次尝试，结论写「出现次数/总次数」 |

## 2. 被测对象

对应 issue：https://github.com/ID-VerNe/dilink-auto-android/issues/472 （`bug(测试): CI build-and-test 偶发失败：CarTouchSenderTest / ConnectionBackpressureTest 计数竞态`，标签 `type/bug`、`sev/P1`）。

- `app-server/src/test/java/com/dilinkauto/server/service/CarTouchSenderTest.kt`：`testTextSendersDeliverTypedFrames` 增加 3s deadline 轮询 `sender.getSendCount() == 3` 再断言（`sendTextFrame` 先写帧后递增计数，见 `CarTouchSender.kt:126-128`）。
- `protocol-core/src/test/java/com/dilinkauto/protocol/ConnectionBackpressureTest.kt`：`trySendDataReportsRejectionWhenWriteQueueIsSaturated` 在循环结束后增加 3s deadline 轮询 `pendingSends <= Connection.QUEUE_CAPACITY` 再断言（writer 出队后才扣减计数，见 `Connection.kt:286`、`:519-523`）。
- `.pipeline/manifest.yaml`：PIPE-WIP-002 豁免记录（Owner 2026-12-26 批准，到期 2026-12-31）与 PIPE-ROLE-003 / PIPE-ROLE-004 评审与回签会话独立性豁免（Owner 2026-12-26 书面指示，到期 2026-12-31）。
- 仅测试与流程配置改动，不改 `CarTouchSender` / `Connection` 运行时语义。

## 3. 方法

1. issue #472 分诊（`type/bug`、`sev/P1`、`st/intake`），拆出 Robolectric 下载抖动为 #473；Owner 书面批准 WIP 豁免与「以 CI 红为基线继续修复」（PIPE-PLAN-006），plan 评论含复现行与原始输出。
2. 在 `origin/main`（base `cf3227b7`，主工作区无 tracked 改动）上按 issue 复现命令（两条命令均带 `--rerun`）循环运行两用例：CarTouchSenderTest 10 次 + ConnectionBackpressureTest 70 次（10 + 40 + 10 + 10 连续循环），合计 80 次，结果全部 `BUILD SUCCESSFUL`（0/80）。
3. 采集 CI 基线红：run 51877342648 三次 `build-and-test` 失败的断言原文（`CarTouchSenderTest.kt:146` 1 次、`ConnectionBackpressureTest.kt:77` 2 次）。
4. `git worktree add .worktrees/wt-472 -b fix/472-stabilize-flaky-tests origin/main`，仅修改两处测试与 manifest；用主工作区临时拷贝执行 `spotlessApply` 后回写（worktree 下 JGit 无法解析 `.git` 文件），并还原主工作区。
5. 补丁后在 worktree 内对两用例各 `--rerun` 连续 10 次，记录原始 `BUILD SUCCESSFUL` 行；再跑完整六模块门禁（测试 + detekt + 四模块 lint + `assembleDebug`）。
6. 证据归档：本 SUMMARY 与 `evidence/EVIDENCE.md` 新增行；原始长日志未入库（PIPE-EVID-005）。

## 4. 期望与实际

| 场景 | 期望 | 实际（原始签名） |
|---|---|---|
| 基线本机 CarTouchSenderTest（10 次，`--rerun`） | 偶发失败复现 | 0/10 失败：`CTS run 1: BUILD SUCCESSFUL in 30s`、`CTS run 2: BUILD SUCCESSFUL in 4s`、`CTS run 3: BUILD SUCCESSFUL in 3s`、`CTS run 4: BUILD SUCCESSFUL in 4s`、`CTS run 5: BUILD SUCCESSFUL in 3s`、`CTS run 6: BUILD SUCCESSFUL in 4s`、`CTS run 7: BUILD SUCCESSFUL in 4s`、`CTS run 8: BUILD SUCCESSFUL in 3s`、`CTS run 9: BUILD SUCCESSFUL in 4s`、`CTS run 10: BUILD SUCCESSFUL in 4s`（命令：`.\gradlew.bat :app-server:testDebugUnitTest --tests "com.dilinkauto.server.service.CarTouchSenderTest.testTextSendersDeliverTypedFrames" --rerun --console=plain`，循环 10 次；未复现） |
| 基线本机 ConnectionBackpressureTest（70 次，`--rerun`） | 偶发失败复现 | 0/70 失败：`CB run 1: BUILD SUCCESSFUL in 4s`，`CB run 2..70: BUILD SUCCESSFUL in 2s`（逐条均为 2s，共 69 行；命令：`.\gradlew.bat :protocol-core:test --tests "com.dilinkauto.protocol.ConnectionBackpressureTest.trySendDataReportsRejectionWhenWriteQueueIsSaturated" --rerun --console=plain`，循环 70 次；未复现） |
| CI 基线红（同一代码，run 51877342648） | 红签名与 issue 一致 | `CarTouchSenderTest > testTextSendersDeliverTypedFrames FAILED` / `AssertionError at CarTouchSenderTest.kt:146`；`ConnectionBackpressureTest > trySendDataReportsRejectionWhenWriteQueueIsSaturated FAILED` / `AssertionError at ConnectionBackpressureTest.kt:77` |
| 补丁后 ConnectionBackpressureTest（10 次） | 10/10 全绿 | `CB run 1: BUILD SUCCESSFUL in 30s`、`CB run 2: BUILD SUCCESSFUL in 2s`、`CB run 3: BUILD SUCCESSFUL in 1s`、`CB run 4: BUILD SUCCESSFUL in 1s`、`CB run 5: BUILD SUCCESSFUL in 1s`、`CB run 6: BUILD SUCCESSFUL in 2s`、`CB run 7: BUILD SUCCESSFUL in 1s`、`CB run 8: BUILD SUCCESSFUL in 1s`、`CB run 9: BUILD SUCCESSFUL in 2s`、`CB run 10: BUILD SUCCESSFUL in 1s`（命令：`.\gradlew.bat :protocol-core:test --tests "com.dilinkauto.protocol.ConnectionBackpressureTest.trySendDataReportsRejectionWhenWriteQueueIsSaturated" --rerun --console=plain`，循环 10 次） |
| 补丁后 CarTouchSenderTest（10 次） | 10/10 全绿 | `CTS run 1: BUILD SUCCESSFUL in 58s`、`CTS run 2: BUILD SUCCESSFUL in 5s`、`CTS run 3: BUILD SUCCESSFUL in 2s`、`CTS run 4: BUILD SUCCESSFUL in 2s`、`CTS run 5: BUILD SUCCESSFUL in 2s`、`CTS run 6: BUILD SUCCESSFUL in 2s`、`CTS run 7: BUILD SUCCESSFUL in 2s`、`CTS run 8: BUILD SUCCESSFUL in 2s`、`CTS run 9: BUILD SUCCESSFUL in 2s`、`CTS run 10: BUILD SUCCESSFUL in 2s`（命令：`.\gradlew.bat :app-server:testDebugUnitTest --tests "com.dilinkauto.server.service.CarTouchSenderTest.testTextSendersDeliverTypedFrames" --rerun --console=plain`，循环 10 次） |
| 完整六模块门禁（worktree） | 全绿 | `BUILD SUCCESSFUL in 2m 10s`，202 actionable tasks: 98 executed, 59 from cache, 45 up-to-date |
| Spotless（主工作区临时拷贝） | 格式化通过 | `BUILD SUCCESSFUL in 21s`，13 actionable tasks: 4 executed, 1 from cache, 8 up-to-date |

## 5. 偏差

- 本机未复现（0/80）：CI 在低核/并行任务竞争下才命中竞态窗口；已由 Owner 书面确认以 CI 基线红为准（PIPE-PLAN-006），PR 与 issue 均已记录。
- 补丁后本机 10/10 绿只能说明等待逻辑生效且不引入新失败，无法单独证明 CI 侧彻底消失；需合并后由独立回签 Agent 按 #472 复现命令连续 10 次验证（PIPE-MERGE-010）。
- 未改 CI workflow 与依赖下载（Robolectric 抖动转 #473）；未改生产计数语义，因此 `pendingSends` 在 writer 出队窗口内仍可瞬时达到 `QUEUE_CAPACITY + 1`，测试等待其收敛后再断言。

## 6. 结论

pass（测试稳定性修复）：补丁后两用例各 10/10 全绿、完整六模块门禁通过；基线红以 CI run 51877342648 原始 job 日志为证。CI 稳定性最终结论待合并后回签 Agent 复验（出现 0/10 为通过）。

## 7. 未覆盖与不确定

- 本机未复现基线红（0/80），无法在本机做「补丁前同命令红 → 补丁后绿」的对照；仅以 CI 同代码红日志作基线红证据。
- 未在 CI 环境本地复刻（无 GitHub runner 等价资源）。
- Robolectric Maven 依赖下载抖动（#473）未在本 PR 处理。
- `Connection` 的 `pendingSendCount` 与出队原子化属生产语义调整，明确不做，另议。

## 8. 证据清单

| 项 | 位置 / 说明 |
|---|---|
| 基线红 CI job 日志 | run 51877342648：job 160388298665（CarTouchSenderTest.kt:146）、job 160389713901 / 160390803952（ConnectionBackpressureTest.kt:77）；GitHub Actions 日志（未入库，PIPE-EVID-005） |
| 本机基线循环输出 | CTS 10 次逐条 `CTS run N: BUILD SUCCESSFUL in ...`（30s / 4s / 3s / 4s / 3s / 4s / 4s / 3s / 4s / 4s）+ CB 70 次逐条 `CB run N: BUILD SUCCESSFUL in ...`（run 1 为 4s，run 2..70 均为 2s），合计 0/80，均带 `--rerun`（见 §4，控制台输出未入库） |
| 补丁后循环输出 | 10 次逐条 `CB run N: BUILD SUCCESSFUL in ...` 与 10 次逐条 `CTS run N: BUILD SUCCESSFUL in ...`（见 §4，控制台输出未入库） |
| 完整门禁 | `BUILD SUCCESSFUL in 2m 10s`（worktree 控制台，未入库） |
| 代码提交 | `884b4caf`（worktree `.worktrees/wt-472`，分支 `fix/472-stabilize-flaky-tests`），PR #474 |
| 证据台账 | `evidence/EVIDENCE.md` 本日 #472 行 |
