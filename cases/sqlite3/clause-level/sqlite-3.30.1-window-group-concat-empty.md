# SQLite 3.30.1: 窗口 GROUP_CONCAT 对空字符串输入返回 NULL

**English title:** SQLite 3.30.1: windowed `GROUP_CONCAT()` returns NULL for
empty-string inputs

**Status:** Confirmed on 3.30.1; returns `''` on 3.54.1. Fixed upstream in SQLite
3.46.1 by check-in [`7fe11274fc`](https://sqlite.org/src/info/7fe11274fc05a377)
("Fix the window-function group_concat() so that it returns an empty string if it
has one or more empty string inputs"). The bug goes back to 3.28.0 per the
upstream [forum thread](https://sqlite.org/forum/forumpost/cf2faaa6ff207bd2).
This is an upstream-known defect, recorded here as a root cause of the overlap
experiment on 3.30.1 rather than as one of our reports in `bugs.csv`.

**Severity:** Low/Medium — wrong result (`NULL` instead of `''`) for a valid
window aggregate; no crash.

**Component:** SQLite core window functions, `group_concat` window finalization.

## 摘要

`GROUP_CONCAT()` 作为普通聚合函数、输入为空字符串或空 BLOB 时返回 `''`；但作为
窗口函数，在窗口帧只包含空字符串/空 BLOB 输入时返回 `NULL`。如果窗口帧里有
两个及以上这类输入，结果又会变成 `,`（分隔符重复），说明问题出在窗口
`group_concat` 的 finalize / 状态维护，而不是普通聚合。

## 环境

- SQLite **3.30.1**（`harness/lib/sqlite-jdbc-3.30.1.jar`）；
- 对照 SQLite **3.54.1**（`harness/lib-backup/sqlite-jdbc-3.54.1.0.jar`）；
- Windows 11 / JDK 21。

## 最小复现

```sql
-- 3.30.1: NULL；3.54.1: ''
SELECT GROUP_CONCAT('') OVER (ORDER BY 1) FROM (SELECT 1);

-- 3.30.1: NULL；3.54.1: ''
SELECT GROUP_CONCAT(x'') OVER () FROM (SELECT 1);

-- 普通聚合没有这个问题：3.30.1 也返回 ''
SELECT GROUP_CONCAT('') FROM (SELECT 1);

-- 显式 EXCLUDE NO OTHERS 让 3.30.1 返回 ''
SELECT GROUP_CONCAT('') OVER (
  ORDER BY 1 RANGE BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW
  EXCLUDE NO OTHERS
) FROM (SELECT 1);
```

两行输入时（`SELECT 1 UNION ALL SELECT 2`）`GROUP_CONCAT(x'') OVER ()` 返回
`TEXT:,`，说明分隔符逻辑本身在工作；单行空输入才退化成 `NULL`。

## 预期 vs 实际

- 窗口 `GROUP_CONCAT` 在帧内至少有一个输入行时应返回 `''`（普通聚合已经这样）；
- 3.30.1 窗口版本在帧内只有空字符串/空 BLOB 时返回 `NULL`；
- 3.54.1 的窗口版本返回 `''`，与普通聚合一致；
- 上游 3.46.1 的修复说明正是 "returns an empty string if it has one or more
  empty string inputs"。

## 实验佐证

本轮有 6 条 `C6:EXCLUDE` 报告收敛到同一根因；它们都是
`REPLAY(verified)`，在 3.30.1 上 base 为 `NULL`、显式加 `EXCLUDE NO OTHERS`
的 mutant 为 `''`，在 3.54.1 上两侧都为 `''`：

- [20261226-170835-57-RTRIM.txt](../harness/runs/pst-F-3.30.1-8h-rules3301/archive/20261226-170835-57-RTRIM.txt)（最小样本：`GROUP_CONCAT(x'') OVER (ORDER BY ...)`，base `NULL`）
- [20261226-192026-148-COTH.txt](../harness/runs/pst-F-3.30.1-8h-rules3301/archive/20261226-192026-148-COTH.txt)
- [20261226-181205-64-FLOOR.txt](../harness/runs/pst-F-3.30.1-8h-rules3301/archive/20261226-181205-64-FLOOR.txt)
- [20261226-192026-58-LEFTSTR.txt](../harness/runs/pst-F-3.30.1-8h-rules3301/archive/20261226-192026-58-LEFTSTR.txt)
- [20261226-204617-49-UNICODE.txt](../harness/runs/pst-F-3.30.1-8h-rules3301/archive/20261226-204617-49-UNICODE.txt)
- [20261226-175325-50-ACOS.txt](../harness/runs/pst-F-3.30.1-8h-rules3301/archive/20261226-175325-50-ACOS.txt)（外层 `ACOS`，根因仍是内层 `GROUP_CONCAT`）

## 状态与建议

- 在 **3.30.1 上确认**；3.46.1 已修复，3.54.1 行为正确；
- 这是旧的上游已知 bug；
- 建议后续规则集增加一条 SPEC 性质：
  `SELECT GROUP_CONCAT('') OVER (ORDER BY 1) FROM (SELECT 1)` 应等于 `''`，
  这样下一轮不必依赖 `C6:EXCLUDE` 间接命中。
