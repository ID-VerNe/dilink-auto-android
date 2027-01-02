# issue #560 CarCommandRouterDispatchTest shutdown 用例偶发失败修复验证记录（2026-12-30）

## 1. 环境矩阵

| 项 | 值 |
|---|---|
| 主机 | 本机 Windows 11（PowerShell 7.6.4） |
| 构建 | Gradle wrapper（`gradlew.bat`），JDK 17，Android SDK（`local.properties` 复制自本地，已 gitignore） |
| 基线 | `origin/main @ 7e2cd92d`（Merge pull request #568） |
| worktree | `.worktrees/wt-560`，分支 `test/560-car-command-router-shutdown`（基于 `origin/main`） |
| CI 基线红 | main 同提交 run https://github.com/ID-VerNe/dilink-auto-android/actions/runs/52663050936 job `verify / build-and-test`：`CarCommandRouterDispatchTest > shutdown stops queued and subsequent blocking commands FAILED` / `java.lang.AssertionError at CarCommandRouterDispatchTest.kt:580`，`543 tests completed, 1 failed` |
| CI 同提交绿 | main 同提交 `Build (Release)` run https://github.com/ID-VerNe/dilink-auto-android/actions/runs/52663051392 job `verify / build-and-test` success（同代码不同调度，偶发）；此前 #548 run 52323975581 attempt 1 红、attempt 2 绿 |
| 样本口径 | 本机补丁后目标用例 `--rerun` 连续 10 次（10/10 绿）；`vd-server` 模块全量单测 `--rerun` 1 次全绿；偶发/时序类按 PIPE-MERGE-010 取 10 次尝试，结论写「出现次数/总次数」 |

## 2. 被测对象

对应 issue：https://github.com/ID-VerNe/dilink-auto-android/issues/560 （`test(vd-server): CarCommandRouterDispatchTest shutdown 用例在 CI 偶发失败（#548 首跑）`，标签 `type/bug`、`sev/P2`）。

- `vd-server/src/test/java/com/dilinkauto/vdserver/CarCommandRouterDispatchTest.kt`：`shutdown stops queued and subsequent blocking commands` 用例：
  - 原实现 `r.launchResolve = "com.app.queued/.MainActivity"` 对所有包名的 `resolve-activity` 都返回同一个组件；且 `execOutHook` 用 `releaseFirst.await(5, TimeUnit.SECONDS)` 墙钟超时等待。CI 高负载下测试线程若在 `firstEntered.countDown()` 与 `router.shutdown()` 之间被抢占超过 5 秒，第一个包 `com.app.running` 的任务会超时继续执行 `am start -n 'com.app.queued/.MainActivity'`，该命令被记入 `execOuts`，使断言 `execOuts.any { it.contains("com.app.queued") }` 误报。
  - 修复：改用 `launchResolveByPkg` 按包名返回各自组件（running → `com.app.running/.MainActivity`，queued → `com.app.queued/.MainActivity`）；`releaseFirst.await()` 改为无超时等待（由 `shutdownNow()` 中断）；显式创建 `CarCommandRouter.createBlockingCommandExecutor()` 传入 `Rig`，`shutdown()` 后断言 `executor.awaitTermination(5, TimeUnit.SECONDS)`，以执行器终止替代 `Thread.sleep(100)`；`try/finally` 兜底释放 latch 与关闭执行器。
- 不改生产代码 `CarCommandRouter.kt`（`shutdownNow` 语义正确）；不改其他用例。

## 3. 方法

1. 从 main 合并提交 `7e2cd92d` 的 `Build (Main)` run 52663050936 失败日志定位失败用例与行号（`CarCommandRouterDispatchTest.kt:580`），同提交 `Build (Release)` run 52663051392 `verify / build-and-test` 通过，确认偶发调度 flake。
2. 读取 `CarCommandRouterDispatchTest.kt:25-83`（`Rig`：`launchResolve` 对所有包返回同一值，`launchResolveByPkg` 可按命令区分）与 `CarCommandRouter.kt:203-225`（`shutdown()` 调 `shutdownNow()`，`submitBlockingCommand` 捕获 `RejectedExecutionException` 丢弃），确认超时路径会把 `com.app.queued` 带进第一个任务的 `am start` 命令导致误报。
3. 在已有 issue #560 追评 plan（含探索结论、方案、明确不做、验证方式与复现结果）；`git worktree add .worktrees/wt-560 -b test/560-car-command-router-shutdown origin/main`。
4. 修改目标用例；通过主工作区临时拷贝执行 `spotlessApply` / `spotlessCheck` 后回写并还原主工作区（worktree 下 JGit 无法解析 `.git` 文件）。
5. 验证：目标测试类 `--rerun` 通过；目标用例 `--rerun` 连续 10 次全绿；`vd-server` 全量单测 `--rerun` `BUILD SUCCESSFUL in 29s`（目标类 XML 43 tests 0 failures）；`:vd-server:detekt` 与 `:vd-server:spotlessCheck` 通过。
6. 归档绿色测试 XML / 控制台日志到 `.tmp/evidence/2026-12-30-560-car-command-router-shutdown/`（原始产物不入库，PIPE-EVID-005）。

## 4. 期望与实际

| 场景 | 期望 | 实际（原始签名） |
|---|---|---|
| CI 基线红（main `7e2cd92d`，run 52663050936） | 红签名与 issue 一致 | `CarCommandRouterDispatchTest > shutdown stops queued and subsequent blocking commands FAILED`、`java.lang.AssertionError at CarCommandRouterDispatchTest.kt:580`、`543 tests completed, 1 failed` |
| CI 同提交绿（main `7e2cd92d`，Build Release run 52663051392） | 同代码通过 | `verify / build-and-test` success（其余 verify 项全 success） |
| 补丁后目标测试类（`--rerun`） | 全绿 | `BUILD SUCCESSFUL in 46s` |
| 补丁后目标用例（10 次 `--rerun`） | 10/10 全绿 | `run 1..10: BUILD SUCCESSFUL`（7s/5s/5s/5s/5s/6s/5s/5s/5s/5s），0/10 失败 |
| 补丁后 `vd-server` 全量单测（`--rerun`） | 全绿 | `BUILD SUCCESSFUL in 29s`；`TEST-com.dilinkauto.vdserver.CarCommandRouterDispatchTest.xml` `tests=43 failures=0 errors=0 time=10.991` |
| `:vd-server:detekt` | 通过 | `BUILD SUCCESSFUL in 7s` |
| `:vd-server:spotlessCheck`（主工作区临时拷贝） | 通过 | `BUILD SUCCESSFUL in 3s` |

## 5. 偏差

- 本机基线未能复现（旧用例需 CI 负载下测试线程被抢占超过 5 秒才进入误报路径）；以同提交 main CI 红（run 52663050936）与同提交 `Build (Release)` 绿（run 52663051392）及 #548 的 attempt 1 红/attempt 2 绿作基线证据。
- 仅修改测试用例，不改生产实现，因此无需新增测试变异红；断言逻辑已改为能区分 running/queued 两个包的命令。
- worktree 下 `spotlessCheck` 无法解析 `.git` 文件，沿用 #472/#564 先例在主工作区临时拷贝执行后回写并还原。

## 6. 结论

pass（测试稳定性修复）：补丁后目标用例连续 10 次全绿、`vd-server` 全量单测与 detekt/spotlessCheck 通过；基线红/绿均以同提交 CI run 为证；CI 最终结果与合并后独立回签以 PR 流程为准（连续 10 次 0 失败为通过）。

## 7. 未覆盖与不确定

- 本机未复现基线失败（依赖 CI 低核/高负载调度）；修复通过消除墙钟超时与修正按包名返回组件消除误报路径，需合并后 CI 与回签 Agent 复验。
- 未处理其他无关 flaky 用例（如 `ReadinessAndSettingsUiTest` Compose 5s 等待抖动）。
- 未做真机验证：仅测试代码改动，无生产行为变化。

## 8. 证据清单

| 项 | 位置 / 说明 |
|---|---|
| CI 基线红 | run 52663050936 job `verify / build-and-test`：`CarCommandRouterDispatchTest.kt:580`，543 tests 1 failed（GitHub Actions 日志，未入库） |
| CI 同提交绿 | run 52663051392（Build Release）job `verify / build-and-test` success；#548 run 52323975581 attempt 1 红 / attempt 2 绿 |
| 补丁后 10 次循环 | `$env:TEMP\560_loop.log`：`run 1..10` 均 `BUILD SUCCESSFUL`（控制台日志未入库，见 §4） |
| 绿色测试快照 | `green-TEST-CarCommandRouterDispatchTest.xml`（20688 bytes，SHA256 `90246CAC42C8DB230DB39697281AC2F050739D64269BEE6C55DD9E6FF00B40D6`，43 tests 0 failures）；`green-console-vd-server-test.log`（2685 bytes，SHA256 `075D875F417873C60F162D73D0533C456BEFCEB2118AA4DED0CB0A370B92C990`）；原始文件未入库（PIPE-EVID-005） |
| 门禁输出 | `:vd-server:testDebugUnitTest --rerun` `BUILD SUCCESSFUL in 29s`；`:vd-server:detekt` `BUILD SUCCESSFUL in 7s`；`:vd-server:spotlessCheck` `BUILD SUCCESSFUL in 3s`（日志未入库，见 §4） |
| 代码改动 | 分支 `test/560-car-command-router-shutdown`（worktree `.worktrees/wt-560`），仅修改 `CarCommandRouterDispatchTest.kt`，PR 见本仓库 |
| 证据台账 | `evidence/EVIDENCE.md` 本日 #560 行 |
