> 这是什么：仓库实测台账，一条实测一行，15 列固定（PIPE-EVID-003）。
> 谁写：每次行为类 PR 的执行者；行为类 PR 至少新增一行，见 PIPE-EVID-009。
> 什么时候写：实测完成、结论确定时；否定结论当次入档，见 PIPE-EVID-006。
> 当前状态：L2 起启用；首行是管线 L1 接入后的独立回签检查（#308），不是运行时代码行为测试。

| date | issue | pr | commit | profile | device | samples | metric | expected | actual | deviation | scene | conclusion | evidence | agent |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| 2026-12-04 | #308 | #309 | a2c243d2 | ci | N/A/Windows 11/PowerShell 7.6.4/本机 | 1 | pipeline-check L1 不符合条数 | 0 条 | 0 条 | ±0 n=1 | main @ a2c243d2，L1 接入合并后复跑，冷启动 1 次 | pass | evidence/2026-12-04-308-pipeline-adopt/ | doubao-verifier/o_0009Kacb7OT/2026-12-04 |
