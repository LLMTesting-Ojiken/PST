package sqlancer.sqlite3.oracle.FRT.PST_F.EXAM;

import sqlancer.Randomly;
import sqlancer.common.oracle.TestOracle;
import sqlancer.common.query.SQLQueryAdapter;
import sqlancer.sqlite3.SQLite3GlobalState;
import sqlancer.sqlite3.SQLite3Visitor;
import sqlancer.sqlite3.oracle.SQLite3RandomQuerySynthesizer;

/**
 * RQ4 基线：NoREC 风格的随机查询生成（不做谓词改写，仅生成随机 SELECT 后执行）。
 * 观测口径与其余 RQ4 harness 一致：统计生成语句数、成功执行数与函数覆盖。
 */
public class SQLite3NoREC_RQ4 implements TestOracle<SQLite3GlobalState> {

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

    public SQLite3NoREC_RQ4(SQLite3GlobalState globalState) {
        this.globalState = globalState;

        String modeProp = System.getProperty("mode", "time");
        if (modeProp.equalsIgnoreCase("count")) {
            MODE = Mode.BY_COUNT;
        } else {
            MODE = Mode.BY_TIME;
        }

        MAX_COUNT = Integer.getInteger("maxCount", MAX_COUNT);
        DURATION_SECONDS = Integer.getInteger("durationSeconds", DURATION_SECONDS);
        REPORT_EVERY_N = Integer.getInteger("reportEveryN", REPORT_EVERY_N);
        REPORT_EVERY_SECONDS = Integer.getInteger("reportEverySeconds", REPORT_EVERY_SECONDS);
    }

    @Override
    public void check() throws Exception {

        FunctionCoverageTracker tracker = new FunctionCoverageTracker(0);

        int total = 0;
        int success = 0;
        int fail = 0;

        long startTime = System.nanoTime();
        long nextReportTime = startTime + REPORT_EVERY_SECONDS * 1_000_000_000L;

        if (MODE == Mode.BY_COUNT) {
            for (int i = 0; i < MAX_COUNT; i++) {
                boolean ok = runOne(tracker);
                total++;
                if (ok) {
                    success++;
                } else {
                    fail++;
                }
                nextReportTime = periodicReport(tracker, startTime, total, nextReportTime);
            }
        } else {
            long endTimeLimit = startTime + DURATION_SECONDS * 1_000_000_000L;

            while (System.nanoTime() < endTimeLimit) {
                boolean ok = runOne(tracker);
                total++;
                if (ok) {
                    success++;
                } else {
                    fail++;
                }
                nextReportTime = periodicReport(tracker, startTime, total, nextReportTime);
            }
        }

        long endTime = System.nanoTime();
        double timeSeconds = (endTime - startTime) / 1_000_000_000.0;

        System.out.println("=== Final Statistics ===");
        System.out.println("Mode                 : " + MODE);
        System.out.println("Total generated SQL  : " + total);
        System.out.println("Executed successfully: " + success);
        System.out.println("Execution failed     : " + fail);

        double successRate = total == 0 ? 0.0 : success * 100.0 / total;
        System.out.printf("Success rate         : %.2f%%%n", successRate);
        System.out.printf("Total time (seconds) : %.2f s%n", timeSeconds);

        tracker.report();
        System.exit(1);
    }

    private boolean runOne(FunctionCoverageTracker tracker) {
        String s = SQLite3Visitor.asString(
                SQLite3RandomQuerySynthesizer.generate(
                        globalState, Randomly.smallNumber() + 1
                )
        ) + ";";

        try {
            globalState.executeStatement(new SQLQueryAdapter(s));
            tracker.observe(s);
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    private long periodicReport(FunctionCoverageTracker tracker,
                                long startTime,
                                int total,
                                long nextReportTime) {

        long now = System.nanoTime();
        double elapsedSeconds = (now - startTime) / 1_000_000_000.0;

        if (REPORT_EVERY_N > 0 && total % REPORT_EVERY_N == 0) {
            System.out.printf("=== Coverage at %d queries (%.1f s) ===%n",
                    total, elapsedSeconds);
            tracker.report();
        }

        if (REPORT_EVERY_SECONDS > 0 && now >= nextReportTime) {
            System.out.printf("=== Coverage at %.1f seconds (%d queries) ===%n",
                    elapsedSeconds, total);
            tracker.report();
            return nextReportTime + REPORT_EVERY_SECONDS * 1_000_000_000L;
        }

        return nextReportTime;
    }
}
