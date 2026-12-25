# issue #394 自动发版评审非阻塞项（OBS-1~5）修复验证记录（2026-12-25）

## 1. 环境矩阵

| 项 | 值 |
|---|---|
| 主机 | 本机 Windows 11（PowerShell 7.6.4，非 WSL / 非 bash） |
| Python | 3.13.16（`python`，stdlib `unittest`；PyYAML 仅用于 YAML 语法自检） |
| aapt2 | `%LOCALAPPDATA%\Android\Sdk\build-tools\36.0.0\aapt2.exe`（36.0.0），对现存 release APK 实跑 |
| 构建 | Gradle wrapper（`gradlew.bat`）：`:app-client:assembleDebug :app-client:testDebugUnitTest :vd-server:testDebugUnitTest` |
| 基线 | `origin/main @ af16420e1dab454583ade04955ca2342397f2d3c`（PR #397 合并后） |
| worktree | `.worktrees/wt-394`，分支 `chore/394-release-review-followups`（基于 `origin/main`） |
| 代码提交 | `9c232ed0dd0edc8fa393a9ede82271ccba2237dc`（11 文件，+795/-22）；PR #401 |
| 样本口径 | Python 单测 26 例（一次性）；变异红 3 处（每处 1 次，还原后复跑绿）；真实 APK aapt2 正例 2、负例 2；真实 git 区间截断 1 次；`--now` 隔离实跑 1 次。不外推到真实发版 run |

## 2. 被测对象

对应 issue：https://github.com/ID-VerNe/dilink-auto-android/issues/394 （`chore(ci): #390 自动发版评审非阻塞项跟踪`，标签 `sev/P2`、`type/chore`）。

- **OBS-1 产物版本断言**：新增 `scripts/verify_apk_version.py`（`parse_badging` / `find_aapt2` / `dump_badging` / `verify_apk`，CLI 支持 `--badging-file`）；`.github/workflows/build-release.yml` Stage 后新增 `Verify staged APK package and versionName`（`:140`），用 build-tools 内 aapt2 校验 `dist/DiLinkAuto-Phone.apk`（`com.dilinkauto.client`）与 `dist/DiLinkAuto-Car.apk`（`com.dilinkauto.server`）的 `versionName == steps.version.outputs.version`。
- **OBS-2 取消语义文档**：`docs/release.md` §5 新增坑 18（`:157`）、§6 应急表新增「发版 run 被取消」行（`:169`），说明 `cancel-in-progress: false` 下被取消的 pending run 不单独成版，提交随下一次成功发版进入 notes。
- **OBS-3 旧口径 4 处**：`.github/workflows/build.yml:15-17` 注释；`docs/release.md` 坑 8（`:148`）；`gradle.properties:6-9`；根 `build.gradle.kts:41-45` 异常文案。统一为「push `main` 自动发版（#390）；`gradle.properties` 仅本地默认值，CI `-Papp.versionName` 注入」。
- **OBS-4 `--now` 隔离说明**：`scripts/compute_release_version.py` 模块 docstring（`:11`）与 `--now` help（`:53`）注明仅测试隔离、不带 `--fetch` 不读真实 tag；`main(argv=None)` 便于单测（行为不变）。
- **OBS-5 notes 瘦身**：新增 `scripts/release_notes.py`，常量 `MAX_COMMITS=60`（`:26`）、`MAX_NOTES_BYTES=12000`（`:27`）、`FALLBACK_COMMITS=30`（`:28`）；`build-release.yml` `Generate release notes`（`:154`）改调该脚本；`docs/release.md` §4 新增截断说明（`:127`）。

## 3. 方法

1. 先在 issue #394 追 plan 评论（探索结论带 `文件:行号` 证据、方案、明确不做、验证方式、复现命令实跑输出），标签 `st/intake → st/planned → st/active`。
2. `git worktree add .worktrees/wt-394 -b chore/394-release-review-followups origin/main`，逐文件 `git add`（未用 `git add -A`），中文 commit message，末行 `Refs #394`，无 `Co-Authored-By`。
3. Python 脚本与单测：`python -m unittest discover -s scripts/tests -v`；变异红按 PIPE-CI-002 分别改坏 `release_notes` 条数切片、`verify_apk` 版本比较、`compute` 读 tag 条件，取红后自动还原，复跑绿档。
4. 真实二进制/区间验证：用本机 build-tools 36.0.0 的 aapt2 对现存 `v20261225-1924` 两个 release APK 跑正例，并故意传入错误版本/包名取负例；用 `--prev-tag v1.0.3` 对真实 `v1.0.3..HEAD`（221 条非 merge 提交）跑截断；`--now` 不带 `--fetch` 实跑确认不读 git tag。
5. YAML 语法：`python -c "import yaml; yaml.safe_load(...)"` 校验两个 workflow。
6. Gradle 门禁（worktree 内复制被 gitignore 的 `local.properties`）：`.\gradlew.bat :app-client:assembleDebug :app-client:testDebugUnitTest :vd-server:testDebugUnitTest`，汇总 JUnit XML。
7. `pwsh "$env:PIPELINE_HOME\scripts\pipeline-check.ps1" -Repo . -Level L2`（在 worktree 内）。
8. 原始控制台/产物落仓库外 `%TEMP%\mut394\`（PIPE-EVID-005，不入库），§8 记 SHA256。

issue 隐含复现命令（旧口径 grep，plan 评论已贴原始输出）：

```powershell
git grep -n "tag 触发\|唯一来源\|tag 推上去\|--now" -- .github/workflows docs/release.md gradle.properties build.gradle.kts scripts/compute_release_version.py
```

## 4. 期望与实际

| 场景 | 期望 | 实际（原始签名） |
|---|---|---|
| OBS-1 真实 APK 正例（phone/car） | aapt2 解析出正确包名与 `20261225-1924`，exit 0 | `package=com.dilinkauto.client versionName=20261225-1924 versionCode=26122519`、`package=com.dilinkauto.server ...`，两个文件各 197 字节、exit 0 |
| OBS-1 版本不符负例 | 断言失败、exit 1、打印 expected/actual | `versionName 期望 '20261225-2219'，实际 '20261225-1924'`，exit 1（`aapt2-version-bad.txt`） |
| OBS-1 包名不符负例 | 断言失败、exit 1、打印 expected/actual | `package 期望 'com.dilinkauto.client'，实际 'com.dilinkauto.server'`，exit 1（`aapt2-package-bad.txt`） |
| OBS-5 大区间截断 | 仅保留最近 60 条，字节超 12000 再按行丢，结尾给省略计数与 `git log` 指引 | `total=221 bytes=6116`（脚本 stdout），落盘 `notes-real.md` 6183 字节；结尾「其余 161 条提交未展开（区间共 221 条）…`git log v1.0.3..HEAD --no-merges`」 |
| OBS-5 基线体积对照 | 旧内联全量 notes 显著大于截断后 | issue 实测 `gh release view v20261225-1924` 的 `update.json` notes 约 24068 字节；截断输出 6183 字节（仅本次 221 条区间样本，非线上同口径重发） |
| OBS-4 `--now` 隔离 | 不带 `--fetch` 不读真实 tag，仅用 `--existing-tag` 撞号 | `--now 2026-12-25T18:00:00+08:00 --existing-tag v20261225-1800` → `version=20261225-1801`、`tag=v20261225-1801`；变异 M3 证明读 tag 分支被钉住 |
| Python 单测 | 26 例全绿 | `Ran 26 tests in 0.028s — OK`（`green-final.txt`） |
| 变异 M1 截断阈值 | 改坏切片后 `test_count_cap...` 红 | `AssertionError: 61 != 60`，`FAILED (failures=1)`（`red-m1-count.txt`） |
| 变异 M2 版本断言失效 | 改坏比较后 3 个断言用例红 | `AssertionError: ApkMetadataError not raised`，`FAILED (failures=3)`（`red-m2-version.txt`） |
| 变异 M3 `--now` 误读 tag | 条件恒真后隔离用例红 | `AssertionError: 不应读取真实 tag`（mock 抛错），`FAILED (failures=1)`（`red-m3-nowisolation.txt`） |
| 还原后绿档 | 26 例全绿 | `Ran 26 tests ... OK`（`green-final.txt`，769 字节） |
| Gradle 门禁 | 与 CI 对齐任务通过 | `BUILD SUCCESSFUL in 1m 40s`，120 actionable tasks: 120 executed；app-client 36 suites/222 tests/0 failures/0 errors，vd-server 65 suites/430 tests/0 failures/0 errors（合计 101/652） |
| YAML 语法 | 两个 workflow 可被 PyYAML 解析 | `YAML OK`（`yaml-check.txt`，24 字节） |
| pipeline-check L2 | 0 不符合、exit 0 | 见 `pipeline-check.txt`（代码提交后、证据台账前的首次运行）；证据提交后复跑结果以 PR 评论/最终输出为准 |

## 5. 偏差

- 未做真实发版端到端：aapt2 断言步骤与 notes 截断在 `ubuntu-latest` 上的实际执行，需合并后下一次 `Build (Release)` 验证；本机用 build-tools 36.0.0 与现存 release APK 走了同一命令路径与退出码，但 runner 的 `ANDROID_HOME`/build-tools 目录结构与本机可能不同（脚本已做 `ANDROID_HOME` 最高版本 glob 与 `PATH` 回退）。
- `v1.0.3..HEAD` 提交数随 `main` 推进变化：issue 撰写时为 283 条（非 merge，@0e9ec1b7），本机实测 221 条非 merge（另有 merge 提交）；截断逻辑只依赖实时区间，不依赖固定计数。
- 旧注释行号漂移：`.github/workflows/build.yml` 原引用的 `app-client/build.gradle.kts:54` 实际 throw 已在约 `:66`（#396 等改动后漂移）；按 PIPE-IMPL-005 不在本 PR 顺手改无关行号，避免扩大 diff，建议另开文档行号校准 issue。`docs/release.md` 坑 4 等历史锚点同样可能漂移，本轮未逐一核对。
- notes 截断以「UTF-8 字节预算 + 从最旧行丢弃」实现，不做语义摘要；被丢弃提交的完整列表仍可通过结尾的 `git log` 命令与 GitHub Release 页面获取，不删 git 历史、不回溯改写已发布 Release。
- 变异为一次性手工改坏并还原，未做变异测试框架（mutmut 等）；每处变异的红/绿控制台已留档。

## 6. 结论

**pass（本机验证范围）**。OBS-1 由真实 aapt2 正/负例、9 个 `verify_apk_version` 单测与变异 M2 钉住；OBS-5 由真实 221 条区间截断、11 个 `release_notes` 单测与变异 M1 钉住；OBS-4 由 6 个 `compute_release_version` 单测与变异 M3 钉住；OBS-2/OBS-3 为文档/注释/文案订正，逐处 `文件:行号` 可核对。Gradle 652 测试 0 失败、pipeline-check L2 首次运行 0 不符合。PR #401 为行为混合类（新增 CI 门禁与 notes 生成行为），按 PIPE-PR-005 用 `Refs #394`，不自行合并/评审/关单。

## 7. 未覆盖与不确定

- 合并后真实 `Build (Release)` run 上的 aapt2 定位（`$ANDROID_HOME/build-tools/*/aapt2`）、`python3` 可用性与 notes 体积的线上实测，建议在合并后首个发版 run 或独立回签窗口确认；若 runner 无 build-tools 导致 `find_aapt2` 失败，需另开 issue 调整定位（当前失败会显式报 `AAPT2_NOT_FOUND` 并终止，不会静默放行）。
- `update.json.notes` 被手机端展示的实际排版（截断提示行在长文本下的换行/弹窗高度）未在真机 UI 验证；本次只控制字节数与文本结构，未改展示侧。
- OBS-2 并发取消语义仅文档化，未在 CI 上真实制造并发取消 run 验证（`cancel-in-progress: false` 行为由 GitHub Actions 平台保证）。
- 未改 `docs/release.md` 除 OBS-2/OBS-3/OBS-5 外的历史行号锚点（见 §5 偏差）。
- 本 PR 不处理 #399（车机自动推送）及其 worktree/分支/PR，不触碰 #392/#396/#397 已合并 worktree。

## 8. 证据清单

- 代码提交 `9c232ed0dd0edc8fa393a9ede82271ccba2237dc`；PR #401 https://github.com/ID-VerNe/dilink-auto-android/pull/401
- plan 评论：https://github.com/ID-VerNe/dilink-auto-android/issues/394#issuecomment-8068856457
- 原始产物（仓库外 `%TEMP%\mut394\`，SHA256 小写；`.tmp/` 已 gitignore，不入库）：
  - `aapt2-phone-ok.txt`（197 B）— `c305945fc2b083af7df4da1acbca443ab1bd3ca5c387c745459ff56e593cf290`
  - `aapt2-car-ok.txt`（197 B）— `199515b09b8b0230a0b542243f003413ae25fa3b6d50a3d3edb83f7985f93749`
  - `aapt2-version-bad.txt`（219 B）— `749639e4abb00170350b76c35dd7c5b8592ed3ac923a6a03810b4ce8ec6d6a11`
  - `aapt2-package-bad.txt`（231 B）— `641dca80f9a6c62f53d4c996452f717c93b124a7259731f278339446a860240c`
  - `compute-help.txt`（1354 B）— `5234496a67c78149490cc1cbd16c4be7f833debf74de8ea52001413abde73037`
  - `compute-now-isolation.txt`（124 B）— `68fb37a2e3020e30819bb42f1cba245bcf7e767e60841c369e003b1522df0775`
  - `notes-real.md`（6183 B）— `682475c188553a8a50c7f8b580e3f43ad853da08f817c596d56ba634e37e6c80`
  - `notes-run.txt`（84 B）— `d954e5f0692d34e4d0bc3f0c81ec6f28973c61ce971bca56acc604d4c108630a`
  - `red-m1-count.txt`（1408 B）— `24550e195a8fbd5768459a38440c50fcacbadc4e3439967f94732cde64c3b52e`
  - `red-m2-version.txt`（2700 B）— `3262471ef8a1338b9cd94be68a61dea6432f53e6be6aa49cdbb8d17bfac46bd5`
  - `red-m3-nowisolation.txt`（2263 B）— `e0346e75247caaa00c9707da8ce99e85b7466c6b38575831bd8969f228b0d7a4`
  - `green-final.txt`（769 B）— `7c477dc6df764235b81914300e7bac50d731bbab44f80fdfc89372dde1942d10`
  - `gradle-gate.txt`（40886 B）— `afea97d212dbaa4e70364778cbf641360d92b5b82669e3145b8b6c59406826f7`
  - `yaml-check.txt`（24 B）— `b75b2156ab31e90e931223d38c5a4cca602cc28018d4789f7cc664e72a083776`
  - `pipeline-check.txt`（3283 B，证据台账提交前首次 L2 运行）— `465842a5a44696546cef7afcd7c707296041ed625d76779ee0f61e53ff3d66dd`
  - `pipeline-check-final.txt`（3283 B，EVIDENCE/SUMMARY 落盘、PR #401 创建后复跑；WIP-001 active=2、WIP-002 open PR=2，不符合 0、exit 0）— `58ab1ea3ed1f3798a0433e88bf926b596f2e87dc0c06064ced623e9eb5edddaf`
- 证据台账提交 hash 与 CI run URL：见 PR #401 评论与最终回报（台账提交在代码提交之后，其自身 hash 不在本文件内自引用）。
