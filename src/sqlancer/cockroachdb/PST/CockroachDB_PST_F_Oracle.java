package sqlancer.cockroachdb.PST;

import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import sqlancer.cockroachdb.CockroachDBProvider.CockroachDBGlobalState;

public final class CockroachDB_PST_F_Oracle {

    private static final boolean PERF_ON = !"false".equals(System.getProperty("pstPerf", "true"));
    private static final double PERF_RATE = Double.parseDouble(System.getProperty("pstPerfRate", "0.01"));
    private static final long CUT_MS = Long.getLong("pstCutMs", 10000);
    /**
     * C6（复杂化）默认**开**：方言差异已逐条改成 MySQL 语法（{@code typeof()}→恒真守卫、
     * {@code FILTER (WHERE …)}→{@code CASE}、{@code VALUES} 派生表→表达式派生表、
     * 空安全等值 {@code X IS X}→{@code X <=> X}）。唯一不支持的是窗口帧 {@code EXCLUDE}，
     * 该形态直接放弃（见 {@code CockroachDB_PST_F_Complex#excludeFrame}）。
     * 需要退回旧行为可加 {@code -DpstC6=false}。
     */
    private static final boolean C6_ON = !"false".equals(System.getProperty("pstC6", "true"));
    /** MySQL 侧尚未建立文档断言表（pst-function-spec.tsv 是 SQLite 的），默认关。 */
    private static final boolean SPEC_ON = !"false".equals(System.getProperty("pstSpec", "false"));
    private static final double SPEC_RATE = Double.parseDouble(System.getProperty("pstSpecRate", "0.05"));

    /** 一个守护线程管所有看门狗：不再每条查询新建 Timer（600 q/s 时那是每秒 600 个线程）。 */
    private static final ScheduledExecutorService WATCHDOG = new ScheduledThreadPoolExecutor(1, r -> {
        Thread t = new Thread(r, "pst-watchdog");
        t.setDaemon(true);
        return t;
    });

    private final CockroachDBGlobalState state;
    private final CockroachDB_PST_F_DataState dataState;

    public CockroachDB_PST_F_Oracle(CockroachDBGlobalState state) {
        this.state = state;
        this.dataState = new CockroachDB_PST_F_DataState(state);
    }

    /**
     * 带看门狗的求值。setQueryTimeout 对 SQLite 的原生 step 不生效（实测：5s 设置下递归 CTE 可跑数分钟不停），
     * 只能靠 sqlite3_interrupt（即 Statement.cancel()）。超时按 cut 处理：不参与判定，不产生假差异。
     */
    private static CockroachDB_PST_F_Judge.Obs runGuarded(Statement statement, String sql) {
        ScheduledFuture<?> timer = WATCHDOG.schedule(() -> {
            try {
                statement.cancel();
            } catch (Exception ignored) {
                // 语句已结束时 cancel 会抛，无意义
            }
        }, CUT_MS, TimeUnit.MILLISECONDS);
        try {
            CockroachDB_PST_F_Judge.Obs obs = CockroachDB_PST_F_Judge.run(statement, sql);
            if (obs.error != null && obs.error.contains("interrupt")) {
                return new CockroachDB_PST_F_Judge.Obs(null, null, obs.ms, true, false);
            }
            return obs;
        } finally {
            timer.cancel(false);
        }
    }

    /** 早退原因统计：第一版移植时 checks 有数、判定恒为 0，靠它定位卡在哪一步。 */
    private static final java.util.Map<String, Long> EARLY = new java.util.concurrent.ConcurrentHashMap<>();

    private static final java.util.Map<String, Long> EARLY_COUNT = new java.util.concurrent.ConcurrentHashMap<>();

    private static void earlyReturn(String stage) {
        long n = EARLY.merge(stage, 1L, Long::sum);
        if (n <= 3) {
            System.err.println("PST_EARLY " + stage + " n=" + n);
        }
    }

    public static String earlyReport() {
        String sig = CockroachDB_PST_F_Injector.badSignatures() + CockroachDB_PST_F_Injector.rejects();
        return (EARLY.isEmpty() ? "" : " early=" + EARLY) + sig;
    }

    public void check() throws Exception {
        CockroachDB_PST_F_Injector.census(state.getConnection());
        dataState.prepare();
        CockroachDB_PST_F_Seed.Seed seed = CockroachDB_PST_F_Seed.generate(state);
        if (seed == null) {
            earlyReturn("seed");
            return;
        }
        CockroachDB_PST_F_Injector.Injection injection = CockroachDB_PST_F_Injector.inject(seed);
        if (injection == null) {
            earlyReturn("inject");
            return;
        }
        CockroachDB_PST_F_Folder.Fold fold = CockroachDB_PST_F_Folder.fold(injection);
        if (fold == null) {
            earlyReturn("fold");
            return;
        }
        List<String> mutants = new ArrayList<>(CockroachDB_PST_F_Mutants.generate(fold));
        // 运算符律（IN 展开）不挂在函数上，跟函数律并行产出，两类变体一起判。
        mutants.addAll(CockroachDB_PST_F_Mutants.generateOperators(fold.sql));
        if (mutants.isEmpty()) {
            earlyReturn("mutants." + fold.func);
        }
        List<String> agreed = new ArrayList<>();
        try (Statement statement = state.getConnection().createStatement()) {
            CockroachDB_PST_F_Judge.Obs base = runGuarded(statement, fold.sql);
            if (base.error != null) {
                // BASE 自己就跑不通，说明注入/生成产出的 SQL 不合法，两侧"同错不同文"没有语义可比性。
                long n = EARLY_COUNT.merge("base-error", 1L, Long::sum);
                // 只有"参数个数不对"才是签名问题，可以直接拉黑；其它语法类报错多为载体构造问题，
                // 反复出现同一 (函数, 元数) 才拉黑。以前把 syntax 一律拉黑，黑名单只增不减，
                // 跑一分钟就把几乎所有函数/元数全禁掉，判定数直接卡死不动。
                if (base.error.contains("Incorrect parameter count")) {
                    // 只有"元数装不进函数"是结构性证据；运行期域报错不算，见 Injector#BAD_SIGNATURE
                    CockroachDB_PST_F_Injector.penalize(fold.func, fold.slots.size());
                }
                earlyReturn("base-error");
                if (n <= 4) {
                    System.err.println("PST_BASE_ERR " + base.error + "\nPST_BASE_SQL " + fold.sql);
                }
                return;
            }
            for (String sql : mutants) {
                CockroachDB_PST_F_Judge.Obs actual = runGuarded(statement, sql);
                String rule = CockroachDB_PST_F_Mutants.ruleOf(sql);
                if (actual.error != null && isCarrierEdge(rule, actual.error)) {
                    // 载体律本身是恒等包裹，但 MySQL 在极端数值上会先按包裹表达式的类型收敛再报溢出；
                    // 这时差异来自"包裹改变了类型推断"，不是被检函数的行为，按载体不可用记，不入归档。
                    EARLY_COUNT.merge("carrierEdge", 1L, Long::sum);
                    continue;
                }
                if (actual.error != null && (rule.startsWith("C5:OP") || rule.startsWith("C5:CTX"))) {
                    // 运算符/上下文律是纯文本改写，变体报错说明是我们的改写不合法，不是数据库缺陷
                    long n = EARLY_COUNT.merge("ctxReject", 1L, Long::sum);
                    if (n <= 3) {
                        System.err.println("PST_CTX_REJECT " + rule + " :: " + actual.error);
                    }
                    continue;
                }
                if (!CockroachDB_PST_F_Judge.judge(sql, base, actual)) {
                    // 归档前必须先自证稳定：带 now()/random()/虚表数据的语句两次结果就不同，
                    // 那种差异归不到函数语义上。只在"已判出差异"时多跑两遍，对总开销无影响。
                    CockroachDB_PST_F_Judge.Obs baseAgain = runGuarded(statement, fold.sql);
                    CockroachDB_PST_F_Judge.Obs mutAgain = runGuarded(statement, sql);
                    if (CockroachDB_PST_F_Judge.sameOutcome(baseAgain, base)
                            && CockroachDB_PST_F_Judge.sameOutcome(mutAgain, actual)) {
                        CockroachDB_PST_F_Archive.save(state.getConnection(), fold.func, fold.sql, base, sql, actual);
                    } else {
                        CockroachDB_PST_F_Judge.c5Unstable++;
                    }
                } else {
                    agreed.add(sql);
                    // 单侧超时：以前只计数、不出详情，等于"知道有 3 条但永远查不了"。
                    // 归档出来至少能看出是哪条语句、谁被掐断。
                    if (base.cut != actual.cut) {
                        CockroachDB_PST_F_Archive.save(state.getConnection(), fold.func, fold.sql, base, sql, actual,
                                "CUT");
                    }
                    if (PERF_ON && !base.cut && !actual.cut && base.error == null && actual.error == null
                            && ThreadLocalRandom.current().nextDouble() < PERF_RATE) {
                        // 性能轴：同值已通过才测，避免把不同语义的语句拿来比耗时
                        CockroachDB_PST_F_Judge.Perf perf = CockroachDB_PST_F_Judge.perfCompare(statement, fold.sql, sql);
                        if (perf.suspect) {
                            CockroachDB_PST_F_Archive.save(state.getConnection(), fold.func, fold.sql, base, sql, actual,
                                    "PERF");
                        }
                    }
                }
            }
            // C6：只在“至少一条改写已判一致”的轮次做一次放大，包的是那条一致变体自己改写过的槽
            // （3.4.2）。整表规则改的是调用宽度，不送放大；挑不到可放的槽就跳过这一轮。
            if (C6_ON && !agreed.isEmpty()) {
                String agreedSql = null;
                CockroachDB_PST_F_Folder.Fold foldAmp = null;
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
                    foldAmp = CockroachDB_PST_F_Mutants.foldOf(fold, agreedSql);
                }
                if (foldAmp != null) {
                    String[] complex = CockroachDB_PST_F_Complex.lift(statement, foldAmp);
                    if (complex != null) {
                        CockroachDB_PST_F_Judge.Obs lifted = runGuarded(statement, complex[0]);
                        if (!CockroachDB_PST_F_Judge.judge(complex[0], base, lifted, false)) {
                            // base 好好的、放大变体报错：说明是我们的改写本身不合法（实测全部来自 C6:PRED
                            // 把 GROUP BY / ORDER BY 里的表达式当谓词改），不是数据库缺陷，不入归档。
                            boolean rewriteBroken = base.error == null && lifted.error != null;
                            // 两侧都要自证稳定：base 带时间/随机成分，或放大语句本身不稳，都不归档
                            if (rewriteBroken) {
                                EARLY_COUNT.merge("c6Rewrite", 1L, Long::sum);
                            } else {
                            CockroachDB_PST_F_Judge.Obs baseAgain = runGuarded(statement, fold.sql);
                            CockroachDB_PST_F_Judge.Obs liftedAgain = runGuarded(statement, complex[0]);
                            boolean stable = CockroachDB_PST_F_Judge.sameOutcome(baseAgain, base);
                            boolean stableVar = CockroachDB_PST_F_Judge.sameOutcome(liftedAgain, lifted);
                            if (!stable || !stableVar) {
                                CockroachDB_PST_F_Judge.c6Unstable++;
                            } else {
                                // base 报错、放大变体不报错照常归档：包裹本身保值，消失的是“有没有被求值”
                                // （SQLite 允许 OR/AND 短路，实测 or(1) 被常量折叠），属数据库侧行为，
                                // 不能据此判定代码不等价，更不能因此改生成逻辑。
                                boolean errorSwallowed = base.error != null && lifted.error == null;
                                if (errorSwallowed) {
                                    CockroachDB_PST_F_Complex.errSwallowed++;
                                    CockroachDB_PST_F_Archive.save(state.getConnection(), fold.func, fold.sql, base,
                                            complex[0], lifted, "COMPLEX", complex[1] + "|ERROR_SWALLOWED",
                                            liftedAgain);
                                } else {
                                    CockroachDB_PST_F_Archive.save(state.getConnection(), fold.func, fold.sql, base,
                                            complex[0], lifted, "COMPLEX", complex[1], liftedAgain);
                                }
                            }
                            }
                        }
                    }
                }
            }

            // SPEC：第五条轴（文档性质）。与 C1–C8 无关，独立抽样跑一对语句。
            if (SPEC_ON && ThreadLocalRandom.current().nextDouble() < SPEC_RATE
                    && !CockroachDB_PST_F_Spec.check(statement)) {
                CockroachDB_PST_F_Judge.specViolation++;
                if (CockroachDB_PST_F_Spec.shouldArchive()) {
                    CockroachDB_PST_F_Archive.save(state.getConnection(), "SPEC", CockroachDB_PST_F_Spec.lastLeft,
                            CockroachDB_PST_F_Spec.lastLeftObs, CockroachDB_PST_F_Spec.lastRight,
                            CockroachDB_PST_F_Spec.lastRightObs, "SPEC", CockroachDB_PST_F_Spec.lastRule);
                }
            }
        } catch (Throwable t) {
            if (t instanceof Error) {
                throw (Error) t;      // OOM/栈溢出不能被静默吞掉：线程悄悄死掉会被看成"还在跑"
            }
            // SQLException 等单条语句层面的问题：丢弃这一轮，继续下一轮，但必须留痕
            CockroachDB_PST_F_Judge.oracleFail++;
        }
    }

    /**
     * 载体边界：只认"载体表达式自身"的越界报错（`out of range in 'coalesce(…)'`）。
     * 其它报错一律照常判，避免把"错误被吃掉"这类真差异当噪声抹掉。
     */
    private static boolean isCarrierEdge(String rule, String error) {
        if (rule.endsWith("_ARG_COALESCE") && error.contains("out of range in 'coalesce(")) {
            return true;
        }
        // NULL_GUARD 用的是 CASE 包裹：MySQL 的 CASE 会把实参收敛到 BIGINT/DOUBLE，
        // 遇到 INT64 边界值就先报溢出（实测 abs(...) | ... 报 BIGINT out of range）。
        // 这是"包裹改变了类型推断"，不是被检函数的行为。
        return rule.contains("_NULL_GUARD") && error.contains("out of range in '");
    }

}
