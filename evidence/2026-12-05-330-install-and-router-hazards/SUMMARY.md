# 证据 SUMMARY：issue #330 C-5 / C-6 / S-02 安装与路由隐患修复

- 日期：2026-12-05
- 分支：`fix/330-install-and-router-hazards`
- PR：#334（https://github.com/ID-VerNe/dilink-auto-android/pull/334）
- plan 追评：https://github.com/ID-VerNe/dilink-auto-android/issues/330#issuecomment-7437623202

## 1. 环境矩阵

| 项 | 值 |
|---|---|
| 主机 | 本机 Windows 11（PowerShell 7.6.4，非 WSL / 非 bash） |
| 构建 | Gradle wrapper（`gradlew.bat`），与 CI 对齐的最小门禁 |
| 真机 | 无连接的 Android 真机 / 车机；本轮以 Gradle 单测 + `assembleDebug` 为准，未做实车验证 |
| 基线 | `origin/main @ ae7fe34f574071e0c5abca61e4350eda0360c908` |
| 代码提交 | 实现提交 `b46c1d30`（台账 commit 列同此值）；证据文档为紧随其后的第二笔提交 |

## 2. 被测对象

| 编号 | 对象 | 关键文件 |
|---|---|---|
| C-5 | 零版本哨兵：未安装与已装版本显式分离，真实 `0` / `0.0` 不被误判已最新 | `app-client/.../service/CarInstaller.kt`、`CarAppInstaller.kt`、`CarInstallCoordinator.kt` |
| C-6 | 安装状态结构化枚举：协调器产出枚举 + 文案，UI 优先消费枚举，`parse` 仅兜底 | `app-client/.../service/InstallStatus.kt`、`CarInstallCoordinator.kt`、`CarAppInstallHost.kt`、`ConnectionService.kt`、`ui/MainScreen.kt`、`ui/CarSetupInstallSection.kt`、`ui/OnboardingScreen.kt` |
| S-02 | 命令路由 decode 保护：`LAUNCH_APP` / `APP_UNINSTALL` 解码异常不外逃、不产 shell 命令 | `vd-server/.../CarCommandRouter.kt` |

## 3. 方法

1. 从 `origin/main` 开 worktree `.worktrees/wt-330`，先在 base 上按新语义改写 / 增补测试并跑红，留存原始输出。
2. 落地实现后，执行与 CI 对齐的本机门禁：
   ```powershell
   .\gradlew.bat :app-client:assembleDebug :app-client:testDebugUnitTest :vd-server:testDebugUnitTest
   ```
3. 从 `build/test-results/testDebugUnitTest/*.xml` 汇总 tests / failures / errors / skipped。
4. 复核 diff 范围：未新增依赖、未改无关文件、未改资源文案与默认值。

## 4. 期望与实际

| 编号 | 期望 | 实际 |
|---|---|---|
| C-5 | 未安装返回 `null`，不再用魔法串 `"0"`；真实 `versionName=0` / `0.0` 非空并参与首装判定 | 单测：未安装 / 空值 / 无关输出 → `null`；`0`、`0.0` 原样返回；协调器 `null` 走首装，`0` / `0.0` 仍推送覆盖。通过 |
| C-6 | 主路径产出结构化 `InstallStatus` 枚举；本地化文案下卡片仍能显示转圈 / 对勾 / 错误 / 需授权；文案语义不变 | 协调器 / 安装器回调双参 `(InstallStatus, String)`；新增 `installStatusKindFlow`；UI 枚举优先、`parse` 兜底。协调器枚举序列用例（`CONNECTING` / `CHECKING` / `DONE` / `ERROR` / `AUTH_NEEDED`）通过；`parse` 兜底边界用例锁定。通过 |
| S-02 | decode 异常记日志后 return，不外逃读帧线程；恶意 payload 不产生 `am start` / `pm uninstall` | 两个恶意 payload 用例：无异常外逃、`execs` / `execOuts` 无对应 shell 命令。通过 |

测试汇总（`build/test-results` XML）：

| 模块 | tests | failures | errors | skipped |
|---|---|---|---|---|
| app-client | 180 | 0 | 0 | 0 |
| vd-server | 395 | 0 | 0 | 0 |

## 5. 偏差

- 无功能偏差。构建输出中 `CallableReference` / `Consumer` 等 desugaring warning 与 kotlin-stdlib 告警为基线既有，非本次引入。
- 协调器终态回调随后续 5s 清屏刷成 `IDLE/""`，测试断言终态枚举用 `any { it.first == ... }` 而非末位，与既有 `keepStatus` 契约一致。

## 6. 结论

**pass**。三项隐患在本机门禁下均由红转绿，行为路径（首装 / 已最新 / 授权 / 失败 / 不可达）保持不变；待独立评审 Agent 回签与 CI 跑完后再关单。

## 7. 未覆盖与不确定

- 无真机 / 实车连接，未做车机 ADB 安装、状态卡片实机目视确认；UI Compose 层无自动化测试，结构化枚举到卡片图标 / 转圈的映射由代码走查 + 协调器枚举单测间接覆盖。
- 本地化兜底只用中文样例断言 `parse` 落 `IDLE`；法语 / 俄语资源文案未逐条跑解析（主路径不依赖 `parse`，风险有限）。
- CI 流水线结果由独立评审环节验证，本证据不含 CI 截图。
- PD 双模接收端五条待办、PE 历史口径、FL 归类边界均不在本轮范围。

## 8. 证据清单

- plan 评论：https://github.com/ID-VerNe/dilink-auto-android/issues/330#issuecomment-7437623202
- PR：https://github.com/ID-VerNe/dilink-auto-android/pull/334
- app-client 测试报告：`app-client/build/reports/tests/testDebugUnitTest/index.html`
- vd-server 测试报告：`vd-server/build/reports/tests/testDebugUnitTest/index.html`
- 红基线原始输出：worktree 构建日志（base 上 app-client `compileDebugUnitTestKotlin FAILED`；vd-server `34 tests completed, 2 failed`）
- 绿门禁原始输出：`BUILD SUCCESSFUL`，测试计数见 §4 表
- 台账行：`evidence/EVIDENCE.md`（issue #330 / PR #334）
