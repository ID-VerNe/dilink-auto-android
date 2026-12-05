> 这是什么：仓库实测台账，一条实测一行，15 列固定（PIPE-EVID-003）。
> 谁写：每次行为类 PR 的执行者；行为类 PR 至少新增一行，见 PIPE-EVID-009。
> 什么时候写：实测完成、结论确定时；否定结论当次入档，见 PIPE-EVID-006。
> 当前状态：L2 起启用；首行是管线 L1 接入后的独立回签检查（#308），不是运行时代码行为测试。

| date | issue | pr | commit | profile | device | samples | metric | expected | actual | deviation | scene | conclusion | evidence | agent |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| 2026-12-04 | #308 | #309 | a2c243d2 | ci | N/A/Windows 11/PowerShell 7.6.4/本机 | 1 | pipeline-check L1 不符合条数 | 0 条 | 0 条 | ±0 n=1 | 同 commit 单进程单次复跑，无冷启动 | pass | evidence/2026-12-04-308-pipeline-adopt/ | doubao-verifier/o_0009Kacb7OT/2026-12-04 |
| 2026-12-05 | #330 | #334 | b46c1d30 | ci-aligned local gate | N/A/Windows 11/PowerShell 7.6.4/本机 | app-client 180 + vd-server 395 | C-5/C-6/S-02 修复单测与 assembleDebug | 0 失败 | app-client 180/0/0、vd-server 395/0/0 | ±0 | base 先红后绿，同 worktree 单进程单次门禁 | pass | evidence/2026-12-05-330-install-and-router-hazards/ | doubao-implementer/s_000k3fUf7Ex/2026-12-05 |
