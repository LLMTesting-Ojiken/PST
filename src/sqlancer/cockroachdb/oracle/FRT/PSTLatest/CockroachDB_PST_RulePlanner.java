package sqlancer.cockroachdb.oracle.FRT.PSTLatest;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sqlancer.cockroachdb.oracle.FRT.PSTLatest.CockroachDB_PST_FPSMRegistry.ActivityStatus;
import sqlancer.cockroachdb.oracle.FRT.PSTLatest.CockroachDB_PST_FPSMRegistry.FunctionSemanticModel;
import sqlancer.cockroachdb.oracle.FRT.PSTLatest.CockroachDB_PST_FPSMRegistry.ParameterConstraint;
import sqlancer.cockroachdb.oracle.FRT.PSTLatest.CockroachDB_PST_FPSMRegistry.ParameterMeta;
import sqlancer.cockroachdb.oracle.FRT.PSTLatest.CockroachDB_PST_FPSMRegistry.Volatility;
import sqlancer.cockroachdb.oracle.FRT.PSTLatest.CockroachDB_PST_ParameterFolder.ParameterFoldResult;

/** SQLite PST_BRANCH-compatible rule planning with CockroachDB scalar/type guards. */
public final class CockroachDB_PST_RulePlanner {
    private static final int MAX_CANDIDATES = Math.max(4,
            Integer.getInteger("pst.cockroachdb.maxComplexCandidates", 24));
    private static final int MAX_LENGTH = Math.max(4096,
            Integer.getInteger("pst.cockroachdb.maxMutationLength", 8000));
    private static final AtomicInteger WINDOW_CURSOR = new AtomicInteger();

    public enum SourceRule {
        R_SRC_SCALAR("SIMPLE", false) {
            String apply(String e, String a) { return "(SELECT " + e + " WHERE TRUE)"; }
        },
        R_SRC_VALUES("SIMPLE", false) {
            String apply(String e, String a) {
                return "(SELECT v FROM (VALUES (" + e + ")) AS " + a + "(v))";
            }
        },
        R_SRC_JOIN("SIMPLE", false) {
            String apply(String e, String a) {
                return "(SELECT " + e + " FROM (VALUES (1)) AS " + a + "(k) JOIN (VALUES (1)) AS "
                        + a + "_j(k) ON " + a + ".k = " + a + "_j.k)";
            }
        },
        R_SRC_CTE("SIMPLE", false) {
            String apply(String e, String a) {
                return "(WITH " + a + "(v) AS (SELECT " + e + ") SELECT v FROM " + a + ")";
            }
        },
        R_SRC_DISTINCT("SIMPLE", false) {
            String apply(String e, String a) { return "(SELECT DISTINCT " + e + ")"; }
        },
        R_SRC_SINGLETON_FILTER("SIMPLE", false) {
            String apply(String e, String a) {
                return "(SELECT " + e + " FROM (VALUES (1)) AS " + a + "(k) WHERE " + a + ".k = 1)";
            }
        },
        R_MULTI_DISTINCT("MULTI_ROW", true) {
            String apply(String e, String a) {
                return "(SELECT DISTINCT v FROM (VALUES (" + e + "), (" + e + ")) AS " + a + "(v))";
            }
        },
        R_MULTI_FILTER("MULTI_ROW", true) {
            String apply(String e, String a) {
                return "(SELECT v FROM (VALUES (" + e + ", TRUE), (" + e + ", FALSE)) AS "
                        + a + "(v,live) WHERE live)";
            }
        },
        R_CTX_CASE("CASE_CONTEXT", true) {
            String apply(String e, String a) {
                return "(SELECT CASE WHEN v IS NULL THEN NULL ELSE v END FROM (VALUES (" + e
                        + ")) AS " + a + "(v))";
            }
        },
        R_CTX_PREDICATE("CASE_CONTEXT", true) {
            String apply(String e, String a) {
                return "(SELECT v FROM (VALUES (" + e + ")) AS " + a
                        + "(v) WHERE v IS NULL OR v IS NOT NULL)";
            }
        };
        public final String sourceKind;
        public final boolean complex;
        SourceRule(String source, boolean isComplex) { sourceKind = source; complex = isComplex; }
        abstract String apply(String expression, String alias);
    }

    public static final class PlannedCandidate {
        public final String sql;
        public final CockroachDB_PST_TransformationPlan plan;
        PlannedCandidate(String sql, CockroachDB_PST_TransformationPlan plan) {
            this.sql = sql; this.plan = plan;
        }
    }

    public List<PlannedCandidate> generate(ParameterFoldResult fold, Map<String, List<String>> tableAnchors) {
        List<PlannedCandidate> all = new ArrayList<>();
        List<Integer> eligible = eligibleArguments(fold);
        for (int argument : eligible) {
            for (SourceRule rule : SourceRule.values()) add(all, fold,
                    Arrays.asList(argument), Arrays.asList(rule));
            addParameterAware(all, fold, argument);
            addRealLookup(all, fold, argument, tableAnchors);
        }
        for (int left = 0; left < eligible.size(); left++) {
            for (int right = left + 1; right < eligible.size(); right++) {
                for (SourceRule a : SourceRule.values()) for (SourceRule b : SourceRule.values()) {
                    if ((a.complex || b.complex) && compatible(fold, eligible.get(left), a,
                            eligible.get(right), b)) add(all, fold,
                            Arrays.asList(eligible.get(left), eligible.get(right)), Arrays.asList(a, b));
                }
            }
        }
        if (all.size() <= MAX_CANDIDATES) return all;
        List<PlannedCandidate> window = new ArrayList<>();
        Set<Integer> selected = new HashSet<>();
        for (String family : Arrays.asList("REAL_LOOKUP", "PARAM_ROLE", "MULTI_ROW",
                "CASE_CONTEXT", "JOINT", "SIMPLE")) {
            for (int i = 0; i < all.size(); i++) if (family.equals(family(all.get(i)))) {
                window.add(all.get(i)); selected.add(i); break;
            }
        }
        int start = Math.floorMod(WINDOW_CURSOR.getAndAdd(MAX_CANDIDATES), all.size());
        for (int i = 0; window.size() < MAX_CANDIDATES && i < all.size(); i++) {
            int index = (start + i) % all.size();
            if (selected.add(index)) window.add(all.get(index));
        }
        return window;
    }

    private static String family(PlannedCandidate candidate) {
        if (candidate.plan.isCombination()) return "JOINT";
        String source = candidate.plan.sourceKind;
        if (source.contains("REAL_LOOKUP")) return "REAL_LOOKUP";
        if (source.contains("MULTI_ROW")) return "MULTI_ROW";
        if (source.contains("CASE_CONTEXT")) return "CASE_CONTEXT";
        if (source.contains("PARAM_ROLE")) return "PARAM_ROLE";
        return "SIMPLE";
    }

    private List<Integer> eligibleArguments(ParameterFoldResult fold) {
        List<Integer> result = new ArrayList<>();
        FunctionSemanticModel model = CockroachDB_PST_FPSMRegistry.getModel(fold.funcName);
        if (model == null || model.getVolatility(fold.paramPlaceholders.size()) == Volatility.VOLATILE) return result;
        for (int i = 0; i < fold.paramPlaceholders.size(); i++) {
            String expression = fold.paramMap.get(fold.paramPlaceholders.get(i));
            ParameterMeta parameter = model.parameterAt(i);
            if (model.getParameterActivity(i) == ActivityStatus.ACTIVE
                    && !parameter.constraints.contains(ParameterConstraint.LITERAL_ONLY)
                    && !parameter.constraints.contains(ParameterConstraint.GROUP_CONSTANT)
                    && safeScalar(expression)) result.add(i);
        }
        return result;
    }

    private static boolean safeScalar(String expression) {
        if (expression == null || expression.trim().isEmpty()) return false;
        String code = CockroachDB_PST_ParameterFolder.maskSQL(expression).toUpperCase(Locale.ROOT);
        return !Pattern.compile("\\b(?:SELECT|WITH|OVER|RANDOM|NEXTVAL|SETVAL|NOW|CURRENT_TIMESTAMP|CLOCK_TIMESTAMP)\\b")
                .matcher(code).find();
    }

    private void addParameterAware(List<PlannedCandidate> out, ParameterFoldResult fold, int argument) {
        String key = fold.paramPlaceholders.get(argument), expression = fold.paramMap.get(key);
        String alias = "__pst_role_" + argument;
        FunctionSemanticModel model = CockroachDB_PST_FPSMRegistry.getModel(fold.funcName);
        if (model == null) return;
        for (CockroachDB_PST_TemplateComplexifier.Variant variant :
                CockroachDB_PST_TemplateComplexifier.parameterAware(expression, model.parameterAt(argument), alias)) {
            Map<String, String> values = new LinkedHashMap<>(fold.paramMap);
            values.put(key, variant.scalarExpression);
            addPlan(out, fold, Arrays.asList(argument),
                    Arrays.asList("R_" + variant.ruleSuffix + "@p" + argument),
                    Arrays.asList(variant.sourceKind + "_L" + variant.complexityLevel),
                    CockroachDB_PST_ParameterFolder.unfold(fold.foldedSQL, values), variant.proof);
        }
    }

    private static boolean compatible(ParameterFoldResult fold, int left, SourceRule a,
            int right, SourceRule b) {
        if (left == right || a == null || b == null) return false;
        FunctionSemanticModel model = CockroachDB_PST_FPSMRegistry.getModel(fold.funcName);
        if (model == null) return false;
        ParameterMeta l = model.parameterAt(left), r = model.parameterAt(right);
        // Combine distinct semantic roles.  Rewriting two same-role varargs adds SQL size but
        // almost no new semantic pressure and dominated the old candidate pool.
        return l.semanticRole != r.semanticRole;
    }

    private void addRealLookup(List<PlannedCandidate> out, ParameterFoldResult fold, int argument,
            Map<String, List<String>> tableAnchors) {
        String expression = fold.paramMap.get(fold.paramPlaceholders.get(argument));
        Matcher columns = Pattern.compile("(?i)\\b([a-z_][a-z_0-9]*)\\.([a-z_][a-z_0-9]*)\\b")
                .matcher(CockroachDB_PST_ParameterFolder.maskSQL(expression));
        String qualifier = null;
        while (columns.find()) {
            if (qualifier == null) qualifier = columns.group(1);
            else if (!qualifier.equalsIgnoreCase(columns.group(1))) return;
        }
        if (qualifier == null || fold.originalSQL == null) return;
        Matcher from = Pattern.compile("(?i)\\b(?:FROM|JOIN)\\s+([a-z_][a-z_0-9]*)"
                + "(?:\\s+(?:AS\\s+)?([a-z_][a-z_0-9]*))?")
                .matcher(CockroachDB_PST_ParameterFolder.maskSQL(fold.originalSQL));
        String table = null;
        while (from.find()) {
            String alias = from.group(2) == null ? from.group(1) : from.group(2);
            if (alias.equalsIgnoreCase(qualifier) || from.group(1).equalsIgnoreCase(qualifier)) {
                table = from.group(1); break;
            }
        }
        if (table == null || tableAnchors == null) return;
        List<String> anchors = tableAnchors.get(table.toLowerCase(Locale.ROOT));
        if (anchors == null || anchors.isEmpty() || hasUnsafeBareIdentifier(expression, qualifier)) return;
        String alias = "__pst_real_" + argument;
        String rewritten = expression.replaceAll("(?i)\\b" + Pattern.quote(qualifier) + "\\.", alias + ".");
        boolean allowDirectLookup = !hasPotentialNullExtension(fold.originalSQL, qualifier);
        for (CockroachDB_PST_TemplateComplexifier.Variant variant :
                CockroachDB_PST_TemplateComplexifier.realLookup(expression, rewritten, table, alias,
                        qualifier, anchors, allowDirectLookup)) {
            Map<String, String> values = new LinkedHashMap<>(fold.paramMap);
            values.put(fold.paramPlaceholders.get(argument), variant.scalarExpression);
            addPlan(out, fold, Arrays.asList(argument),
                    Arrays.asList("R_REAL_LOOKUP_" + variant.ruleSuffix + "@p" + argument),
                    Arrays.asList(variant.sourceKind + "_L" + variant.complexityLevel),
                    CockroachDB_PST_ParameterFolder.unfold(fold.foldedSQL, values), variant.proof);
        }
    }

    /**
     * A defensive fallback is necessary when an outer join can synthesize a row whose key columns
     * are NULL. Keep this deliberately conservative: if any outer join is present, use guarded
     * REAL_LOOKUP variants. Queries containing only comma, CROSS or INNER joins can safely exercise
     * the direct correlated lookup because primary-key and rowid anchors are non-null base columns.
     */
    static boolean hasPotentialNullExtension(String sql, String qualifier) {
        if (sql == null) return true;
        String code = CockroachDB_PST_ParameterFolder.maskSQL(sql);
        boolean hasLeft = Pattern.compile("(?i)\\bLEFT(?:\\s+OUTER)?\\s+JOIN\\b")
                .matcher(code).find();
        boolean hasRightOrFull = Pattern.compile("(?i)\\b(?:RIGHT|FULL)(?:\\s+OUTER)?\\s+JOIN\\b")
                .matcher(code).find();
        if (!hasLeft && !hasRightOrFull) return false;

        // RIGHT/FULL and mixed outer-join trees need a complete join-tree analysis. Keep those
        // guarded. For a LEFT-only tree, however, the first FROM binding is always on the
        // preserved side and cannot be synthesized by null extension. Treating that binding as
        // nullable hid the optimizer-sensitive direct lookup without preventing an FP.
        if (hasRightOrFull || qualifier == null) return true;
        Matcher base = Pattern.compile("(?i)\\bFROM\\s+([a-z_][a-z_0-9]*)"
                + "(?:\\s+(?:AS\\s+)?([a-z_][a-z_0-9]*))?").matcher(code);
        if (!base.find()) return true;
        String alias = base.group(2);
        if (alias == null || Arrays.asList("LEFT", "INNER", "CROSS", "RIGHT", "FULL", "JOIN", "WHERE",
                "GROUP", "ORDER", "LIMIT", "OFFSET").contains(alias.toUpperCase(Locale.ROOT))) {
            alias = base.group(1);
        }
        return !(alias.equalsIgnoreCase(qualifier) || base.group(1).equalsIgnoreCase(qualifier));
    }

    private static boolean hasUnsafeBareIdentifier(String expression, String qualifier) {
        String residual = CockroachDB_PST_ParameterFolder.maskSQL(expression)
                .replaceAll("(?i)\\b" + Pattern.quote(qualifier) + "\\.[a-z_][a-z_0-9]*\\b", "1")
                .replaceAll("(?i)\\b[a-z_][a-z_0-9]*\\s*\\(", "(")
                .replaceAll("(?i)\\b(?:NULL|TRUE|FALSE|CAST|AS|INT|INT2|INT4|INT8|INTEGER|BIGINT|"
                        + "DECIMAL|NUMERIC|FLOAT|FLOAT4|FLOAT8|REAL|DOUBLE|STRING|TEXT|BYTES|BYTEA|"
                        + "BOOL|BOOLEAN|DATE|TIME|TIMETZ|TIMESTAMP|TIMESTAMPTZ|INTERVAL|JSONB|UUID)\\b", " ");
        return Pattern.compile("(?i)\\b[a-z_][a-z_0-9]*\\b").matcher(residual).find();
    }

    private void add(List<PlannedCandidate> out, ParameterFoldResult fold,
            List<Integer> arguments, List<SourceRule> rules) {
        Map<String, String> values = new LinkedHashMap<>(fold.paramMap);
        List<String> ids = new ArrayList<>(), sources = new ArrayList<>();
        for (int i = 0; i < arguments.size(); i++) {
            int argument = arguments.get(i); SourceRule rule = rules.get(i);
            String key = fold.paramPlaceholders.get(argument);
            values.put(key, rule.apply(values.get(key), "__pst_r" + argument + "_" + rule.ordinal()));
            ids.add(rule.name() + "@p" + argument); sources.add(rule.sourceKind);
        }
        addPlan(out, fold, arguments, ids, sources,
                CockroachDB_PST_ParameterFolder.unfold(fold.foldedSQL, values),
                "deterministic active scalar; one typed value; volatile and nested-query inputs excluded");
    }

    private void addPlan(List<PlannedCandidate> out, ParameterFoldResult fold, List<Integer> arguments,
            List<String> ids, List<String> sources, String sql, String guard) {
        if (sql == null || sql.equals(fold.originalSQL) || sql.length() > MAX_LENGTH) return;
        String ruleId = String.join("+", ids), source = String.join("+", sources);
        CockroachDB_PST_TransformationPlan plan = new CockroachDB_PST_TransformationPlan(ruleId,
                "TYPED_ROW_BAG_EQUAL", source, guard, "reject candidate and retain q0",
                arguments, sql, ids, sources);
        out.add(new PlannedCandidate(sql, plan));
    }
}
