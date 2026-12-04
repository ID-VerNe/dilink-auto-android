## 1. 环境矩阵

| 机型 | 系统版本 | 固件 | 连接方式 | 备注 |
|---|---|---|---|---|
| N/A（本机执行） | Windows 11 | PowerShell 7.6.4 | 本机 | 管线静态检查，无 Android 设备参与 |

## 2. 被测对象

- 被测 commit：`a2c243d28614b961db7069816f4fdc26fc975f48`（`main`，L1 接入合并提交）。
- 对应 issue / PR：issue #308（L1 接入）/ PR #309（squash 合并）。
- 构建 profile：`ci`（命令行静态检查，不产 APK）。
- 被测行为项：`pipeline-check.ps1 -Level L1` 在合并后的 `main` 上复跑，核对 L1 全部 16 条检查输出（7 条符合、9 条跳过；跳过项含 EVID/FLAG/CI/HO/WIP 等 L1 不要求项）。

## 3. 方法

- 复现命令（PowerShell 7，工作目录为目标仓库根）：

```powershell
pwsh "C:\Users\VerNe\Downloads\Documents\编程推进管线\scripts\pipeline-check.ps1" -Repo "C:\Users\VerNe\Downloads\Documents\dilink-auto-android" -Level L1
```

- 执行顺序：`git fetch origin main` → 在 `main @ a2c243d2` 直接复跑（合并后主工作区已 ff 到该提交，无 checkout）→ 记录退出码。
- 样本次数：`n=1`；无冷启动概念（静态检查，不涉及进程/设备），按 `n=1` 记录，不外推。
- 真机 A/B/A 不适用：本证据不是运行时代码行为测试；未伪造设备样本。

## 4. 期望与实际

- 期望：`EXIT=0`，且「不符合」计数为 0。
- 实际原始输出关键行（完整原文见第 8 节文件）：

```text
符合 | PIPE-GOV-003 | manifest 七键齐全且 spec_version 一致 | ...\.pipeline\manifest.yaml
符合 | PIPE-GOV-004 | 契约块存在且块内不超 30 行 | ...\AGENTS.md（块内 6 行）
符合 | PIPE-VER-004 | 薄指针不超 20 行 | ...\docs\PIPELINE.md（7 行）
符合 | PIPE-ISSUE-008 | 表单 8 个，labels 均含 type/* 与 st/intake | ...\.github\ISSUE_TEMPLATE
符合 | PIPE-PR-002 | PR 正文七段齐全 | ...\.github\pull_request_template.md
不符合: 0；符合/跳过见上列明细。
EXIT=0
```

- 结论行：`不符合: 0；EXIT=0`，与期望一致。

## 5. 偏差

- `±0 n=1`。
- `n=1` 只代表 `a2c243d2` 这一次复跑；不外推到其它 commit、其它机器或 Windows 以外的环境。

## 6. 结论

- `pass`。
- 依据：合并后 `main` 的 L1 全部 16 条检查输出中 0 条不符合（7 条符合、9 条跳过），退出码 0；PR head `380d4173` 与 merge commit `a2c243d2` 内容一致（`git diff --stat 380d4173 a2c243d2` 无输出）。

## 7. 未覆盖与不确定

- 未覆盖 L2/L3 项（证据台账、FLAGS、CI lint、分支保护、pre-commit 等）；本单只验证 L1 接入结果。
- 未覆盖运行时代码与实车/真机行为；本证据不替代行为类 PR 的真机 A/B/A 样本。
- `PIPE-WIP-001/002` 本轮显示「跳过」：合并后 `st/active` issue 与 open PR 均为 0，脚本把空集按「gh 不可用或未登录」跳过；`0 条不符合 / EXIT=0` 不受影响，但这是脚本口径的已知不确定点。
- 旧 7 个 issue 表单备份曾随 `wt-308` 清理丢失，已由 #311 恢复；与本证据结论无关，但属于 L1 收尾遗留。

## 8. 证据清单

| 文件 | SHA256 | 存放位置 |
|---|---|---|
| verify-308-pipeline-check-L1.txt（回签原始输出全文） | EFFF76E91CE821A86747EAFD85954FEA2E10050A94FF1E46A58BA1BCA47EBA2D | 本机出仓：`C:\Users\VerNe\AppData\Local\DoubaoWork\User Data\Default\.doubaowork\agent_mode\workspace\.sessions\38458387333106690\agents\o_0009Kacb7OT\verify-308-pipeline-check-L1.txt` |
| issue #308 回签评论（八字段 + 关闭依据） | - | https://github.com/ID-VerNe/dilink-auto-android/issues/308#issuecomment-7398746611 |
| PR #309 独立评审评论（review id 6181874365） | - | https://github.com/ID-VerNe/dilink-auto-android/pull/309#pullrequestreview-6181874365 |
| CI run 47246070673（build pass 2m6s） | - | https://github.com/ID-VerNe/dilink-auto-android/actions/runs/47246070673 |
