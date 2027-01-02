# 发布与签名（Release Guide）

> 面向维护者与 Agent。本文记录 DiLink-Auto 的**正式签名**与**发版链路**，以及在这套基建落地过程中踩过的坑。
> 配套：仓库流程见 [AGENTS.md](../AGENTS.md) §3，PR 规范见 [PR_GUIDE.md](./PR_GUIDE.md)。

## 0. 一句话现状

- 发布包由一把**独立的正式 keystore** 签名（证书 `CN=DiLink Auto`），keystore 本体**不入库**，只存在于发布者本机与 GitHub Actions secrets。
- 发版 = 合并到 `main` 后由 `Build (Release)` 自动按 UTC+8 当前时间算出 `YYYYMMDD-HHMM` 版本 → 构建并创建 GitHub Release（资产含 `DiLinkAuto-Phone.apk`、`DiLinkAuto-Car.apk`、`update.json`）；**不再手改版本号、不再人工打 tag**（issue #390）。
- 签名证书变更后，**新旧包不能互相覆盖安装**，必须卸载重装（手机端和车机端都一样）。

## 1. 版本号与 tag 规则

版本号自 issue #224 起改为**日期-时间**格式，不再用 `1.0.3` 这类语义化版本号 —— 日常迭代按天甚至按小时发布，语义化版本的 `+1` 不携带信息。

| 项 | 位置 / 规则 |
|---|---|
| 版本号来源 | 发版时由 `Build (Release)` 按 UTC+8 现算 `YYYYMMDD-HHMM`（`scripts/compute_release_version.py --fetch`，撞已有 tag 自动分钟 +1），通过 `-Papp.versionName` 注入构建；`gradle.properties` 的 `app.versionName` 只作本地默认值。脚本的 `--now` 参数**仅用于测试隔离**：指定 `--now` 且不带 `--fetch` 时既不读本地 git tag 也不 fetch 远端，已存在 tag 仅来自 `--existing-tag`；真实发版必须带 `--fetch`（issue #394 OBS-4） |
| `versionCode` | **由 `app.versionName` 派生**：`20261117-2247` → `26111722`（`YYMMDDHH`）。不要再手填 |
| 正式发版 tag | `vYYYYMMDD-HHMM`（如 `v20261225-1800`），由 `Build (Release)` 在发布时用 `action-gh-release` 创建，不再手推 |
| 预发布 tag | 历史形态 `vX.Y.Z-dev-N`，触发 `Build (Pre-Release)`；日期版本不走这条 |
| 构建版本串 | `BUILD_REVISION` 由 `build.gradle.kts` 用 `git rev-parse --short HEAD` + `git status --porcelain` 计算；工作区**有未跟踪文件**就会带 `-dirty` |

`versionCode` 派生规则在根 `build.gradle.kts` 单点实现，三个模块（`app-client` / `app-server` / `vd-server`）共用同一个 `rootProject.extra`，保证同一次构建里两边版本号绝不漂移。`app.versionName` 不是日期格式时（例如临时回到 `1.0.3` 形态）自动回退读 `app.versionCode`，两者都没有则构建直接失败。

**同一小时内多次构建得到同一个 `versionCode`** —— `pm install -r` 与 Android 都允许同 code 覆盖安装，日常迭代不需要为此等待或手工 bump。

当前已发布版本以 GitHub Releases 最新 tag 为准（`gh release view -R ID-VerNe/dilink-auto-android --json tagName`）；`gradle.properties` 的 `app.versionName` 只作本地默认值，不再随每次发版改动。历史 tag 保持只读 —— **永远不要为了修一个发布包去强推已存在的 tag**，下一次自动发版的时间戳自然会带新改动。

已知例外：`v1.0.1` 的 Release 资产是在正式签名改造**之前**构建的（debug 签名）。它的 tag 不重打，正式签名资产从 `v1.0.2` 起。

## 2. 正式 keystore

| 项 | 值 |
|---|---|
| 本机路径 | `C:\Users\VerNe\.dilink-auto\dilink-auto-release.jks`（**不在仓库内**，已收紧 ACL） |
| 类型 / 别名 | PKCS12 / `dilinkauto` |
| 密钥 | RSA 4096，有效期 9125 天 |
| 证书 DN | `CN=DiLink Auto, OU=ID-VerNe, O=ID-VerNe, L=Shanghai, ST=Shanghai, C=CN` |
| 证书 SHA-256 | `84417b25a0ef960efcaa7e787c4779aa38ff1ffb265c345d95135a540e34f36a` |

> SHA-256 是发布校验的唯一硬标准：Release 资产对不上这个指纹，就当发版失败处理。

### 2.1 生成（换证书时才需要，生成后不可再改）

```powershell
keytool -genkeypair -v `
  -keystore "$env:USERPROFILE\.dilink-auto\dilink-auto-release.jks" `
  -storetype PKCS12 -alias dilinkauto -keyalg RSA -keysize 4096 -validity 9125 `
  -dname "CN=DiLink Auto, OU=ID-VerNe, O=ID-VerNe, L=Shanghai, ST=Shanghai, C=CN"
```

口令自己保管，不要写进任何提交物、issue、PR 或聊天记录。

### 2.2 本机构建时注入

把四个变量写进 `C:\Users\VerNe\.dilink-auto\release-signing.env`（`KEY=VAL` 单行格式），然后 dot-source 注入当前 PowerShell 会话：

```powershell
. $env:USERPROFILE\.dilink-auto\use-signing.ps1
$env:RELEASE_KEYSTORE_PASSWORD; $env:RELEASE_KEY_ALIAS   # 确认已注入
```

变量语义（读自 `app-client/build.gradle.kts:34-92`、`app-server/build.gradle.kts:28-72`）：

| 变量 | 必需 | 说明 |
|---|---|---|
| `RELEASE_KEYSTORE_PASSWORD` | 是 | 缺它且没显式放行 → **配置阶段**抛 `GradleException` |
| `RELEASE_KEY_PASSWORD` | 是 | 同上 |
| `RELEASE_KEYSTORE_FILE` | 否 | 不设时用 `app-client/dilink-auto-release.keystore` 默认相对路径（该文件已不在仓库，CI 必须显式设置） |
| `RELEASE_KEY_ALIAS` | 否 | 默认 `dilinkauto` |
| `ALLOW_DEBUG_SIGNED_RELEASE=1` | 否 | 仅本地应急：显式允许 release 变体用 debug key 签名，**不要**用于任何对外发布的包 |

### 2.3 GitHub Actions secrets

`Build (Release)` / `Build (Pre-Release)` 都需要这四个（大小写严格）：

```
RELEASE_KEYSTORE_BASE64      # jks 单行 base64，解码到 $RUNNER_TEMP
RELEASE_KEYSTORE_PASSWORD
RELEASE_KEY_ALIAS
RELEASE_KEY_PASSWORD
```

`RELEASE_KEYSTORE_BASE64` 生成方式（PowerShell）：

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("$env:USERPROFILE\.dilink-auto\dilink-auto-release.jks")) |
  Set-Content -NoNewline "$env:USERPROFILE\.dilink-auto\keystore.b64" -Encoding ascii

$env:NO_PROXY=""
gh secret set RELEASE_KEYSTORE_BASE64 -R ID-VerNe/dilink-auto-android < "$env:USERPROFILE\.dilink-auto\keystore.b64"
```

## 3. 本地构建与校验

```powershell
. $env:USERPROFILE\.dilink-auto\use-signing.ps1
.\gradlew.bat :app-server:assembleRelease :app-client:assembleRelease
```

校验签名（**每次发版前都跑**）：

```powershell
$sdk = "C:\Users\VerNe\AppData\Local\Android\Sdk\build-tools\36.0.0"
& "$sdk\apksigner.bat" verify --print-certs app-client\build\outputs\apk\release\app-client-release.apk |
  Select-String "certificate DN", "SHA-256"
& "$sdk\apksigner.bat" verify --print-certs app-server\build\outputs\apk\release\app-server-release.apk |
  Select-String "certificate DN", "SHA-256"
```

期望两行都是 `CN=DiLink Auto, …` 与 `84417b25…36a`。

## 4. 发布流程（照抄即可，issue #390 起自动发版）

1. **走 PR 合并到 `main`**（AGENTS.md §3 那五步），CI `Build (Main)` 全绿。不需要改 `gradle.properties` 的 `app.versionName`，也不需要打 tag。
2. **等待 `Build (Release)` 自动串联跑完**：`Build (Main)` 是 `pull_request` 与 `push main` 的唯一验证 workflow；当 `Build (Main)` 在 `main` 分支的 `push` 运行以 `success` 结束后，经 `on.workflow_run` 自动触发 `Build (Release)`（不再在 `push main` 上重复运行 `verify-reusable.yml`，也杜绝 `Build (Main)` 失败却由 `Build (Release)` 发布的问题）。手动 `workflow_dispatch` 仍保留阻塞式 `verify` 前置门禁（workflow 顶层权限为 `contents: read`）：
   - **只读资格评估（`eligibility` job，仅 `workflow_run`）**：仅当 `github.event.workflow_run.event == 'push'` 且 `conclusion == 'success'` 时运行，以 `contents: read` 权限且不注入任何 `RELEASE_*` secret 签出精确的 `github.event.workflow_run.head_sha`，调用 `scripts/check_release_paths.py` 评估 Android 发版路径白名单（仅覆盖 `app-client` / `app-server` / `vd-server` / `protocol` / `protocol-core` 的 `src/main/**`、`src/release/**`、`build.gradle.kts`、`proguard-rules.pro`、根 Gradle 工具链与发版脚本；自动跳过仅改测试、`src/debug/**`、`:app-desktop`、文档或基线文件的提交；新增 Android 发版模块时需同步补充到 `scripts/check_release_paths.py`），输出 `should_release` 与 `commit_sha`。
   - **阻塞式前置门禁（`verify` job，仅 `workflow_dispatch`）**：仅在手动补发时执行，以只读权限（`contents: read`）、不挂载 `environment: release` 且不注入任何 `RELEASE_*` 签名 secret 的方式调用 `.github/workflows/verify-reusable.yml`（与 `Build (Main)` 共用单一事实源），并行执行全部五条校验：`script-lint`（`pre-commit run --all-files --show-diff-on-failure`）、`lint`（`gradle/actions/wrapper-validation` + 四模块 `lintDebug` + 全 6 模块 `detekt` + `spotlessCheck`）、`build-and-test`（`gradle/actions/wrapper-validation` + `python3 -m unittest discover -s scripts/tests -v` + `:app-client:assembleDebug` + 五模块单测）、`script-tests`（离线 mock-adb 与发版脚本冒烟测试）及 `test-desktop`（`windows-latest` 执行 `gradle/actions/wrapper-validation` 与 `:app-desktop:test`）。任一失败都会阻断后续 `build` 与 `publish` job，不创建 GitHub Release，`/releases/latest/download/update.json` 维持上一个已知可用版本。
   - **只读构建与校验（`build` job，`needs: [eligibility, verify]`）**：继承顶层 `contents: read` 权限、**不**挂载 `environment: release`；仅在 `workflow_run` 命中白名单或 `workflow_dispatch` 的 `verify` 通过后运行，显式签出精确的已验证 `commit_sha`（`workflow_run` 为 `head_sha`，`workflow_dispatch` 为 `github.sha`）；开头用 `scripts/compute_release_version.py --fetch` 按 UTC+8 现算 `YYYYMMDD-HHMM`（撞已有 tag 自动分钟 +1），通过 `./.github/actions/setup-android-gradle` 复用 runner 预装 Android SDK（仅补缺 `platforms;android-34` / `build-tools;34.0.0`），解码 keystore 后以 `-Papp.versionName=...` 构建正式包；依次通过签名校验、证书指纹校验、`aapt2` 产物版本断言后，生成截断后的 `release-notes.md` 与 `update.json`，最后将四个产物上传为 workflow artifact（`dilink-auto-release-<version>`）并透传 `commit_sha`。
   - **独立写权限发布（`publish` job，`needs: build`）**：仅在 `build` 通过后执行，单独授予 `contents: write` 权限并挂载 `environment: release`，下载 `build` 上传的产物并用 SHA 固定的 `softprops/action-gh-release` 以 `needs.build.outputs.commit_sha` 作为 `target_commitish` 创建 tag 与 GitHub Release（不触碰源码、Gradle 或 keystore）。`build-pre-release.yml` 同样采用只读 `build`（复用 `./.github/actions/setup-android-gradle`）+ 写权限 `publish` 的拆分结构。
3. **盯流水线**：`gh run list -R ID-VerNe/dilink-auto-android --workflow build-release.yml --limit 3`，`gh run watch <id>` 到 success。
4. **验收资产**：`build` job 内已强制跑三道产物门禁——`Verify embedded car APK signature`（比对内嵌车机包与 release 车机包证书摘要）、`Verify release APK certificate fingerprint`（校验两份正式 APK 指纹逐字匹配 `84417b25…36a`）、`Verify staged APK package and versionName`（`scripts/verify_apk_version.py` 用 `aapt2 dump badging` 断言 `dist/DiLinkAuto-Phone.apk` 为 `com.dilinkauto.client`、`dist/DiLinkAuto-Car.apk` 为 `com.dilinkauto.server` 且 `versionName` 与本次 CI 计算值一致，issue #394 OBS-1）——再生成 `update.json`。可再核对：
   ```powershell
   $env:NO_PROXY=""
   gh release view -R ID-VerNe/dilink-auto-android --json tagName,assets
   ```
   应看到 `DiLinkAuto-Phone.apk`、`DiLinkAuto-Car.apk`、`update.json` 三个资产；人工抽检下载后跑第 3 节的 `apksigner`，指纹必须一致；不一致就删除该 Release 资产，修复后用 `workflow_dispatch` 发新版本。
5. **在 issue 贴证据**：run 链接 + `gh release view` / `update.json` 原始输出。

> **Release notes 截断**（`scripts/release_notes.py`，issue #394 OBS-5）：按上一 tag 取 `<prev_tag>..HEAD`（区间为空或无 tag 时逐级回退到 `HEAD~30..HEAD` / `-30`），默认只展开**最近 60 条**提交，整段 UTF-8 超过 **12000 字节**时再从最旧保留行继续裁剪，被省略条数写入结尾提示（完整列表用提示里的 `git log <range> --no-merges` 查看）。截断只影响 notes 文本与 `update.json.notes` 体积，不删 git 历史、不改 tag；超大区间的历史 Release 不回溯改写，随下一次成功发版自然替换。
>
> **内嵌车机 APK 与车机自动更新**（issue #392 / PR #399）：手机端正式包通过 `embedServerApk` 内嵌同证书的 `app-server-release.apk`。开启手机端 `car_auto_update` 开关（`AppPrefs.CAR_AUTO_UPDATE`，默认**关闭**）后，初始握手阶段（非 `STREAMING`，旋转重握手绝不打断流）若经 `CarAutoUpdatePolicy.decide` 判定车机 `appVersionName` 严格落后于手机端（带 5 分钟冷却与 `CarAppInstallHost.installInFlight` 单飞保护），手机会自动通过 WiFi ADB 推送内嵌车机包并在安装完成后重新连接；因此 `Verify embedded car APK signature` 门禁是保障车机自动更新不因签名不一致被拒装的关键防线。

手动补发（不重打旧 tag，按触发时刻算新版本）：

```powershell
$env:NO_PROXY=""
gh workflow run build-release.yml -R ID-VerNe/dilink-auto-android --ref main
```

## 5. 坑清单（都是实际踩过的）

| # | 坑 | 现象 / 后果 | 处理 |
|---|---|---|---|
| 1 | `runs-on: self-hosted` | 本仓库没有自托管 runner，tag 发布 **永远 queued**，看起来像"发了没反应" | 统一改 `ubuntu-latest`（`build.yml` / `build-release.yml` / `build-pre-release.yml` 三处） |
| 2 | fork 默认不跑 Actions（**历史 / 他仓参考**） | 本仓库已于 2026-11-01 脱离 GitHub fork 网络，此条件不再作用于本仓库；仅保留给仍处在 fork 网络内的拷贝：fork 的 Actions 页没点过 "I understand my workflows… enable them" 时，push/PR **零 check**，`gh pr checks` 输出为空 | owner 在 Actions 页启用；注意 `actions/permissions.enabled=true` ≠ 已启用 |
| 3 | 缺 keystore 就构建 release | 口令缺失时**在配置阶段**抛 `GradleException`，不是打出 unsigned 包 | CI 里 `Decode release keystore` 步骤先落盘并写 `RELEASE_KEYSTORE_FILE`；缺 secret 时该步骤直接 `exit 1` |
| 4 | `RELEASE_*` 齐全时 debug 变体也用正式签名 | `app-client/build.gradle.kts:83-86` 会把 release signingConfig 套到 debug 变体上，**预发布流水线同样需要 keystore** | `build-pre-release.yml` 也要先解码 keystore |
| 5 | 未跟踪文件污染版本串 | `.tmp/`（worktree 目录）未忽略时，`BUILD_REVISION` 恒为 `-dirty` | `/.tmp/` 已进 `.gitignore`；发版前仍要 `git status` 复核 |
| 6 | 签名变更后覆盖安装 | 老包装机 → 新包 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`/签名不一致 | 首次迁移到正式签名时**先卸载旧包**；用户升级说明里要写明 |
| 7 | 车机内嵌 APK 的变体 | 旧行为固定嵌入 `app-server-debug.apk`（audit B-05）；正式签名后手机端手动安装或握手自动更新（`car_auto_update`，issue #392）会推 debug 签名包，与车机上已装的正式签名包冲突 | **已修复（issue #37）**：`embedServerApk` 按客户端变体选 `app-server-release.apk` / `app-server-debug.apk`；`build-release.yml` 的 `Verify embedded car APK signature` 步骤比对两份产物的证书摘要，不一致即失败 |
| 8 | `environment: release` 没有保护规则 | `build-release.yml` 与 `build-pre-release.yml` 均已将 `environment: release` 收敛到独立的 `publish` job（`contents: write`），但 `GET /repos/…/environments` 当前返回 `total_count: 0`，即**没有** required reviewers；issue #390 起 push 到 `main` 通过 `verify` 与 `build` 后即由 `publish` 自动发版 | 想加审批闸门需要手建 environment 并配置 reviewers；不要以为写了 `environment:` 就有闸门 |
| 9 | GitHub 标签过滤器的 `+` 语义 | 分支/标签过滤器里 `+` 表示"前一个字符一次或多次"，`v[0-9]+.[0-9]+.[0-9]+` 才能匹配 `v1.0.2`；它不是正则 | 改 tag 规则时按这个语义写，别用正则直觉 |
| 10 | 历史 tag 的资产不会自动更新 | 改了构建配置后，旧 tag 的 Release 资产仍是旧包 | 用新 tag 发新版本；**不要**删 tag 重推 |
| 11 | PowerShell 读 `local.properties` | `sdk.dir` 值带 `C\:\\…` 转义，直接喂给 `Get-ChildItem -Directory` 会报错 | 脚本里直接用 `C:\Users\VerNe\AppData\Local\Android\Sdk` 硬编码或用 `-LiteralPath` |
| 12 | `gh` 走代理失败 | 本机代理让 `gh` 请求卡住 | 调用前 `$env:NO_PROXY=""` |
| 13 | `Leave fork network` 不可逆（**2026-11-01 历史记录**） | 只能在网页操作，没有 REST API。本仓库 2026-11-01 实测：脱离后 issues / PR / Release / secrets **全部保留**，只是 `parent` 与 fork 标记消失（`gh repo view --json isFork` 变 `false`、`parent` 变 `null`）。本仓库现已脱离，本条仅作历史与他仓参考 | 操作不可逆，脱离前仍建议先导出备份（`gh issue list --json …` + 逐条评论）；备份不要提交进仓库 |
| 14 | 退出 fork 前删本地 remote 不等于脱离（**历史 / 他仓参考**） | `git remote remove upstream` 只影响本地；GitHub 侧 `isFork` 仍为 `true`。本仓库已脱离，此条只对仍在 fork 网络内的仓库成立 | 以 `gh repo view <repo> --json isFork,parent` 为唯一判据 |
| 15 | 日期格式版本号被比较逻辑塌陷 | `compareVersions` 旧实现按 `.` 切段、非数字 coerce 成 0，任意两个 `YYYYMMDD-HHMM` 版本号都判相等 → 车机自更新**永久静默跳过**，UI 还显示「已是最新版本」 | **已修复（issue #224）**：`Versioning.kt` 增加日期格式分支，按 `[YYYYMMDD, HHMM]` 两段比较；`VersioningTest` 有 8 例墓碑 |
| 16 | 日期 tag 匹配不上发布流水线 | `build-release.yml` 原 tag 过滤是 `v[0-9]+.[0-9]+.[0-9]+`，`v20261117-2247` 不触发，push 后毫无反应 | 已由 issue #390 根治：workflow 改为 `push main` 触发、CI 现算版本，不再依赖 tag 过滤器；历史记录保留 |
| 17 | 自动发版与手改版本号冲突 | 旧流程要求先手改 `gradle.properties` 再打 tag；自动发版时 CI 用 `-Papp.versionName` 注入，改文件反而会让本地默认值失真 | 发版不再改 `gradle.properties`；本地临时出包仍可用 `-Papp.versionName=20261225-1800` 覆盖 |
| 18 | 并发排队时被取消的 pending run 不单独成版（issue #394 OBS-2） | `build-release.yml` 的 `concurrency` 为 `cancel-in-progress: false`：同一 group 连续 push 触发多次运行时，GitHub 只保留一个进行中 run 与一个排队 run，更早的 pending run 可能被取消。被取消的 run 不创建 tag/Release、不产生独立版本，但它的提交仍在 `main`，不会丢 | 不需要为被取消的 run 单独补发；下一次成功发版按「上一 tag..HEAD」生成 notes 时会自然包含这些提交。若要让某批提交尽快单独成版，等当前 run 结束后再触发（或用 `workflow_dispatch`），不要重打旧 tag |

## 6. 应急处置

| 情况 | 做法 |
|---|---|
| 自动发版失败 / 需要补发 | 看 `gh run view <id> --log-failed` 定位；修复后 `gh workflow run build-release.yml -R ID-VerNe/dilink-auto-android --ref main` 按触发时刻生成新时间戳版本；**已发布过的 tag 不重打** |
| 同一分钟撞 tag | `compute_release_version.py` 自动把分钟 +1 循环到空闲；不需要手工处理 |
| Release 资产签名不对 | 立即把该 Release 设为 draft / 删除该 Release，查 `Decode release keystore` 与证书指纹门禁，修复后用 `workflow_dispatch` 发新版本 |
| secrets 被清空 | `gh secret list -R ID-VerNe/dilink-auto-android` 复核四项，缺什么补什么（见 2.3） |
| 流水线一直 queued | 先查 `runs-on` 是否又写回 `self-hosted`；再查仓库 Actions 是否被禁用 |
| 用户升级报签名冲突 | 让用户卸载旧版后重装；不要试图"兼容"另一个签名 |
| 发版 run 被取消（canceled）/ 某批提交没单独成版 | `cancel-in-progress: false` 下被取消的通常是排队中的 pending run：它不建 tag、不发 Release，提交仍在 `main` 并会进入下一次成功发版的区间 notes（issue #394 OBS-2）。先 `gh run list --workflow build-release.yml` 确认是否有更晚的成功 run；需要立即补发时等当前 run 结束或手动 `workflow_dispatch`，不要重打旧 tag |
