# SQLite 3.30.1: `round(X,Y)` 的第二参数按 32 位截断

**English title:** SQLite 3.30.1: `round(X,Y)` truncates the `Y` argument to 32 bits  
**Status:** Confirmed on SQLite 3.30.1. Fixed in 3.49 according to this artifact's
regression cases R12/R13; not a new upstream bug, but a reproducible 3.30.1 defect.  
**Severity:** Medium — wrong numeric result; no crash or memory-safety issue.  
**Component:** SQLite core, `src/func.c`, `roundFunc`.

## 摘要

SQLite 3.30.1 用 32 位整数读取 `round(X,Y)` 的第二个参数。只要 `Y` 超出
signed 32-bit 范围，`Y` 就会先被截断/回绕，之后的精度处理和 `Y>30`/`Y<0`
分支使用的是一个错误的精度值，导致返回结果与 `round(X,30)` / `round(X,0)`
不一致。参数本身是合法的 SQLite 整数，问题不在 JDBC 驱动层。

## 环境

- SQLite **3.30.1**，`SELECT sqlite_version()` 返回 `3.30.1`；
- 复现使用 `harness/lib/sqlite-jdbc-3.30.1.jar`，对照使用
  `harness/lib-backup/sqlite-jdbc-3.54.1.0.jar`；
- Windows 11 / JDK 21；行为来自 SQLite core，不是 sqlite-jdbc 的 Java 层。

## 最小复现

```sql
-- 3.30.1: round(123.456, 2147483648) = 123.0
-- 3.54.1: 123.456
SELECT round(123.456, 2147483648);

-- 3.30.1: round(1.5, -2147483649) = 1.5
-- 3.54.1: 2.0
SELECT round(1.5, -2147483649);

-- 更稳的判定：直接比较等价写法
-- 3.30.1: 0；3.54.1: 1
SELECT round(123.456, 2147483648) = round(123.456, 30);

-- 3.30.1: 0；3.54.1: 1
SELECT round(1.5, -2147483649) = round(1.5, 0);
```

## 预期 vs 实际

**预期**（3.49 及之后的语义）：

- `Y >= 30` 时，`round(X,Y)` 等价于 `round(X,30)`；
- `Y < 0` 时，`Y` 视为 0，等价于 `round(X,0)`。

**3.30.1 实际**：

| 表达式 | 3.30.1 | 3.54.1 | 预期 |
|---|---:|---:|---:|
| `round(123.456, 2147483648)` | `123.0` | `123.456` | `123.456` |
| `round(123.456, 30)` | `123.456` | `123.456` | `123.456` |
| `round(123.456, 2147483648) = round(123.456, 30)` | `0` | `1` | `1` |
| `round(1.5, -2147483649)` | `1.5` | `2.0` | `2.0` |
| `round(1.5, 0)` | `2.0` | `2.0` | `2.0` |
| `round(1.5, -2147483649) = round(1.5, 0)` | `0` | `1` | `1` |

小负数（例如 `round(2.5,-5)`）在 3.30.1 上已经得到正确结果 `3.0`；出问题的是
超出 32 位范围的 `Y`，例如 `2^31`、`-2^31-1`、`-6926647556399`。

## 影响

- 任何把“小数位数”放在整数列、表达式或参数里的查询，在 3.30.1 上都可能静默
  得到错误精度；例如 `round(value, n)` 中 `n` 来自列或计算结果时；
- 返回的是错误数值而非报错，容易被上层忽略，属于正确性 bug；
- 不涉及崩溃、越界访问或安全问题。

## 根因（初步 / 源码级）

`roundFunc()` 在 `src/func.c` 中用 `sqlite3_value_int(argv[1])` 读取 `Y`；这是
32 位读取，超出范围的 `Y` 会被截断。3.49 的修复在同一个函数里改为 64 位读取并
把负的 `n` 夹到 0。仓库回归表对此有直接记录：

- **R12**（fixed 3.49）：`round(123.456,2147483648)=round(123.456,30)`，
  evidence: `170aeab92a: Y used to be truncated to 32 bits`；
- **R13**（fixed 3.49）：`round(2.5,-5)=round(2.5,0)`，
  evidence: `func.c clamps n<0 to 0`。

R12 给出正溢出形式，R13 给出负参数/夹取语义；本报告中的
`round(1.5,-2147483649)` 是同一 32 位截断的负溢出变体。

## 实验佐证

- 归档规则 `ROUND_NEGATIVE_AS_ZERO`，样本
  [20261226-014932-5-ROUND.txt](harness/runs/pst-F-3.30.1-8h/archive/20261226-014932-5-ROUND.txt)：
  base `ROUND(c0,c0)` 与 mutant `ROUND(c0, CASE WHEN ... c0<0 THEN 0 ...)` 的结果
  为 `-6926647556399.999` vs `-6926647556400.0`；`c0` 是超出 32 位范围的负整数；
- 正溢出形式与回归 case R12 完全一致；`ROUND_LIMIT_30` 的归档中也出现了
  `n = 9007199254740993` 等超出 32 位的参数；
- 回归表：`rules/pst-function-regression-cases.tsv` 的 R12、R13。

## 状态与建议

- 在 **3.30.1 上确认**；按仓库回归表，**3.49 已修复**；
- 因此它应算作“3.30.1 上真实存在、后续版本已修复”的 bug/回归；
  如果目标是“新发现”，则它不是新 bug；
- 建议人工核查时直接比较 `round(..., 2^31)` 与 `round(..., 30)`，以及
  `round(..., -2^31-1)` 与 `round(..., 0)`，不要只检查小负数。
