package sqlancer.sqlite3.oracle.FRT.PST_F;

import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import sqlancer.sqlite3.SQLite3GlobalState;

public final class SQLite3_PST_F_Oracle {

    private static final boolean PERF_ON = !"false".equals(System.getProperty("pstPerf", "true"));
    private static final double PERF_RATE = Double.parseDouble(System.getProperty("pstPerfRate", "0.01"));
    private static final long CUT_MS = Long.getLong("pstCutMs", 10000);
    private static final boolean C6_ON = !"false".equals(System.getProperty("pstC6", "true"));
    private static final boolean SPEC_ON = !"false".equals(System.getProperty("pstSpec", "true"));
    private static final double SPEC_RATE = Double.parseDouble(System.getProperty("pstSpecRate", "0.05"));

    /** 一个守护线程管所有看门狗：不再每条查询新建 Timer（600 q/s 时那是每秒 600 个线程）。 */
    private static final ScheduledExecutorService WATCHDOG = new ScheduledThreadPoolExecutor(1, r -> {
        Thread t = new Thread(r, "pst-watchdog");
        t.setDaemon(true);
        return t;
    });

    private final SQLite3GlobalState state;
    private final SQLite3_PST_F_DataState dataState;

    public SQLite3_PST_F_Oracle(SQLite3GlobalState state) {
        this.state = state;
        this.dataState = new SQLite3_PST_F_DataState(state);
    }

    /**
     * 带看门狗的求值。setQueryTimeout 对 SQLite 的原生 step 不生效（实测：5s 设置下递归 CTE 可跑数分钟不停），
     * 只能靠 sqlite3_interrupt（即 Statement.cancel()）。超时按 cut 处理：不参与判定，不产生假差异。
     */
    private static SQLite3_PST_F_Judge.Obs runGuarded(Statement statement, String sql) {
        ScheduledFuture<?> timer = WATCHDOG.schedule(() -> {
            try {
                statement.cancel();
            } catch (Exception ignored) {
                // 语句已结束时 cancel 会抛，无意义
            }
        }, CUT_MS, TimeUnit.MILLISECONDS);
        try {
            SQLite3_PST_F_Judge.Obs obs = SQLite3_PST_F_Judge.run(statement, sql);
            if (obs.error != null && obs.error.contains("interrupt")) {
                return new SQLite3_PST_F_Judge.Obs(null, null, obs.ms, true, false);
            }
            return obs;
        } finally {
            timer.cancel(false);
        }
    }

    public void check() throws Exception {
        dataState.prepare();
        SQLite3_PST_F_Seed.Seed seed = SQLite3_PST_F_Seed.generate(state);
        if (seed == null) {
            return;
        }
        SQLite3_PST_F_Injector.Injection injection = SQLite3_PST_F_Injector.inject(seed);
        if (injection == null) {
            return;
        }
        SQLite3_PST_F_Folder.Fold fold = SQLite3_PST_F_Folder.fold(injection);
        if (fold == null) {
            return;
        }
        List<String> mutants = SQLite3_PST_F_Mutants.generate(fold);
        List<String> agreed = new ArrayList<>();
        try (Statement statement = state.getConnection().createStatement()) {
            SQLite3_PST_F_Judge.Obs base = runGuarded(statement, fold.sql);
            for (String sql : mutants) {
                SQLite3_PST_F_Judge.Obs actual = runGuarded(statement, sql);
                if (!SQLite3_PST_F_Judge.judge(sql, base, actual)) {
                    // 归档前必须先自证稳定：带 now()/random()/虚表数据的语句两次结果就不同，
                    // 那种差异归不到函数语义上。只在"已判出差异"时多跑两遍，对总开销无影响。
                    SQLite3_PST_F_Judge.Obs baseAgain = runGuarded(statement, fold.sql);
                    SQLite3_PST_F_Judge.Obs mutAgain = runGuarded(statement, sql);
                    if (SQLite3_PST_F_Judge.sameOutcome(baseAgain, base)
                            && SQLite3_PST_F_Judge.sameOutcome(mutAgain, actual)) {
                        SQLite3_PST_F_Archive.save(state.getConnection(), fold.func, fold.sql, base, sql, actual);
                    } else {
                        SQLite3_PST_F_Judge.c5Unstable++;
                    }
                } else {
                    agreed.add(sql);
                    // 单侧超时：以前只计数、不出详情，等于"知道有 3 条但永远查不了"。
                    // 归档出来至少能看出是哪条语句、谁被掐断。
                    if (base.cut != actual.cut) {
                        SQLite3_PST_F_Archive.save(state.getConnection(), fold.func, fold.sql, base, sql, actual,
                                "CUT");
                    }
                    if (PERF_ON && !base.cut && !actual.cut && base.error == null && actual.error == null
                            && ThreadLocalRandom.current().nextDouble() < PERF_RATE) {
                        // 性能轴：同值已通过才测，避免把不同语义的语句拿来比耗时
                        SQLite3_PST_F_Judge.Perf perf = SQLite3_PST_F_Judge.perfCompare(statement, fold.sql, sql);
                        if (perf.suspect) {
                            SQLite3_PST_F_Archive.save(state.getConnection(), fold.func, fold.sql, base, sql, actual,
                                    "PERF");
                        }
                    }
                }
            }
            // C6：只在“至少一条改写已判一致”的轮次做一次放大，包的是那条一致变体自己改写过的槽
            // （3.4.2）。整表规则改的是调用宽度，不送放大；挑不到可放的槽就跳过这一轮。
            if (C6_ON && !agreed.isEmpty()) {
                String agreedSql = null;
                SQLite3_PST_F_Folder.Fold foldAmp = null;
                int[] order = new int[agreed.size()];
                for (int i = 0; i < order.length; i++) {
                    order[i] = i;
                }
                for (int i = order.length - 1; i > 0; i--) {
                    int j = ThreadLocalRandom.current().nextInt(i + 1);
                    int t = order[i];
                    order[i] = order[j];
                    order[j] = t;
                }
                for (int i = 0; i < order.length && foldAmp == null; i++) {
                    agreedSql = agreed.get(order[i]);
                    foldAmp = SQLite3_PST_F_Mutants.foldOf(fold, agreedSql);
                }
                if (foldAmp != null) {
                    String[] complex = SQLite3_PST_F_Complex.lift(statement, foldAmp);
                    if (complex != null) {
                        SQLite3_PST_F_Judge.Obs lifted = runGuarded(statement, complex[0]);
                        if (!SQLite3_PST_F_Judge.judge(complex[0], base, lifted, false)) {
                            // 两侧都要自证稳定：base 带时间/随机成分，或放大语句本身不稳，都不归档
                            SQLite3_PST_F_Judge.Obs baseAgain = runGuarded(statement, fold.sql);
                            SQLite3_PST_F_Judge.Obs liftedAgain = runGuarded(statement, complex[0]);
                            boolean stable = SQLite3_PST_F_Judge.sameOutcome(baseAgain, base);
                            boolean stableVar = SQLite3_PST_F_Judge.sameOutcome(liftedAgain, lifted);
                            if (!stable || !stableVar) {
                                SQLite3_PST_F_Judge.c6Unstable++;
                            } else {
                                // base 报错、放大变体不报错照常归档：包裹本身保值，消失的是“有没有被求值”
                                // （SQLite 允许 OR/AND 短路，实测 or(1) 被常量折叠），属数据库侧行为，
                                // 不能据此判定代码不等价，更不能因此改生成逻辑。
                                boolean errorSwallowed = base.error != null && lifted.error == null;
                                if (errorSwallowed) {
                                    SQLite3_PST_F_Complex.errSwallowed++;
                                    SQLite3_PST_F_Archive.save(state.getConnection(), fold.func, fold.sql, base,
                                            complex[0], lifted, "COMPLEX", complex[1] + "|ERROR_SWALLOWED",
                                            liftedAgain);
                                } else {
                                    SQLite3_PST_F_Archive.save(state.getConnection(), fold.func, fold.sql, base,
                                            complex[0], lifted, "COMPLEX", complex[1], liftedAgain);
                                }
                            }
                        }
                    }
                }
            }

            // SPEC：第五条轴（文档性质）。与 C1–C8 无关，独立抽样跑一对语句。
            if (SPEC_ON && ThreadLocalRandom.current().nextDouble() < SPEC_RATE
                    && !SQLite3_PST_F_Spec.check(statement)) {
                SQLite3_PST_F_Judge.specViolation++;
                if (SQLite3_PST_F_Spec.shouldArchive()) {
                    SQLite3_PST_F_Archive.save(state.getConnection(), "SPEC", SQLite3_PST_F_Spec.lastLeft,
                            SQLite3_PST_F_Spec.lastLeftObs, SQLite3_PST_F_Spec.lastRight,
                            SQLite3_PST_F_Spec.lastRightObs, "SPEC", SQLite3_PST_F_Spec.lastRule);
                }
            }
        } catch (Throwable t) {
            if (t instanceof Error) {
                throw (Error) t;      // OOM/栈溢出不能被静默吞掉：线程悄悄死掉会被看成"还在跑"
            }
            // SQLException 等单条语句层面的问题：丢弃这一轮，继续下一轮，但必须留痕
            SQLite3_PST_F_Judge.oracleFail++;
        }
    }

}
