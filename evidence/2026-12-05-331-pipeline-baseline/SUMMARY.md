## 1. 环境矩阵

| 机型 | 系统版本 | Shell | 连接方式 | 备注 |
|---|---|---|---|---|
| N/A（本机执行） | Windows 11 | PowerShell 7.6.4 | 本机 | 管线静态检查，无 Android 设备 / 实车参与 |

- 规范根目录（PIPELINE_HOME）：`C:\Users\VerNe\Downloads\Documents\编程推进管线`。
- 仓库：`C:\Users\VerNe\Downloads\Documents\dilink-auto-android`，工作分支 `infra/331-pipeline-baseline`（worktree `.worktrees/wt-331`）。

## 2. 被测对象

- 对应 issue：#331（`infra(ci): 基线 pipeline-check 两条既有不符合（manifest spec_version、issue 模板表单）`，状态 open，标签 `sev/P2 / type/infra / st/intake`）。
- 基线基准 commit：`ae7fe34f574071e0c5abca61e4350eda0360c908`（`origin/main`，本地 main 与之一致）。
- 被测行为项：`pipeline-check.ps1 -Level L2` 在修复前后各复跑一次；核对 GOV-003（manifest 版本面）、ISSUE-008（issue 表单 id 与 checkboxes label）两条不符合是否消除。
- 不产 APK、不跑 Android 构建：本单为静态配置对齐，无运行时行为变更。

## 3. 方法

- 复现命令（PowerShell 7，仓库根目录）：

```powershell
pwsh "$env:PIPELINE_HOME\scripts\pipeline-check.ps1" -Repo . -Level L2
```

- 执行顺序：
  1. 主工作区 `main @ ae7fe34f` 复跑基线（红），原始输出落 `baseline-pipeline-check-L2.txt`，控制台记录 `EXIT=1`。
  2. 开 worktree `.worktrees/wt-331`（分支 `infra/331-pipeline-baseline`），改 manifest 版本面、8 份 issue 表单、薄指针版本号。
  3. worktree 内复跑同一命令（绿），原始输出落 `after-fix-pipeline-check-L2.txt`，控制台记录 `EXIT=0`。
- 样本次数：每侧 `n=1`；静态检查不涉及冷启动 / 进程 / 设备，不外推到其它 commit、其它机器或非 Windows 环境。
- 表单逐份核对：修复前后分别用 `Compare-Object` 比对仓库表单与 `$env:PIPELINE_HOME\templates\issue\<name>.yml`；修复后 8 份均 0 行差异（内容逐行一致，行尾保持仓库原有 LF）。

## 4. 期望与实际

### 4.1 修复前（基线，红）

- 期望（issue 症状）：L2 检查存在 2 条不符合。
- 实际原始输出关键行（全文见第 8 节 `baseline-pipeline-check-L2.txt`）：

```text
不符合 | PIPE-GOV-003 | manifest 七键齐全、spec_version 与本规范一致 | ...\.pipeline\manifest.yaml；spec_version=1.1.3（期望 1.2.0）
不符合 | PIPE-ISSUE-008 | ISSUE_TEMPLATE 至少 3 个表单... | ...\.github\ISSUE_TEMPLATE；labels 不合规: bug.yml（id 非 ASCII: 现象）, bug.yml（id 非 ASCII: 证据链）, ...（8 份表单各 7 项）
== 汇总 ==
不符合: 2；符合/跳过见上列明细。
```

- 控制台退出码：`EXIT=1`，与 issue 症状一致。

### 4.2 修复后（绿）

- 期望：`不符合: 0`，退出码 0。
- 实际原始输出关键行（全文见第 8 节 `after-fix-pipeline-check-L2.txt`）：

```text
符合 | PIPE-GOV-003 | manifest 七键齐全且 spec_version 一致 | ...\.pipeline\manifest.yaml
符合 | PIPE-ISSUE-008 | 表单 8 个，labels 均含 type/* 与 st/intake | ...\.github\ISSUE_TEMPLATE
符合 | PIPE-VER-004 | 薄指针不超 20 行 | ...\docs\PIPELINE.md（7 行）
== 汇总 ==
不符合: 0；符合/跳过见上列明细。
```

- 控制台退出码：`EXIT=0`，与期望一致。

## 5. 偏差

- **版本目标取值偏差（已在 plan 评论 #331 显式说明）**：任务书按主控早先基线记为对齐 1.1.6；现场复跑基线显示检查脚本期望 **1.2.0**。证据：
  - `$env:PIPELINE_HOME\scripts\_common.ps1:7`：`$script:PipelineSpecVersion = '1.2.0'`；
  - 基线输出原文：`spec_version=1.1.3（期望 1.2.0）`；
  - 规范库自身 `.pipeline/manifest.yaml` 与 `PIPELINE.md` 头部均为 1.2.0。
  - 规范库在主控跑基线后顺延到 1.2.0；按「修复后必须不符合 0」且「不得调宽检查规则绕过」，manifest 与薄指针版本面对齐到检查脚本期望的 1.2.0。若写 1.1.6，PIPE-GOV-003 仍会判不符合。
- 其余无方法偏差；`±0 n=1`。

## 6. 结论

- **pass**。
- 依据：修复前 L2 检查 2 条不符合（GOV-003、ISSUE-008）/ EXIT=1；修复后同命令 0 条不符合 / EXIT=0。8 份表单与规范模板内容 0 差异；薄指针仍 7 行（≤20），命令保持 `$env:PIPELINE_HOME` 绝对形式。

## 7. 未覆盖与不确定

- 未覆盖运行时代码、Android 构建与实车 / 真机行为；本证据不替代行为类 PR 的真机 A/B/A 样本。
- 基线中「跳过」的 L3 项（分支保护、pre-commit 资产门、周度 worktree prune、月度 audit）不在本单范围，未做核验。
- `PIPE-HO-002 / WIP-001 / WIP-002` 在 worktree 复跑时 `gh` 可用，按真实 open 集合计（handoff 1、active issue 0、open PR 0）判符合；主工作区基线轮这三项按「gh 不可用或未登录」跳过，属脚本口径差异，不影响本单两条不符合的结论。
- `evidence/EVIDENCE.md` 台账本单未改动：避让另一个并行 PR，避免台账行并发冲突；本证据目录单独落档，台账回填由后续流程统一处理。
- 规范 1.2.0 的 subagent 四段式评论标识属后续评审 / 回签评论义务，不在本单静态配置范围。

## 8. 证据清单

| 文件 | SHA256 | 存放位置 |
|---|---|---|
| baseline-pipeline-check-L2.txt（修复前 L2 检查原始输出全文） | `7D046ED8115F4D9D93458D809636F8AA95AB526FB06DEB923C0C3AAEDCB0088E` | 仓内：`evidence/2026-12-05-331-pipeline-baseline/baseline-pipeline-check-L2.txt` |
| after-fix-pipeline-check-L2.txt（修复后 L2 检查原始输出全文） | `C42AC7C3F63ACD1C4624487911BFC739E666BDEA2834B53606420E0A6AD6DA99` | 仓内：`evidence/2026-12-05-331-pipeline-baseline/after-fix-pipeline-check-L2.txt` |
| issue #331 plan 追评（探索结论 / 方案 / 不做范围 / 验证方式） | - | https://github.com/ID-VerNe/dilink-auto-android/issues/331#issuecomment-7437556466 |
