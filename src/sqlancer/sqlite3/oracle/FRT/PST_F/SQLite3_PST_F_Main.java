package sqlancer.sqlite3.oracle.FRT.PST_F;

import sqlancer.common.oracle.TestOracle;
import sqlancer.sqlite3.SQLite3GlobalState;

/**
 * PST-F 的入口：C1 播种 → C5 函数实参变异 → C6 复杂化 → C7 判定，外加 SPEC 独立通道。
 * <p>线程约定：统计量（{@code Judge}/{@code Complex}/{@code Archive} 里的 {@code static long}）是进程级计数器，
 * 按 {@code --num-threads 1} 设计。多于 1 个线程时计数会偏小（非原子自增），但判定与归档不受影响
 * （{@code Archive.save} 是 synchronized 的，档案文件名用递增序号也不会撞）。多发线程跑出来的数字不要直接引用。
 */
public final class SQLite3_PST_F_Main implements TestOracle<SQLite3GlobalState> {

    /**
     * 每多少次 {@code check()} 打一行 {@code PST_STATS}；0 = 不打（**默认关闭**，避免刷屏）。
     * 长跑要看中间进展加 {@code -DpstStatsEvery=1000}。
     */
    private static final int STATS_EVERY = Integer.parseInt(System.getProperty("pstStatsEvery", "0"));
    /** 进程退出时补打一行最终 {@code PST_STATS}（默认开）。不需要加 {@code -DpstStatsFinal=false}。 */
    private static final boolean STATS_FINAL = Boolean.parseBoolean(System.getProperty("pstStatsFinal", "true"));
    private static long checks;
    private static volatile boolean hookInstalled;

    private final SQLite3_PST_F_Oracle oracle;

    public SQLite3_PST_F_Main(SQLite3GlobalState state) {
        this.oracle = new SQLite3_PST_F_Oracle(state);
        if (STATS_FINAL && !hookInstalled) {
            hookInstalled = true;
            Runtime.getRuntime().addShutdownHook(new Thread(SQLite3_PST_F_Main::statsFinal, "pst-stats-final"));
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
                + " same=" + SQLite3_PST_F_Judge.sameValue
                + " sameErr=" + SQLite3_PST_F_Judge.sameError
                + " valueDiff=" + SQLite3_PST_F_Judge.valueDiverge
                + " errDiff=" + SQLite3_PST_F_Judge.errorDiverge
                + " oneSideErr=" + SQLite3_PST_F_Judge.oneSideError
                + " cut=" + SQLite3_PST_F_Judge.cut
                + " oneSideCut=" + SQLite3_PST_F_Judge.oneSideCut
                + " truncated=" + SQLite3_PST_F_Judge.truncated
                + " truncCellObs=" + SQLite3_PST_F_Judge.truncatedCellObs
                + " truncRowsObs=" + SQLite3_PST_F_Judge.truncatedRowsObs
                + " truncCharsObs=" + SQLite3_PST_F_Judge.truncatedCharsObs
                + " arb=" + SQLite3_PST_F_Judge.arbitrary
                + " perf=" + SQLite3_PST_F_Judge.perfSuspect
                + " c5Unstable=" + SQLite3_PST_F_Judge.c5Unstable
                + " c6Unstable=" + SQLite3_PST_F_Judge.c6Unstable
                + " c6ErrSwallowed=" + SQLite3_PST_F_Complex.errSwallowed
                + " oracleFail=" + SQLite3_PST_F_Judge.oracleFail
                + " spec=" + SQLite3_PST_F_Judge.specViolation
                + " dropBigValue=" + SQLite3_PST_F_Seed.dropped
                + " snapFail=" + SQLite3_PST_F_Archive.snapshotFail
                + " enrichFail=" + SQLite3_PST_F_DataEnrich.enrichFail;
    }
}
