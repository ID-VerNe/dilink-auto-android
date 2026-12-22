# issue #347 PHONE_SCREEN_STATE 编解码与坏帧回调变异红验证记录（2026-12-22）

## 1. 环境矩阵

| 项 | 值 |
|---|---|
| 主机 | 本机 Windows 11（PowerShell 7.6.4，非 WSL / 非 bash） |
| 构建 | Gradle wrapper（`gradlew.bat`），本机单测命令 |
| 真机 | 无连接的 Android 真机 / 车机；本轮为本机变异红记录，未做实车验证 |
| 基线 | `origin/main @ 61686efc20071b4e1a81d02f32a21227252ded96`（PR #361 合并后） |
| worktree | `.worktrees/wt-347`，分支 `test/347-phone-screen-state-mutation` |
| 样本口径 | n=2（协议侧、车机侧各一次轻量变异），单次变异结果不外推到其它机型 / 版本 |

## 2. 被测对象

- 对应 issue：https://github.com/ID-VerNe/dilink-auto-android/issues/347
- 对应 PR：#362（https://github.com/ID-VerNe/dilink-auto-android/pull/362）；证据提交 `430edded`，基线 `origin/main @ 61686efc`。
- 协议侧编解码：
  - `protocol-core/src/main/java/com/dilinkauto/protocol/MessageType.kt:65`：`const val PHONE_SCREEN_STATE: Byte = 0x36`。
  - `protocol-core/src/main/java/com/dilinkauto/protocol/PhoneScreenState.kt:25-32`：`decodeHidden` 要求长度 1、取值仅 0/1，否则抛 `IllegalArgumentException`；`encodeHidden` 0=隐藏、1=显示。
  - 单测：`protocol-core/src/test/java/com/dilinkauto/protocol/PhoneScreenStateTest.kt`（7 用例）。
- 车机侧坏帧回调：
  - `app-server/src/main/java/com/dilinkauto/server/service/CarSessionCoordinator.kt:778-787`：`PHONE_SCREEN_STATE` 分支 try 解码回调，`IllegalArgumentException` 只丢并留痕，不外逃读帧线程。
  - 单测：`app-server/src/test/java/com/dilinkauto/server/service/CarSessionPhoneScreenStateTest.kt`（2 用例）。

## 3. 方法

1. 基于 `origin/main` 建 worktree `.worktrees/wt-347`，先在基线跑复现命令，留存绿色原始输出（`green-baseline.txt`）。
2. 变异 A（协议侧）：`MessageType.kt:65` 字节号 `0x36` → `0x37`，跑 `PhoneScreenStateTest`，留存红色原始输出（`red-mutation-a.txt`）；核对失败用例与断言签名由本次变异触发。
3. 还原变异 A（`git checkout --` 该文件），确认工作区干净。
4. 变异 B（车机侧）：去掉 `CarSessionCoordinator.kt:780-786` 坏帧分支的 try/catch，直接解码回调，跑 `CarSessionPhoneScreenStateTest`，留存红色原始输出（`red-mutation-b.txt`）。
5. 还原变异 B，复跑 issue 复现命令确认回到全绿（`green-after-revert.txt`）。
6. 红 / 绿原始输出落仓库外 `.tmp/issue-347-mutation/`（`.log` 被资产门拒、不入库，PIPE-EVID-005）；本节 §8 记录文件名与 SHA256。
7. 本轮最终 diff 只含证据文件，不含任何实现 / 测试断言改动。

复现命令（issue 原文）：

```powershell
.\gradlew.bat :protocol-core:test --tests "com.dilinkauto.protocol.PhoneScreenStateTest" :app-server:testDebugUnitTest --tests "com.dilinkauto.server.service.CarSessionPhoneScreenStateTest"
```

## 4. 期望与实际

| 变异 | 被覆盖逻辑 | 期望红 | 实际红（原始签名） | 还原绿 |
|---|---|---|---|---|
| A：协议侧字节号 `0x36` → `0x37` | `message id stays in control numbering space` 锁定帧号在控制号段 | 该用例断言失败，expected 0x36 / actual 0x37 | `message id stays in control numbering space: java.lang.AssertionError: expected:<54> but was:<55>`；`7 tests completed, 1 failed`；`BUILD FAILED`（`red-mutation-a.txt`） | 复跑回到 `PhoneScreenStateTest` 7/7，`failures=0 errors=0` |
| B：车机侧去掉坏帧 try/catch | `malformed phone screen state frames are dropped without callback or crash` 锁定坏帧只丢不崩、不回调 | 坏帧 `IllegalArgumentException` 外逃，该用例失败 | `malformed phone screen state frames are dropped without callback or crash FAILED`；`java.lang.reflect.InvocationTargetException`，`Caused by: java.lang.IllegalArgumentException`；`2 tests completed, 1 failed`；`BUILD FAILED`（`red-mutation-b.txt`） | 复跑回到 `CarSessionPhoneScreenStateTest` 2/2，`failures=0 errors=0` |

基线与还原后测试汇总（`build/test-results` XML）：

| 模块 | tests | failures | errors | skipped |
|---|---|---|---|---|
| protocol-core `PhoneScreenStateTest` | 7 | 0 | 0 | 0 |
| app-server `CarSessionPhoneScreenStateTest` | 2 | 0 | 0 | 0 |

基线绿色结论行：`BUILD SUCCESSFUL in 1m 20s`（44 actionable tasks）；还原后绿色结论行：`BUILD SUCCESSFUL in 11s`（44 actionable tasks，10 executed / 34 up-to-date）。

## 5. 偏差

- 无功能偏差：本轮不修改任何实现与断言，变异改动仅在本机 worktree 临时存在并已全部还原；`git status --porcelain` 无本 issue 引入的未跟踪 / 未提交改动。
- 样本数 n=2（协议侧、车机侧各一次变异），不把单次变异结果外推到其它协议帧、机型或版本；本条不新增时延 / P50 / P95 等统计值。
- 变异 A 只改帧号字面量，未放宽 `decodeHidden` 校验；变异 B 只去掉坏帧异常捕获，未改合法帧回调路径。两处红色失败签名均与被覆盖逻辑对应，未发现既有失败混入。

## 6. 结论

**pass**。`PHONE_SCREEN_STATE` 编解码与车机坏帧回调测试具备变异敏感性：改坏帧号协议用例即红、去掉坏帧保护车机用例即红，还原后全绿，断言有效性被钉住（PIPE-CI-002 / PIPE-CI-012）。待独立评审 Agent 回签与 PR CI 跑完后再关单。

## 7. 未覆盖与不确定

- 未做真机 / 实车验证：本轮为本机变异红记录；行为有效性沿用 #338 / #345 既有真机证据。
- 未对 `encodeHidden` 编码路径、车机合法帧回调顺序做变异；未变异其它协议帧的编解码与坏帧处理。
- `protocol-core` 与 `app-server` 测试不在 `.github/workflows/build.yml` 门禁内（该 job 只跑 `:app-client:assembleDebug :app-client:testDebugUnitTest :vd-server:testDebugUnitTest`），变异红在本机留痕，未在 GitHub CI 取红 run；结构性编译失败不属于本条要补的变异红。
- 本证据不含 CI 截图；CI 结果由独立评审环节验证。

## 8. 证据清单

- plan 评论：https://github.com/ID-VerNe/dilink-auto-android/issues/347#issuecomment-7936873810
- PR：#362（https://github.com/ID-VerNe/dilink-auto-android/pull/362）
- 原始日志（仓库外 `.tmp/issue-347-mutation/`，SHA256 小写）：
  - `green-baseline.txt` — `af15b468d651671f8efd79a14288ffa47d57e4925a25ef2be0b84eeeacd6eca6`（基线绿）
  - `red-mutation-a.txt` — `923db5630c58de9c35de58f95ff1de031d48a58e13b823f97f00b76e4a7c990c`（变异 A 红）
  - `red-mutation-b.txt` — `c992900cda30fde18f7e1c7c7eb2352254ba9796717b550d5fc3111709dac3da`（变异 B 红）
  - `green-after-revert.txt` — `4a7bf8272783c597d09b0ba6e43f3dd8efccfc33d7f96e533d6c210441ec6b6c`（还原绿）
- 测试报告：`protocol-core/build/reports/tests/test/index.html`、`app-server/build/reports/tests/testDebugUnitTest/index.html`
- 台账行：`evidence/EVIDENCE.md`（issue #347 / PR #362）
