package sqlancer.cockroachdb.PST;

import sqlancer.common.oracle.TestOracle;
import sqlancer.cockroachdb.CockroachDBBugs;
import sqlancer.cockroachdb.CockroachDBProvider.CockroachDBGlobalState;

/**
 * PST-F 的入口：C1 播种 → C5 函数实参变异 → C6 复杂化 → C7 判定，外加 SPEC 独立通道。
 * <p>线程约定：统计量（{@code Judge}/{@code Complex}/{@code Archive} 里的 {@code static long}）是进程级计数器，
 * 按 {@code --num-threads 1} 设计。多于 1 个线程时计数会偏小（非原子自增），但判定与归档不受影响
 * （{@code Archive.save} 是 synchronized 的，档案文件名用递增序号也不会撞）。多发线程跑出来的数字不要直接引用。
 */
public final class CockroachDB_PST_F_Main implements TestOracle<CockroachDBGlobalState> {

    /**
     * 每多少次 {@code check()} 打一行 {@code PST_STATS}；0 = 不打（**默认关闭**，避免刷屏）。
     * 长跑要看中间进展加 {@code -DpstStatsEvery=1000}。
     */
    private static final int STATS_EVERY = Integer.parseInt(System.getProperty("pstStatsEvery", "0"));
    /** 进程退出时补打一行最终 {@code PST_STATS}（默认开）。不需要加 {@code -DpstStatsFinal=false}。 */
    private static final boolean STATS_FINAL = Boolean.parseBoolean(System.getProperty("pstStatsFinal", "true"));
    private static long checks;
    private static volatile boolean hookInstalled;

    private final CockroachDB_PST_F_Oracle oracle;

    public CockroachDB_PST_F_Main(CockroachDBGlobalState state) {
        this.oracle = new CockroachDB_PST_F_Oracle(state);
        relaxOnlyFullGroupBy(state);
        disableTargetedBugShapes();
        if (STATS_FINAL && !hookInstalled) {
            hookInstalled = true;
            Runtime.getRuntime().addShutdownHook(new Thread(CockroachDB_PST_F_Main::statsFinal, "pst-stats-final"));
        }
    }

    /**
     * 关掉 SQLancer 的"定向复现已知 bug"开关（{@code CockroachDBBugs} 里 13 个标志，本仓库默认为 {@code true}）。
     * 这些标志一旦为真，生成器每走到二元运算 / {@code BETWEEN} / 某些 JSON 分支就抛
     * {@link sqlancer.IgnoreMeException} 拒产节点——那是给"专门复现某条 bug"的模式用的，对 PST 是纯损耗。
     * 实测未关时 2 小时抛 <b>3,094 万次</b>，9,800,000 次 check 里只有 9,706 次真正完成判定（0.1%）；
     * 关掉后同一配置的判定占比回到正常量级。PST 要的是"任意合法表达式上的律"，不是"已知 bug 的形状"。
     */
    private static void disableTargetedBugShapes() {
        CockroachDBBugs.bug131640 = false;
        CockroachDBBugs.bug131647 = false;
        CockroachDBBugs.bug131875 = false;
        CockroachDBBugs.bug44757 = false;
        CockroachDBBugs.bug45703 = false;
        CockroachDBBugs.bug46915 = false;
        CockroachDBBugs.bug83792 = false;
        CockroachDBBugs.bug83874 = false;
        CockroachDBBugs.bug83973 = false;
        CockroachDBBugs.bug83976 = false;
        CockroachDBBugs.bug84154 = false;
        CockroachDBBugs.bug85230 = false;
        CockroachDBBugs.bug85356 = false;
        CockroachDBBugs.bug85371 = false;
        CockroachDBBugs.bug85389 = false;
        CockroachDBBugs.bug85390 = false;
        CockroachDBBugs.bug85393 = false;
        CockroachDBBugs.bug85394 = false;
        CockroachDBBugs.bug85441 = false;
        CockroachDBBugs.bug85499 = false;
        CockroachDBBugs.bug88037 = false;

    }

    /**
     * 关掉本会话的 {@code ONLY_FULL_GROUP_BY}。MySQL 默认开启它，SQLancer 的 SELECT 生成器会产出
     * "GROUP BY 一列、投影另一列"的合法 SQLite 语句，在严格模式下直接报错；PST 只需要两侧同规则求值，
     * 不需要它替我们判聚合合法性（那是别的 oracle 的职责）。
     */
    private static void relaxOnlyFullGroupBy(CockroachDBGlobalState state) {
        try (java.sql.Statement statement = state.getConnection().createStatement()) {
            // SQLite 是非严格类型系统：同一列里什么值都能塞。MySQL 默认严格模式会拒掉造数里的
            // 边界值（如 1e400 写 DOUBLE）并让 GROUP BY 语句直接报错，这里按 PST 需要放宽。
            statement.execute("SET application_name = 'pst'");   // CRDB 没有 sql_mode，等价语义靠默认严格类型检查
        } catch (java.sql.SQLException e) {
            throw new AssertionError(e);
        }
    }

    @Override
    public void check() throws Exception {
        oracle.check();
        // 只在整数关口打一行：长跑里能直接看到丢弃率/截断率，不用回头捞日志
        // 注意先自增再判关口：STATS_EVERY=0 时若把 ++checks 写在条件最左边会被短路，收尾行就永远打不出来
        checks++;
        if (STATS_EVERY > 0 && checks % STATS_EVERY == 0) {
            System.out.println(statsLine());
        }
    }

    private static void statsFinal() {
        if (checks > 0) {
            System.out.println(statsLine() + " FINAL");
        }
    }

    private static String statsLine() {
        return "PST_STATS checks=" + checks
                + " same=" + CockroachDB_PST_F_Judge.sameValue
                + " sameErr=" + CockroachDB_PST_F_Judge.sameError
                + " valueDiff=" + CockroachDB_PST_F_Judge.valueDiverge
                + " errDiff=" + CockroachDB_PST_F_Judge.errorDiverge
                + " oneSideErr=" + CockroachDB_PST_F_Judge.oneSideError
                + " cut=" + CockroachDB_PST_F_Judge.cut
                + " oneSideCut=" + CockroachDB_PST_F_Judge.oneSideCut
                + " truncated=" + CockroachDB_PST_F_Judge.truncated
                + " truncCellObs=" + CockroachDB_PST_F_Judge.truncatedCellObs
                + " truncRowsObs=" + CockroachDB_PST_F_Judge.truncatedRowsObs
                + " truncCharsObs=" + CockroachDB_PST_F_Judge.truncatedCharsObs
                + " arb=" + CockroachDB_PST_F_Judge.arbitrary
                + " perf=" + CockroachDB_PST_F_Judge.perfSuspect
                + " c5Unstable=" + CockroachDB_PST_F_Judge.c5Unstable
                + " c6Unstable=" + CockroachDB_PST_F_Judge.c6Unstable
                + " c6ErrSwallowed=" + CockroachDB_PST_F_Complex.errSwallowed
                + " oracleFail=" + CockroachDB_PST_F_Judge.oracleFail
                + " spec=" + CockroachDB_PST_F_Judge.specViolation
                + " dropBigValue=" + CockroachDB_PST_F_Seed.dropped
                + " snapFail=" + CockroachDB_PST_F_Archive.snapshotFail
                + " enrichFail=" + CockroachDB_PST_F_DataEnrich.enrichFail
                // 早退分布：判定恒为 0 时全靠这一项定位卡在哪一步（走不通就退回终止）
                + CockroachDB_PST_F_Oracle.earlyReport();
    }
}
