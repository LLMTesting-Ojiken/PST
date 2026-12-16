package sqlancer.mysql.PST;

import sqlancer.common.oracle.TestOracle;
import sqlancer.mysql.MySQLBugs;
import sqlancer.mysql.MySQLGlobalState;

/**
 * PST-F 的入口：C1 播种 → C5 函数实参变异 → C6 复杂化 → C7 判定，外加 SPEC 独立通道。
 * <p>线程约定：统计量（{@code Judge}/{@code Complex}/{@code Archive} 里的 {@code static long}）是进程级计数器，
 * 按 {@code --num-threads 1} 设计。多于 1 个线程时计数会偏小（非原子自增），但判定与归档不受影响
 * （{@code Archive.save} 是 synchronized 的，档案文件名用递增序号也不会撞）。多发线程跑出来的数字不要直接引用。
 */
public final class MySQL_PST_F_Main implements TestOracle<MySQLGlobalState> {

    /**
     * 每多少次 {@code check()} 打一行 {@code PST_STATS}；0 = 不打（**默认关闭**，避免刷屏）。
     * 长跑要看中间进展加 {@code -DpstStatsEvery=1000}。
     */
    private static final int STATS_EVERY = Integer.parseInt(System.getProperty("pstStatsEvery", "0"));
    /** 进程退出时补打一行最终 {@code PST_STATS}（默认开）。不需要加 {@code -DpstStatsFinal=false}。 */
    private static final boolean STATS_FINAL = Boolean.parseBoolean(System.getProperty("pstStatsFinal", "true"));
    private static long checks;
    private static volatile boolean hookInstalled;

    private final MySQL_PST_F_Oracle oracle;

    public MySQL_PST_F_Main(MySQLGlobalState state) {
        this.oracle = new MySQL_PST_F_Oracle(state);
        relaxOnlyFullGroupBy(state);
        disableTargetedBugShapes();
        if (STATS_FINAL && !hookInstalled) {
            hookInstalled = true;
            Runtime.getRuntime().addShutdownHook(new Thread(MySQL_PST_F_Main::statsFinal, "pst-stats-final"));
        }
    }

    /**
     * 关掉 SQLancer 的"定向复现已知 bug"开关（{@code MySQLBugs} 里 13 个标志，本仓库默认为 {@code true}）。
     * 这些标志一旦为真，生成器每走到二元运算 / {@code BETWEEN} / 某些 JSON 分支就抛
     * {@link sqlancer.IgnoreMeException} 拒产节点——那是给"专门复现某条 bug"的模式用的，对 PST 是纯损耗。
     * 实测未关时 2 小时抛 <b>3,094 万次</b>，9,800,000 次 check 里只有 9,706 次真正完成判定（0.1%）；
     * 关掉后同一配置的判定占比回到正常量级。PST 要的是"任意合法表达式上的律"，不是"已知 bug 的形状"。
     */
    private static void disableTargetedBugShapes() {
        MySQLBugs.bug99182 = false;
        MySQLBugs.bug99183 = false;
        MySQLBugs.bug95894 = false;
        MySQLBugs.bug99135 = false;
        MySQLBugs.bug111471 = false;
        MySQLBugs.bug112242 = false;
        MySQLBugs.bug112243 = false;
        MySQLBugs.bug112264 = false;
        MySQLBugs.bug114533 = false;
        MySQLBugs.bug114534 = false;
        MySQLBugs.bug120710 = false;
        MySQLBugs.bug120711 = false;
        MySQLBugs.bug120712 = false;
    }

    /**
     * 关掉本会话的 {@code ONLY_FULL_GROUP_BY}。MySQL 默认开启它，SQLancer 的 SELECT 生成器会产出
     * "GROUP BY 一列、投影另一列"的合法 SQLite 语句，在严格模式下直接报错；PST 只需要两侧同规则求值，
     * 不需要它替我们判聚合合法性（那是别的 oracle 的职责）。
     */
    private static void relaxOnlyFullGroupBy(MySQLGlobalState state) {
        try (java.sql.Statement statement = state.getConnection().createStatement()) {
            // SQLite 是非严格类型系统：同一列里什么值都能塞。MySQL 默认严格模式会拒掉造数里的
            // 边界值（如 1e400 写 DOUBLE）并让 GROUP BY 语句直接报错，这里按 PST 需要放宽。
            statement.execute("SET SESSION sql_mode = 'NO_ENGINE_SUBSTITUTION'");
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
                + " same=" + MySQL_PST_F_Judge.sameValue
                + " sameErr=" + MySQL_PST_F_Judge.sameError
                + " valueDiff=" + MySQL_PST_F_Judge.valueDiverge
                + " errDiff=" + MySQL_PST_F_Judge.errorDiverge
                + " oneSideErr=" + MySQL_PST_F_Judge.oneSideError
                + " cut=" + MySQL_PST_F_Judge.cut
                + " oneSideCut=" + MySQL_PST_F_Judge.oneSideCut
                + " truncated=" + MySQL_PST_F_Judge.truncated
                + " truncCellObs=" + MySQL_PST_F_Judge.truncatedCellObs
                + " truncRowsObs=" + MySQL_PST_F_Judge.truncatedRowsObs
                + " truncCharsObs=" + MySQL_PST_F_Judge.truncatedCharsObs
                + " arb=" + MySQL_PST_F_Judge.arbitrary
                + " perf=" + MySQL_PST_F_Judge.perfSuspect
                + " c5Unstable=" + MySQL_PST_F_Judge.c5Unstable
                + " c6Unstable=" + MySQL_PST_F_Judge.c6Unstable
                + " c6ErrSwallowed=" + MySQL_PST_F_Complex.errSwallowed
                + " oracleFail=" + MySQL_PST_F_Judge.oracleFail
                + " spec=" + MySQL_PST_F_Judge.specViolation
                + " dropBigValue=" + MySQL_PST_F_Seed.dropped
                + " snapFail=" + MySQL_PST_F_Archive.snapshotFail
                + " enrichFail=" + MySQL_PST_F_DataEnrich.enrichFail
                // 早退分布：判定恒为 0 时全靠这一项定位卡在哪一步（走不通就退回终止）
                + MySQL_PST_F_Oracle.earlyReport();
    }
}
