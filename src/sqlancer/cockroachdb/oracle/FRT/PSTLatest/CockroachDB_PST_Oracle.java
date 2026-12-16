package sqlancer.cockroachdb.oracle.FRT.PSTLatest;

import sqlancer.cockroachdb.CockroachDBProvider;
import sqlancer.cockroachdb.CockroachDBVisitor;
import sqlancer.cockroachdb.oracle.FRT.CockroachDBFRTOracle;
import sqlancer.cockroachdb.oracle.FRT.PSTLatest.CockroachDB_PST_ParameterFolder.ParameterFoldResult;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Constructor;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import sqlancer.common.query.SQLQueryAdapter;
import sqlancer.common.query.SQLancerResultSet;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.regex.Pattern;

public class CockroachDB_PST_Oracle extends CockroachDBFRTOracle {

    private final CockroachDBProvider.CockroachDBGlobalState globalState;
    private final CockroachDB_PST_MutatorEngine cockroachPstMutatorEngine;
    private final CockroachDB_PST_RulePlanner rulePlanner;
    private final CockroachDB_PST_PatentState patentState;
    private final Map<String, CockroachDB_PST_TransformationPlan> currentPlans = new LinkedHashMap<>();

    private static final boolean ENABLE_WHITE_LIST = Boolean.getBoolean("pst.cockroach.whitelist");
    private static final boolean ENABLE_PERFORMANCE_MONITOR = Boolean.parseBoolean(
            System.getProperty("pst.cockroach.performance", "true"));

    private static final boolean ENABLE_EXCEPTION_DIVERGENCE_DETECTION = Boolean.parseBoolean(
            System.getProperty("pst.cockroach.exceptions", "true"));
    private static final boolean ENABLE_SELF_VALIDATION_GUARD = true;

    private static final long SEVERE_PERF_MS_THRESHOLD = Math.max(1,
            Long.getLong("pst.cockroachdb.performanceMinMs", 250L));
    private static final double SEVERE_PERF_RATIO_THRESHOLD = Math.max(1.0,
            Double.parseDouble(System.getProperty("pst.cockroachdb.performanceRatio", "10.0")));
    private static final int PLAN_SAMPLE_PERCENT = Math.max(0, Math.min(100,
            Integer.getInteger("pst.cockroachdb.planSamplePercent", 1)));

    private static final Set<String> TARGET_FUNCTIONS = new HashSet<>();

    private static Constructor<?> resultConstructor;
    // Metadata belongs to each execution, including zero-row results.
    private final Map<Object, List<Integer>> resultTypes = new IdentityHashMap<>();
    private final Map<Object, Map<List<?>, Integer>> canonicalRows = new IdentityHashMap<>();
    // Values do not retain their weak state keys; counters survive Main creating a new Oracle.
    private static final Map<CockroachDBProvider.CockroachDBGlobalState, Map<String, Long>> COVERAGE =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Set<CockroachDBProvider.CockroachDBGlobalState> TIMEOUT_CONFIGURED =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final int PIPELINE_EVERY = Math.max(0,
            Integer.getInteger("pst.cockroachdb.pipelineEvery", 50000));
    private static final AtomicLong PIPELINE_ATTEMPTS = new AtomicLong();
    private static final AtomicLong MAX_SQL_NANOS = new AtomicLong();
    private static final AtomicLong MAX_RESULT_ROWS = new AtomicLong();
    private static final AtomicLong DIAGNOSTIC_BASELINES = new AtomicLong();
    private static final AtomicLong DIAGNOSTIC_SAMPLES = new AtomicLong();
    private static final Map<String, LongAdder> PIPELINE = new ConcurrentHashMap<>();

    private static final int DIAGNOSTIC_EVERY = Math.max(0,
            Integer.getInteger("pst.cockroachdb.sampleEvery", 0));
    private static final int DIAGNOSTIC_LIMIT = Math.max(0,
            Integer.getInteger("pst.cockroachdb.sampleLimit", 10));
    private static final int DIAGNOSTIC_RESULT_ROWS = Math.max(1,
            Integer.getInteger("pst.cockroachdb.sampleResultRows", 20));

    private static void pipelineCount(String event) {
        PIPELINE.computeIfAbsent(event, ignored -> new LongAdder()).increment();
    }

    private static void pipelineAdd(String event, long value) {
        PIPELINE.computeIfAbsent(event, ignored -> new LongAdder()).add(value);
    }

    private static long pipelineValue(String event) {
        LongAdder value = PIPELINE.get(event);
        return value == null ? 0 : value.sum();
    }

    private static long percentage(String numerator, String denominator) {
        long den = pipelineValue(denominator);
        return den == 0 ? 0 : Math.round(100.0 * pipelineValue(numerator) / den);
    }

    private static long averageMillis(String nanos, String count) {
        long n = pipelineValue(count);
        return n == 0 ? 0 : pipelineValue(nanos) / n / 1_000_000L;
    }

    private static void updateMaximum(AtomicLong maximum, long value) {
        long current;
        while (value > (current = maximum.get()) && !maximum.compareAndSet(current, value)) { }
    }

    private static String topEvents(String prefix, int limit) {
        List<Map.Entry<String, LongAdder>> entries = new ArrayList<>();
        for (Map.Entry<String, LongAdder> entry : PIPELINE.entrySet())
            if (entry.getKey().startsWith(prefix)) entries.add(entry);
        entries.sort((a,b)->Long.compare(b.getValue().sum(),a.getValue().sum()));
        List<String> result=new ArrayList<>();
        for(int i=0;i<Math.min(limit,entries.size());i++)
            result.add(entries.get(i).getKey().substring(prefix.length())+":"+entries.get(i).getValue().sum());
        return result.toString();
    }

    private Map<String,List<String>> primaryKeyAnchors() {
        Map<String,List<String>> anchors=new HashMap<>();
        for(sqlancer.cockroachdb.CockroachDBSchema.CockroachDBTable table:
                globalState.getSchema().getDatabaseTables()) {
            if(table.isView())continue;
            List<String> columns=new ArrayList<>();
            for(sqlancer.cockroachdb.CockroachDBSchema.CockroachDBColumn column:table.getColumns())
                if(column.isPrimaryKey())columns.add(column.getName());
            // SHOW COLUMNS exposes SQLancer's automatically-created hidden rowid, but some
            // CockroachDB versions do not annotate its `indices` text as "primary". It is still
            // a valid unique row anchor when it is present in the schema. Explicit PK columns
            // remain preferred and rowid is never invented for a table that does not expose it.
            if(columns.isEmpty())for(sqlancer.cockroachdb.CockroachDBSchema.CockroachDBColumn column:
                    table.getColumns())if("rowid".equalsIgnoreCase(column.getName())) {
                columns.add(column.getName());break;
            }
            if(!columns.isEmpty())anchors.put(table.getName().toLowerCase(Locale.ROOT),columns);
        }
        return anchors;
    }

    private static String topPlanSurvival(int limit) {
        final String prefix = "rule-plan-sampled/";
        List<Map.Entry<String, LongAdder>> entries = new ArrayList<>();
        for (Map.Entry<String, LongAdder> entry : PIPELINE.entrySet()) {
            if (entry.getKey().startsWith(prefix)) entries.add(entry);
        }
        entries.sort((a, b) -> Long.compare(b.getValue().sum(), a.getValue().sum()));
        List<String> result = new ArrayList<>();
        for (int i = 0; i < Math.min(limit, entries.size()); i++) {
            String rule = entries.get(i).getKey().substring(prefix.length());
            long sampled = entries.get(i).getValue().sum();
            long diverse = pipelineValue("rule-plan-diverse/" + rule);
            long unavailable = pipelineValue("rule-plan-unavailable/" + rule);
            long comparable = sampled - unavailable;
            long survivalPct = comparable <= 0 ? 0 : Math.round(100.0 * diverse / comparable);
            result.add(rule + ":" + diverse + "/" + comparable + "=" + survivalPct + "%");
        }
        return result.toString();
    }

    private static String topRuleNonEmpty(int limit) {
        final String prefix = "rule-executed/";
        List<Map.Entry<String, LongAdder>> entries = new ArrayList<>();
        for (Map.Entry<String, LongAdder> entry : PIPELINE.entrySet()) {
            if (entry.getKey().startsWith(prefix)) entries.add(entry);
        }
        entries.sort((a, b) -> Long.compare(b.getValue().sum(), a.getValue().sum()));
        List<String> result = new ArrayList<>();
        for (int i = 0; i < Math.min(limit, entries.size()); i++) {
            String rule = entries.get(i).getKey().substring(prefix.length());
            long executed = entries.get(i).getValue().sum();
            long nonEmpty = pipelineValue("rule-non-empty-baseline/" + rule);
            long nonEmptyPct = executed == 0 ? 0 : Math.round(100.0 * nonEmpty / executed);
            result.add(rule + ":" + nonEmpty + "/" + executed + "=" + nonEmptyPct + "%");
        }
        return result.toString();
    }

    private static void beginPipelineAttempt() {
        long attempts = PIPELINE_ATTEMPTS.incrementAndGet();
        if (PIPELINE_EVERY <= 0 || attempts % PIPELINE_EVERY != 0) return;
        System.out.println("[CockroachDB PST batch] attempts=" + attempts
                + " generated=" + pipelineValue("generated")
                + " injected=" + pipelineValue("injected")
                + " foldSkipped=" + pipelineValue("fold-skipped")
                + " unsafeSkipped=" + pipelineValue("unsafe-skipped")
                + " noMutation=" + pipelineValue("no-mutation")
                + " mutationsGenerated=" + pipelineValue("mutations-generated")
                + " mutationsSelected=" + pipelineValue("mutations-selected")
                + " valueEquivalentGenerated=" + pipelineValue("value-equivalent-generated")
                + " valueEquivalentSelected=" + pipelineValue("value-equivalent-selected")
                + " valueEquivalentCompared=" + pipelineValue("value-equivalent-compared")
                + " valueEquivalentCandidates=" + pipelineValue("value-equivalent-candidate")
                + " valueEquivalentRecheckRejected=" + pipelineValue("value-equivalent-recheck-rejected")
                + " valueEquivalentStable=" + pipelineValue("value-equivalent-stable")
                + " baselinesOk=" + pipelineValue("baseline-success")
                + " baselinesError=" + pipelineValue("baseline-error")
                + " emptyBaselines=" + pipelineValue("empty-baseline")
                + " nonEmptyBaselines=" + pipelineValue("non-empty-baseline")
                + " emptyBaselinePct=" + percentage("empty-baseline", "baseline-success") + "%"
                + " mutationsOk=" + pipelineValue("mutation-success")
                + " mutationsError=" + pipelineValue("mutation-error")
                + " compared=" + pipelineValue("compared")
                + " orderOnly=" + pipelineValue("order-only")
                + " candidates=" + pipelineValue("candidate")
                + " semanticCandidates=" + pipelineValue("candidate/semantic")
                + " exceptionCandidates=" + pipelineValue("candidate/exception")
                + " performanceCandidates=" + pipelineValue("candidate/performance")
                + " recheckRejected=" + pipelineValue("recheck-rejected")
                + " stableDifference=" + pipelineValue("stable-difference")
                + " archiveDuplicates=" + pipelineValue("archive-duplicate")
                + " planSampled=" + pipelineValue("plan-sampled")
                + " planDiverse=" + pipelineValue("plan-diverse")
                + " planOptDiverse=" + pipelineValue("plan-opt-diverse")
                + " planPhysicalDiverse=" + pipelineValue("plan-physical-diverse")
                + " planIdentical=" + pipelineValue("plan-identical")
                + " planUnavailable=" + pipelineValue("plan-unavailable")
                + " sql=" + pipelineValue("sql-executions")
                + " sqlOkPct=" + percentage("sql-success", "sql-executions")
                + " resultRows=" + pipelineValue("result-rows")
                + " avgSqlMs=" + averageMillis("sql-nanos", "sql-executions")
                + " maxSqlMs=" + MAX_SQL_NANOS.get()/1_000_000L
                + " maxResultRows=" + MAX_RESULT_ROWS.get()
                + " baselineErrorTop=" + topEvents("baseline-error/",3)
                + " functionTop=" + topEvents("function/",5)
                + " ruleTop=" + topEvents("rule/",5)
                + " plannedGeneratedTop=" + topEvents("planned-generated/",7)
                + " selectedFamilyTop=" + topEvents("selected-family/",7)
                + " familyExecutedTop=" + topEvents("family-executed/",6)
                + " ruleExecutedTop=" + topEvents("rule-executed/",5)
                + " ruleNonEmptyTop=" + topRuleNonEmpty(5)
                + " rulePlanSurvivalTop=" + topPlanSurvival(5));
    }

    private void count(String function, String event) {
        synchronized (COVERAGE) {
            COVERAGE.computeIfAbsent(globalState, ignored -> new TreeMap<>())
                    .merge(function + ":" + event, 1L, Long::sum);
        }
    }

    /** Execution counts, distinct from the injector's construction counts. No SQL is printed. */
    public static Map<String, Long> getExecutionCoverage(CockroachDBProvider.CockroachDBGlobalState state) {
        synchronized (COVERAGE) {
            return Collections.unmodifiableMap(new TreeMap<>(COVERAGE.getOrDefault(state, Collections.emptyMap())));
        }
    }

    private static Method reportBugMethod;
    private static Field exField;
    private static Field columnsField;

    static {
        try {
            Class<?> parentClass = CockroachDBFRTOracle.class;
            Class<?> mutatedResultClass = Class.forName(
                    "sqlancer.cockroachdb.oracle.FRT.CockroachDBFRTOracle$MutatedResult"
            );

            resultConstructor = mutatedResultClass.getDeclaredConstructor();
            resultConstructor.setAccessible(true);

            reportBugMethod = parentClass.getDeclaredMethod(
                    "reportIndustrialBug",
                    String.class,
                    String.class,
                    mutatedResultClass,
                    String.class,
                    int.class,
                    List.class,
                    List.class,
                    List.class
            );
            reportBugMethod.setAccessible(true);

            exField = mutatedResultClass.getDeclaredField("ex");
            exField.setAccessible(true);

            columnsField = mutatedResultClass.getDeclaredField("columns");
            columnsField.setAccessible(true);

        } catch (Exception e) {
            throw new RuntimeException(
                    "Failed to initialize reflective access to parent private members in CockroachDB_PST_Oracle",
                    e
            );
        }
    }

    public CockroachDB_PST_Oracle(
            CockroachDBProvider.CockroachDBGlobalState globalState
    ) {
        super(globalState);
        this.globalState = globalState;
        this.cockroachPstMutatorEngine = new CockroachDB_PST_MutatorEngine();
        this.rulePlanner = new CockroachDB_PST_RulePlanner();
        this.patentState = CockroachDB_PST_PatentState.shared();
        if(TIMEOUT_CONFIGURED.add(globalState)){
            int timeoutSeconds=Math.max(1,Integer.getInteger("pst.cockroachdb.queryTimeoutSeconds",5));
            try(Statement statement=globalState.getConnection().createStatement()){
                statement.execute("SET statement_timeout = '"+timeoutSeconds+"s'");
            }catch(SQLException ex){
                TIMEOUT_CONFIGURED.remove(globalState);
                throw new IllegalStateException("Cannot configure CockroachDB PST statement timeout",ex);
            }
        }
    }

    /** Keep the parent's result shape for existing reports, but capture JDBC types
     * during the original execution, not by executing the query a second time. */
    private Object invokeExec(String sql) {
        sql = executableSQL(sql);
        long executionStart = System.nanoTime();
        pipelineCount("sql-executions");
        final Object result;
        try {
            result = resultConstructor.newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot construct execution result", e);
        }
        List<List<String>> rows = new ArrayList<>();
        List<Integer> types = new ArrayList<>();
        int maxRows=Math.max(1,Integer.getInteger("pst.cockroachdb.maxResultRows",10000));
        long maxBytes=Math.max(1024L,Long.getLong("pst.cockroachdb.maxResultBytes",16L*1024L*1024L));
        long resultBytes=0;
        try (SQLancerResultSet rs = globalState.executeStatementAndGet(new SQLQueryAdapter(sql, false))) {
            if (rs == null) throw new IllegalStateException("SELECT returned no result set");
            int count = rs.getColumnCount();
            for (int i = 1; i <= count; i++) types.add(jdbcType(rs.getType(i)));
            while (rs.next()) {
                if(rows.size()>=maxRows)throw new SQLException("PST result row limit exceeded: "+maxRows,"54000");
                List<String> row = new ArrayList<>();
                for (int i = 1; i <= count; i++) {
                    String value=rs.getString(i);row.add(value);
                    if(value!=null)resultBytes+=value.length()*2L;
                }
                if(resultBytes>maxBytes)throw new SQLException("PST result byte limit exceeded: "+maxBytes,"54000");
                rows.add(row);
            }
        } catch (AssertionError wrapper) {
            // SQLQueryAdapter.checkException wraps unexpected JDBC errors in an
            // AssertionError. Capture only JDBC-backed wrappers; real assertions
            // and VM errors must still propagate.
            Throwable databaseError = findDatabaseError(wrapper);
            if (databaseError == null) throw wrapper;
            storeExecutionException(result, databaseError);
        } catch (Exception ex) {
            storeExecutionException(result, ex);
        }
        try { columnsField.set(result, rows); }
        catch (IllegalAccessException e) { throw new IllegalStateException("Cannot save result rows", e); }
        resultTypes.put(result, types);
        pipelineAdd("result-rows", rows.size());
        long executionNanos=System.nanoTime()-executionStart;
        pipelineAdd("sql-nanos", executionNanos);
        updateMaximum(MAX_SQL_NANOS,executionNanos);
        updateMaximum(MAX_RESULT_ROWS,rows.size());
        pipelineCount(hasException(result) ? "sql-error" : "sql-success");
        return result;
    }

    private static int jdbcType(String name) {
        if (name == null) return Types.OTHER;
        String type = name.toUpperCase(Locale.ROOT);
        if (type.contains("DECIMAL") || type.contains("NUMERIC")) return Types.NUMERIC;
        if (type.contains("INT")) return Types.BIGINT;
        if (type.contains("FLOAT") || type.contains("DOUBLE") || type.contains("REAL")) return Types.DOUBLE;
        if (type.contains("BOOL")) return Types.BOOLEAN;
        if (type.contains("CHAR") || type.contains("STRING") || type.contains("TEXT")) return Types.VARCHAR;
        if (type.contains("BYTE") || type.contains("BLOB")) return Types.BINARY;
        if (type.contains("DATE") && !type.contains("TIME")) return Types.DATE;
        if (type.contains("TIME")) return Types.TIMESTAMP;
        if (type.contains("ARRAY")) return Types.ARRAY;
        return Types.OTHER;
    }

    private static Throwable findDatabaseError(Throwable error) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cause = error; cause != null && seen.add(cause); cause = cause.getCause()) {
            if (cause instanceof java.sql.SQLException) return cause;
        }
        return null;
    }

    private void storeExecutionException(Object result, Throwable exception) {
        try { exField.set(result, exception); }
        catch (IllegalAccessException ex) { throw new IllegalStateException("Cannot save execution exception", ex); }
    }

    private boolean claimDiagnosticSample(long baselineNumber) {
        if (DIAGNOSTIC_EVERY <= 0 || DIAGNOSTIC_LIMIT <= 0
                || baselineNumber % DIAGNOSTIC_EVERY != 0) return false;
        while (true) {
            long current = DIAGNOSTIC_SAMPLES.get();
            if (current >= DIAGNOSTIC_LIMIT) return false;
            if (DIAGNOSTIC_SAMPLES.compareAndSet(current, current + 1)) return true;
        }
    }

    private String diagnosticResult(Object result) {
        if (result == null) return "<null result>";
        if (hasException(result)) return "EXCEPTION[" + exceptionCategory(result) + "]: "
                + getExceptionMessage(result);
        try {
            List<?> rows = (List<?>) columnsField.get(result);
            int shown = Math.min(rows.size(), DIAGNOSTIC_RESULT_ROWS);
            return "rows=" + rows.size() + " data=" + rows.subList(0, shown)
                    + (shown < rows.size() ? " ... <" + (rows.size() - shown) + " more rows>" : "");
        } catch (IllegalAccessException ex) {
            throw new IllegalStateException("Cannot read diagnostic result", ex);
        }
    }

    private synchronized void printDiagnosticSample(long baselineNumber, String function, String rule,
            String baselineSQL, Object baselineResult, long baselineMs,
            String mutatedSQL, Object mutatedResult, long mutatedMs) {
        long sample = DIAGNOSTIC_SAMPLES.get();
        System.out.println("\n========== [CockroachDB PST sample " + sample + "/" + DIAGNOSTIC_LIMIT
                + "; baseline=" + baselineNumber + "] ==========");
        System.out.println("function=" + function + " rule=" + rule);
        System.out.println("[BASELINE SQL]\n" + executableSQL(baselineSQL));
        System.out.println("[BASELINE RESULT] timeMs=" + baselineMs + "\n" + diagnosticResult(baselineResult));
        System.out.println("[MUTATION SQL]\n" + executableSQL(mutatedSQL));
        System.out.println("[MUTATION RESULT] timeMs=" + mutatedMs + "\n" + diagnosticResult(mutatedResult));
        System.out.println("========== [CockroachDB PST sample end] ==========\n");
    }

    private static final class PlanProfile {
        final String optimized, physical;
        PlanProfile(String optimized, String physical) {
            this.optimized = optimized; this.physical = physical;
        }
        boolean available() { return optimized != null || physical != null; }
    }

    private String planFingerprint(String explainPrefix, String sql) {
        sql = executableSQL(sql);
        try (Statement statement = globalState.getConnection().createStatement();
             java.sql.ResultSet result = statement.executeQuery(explainPrefix + sql)) {
            StringBuilder fingerprint = new StringBuilder();
            while (result.next()) fingerprint.append(result.getString(1)).append('\n');
            return fingerprint.toString();
        } catch (SQLException ex) {
            return null;
        }
    }

    private PlanProfile planProfile(String sql) {
        return new PlanProfile(planFingerprint("EXPLAIN (OPT) ", sql),
                planFingerprint("EXPLAIN ", sql));
    }

    private void samplePlanDiversity(String function, String rule, String baselineSQL, String mutatedSQL,
            Map<String, PlanProfile> planCache) {
        if (PLAN_SAMPLE_PERCENT <= 0 || ThreadLocalRandom.current().nextInt(100) >= PLAN_SAMPLE_PERCENT) return;
        pipelineCount("plan-sampled");
        pipelineCount("rule-plan-sampled/" + rule);
        PlanProfile baselinePlan = planCache.containsKey(baselineSQL)
                ? planCache.get(baselineSQL) : planProfile(baselineSQL);
        planCache.putIfAbsent(baselineSQL, baselinePlan);
        PlanProfile mutatedPlan = planProfile(mutatedSQL);
        if (baselinePlan == null || mutatedPlan == null || !baselinePlan.available() || !mutatedPlan.available()) {
            pipelineCount("plan-unavailable");
            pipelineCount("rule-plan-unavailable/" + rule);
        } else if (Objects.equals(baselinePlan.optimized, mutatedPlan.optimized)
                && Objects.equals(baselinePlan.physical, mutatedPlan.physical)) {
            pipelineCount("plan-identical");
            pipelineCount("rule-plan-identical/" + rule);
        } else {
            pipelineCount("plan-diverse");
            pipelineCount("rule-plan-diverse/" + rule);
            patentState.recordPlan(function, currentPlans.get(rule), "path-diverse");
            if (!Objects.equals(baselinePlan.optimized, mutatedPlan.optimized)) {
                pipelineCount("plan-opt-diverse");
                pipelineCount("rule-plan-opt-diverse/" + rule);
            } else {
                pipelineCount("plan-physical-diverse");
                pipelineCount("rule-plan-physical-diverse/" + rule);
            }
        }
    }

    /** The shared visitor inserts random join hints. PST compares expressions,
     * so let the optimizer choose a feasible join implementation for both queries. */
    private static String removeJoinHints(String sql) {
        String code = codeOnly(sql);
        java.util.regex.Matcher m = Pattern.compile("(?i)\\b(?:INNER|CROSS|OUTER)\\s+(HASH|MERGE|LOOKUP)\\s+(?=JOIN\\b)").matcher(code);
        StringBuilder result = new StringBuilder(sql);
        while (m.find()) {
            for (int i = m.start(1); i < m.end(1); i++) result.setCharAt(i, ' ');
        }
        return result.toString();
    }

    /** PST anchors are parser-side markers used only while folding the injected
     * function call. They must not reach CockroachDB: some functions do not
     * accept a comment between the function name and its opening parenthesis. */
    private static String executableSQL(String sql) {
        if (sql == null) return null;
        return sql.replaceAll("(?is)/\\*\\s*PST_ANCHOR(?::[^*]*)?\\*/", "");
    }

    private void invokeReportBug(
            String rawSQL,
            String baselineSQL,
            Object baselineResult,
            String foldedSQL,
            int mutationCount,
            List<String> failedTags,
            List<String> failedSQLs,
            List<Object> failedResults
    ) {
        try {
            reportBugMethod.invoke(
                    this,
                    rawSQL,
                    baselineSQL,
                    baselineResult,
                    foldedSQL,
                    mutationCount,
                    failedTags,
                    failedSQLs,
                    failedResults
            );
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof AssertionError) throw (AssertionError) cause;
            throw new RuntimeException(cause != null ? cause : e);
        } catch (Exception e) {
            throw new IllegalStateException("Report industrial bug failed", e);
        }
    }

    private boolean hasException(Object resultObj) {
        if (resultObj == null) {
            return false;
        }

        try {
            return exField.get(resultObj) != null;
        } catch (IllegalAccessException ex) {
            throw new IllegalStateException("Cannot inspect execution exception", ex);
        }
    }

    /** Inspect every OVER clause, including aggregate windows. Named/partition-only
     * windows are deliberately excluded: they do not establish the injector's ordering. */
    private boolean containsUnsafeWindowFunction(String sql) {
        String code = codeOnly(sql);
        java.util.regex.Matcher matcher = Pattern.compile("(?i)\\bOVER\\b").matcher(code);
        while (matcher.find()) {
            int open = matcher.end();
            while (open < code.length() && Character.isWhitespace(code.charAt(open))) open++;
            if (open == code.length() || code.charAt(open) != '(') return true;
            int close = CockroachDB_PST_ParameterFolder.findMatchingParen(code, open);
            if (close < 0) return true;
            String body = code.substring(open + 1, close);
            if (!hasTopLevelOrderBy(body)) return true;
        }
        return false;
    }

    private boolean hasExpectedTargetWindow(String sql, ParameterFoldResult pfr) {
        if (pfr.functionKind != CockroachDB_PST_FPSMRegistry.FunctionKind.WINDOW
                && pfr.functionKind != CockroachDB_PST_FPSMRegistry.FunctionKind.AGGREGATE) return true;
        String suffix = codeOnly(sql).substring(pfr.callEnd);
        java.util.regex.Matcher over = Pattern.compile("(?i)^\\s*OVER\\s*\\(").matcher(suffix);
        if (!over.find()) return false;
        int open = over.end() - 1;
        int close = CockroachDB_PST_ParameterFolder.findMatchingParen(suffix, open);
        if (close < 0) return false;
        String body = suffix.substring(open + 1, close);
        return hasTopLevelOrderBy(body) && Pattern.compile("(?i)\\bROWS\\s+BETWEEN\\s+UNBOUNDED\\s+"
                + "PRECEDING\\s+AND\\s+UNBOUNDED\\s+FOLLOWING\\b").matcher(body).find();
    }

    private boolean hasUnsafeLimit(String sql) {
        // Even an ORDER BY may have ties. The generated witness needs no LIMIT/OFFSET.
        return Pattern.compile("(?i)\\b(?:LIMIT|OFFSET)\\b").matcher(codeOnly(sql)).find();
    }

    private boolean hasTopLevelOrderBy(String code) {
        java.util.regex.Matcher m = Pattern.compile("(?i)\\bORDER\\s+BY\\b").matcher(code);
        int depth = 0, cursor = 0;
        while (m.find()) {
            for (; cursor < m.start(); cursor++) {
                if (code.charAt(cursor) == '(') depth++;
                else if (code.charAt(cursor) == ')') depth--;
            }
            if (depth == 0) return true;
        }
        return false;
    }

    private boolean containsVolatileExpression(String sql) {
        String code = codeOnly(sql);
        java.util.regex.Matcher m = Pattern.compile("(?i)\\b([A-Z_][A-Z_0-9]*)\\s*\\(").matcher(code);
        while (m.find()) {
            String name = m.group(1).toUpperCase(Locale.ROOT);
            CockroachDB_PST_FPSMRegistry.FunctionSemanticModel model = CockroachDB_PST_FPSMRegistry.getModel(name);
            if ((model != null && model.getVolatility(1) == CockroachDB_PST_FPSMRegistry.Volatility.VOLATILE)
                    || Arrays.asList("RANDOM", "UUID_V4", "UNIQUE_ROWID", "STATEMENT_TIMESTAMP",
                    "TRANSACTION_TIMESTAMP", "NEXTVAL", "CURRVAL", "SETVAL").contains(name)) return true;
        }
        return false;
    }

    private boolean isUnsupportedSyntax(String sql) {
        return sql == null || Pattern.compile("(?i)\\b(?:TRANSACTION|COMMIT|ROLLBACK)\\b")
                .matcher(codeOnly(sql)).find();
    }

    private boolean containsNonDeterministicTime(String sql) {
        return Pattern.compile("(?i)\\b(?:NOW\\s*\\(|CURRENT_TIMESTAMP|CURRENT_DATE|CURRENT_TIME|"
                + "LOCALTIME|LOCALTIMESTAMP|CLOCK_TIMESTAMP\\s*\\()").matcher(codeOnly(sql)).find();
    }

    /** Preserve offsets while masking literals, identifiers and nested comments. */
    private static String codeOnly(String sql) {
        if (sql == null) return "";
        char[] code = sql.toCharArray();
        for (int i = 0; i < code.length;) {
            int start = i;
            char ch = sql.charAt(i);
            if (ch == '\'' || ch == '"') {
                boolean escaped = ch == '\'' && i > 0 && (sql.charAt(i - 1) == 'e' || sql.charAt(i - 1) == 'E')
                        && (i < 2 || !Character.isJavaIdentifierPart(sql.charAt(i - 2)));
                i++;
                while (i < code.length) {
                    if (escaped && sql.charAt(i) == '\\') { i = Math.min(code.length, i + 2); continue; }
                    if (sql.charAt(i++) == ch) {
                        if (i < code.length && sql.charAt(i) == ch) { i++; continue; }
                        break;
                    }
                }
            } else if (ch == '-' && i + 1 < code.length && sql.charAt(i + 1) == '-') {
                while (i < code.length && sql.charAt(i) != '\n') i++;
            } else if (ch == '/' && i + 1 < code.length && sql.charAt(i + 1) == '*') {
                i += 2; int nesting = 1;
                while (i < code.length && nesting > 0) {
                    if (i + 1 < code.length && sql.startsWith("/*", i)) { nesting++; i += 2; }
                    else if (i + 1 < code.length && sql.startsWith("*/", i)) { nesting--; i += 2; }
                    else i++;
                }
            } else if (ch == '$') {
                java.util.regex.Matcher delimiter = Pattern.compile("\\$(?:[A-Za-z_][A-Za-z_0-9]*)?\\$")
                        .matcher(sql).region(i, sql.length());
                if (!delimiter.lookingAt()) { i++; continue; }
                String tag = delimiter.group();
                int end = sql.indexOf(tag, delimiter.end());
                i = end < 0 ? code.length : end + tag.length();
            } else { i++; continue; }
            Arrays.fill(code, start, i, ' ');
        }
        return new String(code);
    }

    public void runPSTPipeline(int totalIterations) {

        CockroachDB_PST_BugReportManager bugManager =
                new CockroachDB_PST_BugReportManager(globalState);

        for (int i = 0; i < totalIterations; i++) {
            beginPipelineAttempt();
            resultTypes.clear();
            canonicalRows.clear();

            String originalSimpleSQL;

            try {
                originalSimpleSQL = CockroachDBVisitor.asString(
                        CockroachDB_PST_SelectGenerator.generateComplexSelect(
                                globalState
                        )
                );
            } catch (Exception e) {
                pipelineCount("generation-error");
                continue;
            }

            pipelineCount("generated");

            if (originalSimpleSQL == null
                    || originalSimpleSQL.trim().isEmpty()) {
                continue;
            }

            originalSimpleSQL = removeJoinHints(originalSimpleSQL);
            String q0SQL = null;
            String injectedTargetFunc = null;

            CockroachDB_PST_FunctionInjector.InjectionResult aggInj =
                    CockroachDB_PST_FunctionInjector
                            .injectSmartAggFunctionWithMeta(
                                    originalSimpleSQL,
                                    1, globalState
                            );

            if (aggInj != null && aggInj.injectedFuncName != null) {
                q0SQL = aggInj.sql;
                injectedTargetFunc = aggInj.injectedFuncName;
            }

            if (q0SQL == null || injectedTargetFunc == null) {
                pipelineCount("injection-skipped");
                continue;
            }
            pipelineCount("injected");

            injectedTargetFunc =
                    injectedTargetFunc.toUpperCase(Locale.ROOT);
            count(injectedTargetFunc, "constructed");
            pipelineCount("function/"+injectedTargetFunc);

            if (ENABLE_WHITE_LIST
                    && !TARGET_FUNCTIONS.isEmpty()
                    && !TARGET_FUNCTIONS.contains(injectedTargetFunc)) {
                continue;
            }

            if (containsUnsafeWindowFunction(q0SQL) || hasUnsafeLimit(q0SQL)
                    || containsVolatileExpression(q0SQL)) {
                pipelineCount("unsafe-skipped");
                continue;
            }

            if (isUnsupportedSyntax(q0SQL)
                    || containsNonDeterministicTime(q0SQL)) {
                count(injectedTargetFunc, "unsafe_witness");
                pipelineCount("unsafe-skipped");
                continue;
            }

            // Reject an invalid witness before performing parameter analysis and
            // generating mutations. The injected q0SQL, rather than the pre-injection
            // SELECT, is the actual baseline used by PST.
            long q0Start = System.nanoTime();
            Object q0Result = invokeExec(q0SQL);
            long q0Duration = (System.nanoTime() - q0Start) / 1_000_000L;

            if (q0Result == null || hasException(q0Result)) {
                count(injectedTargetFunc, "baseline_error");
                pipelineCount("baseline-error");
                String category = q0Result == null ? "null-result" : exceptionCategory(q0Result);
                count(injectedTargetFunc, "baseline_error_" + category);
                pipelineCount("baseline-error/" + category);
                continue;
            }
            count(injectedTargetFunc, "baseline_success");
            pipelineCount("baseline-success");
            long diagnosticBaselineNumber = DIAGNOSTIC_BASELINES.incrementAndGet();
            boolean diagnosticPending = claimDiagnosticSample(diagnosticBaselineNumber);
            boolean baselineEmpty;
            try {
                baselineEmpty = ((List<?>) columnsField.get(q0Result)).isEmpty();
                if (baselineEmpty) {
                    count(injectedTargetFunc, "empty_baseline");
                    pipelineCount("empty-baseline");
                } else {
                    pipelineCount("non-empty-baseline");
                }
            } catch (IllegalAccessException ex) { throw new IllegalStateException(ex); }

            CockroachDB_PST_ParameterFolder.FoldBatch batch =
                    CockroachDB_PST_ParameterFolder.foldDetailed(q0SQL);
            List<ParameterFoldResult> foldResults = batch.results;

            if (foldResults.isEmpty()) {
                count(injectedTargetFunc, "fold_skipped");
                pipelineCount("fold-skipped");
                continue;
            }

            ParameterFoldResult pfr = null;

            for (int idx = foldResults.size() - 1; idx >= 0; idx--) {
                ParameterFoldResult candidate = foldResults.get(idx);

                if (candidate.funcName.equalsIgnoreCase(
                        injectedTargetFunc
                )) {
                    pfr = candidate;
                    break;
                }
            }

            if (pfr == null) {
                continue;
            }

            if (!hasExpectedTargetWindow(q0SQL, pfr)) {
                count(injectedTargetFunc, "target_window_skipped");
                continue;
            }

            currentPlans.clear();
            Map<String, String> mutatedSQLs = new LinkedHashMap<>();
            Set<String> distinctMutationSQL = new HashSet<>();

            // SQLite PST_BRANCH-compatible planned families are the primary pool.
            for (CockroachDB_PST_RulePlanner.PlannedCandidate candidate :
                    rulePlanner.generate(pfr, primaryKeyAnchors())) {
                if (candidate.sql == null || !distinctMutationSQL.add(candidate.sql)) continue;
                mutatedSQLs.put(candidate.plan.ruleId, candidate.sql);
                currentPlans.put(candidate.plan.ruleId, candidate.plan);
                pipelineCount("planned-generated/" + planFamily(candidate.plan));
            }

            // Keep mature CockroachDB value/function identities as an explicitly-labelled
            // compatibility family while the SQLite architecture is ported in place.
            for (Map.Entry<String, String> candidate :
                    cockroachPstMutatorEngine.generateMutatedSQLs(pfr).entrySet()) {
                if (candidate.getValue() == null || !distinctMutationSQL.add(candidate.getValue())) continue;
                String tag = "LEGACY_" + candidate.getKey();
                mutatedSQLs.put(tag, candidate.getValue());
                String source = legacySource(candidate.getKey());
                currentPlans.put(tag, new CockroachDB_PST_TransformationPlan(tag,
                        "TYPED_ROW_BAG_EQUAL", source,
                        "legacy CockroachDB rule; deterministic and volatility guards applied",
                        "reject candidate and retain q0", Collections.singletonList(0), candidate.getValue()));
                pipelineCount("planned-generated/LEGACY");
            }

            pipelineAdd("mutations-generated", mutatedSQLs.size());
            pipelineAdd("value-equivalent-generated", countRulePrefix(mutatedSQLs, "StageValueEquivalent_"));

            mutatedSQLs = selectDiverseMutations(injectedTargetFunc, mutatedSQLs);
            pipelineAdd("mutations-selected", mutatedSQLs.size());
            pipelineAdd("value-equivalent-selected", countRulePrefix(mutatedSQLs, "StageValueEquivalent_"));
            for (String selectedRule : mutatedSQLs.keySet()) {
                pipelineCount("selected-family/" + mutationFamily(selectedRule));
            }

            if (mutatedSQLs.isEmpty()) {
                count(injectedTargetFunc, "mutation_skipped");
                pipelineCount("no-mutation");
                continue;
            }

            List<CockroachDB_PST_BugReportManager.StageResult> lineageTrace =
                    new ArrayList<>();

            lineageTrace.add(
                    new CockroachDB_PST_BugReportManager.StageResult(
                            "Stage 0 (Baseline)",
                            q0SQL,
                            q0Result,
                            q0Duration
                    )
            );

            List<String> failedTags = new ArrayList<>();
            List<String> failedSQLs = new ArrayList<>();
            List<Object> failedResults = new ArrayList<>();
            Map<String, PlanProfile> planCache = new HashMap<>();

            for (Map.Entry<String, String> e : mutatedSQLs.entrySet()) {

                String stageTag = e.getKey();
                String mutatedSQL = e.getValue();
                pipelineCount("rule/"+stageTag);
                patentState.recordPlan(injectedTargetFunc, currentPlans.get(stageTag), "attempt");

                if (mutatedSQL == null
                        || containsNonDeterministicTime(mutatedSQL)
                        || containsUnsafeWindowFunction(mutatedSQL)
                        || hasUnsafeLimit(mutatedSQL)
                        || containsVolatileExpression(mutatedSQL)) {
                    continue;
                }

                long mStart = System.nanoTime();
                Object mutatedResult = invokeExec(mutatedSQL);
                long mDuration = (System.nanoTime() - mStart) / 1_000_000L;

                if (mutatedResult == null) {
                    continue;
                }

                if (diagnosticPending) {
                    printDiagnosticSample(diagnosticBaselineNumber, injectedTargetFunc, stageTag,
                            q0SQL, q0Result, q0Duration, mutatedSQL, mutatedResult, mDuration);
                    diagnosticPending = false;
                }

                lineageTrace.add(
                        new CockroachDB_PST_BugReportManager.StageResult(
                                stageTag,
                                mutatedSQL,
                                mutatedResult,
                                mDuration
                        )
                );

                boolean mutHasEx = hasException(mutatedResult);
                pipelineCount("rule-executed/" + stageTag);
                pipelineCount("family-executed/" + mutationFamily(stageTag));
                pipelineCount((baselineEmpty ? "rule-empty-baseline/" : "rule-non-empty-baseline/") + stageTag);
                count(injectedTargetFunc, mutHasEx ? "mutation_error" : "mutation_success");
                pipelineCount(mutHasEx ? "mutation-error" : "mutation-success");
                patentState.recordPlan(injectedTargetFunc, currentPlans.get(stageTag),
                        mutHasEx ? "error" : "completed");
                if (mutHasEx) {
                    count(injectedTargetFunc, "mutation_error_" + exceptionCategory(mutatedResult));
                } else {
                    try {
                        boolean mutationEmpty = ((List<?>) columnsField.get(mutatedResult)).isEmpty();
                        pipelineCount((mutationEmpty ? "rule-empty-result/" : "rule-non-empty-result/") + stageTag);
                    } catch (IllegalAccessException ex) {
                        throw new IllegalStateException("Cannot classify mutation result cardinality", ex);
                    }
                }
                boolean isBugCandidate = false;
                String matchedReasonTag = null;

                if (mutHasEx) {
                    if (ENABLE_PERFORMANCE_MONITOR && isTimeoutException(mutatedResult)
                            && mDuration >= SEVERE_PERF_MS_THRESHOLD) {
                        matchedReasonTag = stageTag + "_[SeverePerformanceRegression]";
                        isBugCandidate = true;
                    } else if (ENABLE_EXCEPTION_DIVERGENCE_DETECTION
                            && shouldReportExceptionDivergence(mutatedResult)) {
                        matchedReasonTag = stageTag + "_[ExceptionDivergence]";
                        isBugCandidate = true;
                    }

                    if (!isBugCandidate) {
                        continue;
                    }
                }

                boolean canCompareSemantic = !mutHasEx;

                if (!isBugCandidate && canCompareSemantic) {
                    samplePlanDiversity(injectedTargetFunc, stageTag, q0SQL, mutatedSQL, planCache);
                    count(injectedTargetFunc, "compared");
                    pipelineCount("compared");
                    if (isValueEquivalent(stageTag)) pipelineCount("value-equivalent-compared");

                    boolean semanticDifferent = isResultSemanticallyDifferent(
                            q0Result, mutatedResult, q0SQL, mutatedSQL);
                    if (!sameRowSequence(q0Result, mutatedResult) && !semanticDifferent) {
                        patentState.recordPlan(injectedTargetFunc, currentPlans.get(stageTag), "order-only");
                        pipelineCount("order-only");
                    }

                    if (semanticDifferent) {
                        matchedReasonTag =
                                stageTag + "_[SemanticInconsistency]";
                        isBugCandidate = true;
                    }
                }

                if (!isBugCandidate && ENABLE_PERFORMANCE_MONITOR) {

                    boolean isSevereRegression =
                            mDuration >= SEVERE_PERF_MS_THRESHOLD
                                    && mDuration >= Math.max(
                                    1,
                                    q0Duration
                            ) * SEVERE_PERF_RATIO_THRESHOLD;

                    if (isSevereRegression) {
                        matchedReasonTag =
                                stageTag + "_[SeverePerformanceRegression]";
                        isBugCandidate = true;
                    }
                }

                if (isBugCandidate) {
                    pipelineCount("candidate");
                    if (isValueEquivalent(stageTag)) pipelineCount("value-equivalent-candidate");
                    if (matchedReasonTag.contains("SemanticInconsistency")) pipelineCount("candidate/semantic");
                    else if (matchedReasonTag.contains("ExceptionDivergence")) pipelineCount("candidate/exception");
                    else if (matchedReasonTag.contains("SeverePerformanceRegression")) pipelineCount("candidate/performance");

                    if (ENABLE_SELF_VALIDATION_GUARD) {

                        long recheckStart = System.nanoTime();
                        Object recheckQ0 = invokeExec(q0SQL);
                        long recheckBaselineNanos = System.nanoTime() - recheckStart;
                        recheckStart = System.nanoTime();
                        Object recheckMut = invokeExec(mutatedSQL);
                        long recheckMutationNanos = System.nanoTime() - recheckStart;
                        if (matchedReasonTag.contains("SeverePerformanceRegression")
                                && (recheckMutationNanos < SEVERE_PERF_MS_THRESHOLD * 1_000_000L
                                || recheckMutationNanos < Math.max(1L, recheckBaselineNanos)
                                * SEVERE_PERF_RATIO_THRESHOLD)) {
                            pipelineCount("recheck-rejected");
                            if (isValueEquivalent(stageTag))
                                pipelineCount("value-equivalent-recheck-rejected");
                            patentState.recordPlan(injectedTargetFunc, currentPlans.get(stageTag), "recheck-rejected");
                            continue;
                        }

                        if (recheckQ0 == null || recheckMut == null) {
                            pipelineCount("recheck-rejected");
                            patentState.recordPlan(injectedTargetFunc, currentPlans.get(stageTag), "recheck-rejected");
                            continue;
                        }

                        if (hasException(recheckQ0) || hasException(recheckMut)) {

                            if (matchedReasonTag != null && matchedReasonTag.contains("SeverePerformanceRegression")
                                    && !hasException(recheckQ0) && isTimeoutException(recheckMut)) {
                                // A second mutation timeout with a successful baseline confirms the regression.
                            } else

                            if (matchedReasonTag != null
                                    && !matchedReasonTag.contains(
                                    "ExceptionDivergence"
                            )) {
                                pipelineCount("recheck-rejected");
                                patentState.recordPlan(injectedTargetFunc, currentPlans.get(stageTag), "recheck-rejected");
                                continue;
                            }
                        }

                        if (matchedReasonTag != null && matchedReasonTag.contains("ExceptionDivergence")
                                && (hasException(recheckQ0) || !hasException(recheckMut)
                                || !sameExceptionSignature(mutatedResult, recheckMut))) {
                            pipelineCount("recheck-rejected");
                            patentState.recordPlan(injectedTargetFunc, currentPlans.get(stageTag), "recheck-rejected");
                            continue;
                        }

                        // Verify that each query is individually stable across runs.
                        // An unstable baseline or mutation is not a valid PST witness.
                        if ((!hasException(recheckQ0)
                                && isResultSemanticallyDifferent(q0Result, recheckQ0, q0SQL, q0SQL))
                                || (!hasException(mutatedResult) && !hasException(recheckMut)
                                && isResultSemanticallyDifferent(mutatedResult, recheckMut,
                                mutatedSQL, mutatedSQL))) {
                            pipelineCount("recheck-rejected");
                            patentState.recordPlan(injectedTargetFunc, currentPlans.get(stageTag), "recheck-rejected");
                            continue;
                        }

                        if (matchedReasonTag != null
                                && matchedReasonTag.contains(
                                "SemanticInconsistency"
                        )) {

                            if (!isResultSemanticallyDifferent(
                                    recheckQ0,
                                    recheckMut,
                                    q0SQL,
                                    mutatedSQL
                            )) {
                                pipelineCount("recheck-rejected");
                                patentState.recordPlan(injectedTargetFunc, currentPlans.get(stageTag), "recheck-rejected");
                                continue;
                            }
                        }
                    }

                    try {

                        String savedDbName =
                                bugManager.saveBugArtifact(
                                        sql -> {
                                            Object result = invokeExec(sql);
                                            resultTypes.remove(result);
                                            canonicalRows.remove(result);
                                            return result;
                                        },
                                        Arrays.asList(lineageTrace.get(0), lineageTrace.get(lineageTrace.size() - 1)),
                                        matchedReasonTag
                                );

                        if (savedDbName == null) {
                            pipelineCount("archive-duplicate");
                        } else {
                            System.out.println("[PST] Archived full trace: " + savedDbName);
                        }

                    } catch (Exception ex) {
                        System.err.println(
                                "Snapshot save failed: "
                                        + ex.getMessage()
                        );
                        ex.printStackTrace(System.err);
                    }

                    count(injectedTargetFunc, "confirmed_candidate");
                    patentState.recordPlan(injectedTargetFunc, currentPlans.get(stageTag), "stable-difference");
                    pipelineCount("stable-difference");
                    if (isValueEquivalent(stageTag)) pipelineCount("value-equivalent-stable");
                    failedTags.add(matchedReasonTag);
                    failedSQLs.add(mutatedSQL);
                    failedResults.add(mutatedResult);

                    break;
                }
            }

            if (!failedSQLs.isEmpty()) {

                invokeReportBug(
                        q0SQL,
                        executableSQL(q0SQL),
                        q0Result,
                        pfr.foldedSQL,
                        mutatedSQLs.size(),
                        failedTags,
                        failedSQLs,
                        failedResults
                );
            }
        }
    }

    /** Reuse one successful baseline for several structurally distinct mutation families. */
    private Map<String,String> selectDiverseMutations(String function,Map<String,String> mutations) {
        int limit=Math.max(1,Integer.getInteger("pst.cockroachdb.maxMutationsPerBaseline",4));
        List<Map.Entry<String,String>> ranked=new ArrayList<>(mutations.entrySet());
        ranked.sort((a,b)->Long.compare(
                patentState.scorePlan(function,currentPlans.get(b.getKey()))-b.getValue().length()/128L,
                patentState.scorePlan(function,currentPlans.get(a.getKey()))-a.getValue().length()/128L));
        Map<String,String> selected=new LinkedHashMap<>();Set<String> families=new HashSet<>();
        // REAL_LOOKUP_DIRECT preserves equivalence through a unique physical-row anchor while
        // exposing the correlated scalar subquery to the optimizer. Do not let its guarded
        // sibling or a historically high-scoring legacy rule consume the whole execution budget.
        // This is the high-signal shape that revealed the GROUP BY row-duplication bugs.
        for(Map.Entry<String,String> entry:ranked) {
            CockroachDB_PST_TransformationPlan plan=currentPlans.get(entry.getKey());
            if(plan!=null&&plan.sourceKind.toUpperCase(Locale.ROOT).contains("REAL_LOOKUP_DIRECT")) {
                selected.put(entry.getKey(),entry.getValue());
                families.add(mutationFamily(entry.getKey()));
                break;
            }
        }
        for(Map.Entry<String,String> entry:ranked) {
            if(selected.size()>=limit)break;
            if(families.add(mutationFamily(entry.getKey())))selected.put(entry.getKey(),entry.getValue());
        }
        if(selected.size()<limit)for(Map.Entry<String,String> entry:ranked) {
            if(selected.size()>=limit)break;
            selected.putIfAbsent(entry.getKey(),entry.getValue());
        }
        return selected;
    }

    private static long countRulePrefix(Map<String,String> mutations,String prefix) {
        long count=0;for(String tag:mutations.keySet())if(tag.contains(prefix))count++;
        return count;
    }

    private static boolean isValueEquivalent(String tag) {
        return tag != null && tag.contains("StageValueEquivalent_");
    }

    private String mutationFamily(String tag) {
        CockroachDB_PST_TransformationPlan plan = currentPlans.get(tag);
        return plan == null ? legacySource(tag) : planFamily(plan);
    }

    private static String planFamily(CockroachDB_PST_TransformationPlan plan) {
        if (plan == null) return "UNKNOWN";
        if (plan.isCombination()) return "JOINT";
        String source = plan.sourceKind.toUpperCase(Locale.ROOT);
        if (source.contains("REAL_LOOKUP")) return "REAL_LOOKUP";
        if (source.contains("MULTI_ROW")) return "MULTI_ROW";
        if (source.contains("CASE_CONTEXT")) return "CASE_CONTEXT";
        if (source.contains("PARAM_ROLE")) return "PARAM_ROLE";
        if (source.contains("LEGACY")) return "LEGACY";
        return "SIMPLE";
    }

    private static String legacySource(String tag) {
        String value = tag.startsWith("LEGACY_") ? tag.substring("LEGACY_".length()) : tag;
        if(value.startsWith("StageValueEquivalent"))return "LEGACY_VALUE_EQUIVALENT";
        if(value.startsWith("StageFunctionIdentity"))return "LEGACY_FUNCTION_IDENTITY";
        if(value.startsWith("Stage1"))return "LEGACY_ACTIVE";
        if(value.startsWith("Stage2_IdentityFamily"))return "LEGACY_IDENTITY_FAMILY";
        if(value.startsWith("Stage2"))return "LEGACY_IDENTITY_COMPLEX";
        if(value.startsWith("Stage3"))return "LEGACY_SYMMETRY";
        return "LEGACY";
    }

    private boolean sameRowSequence(Object left,Object right) {
        try{return Objects.equals(columnsField.get(left),columnsField.get(right));}
        catch(IllegalAccessException e){throw new IllegalStateException("Cannot compare row sequence",e);}
    }

    private String exceptionCategory(Object result) {
        try {
            Throwable ex = (Throwable) exField.get(result);
            Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
            while (ex != null && visited.add(ex)) {
                if (ex instanceof java.sql.SQLException) {
                    String state = ((java.sql.SQLException) ex).getSQLState();
                    if (state != null && state.matches("[A-Z0-9]{5}")) return state;
                }
                ex = ex.getCause();
            }
            return "unknown";
        } catch (IllegalAccessException ex) { throw new IllegalStateException(ex); }
    }

    private String getExceptionMessage(Object mutatedResultObj) {

        try {
            Object ex = exField.get(mutatedResultObj);

            if (ex != null) {
                return ex.toString().toLowerCase(Locale.ROOT);
            }

        } catch (Exception ignored) {
            // Unable to retrieve exception information.
        }

        return "";
    }

    private boolean isTimeoutException(Object result) {
        String category = exceptionCategory(result);
        String message = getExceptionMessage(result);
        return "57014".equals(category) || message.contains("statement timeout")
                || message.contains("deadline exceeded") || message.contains("context canceled");
    }

    /** Error text can contain volatile statement IDs, node IDs and timings.
     * SQLSTATE is the stable database-level signature; fall back to normalized
     * text only for drivers that do not expose one. */
    private boolean sameExceptionSignature(Object first, Object second) {
        String firstCategory = exceptionCategory(first);
        String secondCategory = exceptionCategory(second);
        if (!firstCategory.equals(secondCategory)) return false;
        if (!"unknown".equals(firstCategory)) return true;
        return normalizeExceptionMessage(getExceptionMessage(first))
                .equals(normalizeExceptionMessage(getExceptionMessage(second)));
    }

    private static String normalizeExceptionMessage(String message) {
        return message.replaceAll("(?i)0x[0-9a-f]+", "<hex>")
                .replaceAll("\\b[0-9a-f]{8}-[0-9a-f-]{27,}\\b", "<uuid>")
                .replaceAll("\\b\\d+(?:\\.\\d+)?(?:ms|s|µs|ns)?\\b", "<n>")
                .replaceAll("\\s+", " ").trim();
    }

    private boolean shouldReportExceptionDivergence(Object result) {
        String category = exceptionCategory(result);
        if ("54000".equals(category) || isTimeoutException(result)) return false;
        String message = getExceptionMessage(result);
        if (isKnownReportedException(category, message)) {
            pipelineCount("exception-known-suppressed/ordering-overwrite");
            return false;
        }
        String mode = System.getProperty("pst.cockroachdb.exceptionMode", "internal").toLowerCase(Locale.ROOT);
        if ("all".equals(mode)) return true;
        return category.startsWith("XX") || category.startsWith("08") || category.startsWith("F")
                || message.contains("internal error") || message.contains("assertion")
                || message.contains("panic") || message.contains("server closed the connection");
    }

    static boolean isKnownReportedException(String category, String message) {
        if (!Boolean.parseBoolean(System.getProperty(
                "pst.cockroachdb.suppressKnownOrderingError", "true"))) {
            return false;
        }
        if (!"XX000".equalsIgnoreCase(category) || message == null) {
            return false;
        }
        String normalized = message.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        return normalized.contains("internal error: cannot overwrite [ordering:")
                && normalized.contains(" with []");
    }

    /** Exact multiset comparison; only JDBC DECIMAL/NUMERIC values ignore scale.
     * Text, floats, NULL, JSON and arrays retain their original representations. */
    private boolean isResultSemanticallyDifferent(Object r1, Object r2, String q0SQL, String mutatedSQL) {
        try {
            Object left = columnsField.get(r1), right = columnsField.get(r2);
            if (!(left instanceof List) || !(right instanceof List)) {
                throw new IllegalStateException("Invalid result row representation");
            }
            List<Integer> leftTypes = resultTypes.get(r1), rightTypes = resultTypes.get(r2);
            if (leftTypes == null || rightTypes == null) {
                throw new IllegalStateException("Missing JDBC result metadata");
            }
            if (leftTypes.size() != rightTypes.size()) return true;
            for (int i = 0; i < leftTypes.size(); i++) {
                int a = leftTypes.get(i), b = rightTypes.get(i);
                if (a != b && !(isDecimalType(a) && isDecimalType(b))) return true;
            }
            return !canonicalRows.computeIfAbsent(r1, ignored -> rowBag((List<?>) left, leftTypes))
                    .equals(canonicalRows.computeIfAbsent(r2, ignored -> rowBag((List<?>) right, rightTypes)));
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Cannot compare result rows", e);
        }
    }

    private static boolean isDecimalType(int type) {
        return type == Types.DECIMAL || type == Types.NUMERIC;
    }

    private static Object cellKey(Object value, int type) {
        if (value == null) return null;
        if (isDecimalType(type)) {
            String text = value.toString();
            try {
                // BigDecimal.equals is scale-sensitive; stripTrailingZeros gives
                // compareTo-equivalent keys, including scientific notation/zero.
                return new BigDecimal(text).stripTrailingZeros();
            } catch (NumberFormatException specialValue) {
                // Preserve NaN/Infinity and unexpected representations exactly.
                return text;
            }
        }
        return value;
    }

    private Map<List<?>, Integer> rowBag(List<?> rows, List<Integer> types) {
        Map<List<?>, Integer> bag = new HashMap<>();
        for (Object row : rows) {
            if (!(row instanceof List)) throw new IllegalStateException("Unreadable result row");
            List<?> cells = (List<?>) row;
            if (cells.size() != types.size()) throw new IllegalStateException("Row/metadata width mismatch");
            List<Object> key = new ArrayList<>();
            for (int i = 0; i < cells.size(); i++) key.add(cellKey(cells.get(i), types.get(i)));
            bag.merge(key, 1, Integer::sum);
        }
        return bag;
    }
}
