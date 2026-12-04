> 这是什么：仓库开关登记表，每个开关一行，六列固定（PIPE-FLAG-007）。表头以规范库模板为准，列名逐字不得改写。
> 谁写与何时更新：开关引入时由 Implementer 登记；到期转正或删除后更新 `status` 并写下关闭依据（PIPE-FLAG-008）。
> `status` 只取三者之一：`active`（在用）、`graduated`（已转正）、`removed`（已删除）。
> 当前登记的是代码内真实存在、默认可关闭的开关；密钥/环境变量（`AMAP_KEY`、`RELEASE_*`）不是开关，不登记。

| flag | owner | issue | due | default | status |
|---|---|---|---|---|---|
| ALLOW_DEBUG_SIGNED_RELEASE | ID-VerNe | - | 2027-02-02 | off | active |
| probe.force | ID-VerNe | #188 | 2027-02-02 | off | active |

### 取值约束（spec/00 §4.11，逐字抄录，不得改写）

| 列 | 含义 | 取值约束 |
|---|---|---|
| `flag` | 开关名 | 与代码内配置项 / build flag / 远程开关名一致 |
| `owner` | 负责人 | `<name>` |
| `issue` | 引入 issue | `#<N>` 或 `-` |
| `due` | 到期日 | `YYYY-MM-DD`，默认引入后 60 天（PIPE-FLAG-003） |
| `default` | 默认值 | `on` / `off` |
| `status` | 状态 | `active` / `graduated` / `removed` |
