# SQLite 3.30.1: 窗口 SUM 在 REAL 离开窗口后仍保留浮点累加状态

**English title:** SQLite 3.30.1: windowed `SUM()` retains floating-point
accumulator state after a REAL value leaves the frame

**Status:** Confirmed on 3.30.1 and 3.54.1; fixed in SQLite trunk by
check-in [`faaebaaa0379e85`](https://sqlite.org/src/info/faaebaaa0379e85)
(2026-12-10). Upstream reported 2026-12-09
([forum thread](https://sqlite.org/bugs/info/2d8b01e91c0ac3ef)). This run
independently reproduced it. It is recorded here as a root cause of the overlap
experiment on 3.30.1 rather than as one of our reports in `bugs.csv`.

**Severity:** Medium — a windowed `SUM()` can return a wrong numeric value and
the wrong storage class; no crash.

**Component:** SQLite core, `src/func.c`, `sumStep` / `sumInverse` /
`sumFinalize` (the `SumCtx.approx` flag).

## 摘要

窗口 `SUM()` 在一个 REAL 值进入窗口后会把累加器切到近似浮点模式；当该 REAL
值随后滑出窗口时，`sumInverse` 没有把 `approx` 状态清掉。于是当前窗口里只剩
整数时，`sumFinalize` 仍然返回 REAL（而且可能丢精度）。显式写出
`EXCLUDE NO OTHERS`（文档说它等价于默认行为）会重新计算窗口，从而得到正确的
整数结果——这正好暴露了默认路径的状态残留。

## 环境

- SQLite **3.30.1**，`SELECT sqlite_version()` 返回 `3.30.1`；
- 对照 SQLite **3.54.1**（`harness/lib-backup/sqlite-jdbc-3.54.1.0.jar`）；
- Windows 11 / JDK 21；行为来自 SQLite core，不是 sqlite-jdbc 的 Java 层。

## 最小复现

```sql
WITH t(i,x) AS (
    VALUES (1,0.5),(2,9007199254740992),(3,1)
),
r AS (
    SELECT i,
      SUM(x) OVER (ORDER BY i ROWS BETWEEN 1 PRECEDING AND CURRENT ROW) AS a,
      SUM(x) OVER (ORDER BY i ROWS BETWEEN 1 PRECEDING AND CURRENT ROW
                   EXCLUDE NO OTHERS) AS b
    FROM t
)
SELECT i, a, typeof(a), b, typeof(b) FROM r;
```

3.30.1 与 3.54.1 的观察相同：

| i | `a`（默认帧） | `typeof(a)` | `b`（显式 EXCLUDE NO OTHERS） | `typeof(b)` |
|---:|---|---|---|---|
| 1 | 0.5 | real | 0.5 | real |
| 2 | 9007199254740992.0 | real | 9007199254740992.0 | real |
| 3 | **9007199254740992.0** | **real** | **9007199254740993** | **integer** |

第 3 行的两个窗口都恰好包含 `9007199254740992` 和 `1`，精确和是
`9007199254740993`，可以放进 signed 64-bit 整数。默认帧却给出 REAL 的
`9007199254740992.0`。

## 预期 vs 实际

- `EXCLUDE NO OTHERS` 是文档规定的默认行为（[windowfunctions.html](https://sqlite.org/windowfunctions.html#the_exclude_clause)），
  两个窗口的帧内容相同，结果应当相同；
- 实际默认帧返回 REAL `9007199254740992.0`，显式 `EXCLUDE NO OTHERS` 返回
  INTEGER `9007199254740993`；
- 根因是 `sumStep` 遇到 REAL 后设置 `SumCtx.approx`，`sumInverse` 移出该 REAL
  时没有清理状态；`sumFinalize` 继续走浮点路径。

## 实验佐证

- 归档报告：
  [20261226-212927-45-LIKELY.txt](../harness/runs/pst-F-3.30.1-8h-rules3301/archive/20261226-212927-45-LIKELY.txt)，
  `RULE=C6:EXCLUDE`，`REASON=COMPLEX`，`REPRO=TEMP(inlined:self-contained)+REPLAY(verified)`；
- 报告外层函数是 `LIKELY`，但 `LIKELY` 只是把窗口 `SUM` 的结果包了一层；真正的
  差异是 `SUM(c4 % c1) OVER (... GROUPS CURRENT ROW)` 与显式
  `EXCLUDE NO OTHERS` 的存储类型不同（报告 RES 中 `INTEGER:0` 与 `REAL:0` 的
  分布变化）；
- 独立最小复现如上；3.54.1 仍然复现，trunk 的
  `faaebaaa0379e85` 修复后才消失。

## 状态与建议

- 在 **3.30.1 上确认为真实缺陷**；3.54.1 仍受影响；
- 上游已在 2026-12-09 报告、2026-12-10 修复；
- 建议在后续规则集里增加一个 SPEC 性质，直接覆盖
  `ROWS BETWEEN 1 PRECEDING AND CURRENT ROW` 与加 `EXCLUDE NO OTHERS` 的等价性，
  或直接比较第 3 行的期望值 `9007199254740993`。
