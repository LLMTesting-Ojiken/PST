# RQ4 跨方法覆盖对比实验（EXAM）

对应论文 Fig. 2（早期函数覆盖随时间曲线）与 Table IX（查询生成成功率 + 分类别函数覆盖，SQLite）。

## 目录与方法

| 文件 | 方法 | 生成方式 |
|---|---|---|
| `SQLite3NoREC_RQ4.java` | NoREC | 随机 SELECT，不做谓词改写 |
| `SQLite3TLP_RQ4.java` | TLP | 随机表/列/JOIN，WHERE 谓词由表达式生成器产出（等价于真实 TLP 的 `generatePredicate()`，不构造三分分区查询） |
| `SQLite3CoDDTest_RQ4.java` | CODDTest | 随机表/列/JOIN，WHERE 与投影列由表达式生成器产出（等价于真实 CODDTest 的 `generateExpression()` 折叠表达式） |
| `SQLite3FRT_RQ4.java` | FRT | 种子查询 + Agg/Math/DateTime/Core/JSON 五类函数注入 |
| `SQLite3PST_RQ4.java` | PST | 观测简化版：随机合成原始查询 → Injector 注入一个目标函数 → 执行注入后语句观测覆盖；不走 Folder 折叠、Mutants 变异、C7 判定与归档 |
| `FunctionCoverageTracker.java` | — | 正则匹配 SQL 文本中的函数名，按 JSON / Date\&Time / Math / Core / Agg / Window 六类统计命中 |

> EET 基线暂未接入（附件未提供对应 harness），Table IX 的 EET 行待补。

## 运行

编译：

```bash
mvn -o compile
```

单方法限时运行（JVM 属性在主类之前传入）：

```bash
java -Dmode=time -DdurationSeconds=150 -DreportEverySeconds=10 \
  -cp "target/classes:<依赖 classpath>" \
  sqlancer.Main --num-threads 1 sqlite3 --oracle PST_RQ4
```

`--oracle` 取值：`NoREC_RQ4` / `TLP_RQ4` / `CoDDTest_RQ4` / `FRT_RQ4` / `PST_RQ4`。

### JVM 参数

| 属性 | 默认 | 说明 |
|---|---|---|
| `mode` | `time` | `time` 限时运行；`count` 限定语句轮次 |
| `durationSeconds` | `10` | 限时模式时长（秒） |
| `maxCount` | `100000` | 计数模式轮次上限 |
| `reportEverySeconds` | `0`（关） | 每隔多少秒打一次覆盖快照（画 Fig. 2 曲线用） |
| `reportEveryN` | `0`（关） | 每隔多少轮/语句打一次快照 |

## 输出与论文表格/图的对应

- **Table IX（SQLite）**
  - *Generated Queries*：终态 `Total generated SQL`。
  - *Success (%)*：终态 `Success rate`（单条语句执行不抛异常即成功，语句级口径）。
  - 分类别覆盖：终态 `Function Coverage Report` 各类 `hit / total`。
- **Fig. 2（覆盖随时间）**：解析过程中每条 `=== Coverage at ... seconds ...===` 快照的分类别命中数，按时间轴连成曲线。
- PST 的语句级口径：与基线一致，一轮一条注入后的原始语句，计入 Generated / Success；合成/注入失败的轮次不产出可观测语句。执行超时由看门狗调 `sqlite3_interrupt` 中断，超时语句记为失败。

## 复现注意

- 对比实验需固定同一 SQLite 旧版本、同一时间预算、人工去重（与正文 Bug Overlap 口径一致）。
- 规则文件默认从工作目录读取 `pst-function-equivalence-rules.tsv` 等，运行目录应在仓库根。
- 观测口径是**文本函数名命中**（与 FRT 时期 RQ4 一致），不是 SQLite 内部代码覆盖率。
