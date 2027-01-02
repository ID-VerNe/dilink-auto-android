# DiLink-Auto AI Agent 协作与开发指南（AGENTS.md）

本文件面向进入本仓库的 AI Agent 与协同开发者，规定**仓库改动流程**与**硬性约束**。

配套文档：

- 怎么发 issue：[docs/ISSUE_GUIDE.md](docs/ISSUE_GUIDE.md)
- 怎么开 PR：[docs/PR_GUIDE.md](docs/PR_GUIDE.md)
- 怎么发版、签名怎么配：[docs/release.md](docs/release.md)

面向使用者的说明在 [README.md](README.md)；架构、协议、车机端、桌面端的实现细节在 `docs/`。

## 0. 硬性约束（违反即不合格）

- 沟通、代码注释、README、文档一律用中文。
- 运行环境是 **Windows + PowerShell**：不要给 Linux 命令，不要用 cmd 语法。
- Python 命令必须从 `.vnev` 激活虚拟环境后再运行。
- Node 包管理用 **pnpm**。
- 本项目**禁止 Tailwind CSS v4**，必须使用 v3.x 及其配套 PostCSS 配置。
- VD 部署必须 `background = false`（见 `VdServerDeployer`）；启动引擎用 `exec app_process` 保持 shell 流附加，不要用 `&` 后台化。
- 视频发送顺序必须由单线程派发器保证：**入队顺序 = 调用顺序**。
- 不提交真实域名、车牌、群号等隐私信息；提交前自查。
- **正式签名 keystore 与口令绝不入库**：keystore 只在发布者本机与 GitHub Actions secrets，仓库里只允许出现变量名与路径模板。
- **对外发布的包必须是正式签名**：`ALLOW_DEBUG_SIGNED_RELEASE=1` 只用于本地应急，任何 Release 资产都要用 `apksigner verify --print-certs` 校验证书指纹。
- **发版由 `main` 推送自动触发**（`Build (Release)`，issue #390）：版本号由 CI 按 UTC+8 现算并通过 `-Papp.versionName` 注入，**不要再手改 `gradle.properties` 的 `app.versionName`，也不要手工打 tag**；本地临时出包可用 `-Papp.versionName=...` 覆盖（不写回文件）。
- **已发布的 tag 不重打、不强推**；修问题用新版本号发新 tag。

## 1. 仓库结构（改代码前先定位）

| 模块 | 职责 |
|---|---|
| `:protocol-core` | 协议帧、编解码、连接/NIO 读写、黑屏检测等共享层 |
| `:protocol` | ADB、Android hooks 等平台适配 |
| `:vd-server` | 手机端 shell 进程：EGL + GLES2 + MediaCodec 编码管线、虚拟显示、触摸注入 |
| `:app-client` | 手机端 App：部署引擎、会话编排、设置与 UI |
| `:app-server` | 车机端 App：解码器、镜像界面、连接状态机 |
| `:app-desktop` | Windows 桌面接收端（JavaCV/FFmpeg） |

### 1.1 安全与架构硬不变量（改相关路径前必读）

- **`vd-server.jar` 私有暂存与 SHA-256 校验（#407 / #420 / #470 / #471）**：可执行字节码固定位于 shell 私有目录 `VdDeploy.JAR_PATH`（`/data/local/tmp/dilink-auto/vd-server.jar`，与共享目录 `/sdcard/DiLinkAuto` 的日志/哨兵隔离）；`VdDeploy.isValidJarPath` / `sanitizeJarPath` / `requireValidJarPath` 明确拒绝 `/sdcard/`、目录穿越（`..`）与子目录。部署侧（手机 `ShizukuVdDeployer`、车机 `VdServerDeployer` + `VdJarStaging`、桌面 `AdbDeployer`）通过 `VdDeploy.stageJarFromStdinCommand` 经 stdin 写入并以 `VdDeploy.verifyJarSha256Command` 做 fail-closed SHA-256 校验；无 Shizuku 时车机端由内嵌 assets 经 ADB stdin 暂存到手机（#470 / #471）。
- **每会话认证与 `CAR_HOST` 绑定（#414 / #430）**：`VdSessionAuth` 为视频（9638）/ 输入（9639）/ 音频（9640）以及回环生命周期通道（`127.0.0.1:19647`）强制 256-bit 每会话随机密钥（经环境变量 `DILINK_AUTH_TOKEN` 传入 `vd-server`，不进 `app_process` argv、不落 `/sdcard/`、不入日志），握手使用 `"DLA1"` 魔数与常量时间 `MessageDigest.isEqual`，未配置合法密钥一律 fail-closed 拒连；`PortAcceptor.acceptCarChannel` 同时锁定 `CAR_HOST` 对端 IP；`CarCommandRouter` 强制应用白名单校验与卸载中继。
- **ADB 密钥仅限应用私有存储（#413）**：`UsbAdbKeyStore` 仅在应用私有目录（优先 `filesDir`，不可写时降级 `externalFilesDir` 并告警）读写并强制 owner-only 权限，绝不从 `/sdcard/DiLinkAuto/` 读取或迁移私钥。
- **包名校验与图标缓存隔离（#409）**：协议层 `requirePackageName` 在 `CarAppListReceiver`、`AppIconCache`、`DesktopConnectionService` 强制校验合法 Android 包名，防止路径穿越（CWE-22）。
- **AndroidX Compat 迁移规范（#462 / #466 / #468）**：版本号查询统一走 `PackageInfoCompat.getLongVersionCode`（`AppVersion` / `HandshakeFactory`）；NSD 与 DHCP/LinkProperties 就地迁移至非废弃 API（`Discovery` / `WifiGatewayProbe` / `CarIpLocator`）；`Intent`、广播接收器与系统栏/返回键统一使用 `IntentCompat`、`ContextCompat.registerReceiver`、`WindowInsetsControllerCompat` / `OnBackPressedCallback`。

## 2. 证据与验证纪律

- **无证据不修复**：每条判断都要有 `文件:行号` 或可复现命令 + 原始输出。没有证据的 finding 视为虚构。
- **完成声明以磁盘为准**：`git status`、文件是否存在、构建/单测原始输出，三者对得上才算完成，不采信"我改好了"。
- **修红门禁先做基线**：同一检查在未打补丁的 base 上必须先红，且红的签名与 issue 症状一致；只有"打补丁后绿"属于假绿，不予合并。
- **实车问题先取现场日志**：没有 `adb` 设备或车机诊断日志时，不要靠猜下结论，按 `docs/ISSUE_GUIDE.md` 贴 `needs-repro` 或写明不可复现的原因。

## 3. 仓库改动流程（issue → plan → worktree → PR → 对账/回签）

所有仓库改动（代码、文档、配置、脚本）按五步走，缺一步即不合规：

1. **先发 issue**：按 [docs/ISSUE_GUIDE.md](docs/ISSUE_GUIDE.md) 立单，正文四要素（现象 / 证据链 / 影响面 / 修复候选）齐全。issue 是派活与验收的唯一依据；行为类 issue 必须带**一条可直接粘贴进 PowerShell 的复现命令**，给不出就贴 `needs-repro`。
2. **写 plan 追评到 issue 下面**：探索结论（带 `文件:行号` 证据）+ 方案 + 明确不做 + 验证方式，并包含一行「用 issue 的复现命令复现：成功 / 失败（贴原始输出）」。复现失败说明 issue 与现状不符，退回发现者补充，不进实施。
3. **开 worktree 改代码**：`git worktree add .worktrees/wt-<issue> -b <type>/<issue>-<slug> main`，不在主工作区切分支；分支、PR 标题、commit message 三处都带 issue 号。
4. **开 PR**：按 [docs/PR_GUIDE.md](docs/PR_GUIDE.md)，正文分段齐全。**CI 全绿 + 无冲突才合并**。行为类 PR 用 `Refs #NN`，纯文档/纯重构才用 `Closes #NN`。
5. **合并后对账与回签**：修复者先逐项核对「自述 vs 实际」，并给行为类 issue 贴 `needs-live-verify`；再由发现者或全新上下文的验证 agent 按 `docs/PR_GUIDE.md` 的回签模板复跑复现命令，**回签通过才关 issue**（修复者不能给自己回签）。欠账转新 issue。
   - **角色单位是 Agent，不是 GitHub 账号**：PR 作者 Agent 与 issue 作者/回签 Agent 必须是不同 Agent；同一 GitHub 账号（如 `ID-VerNe`）可以代表不同 Agent 的不同轮次，不构成自签，也不要求另建 reviewer 账号。评审记录应写清「哪个 Agent / 哪个会话」，而不是以账号是否相同判定独立性。

## 4. 构建与验证（PowerShell）

```powershell
# 代码格式自动修复（Spotless + ktlint，仅处理相对 origin/main 变更的 Kotlin 文件）
.\gradlew.bat spotlessApply

# 与 CI 对齐的完整六模块门禁（五模块 Linux/Android + 桌面端 Windows）
.\gradlew.bat :app-client:assembleDebug :app-client:testDebugUnitTest :vd-server:testDebugUnitTest :app-server:testDebugUnitTest :protocol-core:test :protocol:testDebugUnitTest :app-desktop:test

# 与 CI lint job 对齐（四模块 Android Lint + 全 6 模块 Detekt + Spotless ktlint）
.\gradlew.bat :app-client:lintDebug :app-server:lintDebug :vd-server:lintDebug :protocol:lintDebug detekt spotlessCheck

# 与 CI script-tests 对齐的离线脚本与发版 Python 检查（需已激活含 Pillow 的 .vnev，PowerShell 中调用 Git Bash）
bash scripts/lib/mock-adb/run-mock-test.sh --offline-only
python scripts/test_release_scripts.py -v

# 校验 Gradle Wrapper（gradle-wrapper.properties 已配置 distributionSha256Sum）
.\gradlew.bat --version

# 仅跑单个模块单测时可按需裁剪（如开发期快速回归）
.\gradlew.bat :protocol-core:test :app-desktop:test
```

`.github/workflows/build.yml` 在 push 与 PR 上通过共享只读门禁 `.github/workflows/verify-reusable.yml` 并行运行五条校验并由 `ci-gate`（#405）汇总最终状态（PR 推送新提交会自动取消同一 PR 的旧运行，`push main` 不取消）：`script-lint`（`pre-commit run --all-files --show-diff-on-failure`，统一执行 `.pre-commit-config.yaml` 全部 6 个钩子：`check-yaml` / `check-json` / `end-of-file-fixer` / `detect-private-key` / `ruff-check` / `shellcheck`）、`lint`（`gradle/actions/wrapper-validation` 校验 `gradle-wrapper.jar` + 四模块 Android Lint `:app-client:lintDebug :app-server:lintDebug :vd-server:lintDebug :protocol:lintDebug` + 全 6 模块 Detekt + Spotless ktlint；`:app-client` 与 `:app-server` 已将 `UnusedResources` 设为 `error`（#465，`app-client/build.gradle.kts:126`、`app-server/build.gradle.kts:129`），`:app-server`/`:vd-server` 存量基线锁定，Detekt 基线按模块锁定，Spotless `ratchetFrom("origin/main")` 且 checkout `fetch-depth: 0`；失败时上传 `verify-lint-reports` 产物）、`build-and-test`（`gradle/actions/wrapper-validation` + 发版脚本 `unittest` + `:app-client:assembleDebug :app-client:testDebugUnitTest :vd-server:testDebugUnitTest :app-server:testDebugUnitTest :protocol-core:test :protocol:testDebugUnitTest`，`:vd-server` 承载 BuildRevisionNotInlinedTest，issue #178；失败时上传 `verify-android-test-reports` 产物）、`script-tests`（#404，`bash scripts/lib/mock-adb/run-mock-test.sh --offline-only` + `python scripts/test_release_scripts.py -v`）、`test-desktop`（#444，`windows-latest` 执行 `gradle/actions/wrapper-validation` 与 `:app-desktop:test`；失败时上传 `verify-desktop-test-reports` 产物）。`:app-client` 与 `:app-server` 的 Robolectric 4.11.1 单测运行在离线模式（`robolectric.offline=true` + `robolectric.dependency.dir`），通过 Gradle `robolectricSdk29` / `robolectricSdk33` / `robolectricSdk34` 配置解析并按 `gradle/verification-metadata.xml` SHA-256 校验 SDK 29 / SDK 33 / SDK 34（`compileSdk` 资源加载所需）的 `org.robolectric:android-all-instrumented` JAR，零运行期外网下载；若后续单测新增 `@Config(sdk = ...)` 目标版本，须同步补充对应的 `android-all-instrumented` 依赖坐标并更新 `gradle/verification-metadata.xml`。`gradle/wrapper/gradle-wrapper.properties` 已配置 `distributionSha256Sum` 校验 `gradle-8.7-bin.zip`；所有 Android workflow 统一复用 `.github/actions/setup-android-gradle`（复用 runner 预装 Android SDK，Gradle 启用 caching/parallel，#410）。`.github/workflows/build-release.yml` 在 `Build (Main)` 于 `main` 分支 `push` 校验通过后经 `workflow_run` 自动串联触发，先由只读 `eligibility` job（`scripts/check_release_paths.py`）对已验证的 `head_sha` 评估发版路径白名单再进入 `build` / `publish`（不再重复跑 `verify`）；手动 `workflow_dispatch` 仍保留阻塞式 `verify` job（复用 `.github/workflows/verify-reusable.yml`，#406），保证任何未通过主 CI 的提交均无法进入 `build` / `publish`。PR 的「测试」段必须贴原始输出（不是「已通过」）。

### 4.1 本地脚本门禁与 pre-commit（PowerShell）

仓库根目录已提供固定版本的 `.pre-commit-config.yaml` 与 `ruff.toml`，CI 的 `script-lint` 直接执行 `pre-commit run --all-files --show-diff-on-failure`（覆盖 `check-yaml` / `check-json` / `end-of-file-fixer` / `detect-private-key` / `ruff-check` / `shellcheck`）。首次协作或新环境初始化时，在 PowerShell 中激活 `.vnev` 后安装钩子并运行本地检查：

```powershell
# 1. 激活虚拟环境并安装固定版本 pre-commit
.\.vnev\Scripts\Activate.ps1
python -m pip install pre-commit==4.7.0

# 2. 安装 Git pre-commit 钩子
pre-commit install

# 3. 与 CI script-lint 完全对齐的单条本地校验命令
pre-commit run --all-files --show-diff-on-failure
```

## 5. 现场取证

- 手机引擎日志：`adb pull /sdcard/DiLinkAuto/vd-server.log`。重点看 `Pipeline:` 行里的 `tex= / cb= / swapFails=` 与是否出现 `Write timed out`。
- 车机日志：release 构建下诊断日志默认关闭（`CarLogWriter.setEnabled(BuildConfig.DEBUG)`），需先在设置里打开；重点看 `[VideoDecoder]` 的 `Fed ... drops= inputFails= queue=` 与 `Rendered` 计数。
- 桌面端日志：`%APPDATA%\DiLinkAuto\desktop.log`，每秒一行 `decoded fps / total / rebuilds / recv / cfg / hw`。
- 日志与截图属于证据，不要修改原文后贴出；长日志截取关键行并标注文件路径。

### 5.1 真机实测收尾（2026-12-25 Redmi 事故后新增）

- **手机实测结束必须恢复设备原状**：不仅 `adb shell svc power stayon false` 并关屏，测试期间改过的系统设置（息屏超时、锁屏开关、开发者选项等）也必须改回原值，绝不允许留下「永不熄屏 / 禁用锁屏 / 直接进入系统」。
- **改前先快照**：执行前先记录原值，例如 `adb shell settings get system screen_off_timeout`（并留一份到设备 `/sdcard/DiLinkAuto/screen-timeout.snapshot` 便于回滚）、`adb shell locksettings get-disabled`。
- **收尾验收（逐条核对）**：
  - `settings get system screen_off_timeout` 为正常值（本机 Redmi 原值 `120000`），不得为 `2147483647`；
  - `settings get global stay_on_while_plugged_in` 为 `0`；
  - `locksettings get-disabled` 为 `false`，`settings get secure lockscreen.disabled` 为 `0`；
  - `dumpsys power | grep -E 'mWakefulness=|mStayOn='` 显示 `mStayOn=false`，实测结束应处于 `Asleep`。
- **HyperOS 坑与恢复手法**（Redmi / Android 14 实测）：HyperOS 会拦截 `adb shell settings put`（`SecurityException: com.android.shell was not granted WRITE_SETTINGS`），同时 `adb shell input tap` / `uiautomator2` 注入会被 `INJECT_EVENTS` 拒绝。恢复系统设置可临时放行 shell 的 appop：
  ```powershell
  adb -s <serial> shell appops set com.android.shell WRITE_SETTINGS allow
  adb -s <serial> shell settings put system screen_off_timeout 120000
  adb -s <serial> shell locksettings set-disabled false
  adb -s <serial> shell appops set com.android.shell WRITE_SETTINGS default   # 改完立刻还原
  ```
  若确实需要模拟点击，须先在开发者选项打开「USB 调试（安全设置）」；不要为了图省事长期放行 appop 或禁用锁屏。

## 6. 文档与计划目录

| 目录 | 用途 |
|---|---|
| `docs/` | 面向使用者与后续维护者的架构/协议/端侧文档、流程指引 |
| `.plan/` | 内部方案、审计报告、实施计划（结论落定后回填 `docs/`） |
| `.handoffs/` | 会话交接记录 |
| `.agents/teamwork/` | 多 Agent 协作的派工、简报与交接记录 |

新增方案优先写 `.plan/`，稳定结论回填 `docs/`；不要把过程性讨论写进 issue 长文。

> 已接入《编程推进管线》（`.pipeline/manifest.yaml`）：切点之后新开的 issue 按 `docs/PIPELINE.md` 指针执行；新 plan 写 issue 评论（PIPE-PLAN-002），新 handoff 开 handoff issue（PIPE-HO-007）；`.plan/` 与 `.handoffs/` 只保留历史，不再新增。

## 7. 发布与签名（详见 [docs/release.md](docs/release.md)）

### 7.1 硬事实

| 项 | 值 / 规则 |
|---|---|
| 版本号来源 | 发版时 CI 按 UTC+8 现算 `YYYYMMDD-HHMM`（`scripts/compute_release_version.py`，撞已有 tag 自动分钟 +1），通过 `-Papp.versionName` 注入构建；`gradle.properties` 的 `app.versionName` 只作本地默认值；`versionCode` 由它派生（`YYMMDDHH`），不再手填（issue #224 / #390） |
| 正式签名证书 | `CN=DiLink Auto`，SHA-256 `84417b25a0ef960efcaa7e787c4779aa38ff1ffb265c345d95135a540e34f36a` |
| keystore 位置 | 发布者本机 `%USERPROFILE%\.dilink-auto\dilink-auto-release.jks`；CI 走 `RELEASE_KEYSTORE_BASE64` secret 解码到 `$RUNNER_TEMP` |
| 环境变量 | `RELEASE_KEYSTORE_PASSWORD` / `RELEASE_KEY_PASSWORD` 必需，`RELEASE_KEYSTORE_FILE` / `RELEASE_KEY_ALIAS` 可选 |
| 触发条件 | `Build (Main)` 在 `push main` 校验成功后经 `workflow_run` 触发 `Build (Release)`，由只读 `eligibility` job（`scripts/check_release_paths.py`）对已验证的 `head_sha` 评估 Android 发版路径白名单（`app-client` / `app-server` / `vd-server` / `protocol` / `protocol-core` 的 `src/main/**`、`src/release/**`、`build.gradle.kts`、`proguard-rules.pro`，根 Gradle 文件与发版脚本；排除测试、debug 源码、`:app-desktop`、文档与基线），命中后跳过重复 `verify` 直接构建并创建 `vYYYYMMDD-HHMM` tag + GitHub Release（含 `update.json`）；新增 Android 发版模块时需同步更新 `scripts/check_release_paths.py` 白名单；`workflow_dispatch` 可随时手动补发（保留阻塞 `verify`）；历史 `vX.Y.Z-dev-N` → `Build (Pre-Release)` |
| runner | 两条发布流水线都是 `ubuntu-latest`；本仓库**没有** self-hosted runner |

### 7.2 发布步骤（PowerShell）

```powershell
# 1. PR 合并到 main 后自动触发 Build (Release)，无需改 gradle.properties、无需打 tag
# 2. 盯流水线
gh run list -R ID-VerNe/dilink-auto-android --workflow build-release.yml --limit 3
# 3. 看新 Release 的三个资产：两个 APK + update.json
gh release view -R ID-VerNe/dilink-auto-android --json tagName,assets
# 4. 需要手动补发时（按触发时刻算新版本，不重打旧 tag）
gh workflow run build-release.yml -R ID-VerNe/dilink-auto-android --ref main
```

### 7.3 不能忘的坑（完整版见 `docs/release.md` §5）

- 缺 keystore 时 release 变体在**配置阶段**直接失败（`app-client/build.gradle.kts:54`），不是产出 unsigned 包。
- `RELEASE_*` 齐全时 debug 变体也会套正式签名（`app-client/build.gradle.kts:83-86`），预发布流水线同样要 keystore。
- `.tmp/` 等未跟踪目录会让 `BUILD_REVISION`（`build.gradle.kts:14-23`）带 `-dirty`；`/.tmp/` 已在 `.gitignore`。
- 正式签名上线后**旧包不能覆盖安装**，手机与车机都要先卸载。
- `app-client` 的 `embedServerApk` 现在按客户端变体内嵌车机包（issue #37）：release 客户端内嵌正式签名车机包，debug 客户端内嵌 debug 包；`build-release.yml` 有证书摘要比对门禁，别把这条门禁删了。
- `:vd-server:packageVdServerJar` 是 `vd-server.jar` 的单一打包来源（同时依赖 `:protocol:bundleLibRuntimeToJarDebug` 与 `:protocol-core:jar`，固定 ZipEntry 时间戳保证可复现），release-only 构建里否则会因找不到 protocol 的 debug `classes.jar` 而 D8 失败；`app-client:buildVdServer` 与 `app-server:buildVdServerJar` 只负责把该产物复制到各自 `src/main/assets/vd-server.jar`（app-server 挂在 `preBuild`，供无 Shizuku 时经 ADB stdin 暂存到手机，issue #470）。
- `environment: release` 当前**没有**人工审批保护规则（`/environments` 返回 `total_count: 0`），但 `build-release.yml` 已按只读前置门禁 → 只读签名构建 → 写权限发布分段（#402 / #406）：自动发版由 `Build (Main)` 在 `push main` 完整通过 `verify-reusable.yml` 后经 `workflow_run` 触发，先跑只读 `eligibility` job（无 `RELEASE_*` secret，校验 `head_sha` 变更是否命中发版白名单），手动 `workflow_dispatch` 则先跑阻塞 `verify` job（复用 `verify-reusable.yml`）；随后 `build` job（无 `contents: write` 权限、不挂载 `environment: release`）签出精确的已验证 `commit_sha`、解码 keystore、签名构建并校验证书指纹与 APK 版本号；最后 `publish` job（唯一挂载 `environment: release` 与 `contents: write`）以同一 `commit_sha` 作为 `target_commitish` 发布 GitHub Release。前置校验与 `build` 通过后会自动发版，别以为有人工审批闸门。
- workflow 已改为 `push main` 触发、CI 现算版本（issue #390），不再用 tag 过滤器；`workflow_dispatch` 可手动补发。
- `Leave fork network` 不可逆且无 API；本仓库 2026-11-01 实测脱离后 issues / PR / Release / secrets 均保留（只是 `parent` 变 `null`），但操作前仍建议导出备份。

<!-- pipeline:begin -->
规范等级: L2
PIPELINE_HOME: 需先在 PowerShell 设置 `$env:PIPELINE_HOME`（指向本机《编程推进管线》目录）
检查命令: pwsh "$env:PIPELINE_HOME\scripts\pipeline-check.ps1" -Repo . -Level L2
三条红线: 先开 issue 再动手（PIPE-ISSUE-001）；一个 PR 必须有一个不同会话的 Reviewer 书面 approve（PIPE-ROLE-003）；回签通过才能关单（PIPE-MERGE-005）。
<!-- pipeline:end -->
