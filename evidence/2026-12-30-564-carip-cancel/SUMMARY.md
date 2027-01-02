# issue #564 CarIpLocatorTest 取消探测用例确定性修复验证记录（2026-12-30）

## 1. 环境矩阵

| 项 | 值 |
|---|---|
| 主机 | 本机 Windows 11（PowerShell 7.6.4） |
| 构建 | Gradle wrapper（`gradlew.bat`），JDK 17，Android SDK（`local.properties` 复制自本地，已 gitignore） |
| 基线 | `origin/main @ 478c5b7f`（Merge pull request #554） |
| worktree | `.worktrees/wt-564`，分支 `test/564-carip-deterministic-cancel`（基于 `origin/main`） |
| CI 基线红 | run https://github.com/ID-VerNe/dilink-auto-android/actions/runs/52653408299 job `verify / build-and-test`：`CarIpLocatorTest > findCarAdb_cancelsSiblingProbesEarlyOnFirstMatch FAILED` / `java.lang.AssertionError at CarIpLocatorTest.kt:335`，`458 tests completed, 1 failed` |
| CI 同提交绿 | run https://github.com/ID-VerNe/dilink-auto-android/actions/runs/52653408302 job `verify / build-and-test`：success（同提交 `Build (Main)` 通过、`Build (Release)` verify 红，属偶发调度） |
| 样本口径 | 基线本机循环 `--rerun` 20 次（0/20 未复现）；补丁后目标用例连续 10 次（10/10 绿，最终代码另跑全类 12 tests 0 failures）；变异红 1 次；偶发/时序类按 PIPE-MERGE-010 取 10 次尝试，结论写「出现次数/总次数」 |

## 2. 被测对象

对应 issue：https://github.com/ID-VerNe/dilink-auto-android/issues/564 （`test(app-client): CarIpLocatorTest.findCarAdb_cancelsSiblingProbesEarlyOnFirstMatch 依赖真实调度与 sleep，CI 偶发失败`，标签 `type/test`、`sev/P2`）。

- `app-client/src/main/java/com/dilinkauto/client/service/CarIpLocator.kt`：`probeCandidatesConcurrent` 从「一次性 launch 全部候选 + `Semaphore(32)`」改为固定并发 worker 池 + `AtomicInteger` 顺序领取候选；任一 worker 命中后 `complete(winner)` 并 `return@launch`，其余 worker 不再领取新候选。新增 `@Volatile internal var maxConcurrentProbesOverride: Int? = null` 单测注入点，`probeSubnetConcurrent` 使用 `maxConcurrentProbesOverride ?: maxConcurrent`（生产为 null，保持 `MAX_CONCURRENT_PROBES=32`）。
- `app-client/src/test/java/com/dilinkauto/client/service/CarIpLocatorTest.kt`：重写 `findCarAdb_cancelsSiblingProbesEarlyOnFirstMatch`，注入 `maxConcurrentProbesOverride = 1`，用 `firstProbeEntered` / `releaseFirstProbe` 两个 `CountDownLatch` 门控 `10.99.99.1`，断言放行前仅探测 `[10.99.99.1]`、放行后 `.2` 命中返回 `10.99.99.2`，最终探测序列精确为 `[10.99.99.1, 10.99.99.2]`；去掉 `TimeUnit.MILLISECONDS.sleep(60)` 与 `probedCount < 100` 上界断言；`finally` 恢复注入点与快照。
- 仅 `CarIpLocator` 内部并发调度实现与测试改动，不改变 `findCarAdb` 对外结果语义与端口探测超时。

## 3. 方法

1. 从 CI 红 run 52653408299 与同提交 `Build (Main)` 绿 run 52653408302 确认 `CarIpLocatorTest.findCarAdb_cancelsSiblingProbesEarlyOnFirstMatch` 为调度偶发失败；读取 `CarIpLocator.kt:268-299` 与 `CarIpLocatorTest.kt:333-370` 定位根因：命中瞬间排队协程仍可能拿 `Semaphore` 许可、测试依赖 `sleep(60)` 与探测数上界。
2. 在 issue #564 写下四要素正文并追评 plan（含复现行、方案 A、明确不做、验证方式）；基线本机按复现命令 `--rerun` 循环 20 次，0/20 未复现（CI 低核环境才触发），以 CI 红为基线证据。
3. `git worktree add .worktrees/wt-564 -b test/564-carip-deterministic-cancel origin/main`，完成实现与测试改造。
4. worktree 下 `spotlessCheck` 因 JGit 无法解析 `.git` 文件失败，沿用 #472 先例：把两个改动 `.kt` 临时拷贝到主工作区执行 `spotlessApply` / `spotlessCheck` 后回写并还原主工作区文件。
5. 跑门禁：四模块 `lintDebug` + `detekt`、`spotlessCheck`（主工作区临时拷贝）、六模块测试门禁；修掉 detekt `LoopWithTooManyJumpStatements`（命中终止从 `break` 改为 `return@launch`）。
6. 变异红：临时移除命中终止逻辑（`while (true)` 且不终止 worker），目标用例失败并落盘 XML；随后还原源码。
7. 本机完整六模块测试门禁暴露两例与本次改动无关、且在未改动主工作区同样复现的 Windows 平台预存失败（见 §4/§5），未纳入本次修复范围。

## 4. 期望与实际

| 场景 | 期望 | 实际（原始签名） |
|---|---|---|
| CI 基线红（run 52653408299） | 红签名与 issue 一致 | `CarIpLocatorTest > findCarAdb_cancelsSiblingProbesEarlyOnFirstMatch FAILED`、`java.lang.AssertionError at CarIpLocatorTest.kt:335`、`458 tests completed, 1 failed`；同提交 run 52653408302 `verify / build-and-test` success |
| 基线本机循环（20 次，`--rerun`） | 偶发失败复现 | 0/20：`run 1 exit=0` .. `run 20 exit=0`（每轮均为 `BUILD SUCCESSFUL`，未复现；日志 `$env:TEMP\flake_runs.log`） |
| 补丁后目标用例（最终代码，10 次 `--rerun`） | 10/10 全绿 | `new_run_1..10.log` 均 `BUILD SUCCESSFUL`（每次 13–16s，0/10 出现失败） |
| 补丁后 `CarIpLocatorTest` 全类（`--rerun`，最终代码） | 全绿 | `BUILD SUCCESSFUL in 16s`；XML `tests=12 failures=0 errors=0 time=1.434` |
| 变异红（移除命中停止逻辑） | 目标用例失败且签名指向误继续探测 | `findCarAdb_cancelsSiblingProbesEarlyOnFirstMatch FAILED`：`AssertionError: 命中 10.99.99.2 后应立即停止，不得探测 .3 及之后的候选 expected:<[10.99.99.1, 10.99.99.2]> but was:<[10.99.99.1, 10.99.99.2, 10.99.99.3, ..., 10.99.99.106]>`（`CarIpLocatorTest.kt:376`） |
| 四模块 lint + detekt（worktree） | 全绿 | `BUILD SUCCESSFUL in 1m 23s`（含 `:app-client:lintDebug`、`:app-server:lintDebug`、`:vd-server:lintDebug`、`:protocol:lintDebug`、`detekt`） |
| `:app-client:spotlessCheck`（主工作区临时拷贝） | 通过 | `BUILD SUCCESSFUL in 7s` |
| 六模块测试门禁（worktree，并发无其他 gradle 进程） | 全绿 | `BUILD FAILED`：仅两例与本次改动无关的预存 Windows 平台失败——`NioReaderIdleWakeupTest.default 500ms selector timeout reduces idle wakeups by at least 20x vs 16ms FAILED`（`16ms 基线在 1100ms 空闲窗口内应产生至少 40 次唤醒，实际=33`）、`AssetDeployerExtractTest.ensureCurrent memoizes immutable asset digest and still rewrites if target changes or disappears FAILED`（`篡改重写时应再打开一次资产流写出文件 expected:<2> but was:<3>`）；`app-client: 458 tests completed, 1 failed`（仅 AssetDeployerExtractTest），`protocol-core: 623 tests completed, 1 failed`（仅 NioReaderIdleWakeupTest）；`CarIpLocatorTest` 全类含目标用例通过 |
| 主工作区未改动基线复跑上述两例 | 同样失败，证明预存 | `BUILD FAILED in 16s`：`:protocol-core:test FAILED` 与 `:app-client:testDebugUnitTest FAILED`，失败签名同上（`$env:TEMP\baseline_unrelated.log`） |

## 5. 偏差

- 本机基线 20/20 未复现 CI 偶发失败：CI 在低核/并行任务竞争下触发；以 CI 同提交红（run 52653408299）与 `Build (Main)` 绿（run 52653408302）作基线，参照 #472/#474 先例。
- 本机 Windows 上六模块测试门禁有两例与本次改动无关的预存失败（`NioReaderIdleWakeupTest` 的 Windows 定时器粒度使 1100ms 内 16ms 周期唤醒仅 33 次 < 40；`AssetDeployerExtractTest` 依赖 `File.renameTo` 覆盖已存在目标，Windows 上返回 false 触发一次额外 `open`，openCount=3 而非 2）；已在主工作区未改动代码复跑同样失败，属平台预存问题，不在本次 scope；CI 为 Linux，预计通过并以 PR 的 CI 结果为准。
- worktree 下 `spotlessCheck` 无法解析 `.git` 文件（`Cannot find git repository in any parent directory`），沿用 #472 先例在主工作区临时拷贝执行后回写并还原。
- 变异红针对同一命中终止逻辑（早期修改前快照，断言与最终测试一致：期望精确序列 `[10.99.99.1, 10.99.99.2]`）；最终代码仅把 `break` 改为 `return@launch`（消除 detekt `LoopWithTooManyJumpStatements`），测试语义不变。

## 6. 结论

pass（测试稳定性修复，待合并后独立回签）：补丁后最终代码目标用例 10/10 绿、`CarIpLocatorTest` 全类 12 tests 0 failures、lint/detekt/spotlessCheck 全绿、变异红签名闭合；本机六模块门禁仅剩两例已证实预存的 Windows 平台失败，其余模块与目标用例通过；CI 最终结果以 PR 门禁与合并后回签为准（复现命令连续 10 次出现 0 次失败为通过）。

## 7. 未覆盖与不确定

- 未在本机复刻 CI 低核 Linux 调度环境，无法验证 CI 侧彻底不再 flake，只能靠确定性门闩逻辑与 CI 实跑验证。
- 未修复两例预存 Windows 平台失败（`NioReaderIdleWakeupTest`、`AssetDeployerExtractTest`），需另开 issue 处理。
- 未做真机验证：改动仅影响 `findCarAdb` /24 扫描内部并发调度（并发窗口仍为 32，结果仍为首个命中 IP）与内部测试注入点，不改变对外协议与 UI。
- 本机 `gradlew.bat` 在失败场景退出码不可靠，判定以控制台 `BUILD SUCCESSFUL/FAILED` 与测试 XML 为准。

## 8. 证据清单

| 项 | 位置 / 说明 |
|---|---|
| CI 基线红 | run 52653408299 job `verify / build-and-test`，`CarIpLocatorTest.kt:335`，458 tests 1 failed（GitHub Actions 日志，未入库） |
| CI 同提交绿 | run 52653408302 job `verify / build-and-test` = success |
| 基线本机循环 | 20 次 `--rerun` 均 `BUILD SUCCESSFUL`（0/20，控制台日志未入库，见 §4） |
| 补丁后 10 次循环 | `new_run_1..10.log` 均 `BUILD SUCCESSFUL`（控制台日志未入库，见 §4） |
| 最终绿色测试快照 | `green-TEST-CarIpLocatorTest.xml`（2093 bytes，SHA256 `F8FE21F92215028E118C2AA691B0370E905B96DAA31B873CB5DD583322E618AF`，`tests=12 failures=0`）；`green-console.log`（32413 bytes，SHA256 `A528D5E618279BB055A0B5779D0068189FA630D823D5E5D36217A9CCC8530FB8`）；原始文件未入库（PIPE-EVID-005） |
| 变异红测试快照 | `mutation-red-TEST-CarIpLocatorTest.xml`（9340 bytes，SHA256 `29B14C25BD2661B9176FC31324F489FF4451D37996AFF1927E5972D72D052024`，1 failed）；`mutation-red-console.log`（32933 bytes，SHA256 `3B7785E97FBD4E91069465B0DE3947F073B3437190121F3714F17416713742FA`）；原始文件未入库（PIPE-EVID-005） |
| 门禁与预存失败日志 | lint+detekt `BUILD SUCCESSFUL in 1m 23s`；spotlessCheck `BUILD SUCCESSFUL in 7s`；六模块 `BUILD FAILED in 49s`（仅两例预存失败）；主工作区基线复跑 `BUILD FAILED in 16s`（同两例；日志未入库，见 §4） |
| 代码改动 | 分支 `test/564-carip-deterministic-cancel`（worktree `.worktrees/wt-564`），修改 `CarIpLocator.kt`、`CarIpLocatorTest.kt`，PR 见本仓库 |
| 证据台账 | `evidence/EVIDENCE.md` 本日 #564 行 |
