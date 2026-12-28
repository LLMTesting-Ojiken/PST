# SQLite 3.30.1: `date('YYYY-MM-DD')` 对越界日期不归一化

**English title:** SQLite 3.30.1: `date('YYYY-MM-DD')` returns an out-of-range day
unchanged unless a modifier is applied  
**Status:** Confirmed on SQLite 3.30.1. Fixed in 3.43 according to this artifact's
regression case R26; not a new upstream bug, but a reproducible 3.30.1 defect.  
**Severity:** Medium-low — incorrect/non-normalized date result and modifier-dependent
behavior; no crash or memory-safety issue.  
**Component:** SQLite date/time functions, `src/date.c`.

## 摘要

在 SQLite 3.30.1 上，`date('2021-02-30')` 直接返回非法日期字符串
`2021-02-30`；但加上一个语义上无操作的 modifier 后，
`date('2021-02-30','+0 days')` 会返回归一化后的 `2021-03-02`。同一个 3.30.1
在“无 modifier”和“有 modifier”两条路径上结果不一致。3.54.1 上两条语句都返回
`2021-03-02`。

## 环境

- SQLite **3.30.1**，`SELECT sqlite_version()` 返回 `3.30.1`；
- 复现使用 `harness/lib/sqlite-jdbc-3.30.1.jar`，对照使用
  `harness/lib-backup/sqlite-jdbc-3.54.1.0.jar`；
- Windows 11 / JDK 21；行为来自 SQLite core，不是 sqlite-jdbc 的 Java 层。

## 最小复现

```sql
-- 3.30.1: 2021-02-30；3.54.1: 2021-03-02
SELECT date('2021-02-30');

-- 3.30.1: 2021-03-02；3.54.1: 2021-03-02
SELECT date('2021-02-30', '+0 days');

-- 另一组：3.30.1: 2021-04-31；3.54.1: 2021-05-01
SELECT date('2021-04-31');

-- 3.30.1: 2021-05-01
SELECT date('2021-04-31', '+0 days');

-- 判定
-- 3.30.1: 0；3.54.1: 1
SELECT date('2021-02-30') = '2021-03-02';
```

`2024-02-30`、`2024-13-01` 等越界日期也有相同现象（2024-13-01 在两条路径上都
返回 NULL；本报告关注的是“能被解析出错误日期、但未归一化”的路径）。

## 预期 vs 实际

**预期**（3.43 及之后的语义）：越界日期在 `date()` 中得到一致的归一化；例如
`date('2021-02-30') = '2021-03-02'`，`date('2021-04-31') = '2021-05-01'`。

**3.30.1 实际**：

| 表达式 | 3.30.1 | 3.54.1 |
|---|---:|---:|
| `date('2021-02-30')` | `2021-02-30` | `2021-03-02` |
| `date('2021-02-30','+0 days')` | `2021-03-02` | `2021-03-02` |
| `date('2021-04-31')` | `2021-04-31` | `2021-05-01` |
| `date('2021-04-31','+0 days')` | `2021-05-01` | `2021-05-01` |
| `date('2021-02-30') = '2021-03-02'` | `0` | `1` |

## 影响

- `'+0 days'` 是语义上的 no-op；在 3.30.1 上它却会改变 `date()` 的结果，说明
  无 modifier 路径和 modifier 路径使用了不同的日期校验/归一化逻辑；
- 如果上层把 `date()` 的结果用于比较、分组、连接或持久化，可能在同一个日期
  上得到 `2021-02-30` 与 `2021-03-02` 两种不一致的结果；
- 返回的是错误/未归一化的文本，不是报错，容易被忽略；
- 不涉及崩溃、越界访问或安全问题。

## 根因（初步 / 源码级）

这是 `src/date.c` 中日期校验与归一化路径不一致导致的：3.30.1 的“无 modifier”
路径会把解析出的 Y/M/D 直接格式化输出，而带 modifier 的路径会经过
`computeJD`/`computeYMD` 的归一化，因此 `+0 days` 反而修正了越界日期。
3.43 的修复使越界日期在无 modifier 路径上也归一化（R26）。

这个根因描述是初步的；建议源码级核查时直接比较 3.30.1 与 3.43 的
`src/date.c` 在 `dateFunc`/`computeYMD` 附近的差异。可复现的行为和固定版本
由仓库回归表确认：

- **R26**（fixed 3.43）：
  `date('2021-02-30')='2021-03-02' AND date('2021-04-31')='2021-05-01'`，
  evidence: `out-of-range days normalize instead of returning NULL`。

## 实验佐证

- 归档规则 `DATE_ADD_ZERO_DAYS`，样本
  [20261226-041519-4-DATE.txt](harness/runs/pst-F-3.30.1-8h/archive/20261226-041519-4-DATE.txt)：
  base `DATE(pstarg.d)` 与 mutant `DATE(pstarg.d, '+0 days')` 的结果不同；
  归档中的 `pstarg.d` 来自测试数据（含 `2024-02-30` 等越界日期）；
- 规则本身是 `DATE(@1)` → `DATE(@1, '+0 days')`，因此它找到的正是
  “无 modifier 与有 modifier 不一致”这一类问题；
- 回归表：`rules/pst-function-regression-cases.tsv` 的 R26。

## 状态与建议

- 在 **3.30.1 上确认**；按仓库回归表，**3.43 已修复**；
- 因此它应算作“3.30.1 上真实存在、后续版本已修复”的 bug/回归；
  如果目标是“新发现”，则它不是新 bug；
- 人工核查时建议同时检查 `2021-02-30`、`2021-04-31`、`2024-02-30`，并对比
  `date(x)` 与 `date(x,'+0 days')`，不要只看其中一个。
