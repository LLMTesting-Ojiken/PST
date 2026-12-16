package sqlancer.sqlite3.oracle.FRT.PST_F.EXAM;

import java.sql.Statement;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.sqlite.SQLiteConnection;
import org.sqlite.core.DB;

import sqlancer.Randomly;
import sqlancer.common.oracle.TestOracle;
import sqlancer.sqlite3.SQLite3GlobalState;
import sqlancer.sqlite3.SQLite3Visitor;
import sqlancer.sqlite3.ast.SQLite3Expression;
import sqlancer.sqlite3.oracle.SQLite3RandomQuerySynthesizer;
import sqlancer.sqlite3.oracle.FRT.PST_F.SQLite3_PST_F_DataState;
import sqlancer.sqlite3.oracle.FRT.PST_F.SQLite3_PST_F_Injector;
import sqlancer.sqlite3.oracle.FRT.PST_F.SQLite3_PST_F_Seed;

/**
 * RQ4 被测方法：PST（观测简化版）。
 *
 * <p>每一轮只做：随机合成一条原始查询 → {@code Injector} 往投影列上嵌套一个
 * 目标函数 → 执行注入后的语句并观测函数覆盖，随后直接进入下一轮。不走正式
 * 管线的实参折叠（{@code Folder}）、C5 等价变异（{@code Mutants}）、C7 判定
 * 与缺陷归档；与基线对比只关心"生成了多少语句、成功执行多少、命中了哪些函数"。
 *
 * <p>统计口径与其余 RQ4 基线 harness 一致：一轮一条注入后的原始语句，语句级
 * 累计 total / success，单条语句执行不抛 {@link Throwable} 即记为成功。覆盖
 * 观测直接匹配执行语句的 SQL 文本。
 */
public class SQLite3PST_RQ4 implements TestOracle<SQLite3GlobalState> {

    enum Mode {
        BY_COUNT,
        BY_TIME
    }

    private Mode MODE = Mode.BY_TIME;
    private int MAX_COUNT = 100_000;
    private int DURATION_SECONDS = 10;
    private int REPORT_EVERY_N = 0;
    private int REPORT_EVERY_SECONDS = 0;

    private final SQLite3GlobalState globalState;
    private final SQLite3_PST_F_DataState dataState;

    public SQLite3PST_RQ4(SQLite3GlobalState globalState) {
        this.globalState = globalState;
        this.dataState = new SQLite3_PST_F_DataState(globalState);

        String modeProp = System.getProperty("mode", "time");
        MODE = modeProp.equalsIgnoreCase("count") ? Mode.BY_COUNT : Mode.BY_TIME;

        MAX_COUNT = Integer.getInteger("maxCount", MAX_COUNT);
        DURATION_SECONDS = Integer.getInteger("durationSeconds", DURATION_SECONDS);
        REPORT_EVERY_N = Integer.getInteger("reportEveryN", REPORT_EVERY_N);
        REPORT_EVERY_SECONDS = Integer.getInteger("reportEverySeconds", REPORT_EVERY_SECONDS);
    }

    @Override
    public void check() throws Exception {
        dataState.prepare();

        FunctionCoverageTracker tracker = new FunctionCoverageTracker(0);

        int rounds = 0;
        int total = 0;
        int success = 0;

        long startTime = System.nanoTime();
        long nextReportTime = startTime + REPORT_EVERY_SECONDS * 1_000_000_000L;

        if (MODE == Mode.BY_COUNT) {
            for (int i = 0; i < MAX_COUNT; i++) {
                int[] st = runOne(tracker);
                rounds++;
                total += st[0];
                success += st[1];
                nextReportTime = periodicReport(tracker, startTime, rounds, total, nextReportTime);
            }
        } else {
            long endTimeLimit = startTime + DURATION_SECONDS * 1_000_000_000L;

            while (System.nanoTime() < endTimeLimit) {
                int[] st = runOne(tracker);
                rounds++;
                total += st[0];
                success += st[1];
                nextReportTime = periodicReport(tracker, startTime, rounds, total, nextReportTime);
            }
        }

        long endTime = System.nanoTime();
        double timeSeconds = (endTime - startTime) / 1_000_000_000.0;

        System.out.println("=== Final Statistics ===");
        System.out.println("Mode                 : " + MODE);
        System.out.println("Rounds               : " + rounds);
        System.out.println("Total generated SQL  : " + total);
        System.out.println("Executed successfully: " + success);
        System.out.println("Execution failed     : " + (total - success));

        double successRate = total == 0 ? 0.0 : success * 100.0 / total;
        System.out.printf("Success rate         : %.2f%%%n", successRate);
        System.out.printf("Total time (seconds) : %.2f s%n", timeSeconds);

        tracker.report();
        System.exit(1);
    }

    /**
     * 跑一轮观测：随机原始查询 → 函数注入 → 执行注入后语句。
     *
     * @return {@code [本轮语句数, 其中成功执行数]}；合成/注入失败则返回
     *         {@code [0, 0]}（该轮不产出可观测语句）。
     */
    private int[] runOne(FunctionCoverageTracker tracker) {
        try {
            SQLite3Expression core = SQLite3RandomQuerySynthesizer.generate(globalState,
                    Randomly.smallNumber() + 1);
            if (core == null) {
                return new int[]{0, 0};
            }
            String body = SQLite3Visitor.asString(core).trim();
            if (body.isEmpty()) {
                return new int[]{0, 0};
            }
            SQLite3_PST_F_Seed.Seed seed = SQLite3_PST_F_Seed.lightweight(body);
            SQLite3_PST_F_Injector.Injection injection = SQLite3_PST_F_Injector.inject(seed);
            if (injection == null) {
                return new int[]{0, 0};
            }

            int total = 0;
            int ok = 0;
            total++;
            if (execObserve(injection.sql, tracker)) {
                ok++;
            }
            return new int[]{total, ok};
        } catch (Throwable t) {
            return new int[]{0, 0};
        }
    }

    /** 单条语句执行超时（秒）；驱动自带 queryTimeout 只管锁等待，这里用看门狗调
     *  {@code sqlite3_interrupt} 中断 CPU 上跑飞的查询，防止其占满整轮预算。 */
    private static final int QUERY_TIMEOUT_SECONDS = 5;

    private static final ScheduledExecutorService WATCHDOG =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "pst-rq4-watchdog");
                t.setDaemon(true);
                return t;
            });

    private boolean execObserve(String sql, FunctionCoverageTracker tracker) {
        ScheduledFuture<?> watchdog = null;
        try (Statement s = globalState.getConnection().createStatement()) {
            DB db = underlyingDb(s);
            if (db != null) {
                watchdog = WATCHDOG.schedule(() -> {
                    try {
                        db.interrupt();
                    } catch (Throwable ignore) {
                    }
                }, QUERY_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            }
            s.execute(sql);
            tracker.observe(sql);
            return true;
        } catch (Throwable e) {
            return false;
        } finally {
            if (watchdog != null) {
                watchdog.cancel(false);
            }
        }
    }

    /** 从语句反查底层 sqlite-jdbc {@link DB}，拿不到则返回 {@code null}。 */
    private static DB underlyingDb(Statement s) {
        try {
            java.sql.Connection raw = s.getConnection();
            if (raw instanceof SQLiteConnection) {
                return ((SQLiteConnection) raw).getDatabase();
            }
        } catch (Throwable ignore) {
        }
        return null;
    }

    private long periodicReport(FunctionCoverageTracker tracker,
                                long startTime,
                                int rounds,
                                int total,
                                long nextReportTime) {

        long now = System.nanoTime();
        double elapsedSeconds = (now - startTime) / 1_000_000_000.0;

        if (REPORT_EVERY_N > 0 && rounds % REPORT_EVERY_N == 0) {
            System.out.printf("=== Coverage at %d rounds / %d queries (%.1f s) ===%n",
                    rounds, total, elapsedSeconds);
            tracker.report();
        }

        if (REPORT_EVERY_SECONDS > 0 && now >= nextReportTime) {
            System.out.printf("=== Coverage at %.1f seconds (%d rounds, %d queries) ===%n",
                    elapsedSeconds, rounds, total);
            tracker.report();
            return nextReportTime + REPORT_EVERY_SECONDS * 1_000_000_000L;
        }

        return nextReportTime;
    }
}
