package sqlancer.sqlite3.oracle.FRT.PST_BRANCH;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import sqlancer.Randomly;
import sqlancer.SQLConnection;
import sqlancer.sqlite3.SQLite3GlobalState;
import sqlancer.sqlite3.SQLite3Visitor;
import sqlancer.sqlite3.oracle.SQLite3RandomQuerySynthesizer;
import sqlancer.sqlite3.schema.SQLite3Schema.SQLite3Column;
import sqlancer.sqlite3.schema.SQLite3Schema.SQLite3Table;
import sqlancer.sqlite3.oracle.FRT.PST_BRANCH.SQLite3_PST_FPSMRegistry.ActivityStatus;
import sqlancer.sqlite3.oracle.FRT.PST_BRANCH.SQLite3_PST_FPSMRegistry.InjectionKind;
import sqlancer.sqlite3.oracle.FRT.PST_BRANCH.SQLite3_PST_FPSMRegistry.InjectionSpec;

/**
 * FRT-only initial queries with local PST function promotion.
 * No controlled initial scenarios or template fallback; retries and SQL growth are bounded.
 */
public final class SQLite3_PST_SelectGenerator {
    private SQLite3_PST_SelectGenerator() {
    }

    private static final Map<SQLConnection, List<InjectionSpec>> CAPABILITIES =
            Collections.synchronizedMap(new WeakHashMap<SQLConnection, List<InjectionSpec>>());
    private static final Map<SQLConnection, Set<String>> SEMANTIC_CAPABILITIES =
            Collections.synchronizedMap(new WeakHashMap<SQLConnection, Set<String>>());

    private static final int NATIVE_TRIES = Math.max(1, Math.min(32,
            Integer.getInteger("pst.sqlite.plusNativeTries", 8)));
    /** How many of the trailing retries reuse the legacy narrow source width. */
    private static final int NARROW_FALLBACK_TRIES = Math.max(1, Math.min(8,
            Integer.getInteger("pst.sqlite.seedNarrowFallbackTries", 3)));
    private static final int SEED_LENGTH = Math.max(2048,
            Integer.getInteger("pst.sqlite.plusMaxSeedLength", 6000));
    private static final int MAX_PLAN_STEPS = Math.max(4,
            Integer.getInteger("pst.sqlite.maxPlanSteps", 18));
    private static final int MAX_PLAN_SCANS = Math.max(1,
            Integer.getInteger("pst.sqlite.maxPlanScans", 3));
    private static final int MAX_WINDOW_SCANS = Math.max(1,
            Integer.getInteger("pst.sqlite.maxWindowScans", 2));
    /** Structural allowance: extra plan steps / scans granted to GROUP BY or JOIN seeds only. */
    private static final int STRUCTURAL_EXTRA_STEPS = Math.max(0,
            Integer.getInteger("pst.sqlite.planStructuralExtraSteps", 0));
    private static final int STRUCTURAL_EXTRA_SCANS = Math.max(0,
            Integer.getInteger("pst.sqlite.planStructuralExtraScans", 0));
    private static final java.util.concurrent.atomic.AtomicInteger PLAN_ERROR_SAMPLES =
            new java.util.concurrent.atomic.AtomicInteger();
    /** Keep specs whose carrier slot cannot hold the parameter out of the draw pool. */
    private static final boolean SKIP_NON_CARRYING_SPECS =
            !Boolean.getBoolean("pst.sqlite.keepNonCarryingSpecs");
    private static final int NONEMPTY_PROBE_PERCENT = Math.max(0, Math.min(100,
            Integer.getInteger("pst.sqlite.nonEmptyProbePercent", 90)));
    /**
     * Projection width handed to the native synthesizer.  Randomly.smallNumber()+1 is almost
     * always 1, which keeps every seed as a single-column CASE over one table; a wider seed
     * exposes more result cells to the differential and gives window functions a chance to
     * appear.  0 restores the legacy draw for A/B runs.
     */
    private static final int SEED_COLUMNS = Math.max(0, Math.min(8,
            Integer.getInteger("pst.sqlite.seedColumns", 3)));
    /**
     * A wide source query is also a richer one for the synthesizer, so it can pick GROUP BY /
     * aggregate shapes more often and come back empty.  Exhaustion measured ~30% at width 3
     * versus ~13% at the legacy width, therefore the last retries of a seed fall back to the
     * narrow draw instead of dropping the seed outright.
     */
    private static final boolean SEED_NARROW_FALLBACK = !"false".equalsIgnoreCase(
            System.getProperty("pst.sqlite.seedNarrowFallback", "true"));

    private static int seedSize() {
        return SEED_COLUMNS > 0 ? SEED_COLUMNS : Randomly.smallNumber() + 1;
    }

    /** Attempt-aware width: wide first, then narrow so a probe failure costs a retry, not a seed. */
    private static int seedSize(int attempt) {
        if (SEED_COLUMNS <= 0) return Randomly.smallNumber() + 1;
        if (SEED_NARROW_FALLBACK && attempt >= NATIVE_TRIES - NARROW_FALLBACK_TRIES)
            return Randomly.smallNumber() + 1;
        return SEED_COLUMNS;
    }
    public enum SeedSource { NATIVE_FULL, TEMPLATE, INDEPENDENT, LEGACY }
    /** SourceBinding remains available to downstream semantic transformations, not initial generation. */
    public static Map<String,Long> sourceStatistics(SQLConnection connection) {
        Map<String,Long> out=new java.util.LinkedHashMap<>();
        long[] n=NATIVE_STATS.get(connection);
        if(n!=null){out.put("nativeAttempts",n[0]);out.put("nativeAccepted",n[1]);
            out.put("nativeExhausted",n[2]);}
        out.put("templateSeeds",0L);
        return out;
    }

    public static final class SourceBinding {
        public final String sql, description;
        public final boolean uniqueKey;
        public final int sampledRows,nonNull,distinct,numericDistinct;
        private SourceBinding(String sql, String description, boolean unique) {
            this(sql,description,unique,-1,-1,-1,-1);
        }
        private SourceBinding(String sql,String description,boolean unique,int rows,int nn,int dc,int nd) {
            this.sql=sql;this.description=description;uniqueKey=unique;sampledRows=rows;nonNull=nn;distinct=dc;numericDistinct=nd;
        }
        public static SourceBinding rowidTable(String table, String column, String rowid) {
            String t = quoteIdentifier(table), c = quoteIdentifier(column), k = quoteIdentifier(rowid);
            return new SourceBinding("SELECT " + c + " AS c, " + k + " AS k FROM " + t
                    + " ORDER BY " + k + " LIMIT 16", "rowid source " + t + "." + c + " (at most 16 rows)", true);
        }
        public static SourceBinding synthetic() {
            java.util.concurrent.ThreadLocalRandom random=java.util.concurrent.ThreadLocalRandom.current();
            int x=random.nextInt(1,998),y=random.nextInt(1,998);
            String[] values={"NULL","0",Integer.toString(x),Integer.toString(-y),
                Double.toString((x+0.5)/7.0),"''","' '","'Aa_"+x+"'","'"+y+"'",
                "X'00FF'","'中_"+y+"'","NULL"};
            List<String> shuffled=new ArrayList<>(java.util.Arrays.asList(values));
            Collections.shuffle(shuffled);StringBuilder sql=new StringBuilder();
            for(int i=0;i<shuffled.size();i++) {
                if(i>0)sql.append(" UNION ALL ");sql.append("SELECT ").append(shuffled.get(i));
                if(i==0)sql.append(" AS c");sql.append(",").append(i+1);if(i==0)sql.append(" AS k");
            }
            return new SourceBinding(sql.toString(),"constructed randomized 12-row source",true,12,10,-1,-1);
        }
        public SourceBinding withBoundaryRows() {
            SourceBinding extra=synthetic();
            String mixed="SELECT c,ROW_NUMBER() OVER (ORDER BY k) AS k FROM ("+sql+")"
                    +" UNION ALL SELECT c,-k AS k FROM ("+extra.sql+")";
            return new SourceBinding(mixed,description+" + randomized boundaries (positive/negative unique keys)",true,
                    sampledRows<0?-1:sampledRows+12,nonNull<0?-1:nonNull+10,-1,-1);
        }
    }

    public static final class GeneratedSeed {
        public final String sql;
        public final SeedSource source;
        public final SourceBinding controlledSource;
        public final Map<String, Integer> supportedConditionalArities;
        public final Set<String> supportedParameterRules;
        public SQLite3_PST_FPSMRegistry.SemanticRule preferredRule;
        // Only ordinary tables with schema-provided rowid keys may be used for identity lookup.
        public final Map<String,String> lookupKeys = new java.util.LinkedHashMap<>();
        public GeneratedSeed(String sql, SeedSource source, SourceBinding binding,
                Map<String, Integer> conditionalArities, Set<String> parameterRules) {
            this.sql=sql; this.source=source; controlledSource=binding;
            supportedConditionalArities= Collections.unmodifiableMap(new java.util.LinkedHashMap<>(conditionalArities));
            supportedParameterRules=Collections.unmodifiableSet(new java.util.LinkedHashSet<>(parameterRules));
        }
        /** Compatibility constructor for focused tests that do not own a live capability probe. */
        public GeneratedSeed(String sql, SeedSource source, SourceBinding binding,
                Map<String, Integer> conditionalArities) {
            this(sql,source,binding,conditionalArities,Collections.emptySet());
        }
        public boolean supports(SQLite3_PST_FPSMRegistry.SemanticRule rule) {
            return !rule.parameterSemantic || supportedParameterRules.contains(rule.caseId);
        }
    }
    public static GeneratedSeed generateSeed(SQLite3GlobalState state) {
        return generateSeed(state, null);
    }

    public static GeneratedSeed generateSeed(SQLite3GlobalState state, SQLite3_PST_PatentState feedback) {
        // Probe strict parameter-semantic rules before function selection so the selector can
        // balance strict PST coverage, mature generic coverage and broad exploration.
        Set<String> parameterRules=supportedParameterRules(state);
        String sql = generate(state, feedback);
        Map<String,Integer> conditionalArities=new java.util.LinkedHashMap<>();
        for (InjectionSpec spec : supportedSpecs(state)) {
            if (spec.name.equals("IF") || spec.name.equals("IIF")) conditionalArities.merge(spec.name,spec.arity,Math::max);
        }
        GeneratedSeed result = new GeneratedSeed(sql,SeedSource.NATIVE_FULL,null,conditionalArities,
                parameterRules);
        for (SQLite3Table table : state.getSchema().getDatabaseTablesWithoutViewsWithoutVirtualTables())
            if (table.getRowid()!=null) result.lookupKeys.put(table.getName(), table.getRowid().getName());
        return result;
    }

    /** Probe dependencies and implementation-semantic claims once per JDBC connection. */
    public static Set<String> supportedParameterRules(SQLite3GlobalState state) {
        SQLConnection connection=state.getConnection();
        Set<String> cached=SEMANTIC_CAPABILITIES.get(connection);
        if(cached!=null)return cached;
        Set<String> functions=new java.util.LinkedHashSet<>();
        for(InjectionSpec spec:supportedSpecs(state))functions.add(spec.name);
        Set<String> supported=new java.util.LinkedHashSet<>();
        for(SQLite3_PST_FPSMRegistry.SemanticRule rule:SQLite3_PST_FPSMRegistry.getSemanticRules()) {
            if(!rule.parameterSemantic)continue;
            if(!functions.containsAll(rule.requiredFunctions))continue;
            if(rule.capabilityProbeSQL!=null) {
                try(Statement statement=connection.createStatement()) {
                    statement.setQueryTimeout(2);
                    try(ResultSet rows=statement.executeQuery(rule.capabilityProbeSQL)) {
                        if(!rows.next()||rows.getInt(1)==0||rows.wasNull())continue;
                    }
                } catch(SQLException ignored) { continue; }
            }
            supported.add(rule.caseId);
        }
        Set<String> result=Collections.unmodifiableSet(supported);
        SEMANTIC_CAPABILITIES.put(connection,result);
        return result;
    }

    public static String quoteIdentifier(String name) {
        return "\"" + name.replace("\"", "\"\"") + "\"";
    }

    /**
     * Probe real execution, including arity, aggregate ORDER BY and window syntax.
     */
    public static List<InjectionSpec> supportedSpecs(SQLite3GlobalState state) {
        SQLConnection connection = state.getConnection();
        List<InjectionSpec> cached = CAPABILITIES.get(connection);
        if (cached != null) {
            return cached;
        }
        List<InjectionSpec> supported = new ArrayList<>();
        for (InjectionSpec spec : SQLite3_PST_FPSMRegistry.getInjectionSpecs()) {
            List<String> args = new ArrayList<>();
            for (String template : spec.defaults) {
                args.add(SQLite3_PST_FunctionInjector.resolve(template, "1", "1"));
            }
            String call = SQLite3_PST_FunctionInjector.buildCall(spec, args, "1", false);
            if (spec.kind == InjectionKind.WINDOW) {
                call += " OVER (ORDER BY 1 ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING)";
            }
            try (Statement statement = connection.createStatement()) {
                statement.setQueryTimeout(2);
                try (ResultSet rows = statement.executeQuery("SELECT " + call)) {
                    if (rows.next()) {
                        rows.getObject(1);
                        supported.add(spec);
                    }
                }
            } catch (SQLException ignored) {
                // Unsupported optional function, arity or syntax: never sample this template.
            }
        }
        if (supported.isEmpty()) {
            throw new IllegalStateException("No executable SQLite PST templates");
        }
        List<InjectionSpec> result = Collections.unmodifiableList(supported);
        CAPABILITIES.put(connection, result);
        return result;
    }

    private static final Map<SQLConnection, Map<InjectionKind, List<List<InjectionSpec>>>> POOLS =
            Collections.synchronizedMap(new WeakHashMap<SQLConnection, Map<InjectionKind, List<List<InjectionSpec>>>>());

    private static final Map<SQLConnection,SQLite3_PST_FunctionInjector.InitialExpressionPool> EXPRESSION_POOLS =
            Collections.synchronizedMap(new WeakHashMap<SQLConnection,SQLite3_PST_FunctionInjector.InitialExpressionPool>());
    private static SQLite3_PST_FunctionInjector.InitialExpressionPool expressionPool(SQLite3GlobalState state) {
        return EXPRESSION_POOLS.computeIfAbsent(state.getConnection(),
                ignored -> new SQLite3_PST_FunctionInjector.InitialExpressionPool(supportedSpecs(state)));
    }

    private static final Map<SQLConnection,long[]> NATIVE_STATS=
            Collections.synchronizedMap(new WeakHashMap<SQLConnection,long[]>());
    private static final Map<SQLConnection,Map<String,Long>> GUIDANCE_ATTEMPTS=
            Collections.synchronizedMap(new WeakHashMap<SQLConnection,Map<String,Long>>());
    private static final Map<SQLConnection,Map<String,long[]>> MUTATION_OUTCOMES=
            Collections.synchronizedMap(new WeakHashMap<SQLConnection,Map<String,long[]>>());
    /** Per-function injection ledger: {chosen, injected, folded}. Keeps broad questions
     *  like "why does this function never reach the mutator" answerable from one dump. */
    private static final Map<String,long[]> INJECT_LEDGER=
            Collections.synchronizedMap(new LinkedHashMap<String,long[]>());
    /** Why an injection attempt was refused, so a "chosen but never injected" pair is explainable. */
    private static final Map<String,Long> INJECT_REJECT=new java.util.concurrent.ConcurrentHashMap<>();

    static void injectReject(String reason) {
        INJECT_REJECT.merge(reason,1L,Long::sum);
    }

    public static String injectRejectTop(int limit) {
        List<Map.Entry<String,Long>> rows=new ArrayList<>(INJECT_REJECT.entrySet());
        rows.sort((a,b)->Long.compare(b.getValue(),a.getValue()));
        List<String> out=new ArrayList<>();
        for(int i=0;i<Math.min(limit,rows.size());i++)
            out.add(rows.get(i).getKey()+":"+rows.get(i).getValue());
        return out.toString();
    }

    static void injectionLedger(String function,int slot) {
        if(function==null)return;
        INJECT_LEDGER.computeIfAbsent(function,k->new long[3])[slot]++;
    }

    public static String injectionLedgerTop(int limit) {
        List<Map.Entry<String,long[]>> rows=new ArrayList<>(INJECT_LEDGER.entrySet());
        rows.sort((a,b)->Long.compare(b.getValue()[1],a.getValue()[1]));
        List<String> out=new ArrayList<>();
        for(int i=0;i<Math.min(limit,rows.size());i++) {
            long[] v=rows.get(i).getValue();
            out.add(rows.get(i).getKey()+":"+v[0]+"/"+v[1]+"/"+v[2]);
        }
        return out.toString();
    }

    /** Feedback from the complete fold/planner path, not merely successful SQL construction. */
    public static void recordMutationOutcome(SQLConnection connection,String function,boolean usable) {
        if(connection==null||function==null)return;
        Map<String,long[]> byFunction=MUTATION_OUTCOMES.computeIfAbsent(connection,
                ignored->new java.util.LinkedHashMap<>());
        long[] outcome=byFunction.computeIfAbsent(function,ignored->new long[2]);
        outcome[usable?0:1]++;
    }

    /** Diagnostic: entry counts of every static per-connection cache (property pst.sqlite.memDebug). */
    public static String cacheReport() {
        long outcomes=0;
        synchronized (MUTATION_OUTCOMES) {
            for (Map<String, long[]> perConnection : MUTATION_OUTCOMES.values()) {
                outcomes += perConnection.size();
            }
        }
        return "caches={caps=" + CAPABILITIES.size() + ",semCaps=" + SEMANTIC_CAPABILITIES.size()
                + ",pools=" + POOLS.size() + ",exprPools=" + EXPRESSION_POOLS.size()
                + ",native=" + NATIVE_STATS.size() + ",guidance=" + GUIDANCE_ATTEMPTS.size()
                + ",outcomeConns=" + MUTATION_OUTCOMES.size() + ",outcomeKeys=" + outcomes
                + ",cursor=" + INJECTION_CURSOR.size() + "}";
    }

    public static String generate(SQLite3GlobalState state) {
        return generate(state, null);
    }

    private static String generate(SQLite3GlobalState state, SQLite3_PST_PatentState feedback) {
        Map<InjectionKind, List<List<InjectionSpec>>> pool = POOLS.get(state.getConnection());
        if (pool == null) {
            Map<InjectionKind, Map<String, List<InjectionSpec>>> grouped = new EnumMap<>(InjectionKind.class);
            for (InjectionSpec spec : supportedSpecs(state)) {
                // Specs whose carrier slot can never take the parameter only pay for a rejected
                // attempt each time they are drawn, so they never enter the pool.
                if (SKIP_NON_CARRYING_SPECS && !SQLite3_PST_FunctionInjector.carrierAcceptsSource(spec)) continue;
                grouped.computeIfAbsent(spec.kind, k -> new java.util.LinkedHashMap<>())
                        .computeIfAbsent(spec.name, n -> new ArrayList<>()).add(spec);
            }
            pool = new EnumMap<>(InjectionKind.class);
            for (Map.Entry<InjectionKind, Map<String, List<InjectionSpec>>> entry : grouped.entrySet()) {
                pool.put(entry.getKey(), new ArrayList<>(entry.getValue().values()));
            }
            POOLS.put(state.getConnection(), pool);
        }
        long[] counters=NATIVE_STATS.computeIfAbsent(state.getConnection(),k->new long[4]);
        // Sample once per seed, not once per insertion attempt. Otherwise an empty
        // query can pass merely by retrying until it draws an unprobed insertion.
        boolean requireNonempty=java.util.concurrent.ThreadLocalRandom.current().nextInt(100)<NONEMPTY_PROBE_PERCENT;
        for(int attempt=0;attempt<NATIVE_TRIES;attempt++) {
            counters[0]++;
            try {
                // FRT first: obtain the source query before choosing an insertion-compatible kind.
                String raw=rawSeed(state,attempt);
                String mask=SQLite3_PST_ParameterFolder.maskSQL(raw);
                boolean specialScope=java.util.regex.Pattern.compile(AGGREGATE_REGEX).matcher(mask).find()
                        || java.util.regex.Pattern.compile("(?i)\\bOVER\\s*\\(").matcher(mask).find()
                        || SQLite3_PST_ParameterFolder.topLevelKeyword(raw,"GROUP")>=0;
                InjectionSpec chosen=chooseGuidedSpec(state.getConnection(),pool,specialScope,feedback);
                if(chosen==null)continue;
                String sql=injectNativeSQL(state,raw,chosen,feedback,requireNonempty);
                for(int retry=0;sql==null && retry<2;retry++) sql=injectNativeSQL(state,raw,chosen,feedback,requireNonempty);
                if(sql!=null){counters[1]++;injectionLedger(chosen.name+"@"+chosen.arity,1);return sql;}
            } catch(RuntimeException ignored) { /* A bounded retry obtains another FRT query. */ }
        }
        counters[2]++;
        return null; // Exhaustion skips this seed; no template or synthetic-row replacement.
    }

    /**
     * Seed source for one attempt. The structural profile builds the clauses itself when enabled and
     * drawn; a refused draw (or a null seed) falls back to the native synthesizer so the attempt is
     * not wasted.
     */
    private static String rawSeed(SQLite3GlobalState state,int attempt) {
        if(SQLite3_PST_StructuralSeedGenerator.draw()) {
            String structural=SQLite3_PST_StructuralSeedGenerator.next(state);
            if(structural!=null) return structural;
        }
        return SQLite3Visitor.asString(SQLite3RandomQuerySynthesizer.generate(state,seedSize(attempt)));
    }

    private static InjectionSpec chooseGuidedSpec(SQLConnection connection,
            Map<InjectionKind,List<List<InjectionSpec>>> pool, boolean scalarOnly,
            SQLite3_PST_PatentState feedback) {
        Map<String,Long> attempts=GUIDANCE_ATTEMPTS.computeIfAbsent(connection,
                ignored->new java.util.LinkedHashMap<>());
        Map<String,long[]> outcomes=MUTATION_OUTCOMES.computeIfAbsent(connection,
                ignored->new java.util.LinkedHashMap<>());
        List<List<InjectionSpec>> all=new ArrayList<>();
        List<List<InjectionSpec>> generic=new ArrayList<>();
        List<List<InjectionSpec>> strict=new ArrayList<>();
        Set<String> supportedRules=SEMANTIC_CAPABILITIES.getOrDefault(connection,Collections.emptySet());
        for(Map.Entry<InjectionKind,List<List<InjectionSpec>>> entry:pool.entrySet()) {
            if(entry.getKey()==InjectionKind.SPECIAL || scalarOnly&&entry.getKey()!=InjectionKind.SCALAR)continue;
            for(List<InjectionSpec> signatures:entry.getValue()) {
                if(signatures.isEmpty())continue;
                all.add(signatures);
                if(SQLite3_PST_ParameterFolder.permitsScalarBoundary(signatures.get(0).name,"1"))
                    generic.add(signatures);
                String selectedFunction=signatures.get(0).name;
                if(SQLite3_PST_FPSMRegistry.getModel(selectedFunction)!=null)
                    for(SQLite3_PST_FPSMRegistry.SemanticRule rule:
                            SQLite3_PST_FPSMRegistry.getSemanticRules()) {
                    if(rule.function.equals(selectedFunction)&&rule.kind==signatures.get(0).kind
                            &&rule.parameterSemantic
                            &&SQLite3_PST_MutatorEngine.supportsInPlaceSignature(
                                    rule,signatures.get(0).arity)
                            &&supportedRules.contains(rule.caseId)) {
                        strict.add(signatures);break;
                    }
                }
            }
        }
        if(all.isEmpty())return null;
        // Function-first balancing is retained.  The default discovery pipeline requires Q=P,
        // so 90% targets a probed in-place rule with a compatible signature.  Ten percent keeps
        // broad exploration for capability/coverage discovery; unsupported seeds are rejected by
        // the Oracle rather than being converted into a constructed baseline.
        int populationRoll=java.util.concurrent.ThreadLocalRandom.current().nextInt(100);
        List<List<InjectionSpec>> population=populationRoll<90&&!strict.isEmpty()?strict:all;
        List<List<InjectionSpec>> best=new ArrayList<>();long bestScore=Long.MAX_VALUE;
        // One coverage lookup per function instead of one per candidate signature.
        Map<String,Long> coverageMemo=new LinkedHashMap<>();
        for(List<InjectionSpec> candidate:population) {
            String function=candidate.get(0).name;
            long effective=feedback==null?0:coverageMemo.computeIfAbsent(function,feedback::functionCoverage);
            long[] outcome=outcomes.get(function);
            // A large failure penalty starved exactly the functions whose boundaries are most
            // likely to expose engine defects (arity/FTS/encoding edges).  Keep a bounded nudge
            // for really unproductive signatures instead of a 128-point exclusion.
            long failurePenalty=outcome==null?0:Math.min(8L,(4L*outcome[1])/(1L+outcome[0]));
            long score=Math.min(8L,effective)+attempts.getOrDefault(function,0L)+failurePenalty;
            if(score<bestScore){bestScore=score;best.clear();best.add(candidate);}
            else if(score==bestScore)best.add(candidate);
        }
        List<InjectionSpec> signatures=Randomly.fromList(best);
        InjectionSpec chosen=Randomly.fromList(signatures);
        attempts.merge(chosen.name,1L,Long::sum);
        injectionLedger(chosen.name+"@"+chosen.arity,0);
        return chosen;
    }

    /** Compatibility API: a requested signature is also inserted into an FRT-generated query. */
    public static String generateForSpec(SQLite3GlobalState state, InjectionSpec spec) {
        return generateNativeForSpec(state, spec);
    }

    private static final class ArithmeticNode {
        final int start,end,next;final boolean column;
        ArithmeticNode(int a,int b,int n,boolean c){start=a;end=b;next=n;column=c;}
    }
    private static int arithmeticPrecedence(String op) {
        if(op.equals("+")||op.equals("-"))return 1;
        if(op.equals("*")||op.equals("/")||op.equals("%"))return 2;
        return -1;
    }
    private static ArithmeticNode arithmetic(List<SQLite3_PST_ParameterFolder.SQLToken> t,int at,int minimum,List<int[]> out) {
        if(at>=t.size())return null;
        SQLite3_PST_ParameterFolder.SQLToken token=t.get(at);ArithmeticNode left=null;
        if(token.text.equals("(")) {
            ArithmeticNode child=arithmetic(t,at+1,0,out);
            if(child!=null && child.next<t.size() && t.get(child.next).text.equals(")"))
                left=new ArithmeticNode(token.start,t.get(child.next).end,child.next+1,child.column);
        } else if(token.text.equals("+")||token.text.equals("-")) {
            ArithmeticNode child=arithmetic(t,at+1,3,out);
            if(child!=null)left=new ArithmeticNode(token.start,child.end,child.next,child.column);
        } else if(at+2<t.size() && referenceIdentifier(token.text) && t.get(at+1).text.equals(".")
                && referenceIdentifier(t.get(at+2).text)) {
            left=new ArithmeticNode(token.start,t.get(at+2).end,at+3,true);
        } else if(token.text.matches("[0-9]+(?:[eE][+-]?[0-9]+)?")) {
            int next=at+1,end=token.end;
            if(next+1<t.size() && t.get(next).text.equals(".") && t.get(next+1).text.matches("[0-9]+(?:[eE][+-]?[0-9]+)?"))
                {end=t.get(next+1).end;next+=2;}
            left=new ArithmeticNode(token.start,end,next,false);
        }
        if(left==null)return null;
        while(left.next<t.size()) {
            int prec=arithmeticPrecedence(t.get(left.next).text);if(prec<minimum)break;
            ArithmeticNode right=arithmetic(t,left.next+1,prec+1,out);if(right==null)break;
            left=new ArithmeticNode(left.start,right.end,right.next,left.column||right.column);
            if(left.column && left.next-at<=15)out.add(new int[]{left.start,left.end});
        }
        return left;
    }
    /** Discover arithmetic AST fragments at expression boundaries; never consume CASE or a whole SELECT. */
    private static List<int[]> simpleColumnExpressions(String selected,List<SQLite3_PST_ParameterFolder.SQLToken> tokens) {
        List<int[]> out=new ArrayList<>();
        if(tokens.size()>160)return out; // Large items still admit column-only insertion.
        java.util.Set<String> starts=new java.util.HashSet<>(java.util.Arrays.asList("(",",","WHEN","THEN","ELSE",
                "SELECT","=","<",">","AND","OR","BETWEEN"));
        for(int i=0;i<tokens.size();i++) {
            if(i>0&&!starts.contains(tokens.get(i-1).text.toUpperCase(java.util.Locale.ROOT)))continue;
            arithmetic(tokens,i,0,out);
        }
        return out;
    }

    /** A complete arithmetic expression has a numeric/NULL result, not a raw column subtype. */
    public static boolean isPlainArithmeticValue(String expression) {
        List<SQLite3_PST_ParameterFolder.SQLToken> t=SQLite3_PST_ParameterFolder.tokens(expression);
        if(t.isEmpty()||t.size()>160)return false;
        List<int[]> nodes=new ArrayList<>();ArithmeticNode node=arithmetic(t,0,0,nodes);
        return node!=null && node.next==t.size() && !nodes.isEmpty();
    }

    private static boolean referenceIdentifier(String text) {
        if(text.isEmpty())return false;
        char first=text.charAt(0);
        return Character.isLetter(first)||first=='_'||first=='"'||first=='`'||first=='[';
    }

    private static final Map<SQLConnection,Integer> INJECTION_CURSOR=
            Collections.synchronizedMap(new WeakHashMap<SQLConnection,Integer>());

    /** Preserve the native SELECT/set structure; inject in one projection, never rebuild FROM. */
    public static String generateNativeForSpec(SQLite3GlobalState state, InjectionSpec spec) {
        if (spec.kind == InjectionKind.SPECIAL) return null;
        try {
            String raw = SQLite3Visitor.asString(SQLite3RandomQuerySynthesizer.generate(state, seedSize()));
            return injectNativeSQL(state, raw, spec);
        } catch (RuntimeException ignored) { return null; }
    }

    /** Public for reproducible validation of native query contexts. Original clauses are retained. */
    public static String injectNativeSQL(SQLite3GlobalState state, String raw, InjectionSpec spec) {
        return injectNativeSQL(state, raw, spec, null);
    }

    private static String injectNativeSQL(SQLite3GlobalState state, String raw, InjectionSpec spec,
            SQLite3_PST_PatentState feedback) {
        return injectNativeSQL(state,raw,spec,feedback,
                java.util.concurrent.ThreadLocalRandom.current().nextInt(100)<NONEMPTY_PROBE_PERCENT);
    }

    private static String injectNativeSQL(SQLite3GlobalState state, String raw, InjectionSpec spec,
            SQLite3_PST_PatentState feedback, boolean requireNonempty) {
        if (raw == null || spec.kind == InjectionKind.SPECIAL || raw.length() > SEED_LENGTH) {
            injectReject(raw==null?"null-seed":"special-or-long"); return null;
        }
        raw = raw.trim().replaceFirst(";\\s*$", "");
        String masked = SQLite3_PST_ParameterFolder.maskSQL(raw);
        if (java.util.regex.Pattern.compile("(?i)\\b(?:RANDOM|RANDOMBLOB|CHANGES|TOTAL_CHANGES|LAST_INSERT_ROWID|LOAD_EXTENSION|RAISE|CURRENT_DATE|CURRENT_TIME|CURRENT_TIMESTAMP)\\b")
                .matcher(masked).find()) return null;
        // Do not change LIMIT/OFFSET or guess a first row for an unordered source.
        if (!SQLite3_PST_ParameterFolder.hasOrderedLimits(raw) || unstableWindow(raw)
                || ambiguousGroupProjection(raw)) { injectReject("limit-or-unstable-shape"); return null; }
        int select = SQLite3_PST_ParameterFolder.topLevelKeyword(raw, "SELECT");
        if (select < 0) { injectReject("no-top-level-select"); return null; }
        String arm = raw.substring(select);
        int from = SQLite3_PST_ParameterFolder.topLevelKeyword(arm, "FROM");
        if (from < 0) { injectReject("no-from"); return null; }
        String fetch = arm.substring(6, from);
        java.util.regex.Matcher modifier = java.util.regex.Pattern.compile("(?is)^\\s*(?:(?:DISTINCT|ALL)\\b\\s*)?").matcher(fetch);
        modifier.find();
        int prefix = modifier.end();
        List<String> items = SQLite3_PST_ParameterFolder.splitArguments(fetch.substring(prefix));
        if (items.isEmpty()) { injectReject("empty-projection"); return null; }
        List<String> grouping = groupingTerms(arm);
        // Skip items that carry no real column reference: they have nothing to promote, so the
        // draw is spent for certain. That is the only case worth filtering here — targeting a
        // GROUP BY term's projection copy is still worth attempting (the grouped-projection gate
        // decides later), and filtering those out measurably lowered the comparable-pair rate.
        List<Integer> slots = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            String item = items.get(i);
            if (item.trim().equals("*") || !NATIVE_COLUMN.matcher(item).find()) continue;
            slots.add(i);
        }
        if (slots.isEmpty()) {
            injectReject("columnless-item/" + (spec.kind == InjectionKind.SCALAR ? "scalar" : "special"));
            return null;
        }
        int slot = slots.get(java.util.concurrent.ThreadLocalRandom.current().nextInt(slots.size()));
        String selected = items.get(slot);
        // Locate this exact item in the original projection without altering siblings or clauses.
        int itemOffset = prefix;
        for (int i = 0; i <= slot; i++) {
            itemOffset = fetch.indexOf(items.get(i), itemOffset);
            if (itemOffset < 0) { injectReject("item-not-located"); return null; }
            if (i < slot) itemOffset += items.get(i).length();
        }
        List<SQLite3_PST_ParameterFolder.SQLToken> selectedTokens=SQLite3_PST_ParameterFolder.tokens(selected);
        List<int[]> columnSpans=new ArrayList<>();
        for(int i=0;i+2<selectedTokens.size();i++) {
            SQLite3_PST_ParameterFolder.SQLToken x=selectedTokens.get(i),dot=selectedTokens.get(i+1),y=selectedTokens.get(i+2);
            if(dot.text.equals(".") && referenceIdentifier(x.text) && referenceIdentifier(y.text))
                columnSpans.add(new int[]{x.start,y.end});
        }
        if(columnSpans.isEmpty()){injectReject("columnless-item/"+(spec.kind==InjectionKind.SCALAR?"scalar":"special"));return null;}
        int[] columnSpan=columnSpans.get(java.util.concurrent.ThreadLocalRandom.current().nextInt(columnSpans.size()));
        int columnStart=columnSpan[0],columnEnd=columnSpan[1];
        List<int[]> simpleSpans=simpleColumnExpressions(selected,selectedTokens);
        int configuredMode=Math.max(0,Math.min(4,Integer.getInteger("pst.sqlite.nativeInjectionMode",0)));
        int cursor=INJECTION_CURSOR.merge(state.getConnection(),1,(oldValue,one)->(oldValue+1)%5);
        // Automatic mix: direct column, arithmetic, null-preserving CASE, and two
        // direct-projection slots. Forty percent of seeds expose the target call itself.
        int injectionMode=configuredMode==0?(cursor%5>=3?4:1+cursor%5):configuredMode;
        int valueStart=columnStart,valueEnd=columnEnd;
        if(injectionMode==2 && !simpleSpans.isEmpty()) {
            int[] span=simpleSpans.get(java.util.concurrent.ThreadLocalRandom.current().nextInt(simpleSpans.size()));
            valueStart=span[0];valueEnd=span[1];
        }
        String value=selected.substring(valueStart,valueEnd);
        boolean hasAggregate = java.util.regex.Pattern.compile(
                "(?i)\\b(?:COUNT|SUM|TOTAL|AVG|MIN|MAX|MEDIAN|GROUP_CONCAT|STRING_AGG|JSON_GROUP_ARRAY|JSONB_GROUP_ARRAY|JSON_GROUP_OBJECT|JSONB_GROUP_OBJECT|PERCENTILE[A-Z_]*)\\s*\\(").matcher(masked).find();
        boolean grouped = SQLite3_PST_ParameterFolder.topLevelKeyword(arm, "GROUP") >= 0;
        boolean nativeWindow = java.util.regex.Pattern.compile("(?i)\\bOVER\\s*\\(").matcher(masked).find();
        // Scalar injection is legal inside existing aggregates/window arguments. Adding a new
        // aggregate/window to such a scope needs a different proof, so keep this attempt local.
        if (spec.kind != InjectionKind.SCALAR && (hasAggregate || grouped || nativeWindow)) {
            injectReject(spec.kind+"-into-"+(hasAggregate?"aggregate":grouped?"group":"window")); return null;
        }
        if (spec.kind == InjectionKind.AGGREGATE && items.size() > 1) {
            // Introducing aggregation must not turn sibling row expressions into arbitrary bare
            // values. A sibling that is itself a grouping term stays well defined after grouping,
            // so it is not one of those bare values; only ungrouped siblings are.
            for (int i = 0; i < items.size(); i++) {
                if (i != slot && NATIVE_COLUMN.matcher(items.get(i)).find()) {
                    boolean groupingSibling = false;
                    for (String term : grouping) {
                        if (sameGroupingExpression(items.get(i), term)) { groupingSibling = true; break; }
                    }
                    if (!groupingSibling) { injectReject("aggregate-sibling-column"); return null; }
                }
            }
        }
        int overPosition = SQLite3_PST_ParameterFolder.topLevelKeyword(selected, "OVER");
        // Do not inject into window ordering keys: preserve the original tie-breaking order.
        if (overPosition >= 0 && valueEnd > overPosition) {
            injectReject("window-order-key"); return null;
        }
        boolean wholeSpecialExpression = false;
        String key = value;
        int armEnd = arm.length();
        for (String word : new String[] { "UNION", "INTERSECT", "EXCEPT" }) {
            int position = SQLite3_PST_ParameterFolder.topLevelKeyword(arm, word);
            if (position >= 0) armEnd = Math.min(armEnd, position);
        }
        String localMask = SQLite3_PST_ParameterFolder.maskSQL(arm.substring(0, armEnd));
        List<String> keys = new ArrayList<>();
        for (SQLite3Table table : state.getSchema().getDatabaseTablesWithoutViewsWithoutVirtualTables()) {
            String qualifier = table.getName() + ".";
            if (table.getRowid() != null && localMask.contains(qualifier)) {
                keys.add(quoteIdentifier(table.getName()) + "." + quoteIdentifier(table.getRowid().getName()));
            }
        }
        if (!keys.isEmpty()) key = keys.get(0);
        // Initial arguments may contain one bounded scalar subquery; this complete SQL is the fixed baseline.
        boolean independentParameters = false;
        String parameterValue = "(" + value + ")";
        if(injectionMode==3) {
            parameterValue="(CASE WHEN ("+value+") IS NULL THEN ("+value+") ELSE ("+value+") END)";
        }
        List<String> visibleValues = initialVisibleValues(state, raw, arm, selected, parameterValue);
        List<String> args = SQLite3_PST_FunctionInjector.buildInitialArguments(
                spec, parameterValue, visibleValues, key, expressionPool(state));
        boolean initialSubquery=java.util.regex.Pattern.compile("(?i)\\bSELECT\\b")
                .matcher(SQLite3_PST_ParameterFolder.maskSQL(String.join(" ",args))).find();
        if(!String.join(" ",args).contains(value)){
            // Split by the spec whose carrier slot dropped the parameter: a role that renders a
            // literal domain (probability, percentile, offset) never carries the value, so the
            // counter has to say which rule keeps paying for it.
            injectReject("value-not-carried/"+spec.name+"/"+spec.kind);
            return null;
        }
        if (wholeSpecialExpression && (independentParameters || !String.join(" ", args).contains(selected))) {
            injectReject("special-expression-not-carried"); return null;
        }
        List<Integer> eligible = new ArrayList<>();
        for (int i = 0; i < args.size(); i++) {
            if (SQLite3_PST_FPSMRegistry.getModel(spec.name).getParameterActivity(i) == ActivityStatus.INACTIVE) continue;
            String argumentMask = SQLite3_PST_ParameterFolder.maskSQL(args.get(i));
            if (wholeSpecialExpression && (java.util.regex.Pattern.compile(AGGREGATE_REGEX).matcher(argumentMask).find()
                    || java.util.regex.Pattern.compile("(?i)\\bOVER\\s*\\(").matcher(argumentMask).find())) continue;
            eligible.add(i);
        }
        if (eligible.isEmpty()) { injectReject("no-eligible-parameter"); return null; }
        List<Integer> sourceMutable=new ArrayList<>();
        SQLite3_PST_FPSMRegistry.FunctionSemanticModel model=SQLite3_PST_FPSMRegistry.getModel(spec.name);
        for(int argument:eligible) {
            SQLite3_PST_FPSMRegistry.ParameterSpec parameter=model.parameterAt(spec.kind,args.size(),argument);
            if(parameter.allowsInitialSubquery()
                    && SQLite3_PST_ParameterFolder.permitsScalarBoundary(spec.name,args.get(argument)))
                sourceMutable.add(argument);
        }
        int target = chooseGuidedArgument(spec.name,
                sourceMutable.isEmpty()?eligible:sourceMutable, feedback);
        // Generation only selects a parameter. Subquery introduction belongs to MutatorEngine.
        String call = SQLite3_PST_FunctionInjector.buildCall(spec, args,
                keys.isEmpty() ? value : String.join(", ", keys), true);
        if (spec.kind == InjectionKind.WINDOW) {
            // An unqualified seed has no "table." prefix, but the projection item itself always
            // carries a column reference, so that reference is the scope-local ordering key.
            String orderKey = keys.isEmpty() ? selected.substring(columnStart, columnEnd)
                    : String.join(", ", keys);
            if (orderKey.isEmpty()) { injectReject("window-without-order-key"); return null; }
            call += " OVER (ORDER BY " + orderKey
                    + " ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING)";
        }
        String replacement=injectionMode==4?directProjection(call,selected)
                :selected.substring(0,valueStart)+call+selected.substring(valueEnd);
        int start = select + 6 + itemOffset;
        String sql = raw.substring(0, start) + replacement + raw.substring(start + selected.length());
        // Structural clauses lift the plan step count on their own (GROUP BY adds a temp b-tree,
        // a join adds a nested loop), so the budget is tiered: a seed that keeps a grouped or
        // joined shape gets the structural allowance, a flat one keeps the plain budget.
        String exceeded = planBudgetExceeded(state, sql, raw);
        if (exceeded != null && exceeded.startsWith("__invalid__")) {
            // EXPLAIN refused the SQL outright, so no plan exists to budget. These are injector-made
            // invalid queries (nested aggregates, ordinal ORDER BY, set-op arity), not cost overruns;
            // counting them as plan cost hid the real budget numbers behind them.
            injectReject("invalid-sql/" + exceeded.substring(11));
            return null;
        }
        if (exceeded != null) {
            boolean structural = SQLite3_PST_ParameterFolder.topLevelKeyword(raw, "GROUP") >= 0
                    || SQLite3_PST_ParameterFolder.topLevelKeyword(raw, "JOIN") >= 0;
            if (!(structural && withinStructuralAllowance(state, sql))) {
                injectReject("plan-cost-budget/" + exceeded + (structural ? "/structural" : "/plain"));
                return null;
            }
        }
        // Split the empty-result rejection by seed shape: an aggregated/grouped seed and a flat one
        // fail this probe for different reasons, and only the split tells which side to fix.
        if(requireNonempty && !hasAtLeastOneRow(state,sql)){
            injectReject("empty-result-probe/"+(SQLite3_PST_ParameterFolder.topLevelKeyword(raw,"GROUP")>=0?"grouped":"flat"));
            return null;
        }
        String parameterKind=injectionMode==4?"directProjection":injectionMode==3?"nullPreservingCase"
                :(valueStart==columnStart && valueEnd==columnEnd?"column":"simpleExpression");
        sql += " /*PST_SOURCE:nativeFull*/ /*PST_TARGET:arg=" + target + ",kind=" + spec.kind
                + ",seed=nativeFull,tables=" + keys.size() + ",depth=" + (initialSubquery?1:0) + ",context=original,params="
                + parameterKind
                + ",injectionMode="+injectionMode+",parameterPhase="+(initialSubquery?"initial-subquery":"plain")+"*/;";
        if (sql.length() > SEED_LENGTH) { injectReject("rewritten-too-long"); return null; }
        if (ambiguousGroupProjection(sql)) { injectReject("ambiguous-group-projection"); return null; }
        return sql;
    }

    private static String directProjection(String call,String selected) {
        int alias=SQLite3_PST_ParameterFolder.topLevelKeyword(selected,"AS");
        return alias<0?call:call+" "+selected.substring(alias).trim();
    }

    private static int chooseGuidedArgument(String function,List<Integer> eligible,
            SQLite3_PST_PatentState feedback) {
        if(feedback==null)return Randomly.fromList(eligible);
        List<Integer> best=new ArrayList<>();long count=Long.MAX_VALUE;
        for(int argument:eligible) {
            long current=feedback.argumentCoverage(function,argument);
            if(current<count){count=current;best.clear();best.add(argument);}
            else if(current==count)best.add(argument);
        }
        return Randomly.fromList(best);
    }

    /** Extra plan allowance granted only to seeds that keep a GROUP BY or JOIN shape. */
    private static boolean withinStructuralAllowance(SQLite3GlobalState state,String sql) {
        if(STRUCTURAL_EXTRA_STEPS<=0&&STRUCTURAL_EXTRA_SCANS<=0)return false;
        int steps=0,scans=0;
        try(Statement statement=state.getConnection().createStatement()) {
            statement.setQueryTimeout(2);
            try(ResultSet rows=statement.executeQuery("EXPLAIN QUERY PLAN "+sql)) {
                while(rows.next()) {
                    steps++;
                    String detail=rows.getString(4);
                    if(detail!=null) {
                        String upper=detail.toUpperCase(java.util.Locale.ROOT);
                        if(upper.startsWith("SCAN ")||upper.startsWith("SEARCH "))scans++;
                    }
                    if(steps>MAX_PLAN_STEPS+STRUCTURAL_EXTRA_STEPS)return false;
                    if(scans>MAX_PLAN_SCANS+STRUCTURAL_EXTRA_SCANS)return false;
                }
            }
            return steps>0;
        } catch(SQLException ignored) {
            return false;
        }
    }

    /** EXPLAIN-only budget: reject expanded views and window plans whose scan fan-out
     * is likely to spend the test budget on Cartesian products rather than semantics.
     * Returns the exceeded dimension so the reject counter shows whether steps or scans bound us. */
    private static String planBudgetExceeded(SQLite3GlobalState state,String sql,String raw) {
        int steps=0,scans=0;
        boolean window=java.util.regex.Pattern.compile("(?i)\\bOVER\\s*\\(")
                .matcher(SQLite3_PST_ParameterFolder.maskSQL(sql)).find();
        try(Statement statement=state.getConnection().createStatement()) {
            statement.setQueryTimeout(2);
            try(ResultSet rows=statement.executeQuery("EXPLAIN QUERY PLAN "+sql)) {
                while(rows.next()) {
                    steps++;
                    String detail=rows.getString(4);
                    if(detail!=null) {
                        String upper=detail.toUpperCase(java.util.Locale.ROOT);
                        if(upper.startsWith("SCAN ")||upper.startsWith("SEARCH "))scans++;
                    }
                    if(steps>MAX_PLAN_STEPS)return "steps";
                    if(scans>MAX_PLAN_SCANS)return "scans";
                    if(window&&scans>MAX_WINDOW_SCANS)return "windowScans";
                }
            }
            return steps>0?null:"steps";
        } catch(SQLException ignored) {
            // Not a budget verdict at all: EXPLAIN itself failed. Keep the reason in the counter
            // key so the reject table separates "plan too big" from "plan could not be computed".
            String message = ignored.getMessage() == null ? "null" : ignored.getMessage();
            dumpPlanErrorSample(raw, sql, message);
            return "__invalid__" + message.replaceAll("[^A-Za-z ]", "").trim().replace(' ', '_');
        }
    }

    /** Sample the SQL behind an EXPLAIN failure so the cause can be read offline. */
    private static void dumpPlanErrorSample(String raw, String sql, String message) {
        if (!Boolean.getBoolean("pst.sqlite.dumpPlanErrorSample")) return;
        if (PLAN_ERROR_SAMPLES.incrementAndGet() > 25) return;
        try {
            java.nio.file.Files.write(java.nio.file.Paths.get(System.getProperty("pst.sqlite.dumpPlanErrorFile",
                    "/tmp/pst-plan-errors.sql")),
                    ("-- " + message + "\n-- RAW:\n" + raw + ";\n-- INJECTED:\n" + sql + ";\n\n")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (java.io.IOException ignoredException) {
            // sampling is best effort only
        }
    }

    /** Bounded read-only probe. This is sampling, not an oracle comparison; a minority
     * of unprobed seeds is retained so empty-result optimizer paths remain reachable. */
    private static boolean hasAtLeastOneRow(SQLite3GlobalState state,String sql) {
        try(Statement statement=state.getConnection().createStatement()) {
            statement.setQueryTimeout(2);
            try(ResultSet rows=statement.executeQuery(
                    "SELECT 1 FROM ("+sql+") AS __pst_nonempty LIMIT 1")) {
                return rows.next();
            }
        } catch(SQLException ignored) {
            return false;
        }
    }

    /** Collect only bindings in the first outer SELECT scope; cap the argument-source pool. */
    private static List<String> initialVisibleValues(SQLite3GlobalState state, String raw, String arm,
            String selected, String selectedValue) {
        final int maximum = 24;
        java.util.LinkedHashSet<String> values = new java.util.LinkedHashSet<>();
        values.add(selectedValue);
        // The legacy insertion locator can select inside a scalar subquery. Do not import outer
        // siblings into that scope without resolving shadowed aliases.
        for (SQLite3_PST_ParameterFolder.SQLToken token : SQLite3_PST_ParameterFolder.tokens(selected))
            if (token.text.equalsIgnoreCase("SELECT")) return new ArrayList<>(values);
        List<SQLite3_PST_ParameterFolder.SQLToken> tokens = SQLite3_PST_ParameterFolder.tokens(arm);
        Map<String,String> bindings = new java.util.LinkedHashMap<>();
        boolean from = false;
        java.util.Set<String> boundaries = new java.util.HashSet<>(java.util.Arrays.asList(
                "WHERE", "GROUP", "HAVING", "ORDER", "LIMIT", "WINDOW", "UNION", "EXCEPT", "INTERSECT"));
        java.util.Set<String> reserved = new java.util.HashSet<>(boundaries);
        reserved.addAll(java.util.Arrays.asList("JOIN", "LEFT", "RIGHT", "INNER", "OUTER", "CROSS",
                "FULL", "NATURAL", "ON", "USING", "INDEXED", "NOT"));
        for (int i = 0; i < tokens.size(); i++) {
            SQLite3_PST_ParameterFolder.SQLToken token = tokens.get(i);
            if (token.depth != 0) continue;
            String word = token.text.toUpperCase(java.util.Locale.ROOT);
            if (from && boundaries.contains(word)) break;
            boolean relation = token.text.equalsIgnoreCase("FROM")
                    || from && (token.text.equalsIgnoreCase("JOIN") || token.text.equals(","));
            if (!relation) continue;
            from = true;
            int j = i + 1;
            if (j >= tokens.size()) break;
            String table = null, qualifier = null;
            if (tokens.get(j).text.equals("(")) {
                j++;
                while (j < tokens.size() && !(tokens.get(j).text.equals(")") && tokens.get(j).depth == 0)) j++;
                j++;
            } else if (referenceIdentifier(tokens.get(j).text)) {
                table = unquoteReference(tokens.get(j).text);
                qualifier = tokens.get(j).text;
                j++;
                if (j + 1 < tokens.size() && tokens.get(j).text.equals(".")) {
                    table = unquoteReference(tokens.get(j + 1).text);
                    qualifier = tokens.get(j + 1).text;
                    j += 2;
                }
                if (j < tokens.size() && tokens.get(j).text.equals("(")) {
                    table = null; // Table-valued function: use only references already in the query.
                    j++;
                    while (j < tokens.size() && !(tokens.get(j).text.equals(")") && tokens.get(j).depth == 0)) j++;
                    j++;
                }
            } else continue;
            if (j < tokens.size() && tokens.get(j).text.equalsIgnoreCase("AS")) j++;
            if (j < tokens.size() && tokens.get(j).depth == 0 && referenceIdentifier(tokens.get(j).text)
                    && !reserved.contains(tokens.get(j).text.toUpperCase(java.util.Locale.ROOT)))
                qualifier = tokens.get(j).text;
            if (qualifier != null) bindings.put(qualifier, table);
        }
        java.util.Set<String> aliases = new java.util.HashSet<>();
        for (String qualifier : bindings.keySet()) aliases.add(unquoteReference(qualifier).toLowerCase(java.util.Locale.ROOT));
        int skipSelectDepth = -1;
        for (int i = 0; i + 2 < tokens.size() && values.size() < maximum; i++) {
            SQLite3_PST_ParameterFolder.SQLToken token = tokens.get(i);
            if (skipSelectDepth >= 0 && token.depth < skipSelectDepth) skipSelectDepth = -1;
            if (token.depth == 0 && (token.text.equalsIgnoreCase("UNION")
                    || token.text.equalsIgnoreCase("INTERSECT") || token.text.equalsIgnoreCase("EXCEPT"))) break;
            if (skipSelectDepth < 0 && token.text.equalsIgnoreCase("SELECT") && token.depth > 0) skipSelectDepth = token.depth;
            if (skipSelectDepth >= 0) continue;
            if (aliases.contains(unquoteReference(token.text).toLowerCase(java.util.Locale.ROOT))
                    && tokens.get(i + 1).text.equals(".") && referenceIdentifier(tokens.get(i + 2).text))
                values.add("(" + arm.substring(token.start, tokens.get(i + 2).end) + ")");
        }
        // CTE names can shadow physical tables. Existing scoped references remain usable, but
        // do not infer additional columns from a physical table with the same name.
        if (SQLite3_PST_ParameterFolder.topLevelKeyword(raw, "WITH") < 0) {
            for (Map.Entry<String,String> binding : bindings.entrySet()) {
                if (binding.getValue() == null || values.size() >= maximum) continue;
                for (SQLite3Table table : state.getSchema().getDatabaseTables()) {
                    if (!table.getName().equalsIgnoreCase(binding.getValue())) continue;
                    for (SQLite3Column column : table.getColumns()) {
                        values.add("(" + binding.getKey() + "." + quoteIdentifier(column.getName()) + ")");
                        if (values.size() >= maximum) break;
                    }
                    break;
                }
            }
        }
        return new ArrayList<>(values);
    }
    private static String unquoteReference(String value) {
        if (value.length() > 1 && (value.charAt(0) == '"' || value.charAt(0) == '`' || value.charAt(0) == '['))
            return value.substring(1, value.length() - 1).replace("\"\"", "\"").replace("``", "`");
        return value;
    }

    private static final String AGGREGATE_REGEX = "(?i)\\b(?:COUNT|SUM|TOTAL|AVG|MIN|MAX|MEDIAN|GROUP_CONCAT|STRING_AGG|JSON_GROUP_ARRAY|JSONB_GROUP_ARRAY|JSON_GROUP_OBJECT|JSONB_GROUP_OBJECT|PERCENTILE[A-Z_]*)\\s*\\(";
    private static final java.util.regex.Pattern NATIVE_COLUMN = java.util.regex.Pattern.compile("\\b[A-Za-z_][A-Za-z_0-9]*\\.(?:[A-Za-z_][A-Za-z_0-9]*|\"(?:[^\"]|\"\")+\")");
    /** Reject only ambiguous bare-column projections, not the GROUP BY family. */
    public static boolean hasAmbiguousAggregation(String sql) { return ambiguousGroupProjection(sql); }
    private static boolean ambiguousGroupProjection(String raw) {
        int split = -1;
        String operator = null;
        for (String word : new String[] { "UNION", "INTERSECT", "EXCEPT" }) {
            int at = SQLite3_PST_ParameterFolder.topLevelKeyword(raw, word);
            if (at >= 0 && (split < 0 || at < split)) { split = at; operator = word; }
        }
        if (split >= 0) {
            String right = raw.substring(split + operator.length()).trim().replaceFirst("(?i)^ALL\\s+", "");
            return ambiguousGroupProjection(raw.substring(0, split)) || ambiguousGroupProjection(right);
        }
        int start = SQLite3_PST_ParameterFolder.topLevelKeyword(raw, "SELECT");
        if (start < 0) return true;
        String arm = raw.substring(start);
        int from = SQLite3_PST_ParameterFolder.topLevelKeyword(arm, "FROM");
        if (from < 0) return false;
        String fetch = arm.substring(6, from).trim().replaceFirst("(?i)^(?:ALL|DISTINCT)\\s+", "");
        List<String> projections = SQLite3_PST_ParameterFolder.splitArguments(fetch);
        int group = SQLite3_PST_ParameterFolder.topLevelKeyword(arm, "GROUP");
        List<String> grouping = new ArrayList<>();
        if (group >= 0) {
            int end = arm.length();
            for (String word : new String[] { "HAVING", "ORDER", "LIMIT", "UNION", "EXCEPT", "INTERSECT" }) {
                int position = SQLite3_PST_ParameterFolder.topLevelKeyword(arm, word);
                if (position > group) end = Math.min(end, position);
            }
            String terms = arm.substring(group, end).replaceFirst("(?i)^GROUP\\s+BY\\s+", "");
            for (String term : SQLite3_PST_ParameterFolder.splitArguments(terms)) grouping.add(term.trim());
        }
        java.util.regex.Pattern aggregate = java.util.regex.Pattern.compile(AGGREGATE_REGEX);
        boolean globalAggregate = false;
        for (String expression : projections) {
            java.util.regex.Matcher calls = aggregate.matcher(SQLite3_PST_ParameterFolder.maskSQL(expression));
            while (calls.find()) {
                if (insideNestedSelect(expression, calls.start())) continue;
                int close = SQLite3_PST_ParameterFolder.findMatchingParen(expression, expression.indexOf('(', calls.start()));
                if (close >= 0 && ordinaryAggregate(expression,calls.start(),close)
                        && !expression.substring(close + 1).matches("(?is)^\\s*OVER\\b.*")) globalAggregate = true;
            }
        }
        if (group < 0 && !globalAggregate) return false;
        for (String expression : projections) {
            boolean groupExpression = false;
            for (String term : grouping) if (sameGroupingExpression(expression, term)) { groupExpression = true; break; }
            if (groupExpression) continue;
            String mask = SQLite3_PST_ParameterFolder.maskSQL(expression);
            List<int[]> aggregateRanges = new ArrayList<>();
            java.util.regex.Matcher calls = aggregate.matcher(mask);
            while (calls.find()) {
                if (insideNestedSelect(expression, calls.start())) continue;
                int close = SQLite3_PST_ParameterFolder.findMatchingParen(expression, expression.indexOf('(', calls.start()));
                if (close >= 0 && ordinaryAggregate(expression,calls.start(),close)
                        && !expression.substring(close + 1).matches("(?is)^\\s*OVER\\b.*"))
                    aggregateRanges.add(new int[] { calls.start(), close });
            }
            java.util.regex.Matcher columns = NATIVE_COLUMN.matcher(expression);
            while (columns.find()) {
                if (Character.isWhitespace(mask.charAt(columns.start()))) continue;
                if (grouping.contains(columns.group())) continue;
                boolean covered = false;
                for (int[] range : aggregateRanges) if (columns.start() >= range[0] && columns.end() <= range[1]) covered = true;
                if (!covered) return true;
            }
        }
        return false;
    }

    private static boolean ordinaryAggregate(String expression,int start,int close) {
        int open=expression.indexOf('(',start);
        String name=SQLite3_PST_ParameterFolder.maskSQL(expression.substring(start,open)).trim();
        if ((name.equalsIgnoreCase("MIN") || name.equalsIgnoreCase("MAX"))
                && SQLite3_PST_ParameterFolder.splitArguments(expression.substring(open+1,close)).size()>1) return false;
        return true;
    }
    private static boolean sameGroupingExpression(String projection,String term) {
        int alias=SQLite3_PST_ParameterFolder.topLevelKeyword(projection,"AS");
        String value=alias<0?projection:projection.substring(0,alias);
        return !SQLite3_PST_ParameterFolder.meaningfulChange(value,term);
    }

    /** Top-level GROUP BY terms of one arm; empty when the arm has no grouping. */
    private static List<String> groupingTerms(String arm) {
        List<String> grouping = new ArrayList<>();
        int group = SQLite3_PST_ParameterFolder.topLevelKeyword(arm, "GROUP");
        if (group < 0) return grouping;
        int end = arm.length();
        for (String word : new String[] { "HAVING", "ORDER", "LIMIT", "UNION", "EXCEPT", "INTERSECT" }) {
            int position = SQLite3_PST_ParameterFolder.topLevelKeyword(arm, word);
            if (position > group) end = Math.min(end, position);
        }
        String terms = arm.substring(group, end).replaceFirst("(?i)^GROUP\\s+BY\\s+", "");
        for (String term : SQLite3_PST_ParameterFolder.splitArguments(terms)) grouping.add(term.trim());
        return grouping;
    }

    private static boolean insideNestedSelect(String expression, int position) {
        List<SQLite3_PST_ParameterFolder.SQLToken> tokens = SQLite3_PST_ParameterFolder.tokens(expression);
        for (int i=0;i<tokens.size();i++) {
            SQLite3_PST_ParameterFolder.SQLToken t=tokens.get(i);
            if (t.start>=position) break;
            if (!t.text.equalsIgnoreCase("SELECT")) continue;
            boolean closed=false;
            for (int j=i+1;j<tokens.size() && tokens.get(j).start<position;j++)
                if (tokens.get(j).depth<t.depth) { closed=true; break; }
            if (!closed) return true;
        }
        return false;
    }

    /** Scope-local admission: unordered order-sensitive windows are not an equivalence oracle. */
    private static boolean unstableWindow(String sql) {
        String masked = SQLite3_PST_ParameterFolder.maskSQL(sql);
        java.util.regex.Matcher functions = java.util.regex.Pattern.compile(
                "(?i)\\b(?:ROW_NUMBER|NTILE|LAG|LEAD|FIRST_VALUE|LAST_VALUE|NTH_VALUE)\\s*\\(").matcher(masked);
        while (functions.find()) {
            int close = SQLite3_PST_ParameterFolder.findMatchingParen(sql, masked.indexOf('(', functions.start()));
            if (close < 0) return true;
            java.util.regex.Matcher over = java.util.regex.Pattern.compile("(?i)^\\s*OVER\\s*\\(").matcher(masked.substring(close + 1));
            if (!over.find()) continue;
            int open = close + 1 + over.end() - 1;
            int end = SQLite3_PST_ParameterFolder.findMatchingParen(sql, open);
            if (end < 0 || SQLite3_PST_ParameterFolder.topLevelKeyword(sql.substring(open + 1, end), "ORDER") < 0) return true;
        }
        return false;
    }

    public static String generateComplexSelect(SQLite3GlobalState state) {
        return generate(state);
    }
}
