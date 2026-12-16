package sqlancer.cockroachdb.oracle.FRT.PSTLatest;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import sqlancer.cockroachdb.oracle.FRT.PSTLatest.CockroachDB_PST_FPSMRegistry.ActivityStatus;
import sqlancer.cockroachdb.oracle.FRT.PSTLatest.CockroachDB_PST_FPSMRegistry.FunctionKind;
import sqlancer.cockroachdb.oracle.FRT.PSTLatest.CockroachDB_PST_FPSMRegistry.FunctionSemanticModel;
import sqlancer.cockroachdb.oracle.FRT.PSTLatest.CockroachDB_PST_FPSMRegistry.Volatility;
import sqlancer.cockroachdb.oracle.FRT.PSTLatest.CockroachDB_PST_ParameterFolder.ParameterFoldResult;

/** Rebuild the anchored call from parameter vectors; never replace raw SQL fragments globally. */
public class CockroachDB_PST_MutatorEngine {
    private static final Random RANDOM = new Random();
    private static final AtomicLong FAMILY_CURSOR = new AtomicLong();
    private static final Pattern DOLLAR = Pattern.compile("\\$(?:[A-Za-z_][A-Za-z_0-9]*)?\\$");
    private static final Pattern OVER = Pattern.compile("(?i)\\bOVER\\s*\\(");
    private static final Pattern TIME = Pattern.compile("(?i)\\b(?:CURRENT_TIMESTAMP|CURRENT_DATE|CURRENT_TIME)\\b");
    private static final Pattern AGE = Pattern.compile("(?i)\\bAGE\\s*\\(");
    private static final Pattern CALL = Pattern.compile("\\b([A-Za-z_]\\w*)\\s*\\(");
    private static final Set<String> UNSAFE_CALLS = new HashSet<>(Arrays.asList("RANDOM", "NEXTVAL", "SETVAL",
            "GEN_RANDOM_UUID", "UUID_V4", "GEN_RANDOM_BYTES", "GEN_SALT", "UNIQUE_ROWID", "NOW",
            "CLOCK_TIMESTAMP", "STATEMENT_TIMESTAMP", "TRANSACTION_TIMESTAMP", "CLUSTER_LOGICAL_TIMESTAMP",
            "EXPERIMENTAL_FOLLOWER_READ_TIMESTAMP"));
    private final List<String> lastSkipReasons = new ArrayList<>();

    public List<String> getLastSkipReasons() {
        return Collections.unmodifiableList(new ArrayList<>(lastSkipReasons));
    }

    public Map<String, String> generateMutatedSQLs(ParameterFoldResult pfr) {
        lastSkipReasons.clear();
        Map<String, String> mutations = new LinkedHashMap<>();
        if (pfr == null || pfr.funcName == null || pfr.foldedSQL == null
                || pfr.paramMap == null || pfr.paramPlaceholders == null) {
            lastSkipReasons.add("Missing folded-call metadata"); return mutations;
        }
        FunctionSemanticModel model = CockroachDB_PST_FPSMRegistry.getModel(pfr.funcName);
        int argc = pfr.paramPlaceholders.size();
        if (model == null || !model.acceptsArgumentCount(argc) || argc == 0) {
            lastSkipReasons.add("Unknown model, invalid arity or no parameters"); return mutations;
        }
        if (model.getKind() == FunctionKind.INTERNAL || model.getVolatility(argc) == Volatility.VOLATILE
                || (pfr.funcName.equals("AGE") && argc == 1)) {
            lastSkipReasons.add("Target requires a dedicated oracle"); return mutations;
        }
        List<String> original = new ArrayList<>();
        for (String key : pfr.paramPlaceholders) {
            String value = pfr.paramMap.get(key);
            if (value == null || value.trim().isEmpty()) {
                lastSkipReasons.add("Missing expression for " + key); return mutations;
            }
            original.add(value);
        }
        for (String expression : original) {
            if (containsVolatileCode(codeOnly(expression))) {
                lastSkipReasons.add("Volatile/time-dependent parameter makes cross-execution comparison unsafe");
                return mutations;
            }
        }
        int callOpen = pfr.callStart + pfr.funcName.length();
        if (pfr.callStart < 0 || callOpen >= pfr.foldedSQL.length()
                || !pfr.foldedSQL.regionMatches(true, pfr.callStart, pfr.funcName + "(", 0, pfr.funcName.length() + 1)) {
            lastSkipReasons.add("Folded-call offsets do not match SQL"); return mutations;
        }
        int callClose = CockroachDB_PST_ParameterFolder.findMatchingParen(pfr.foldedSQL, callOpen);
        if (callClose < 0) { lastSkipReasons.add("Cannot locate folded-call end"); return mutations; }
        String before = pfr.foldedSQL.substring(0, pfr.callStart);
        String after = pfr.foldedSQL.substring(callClose + 1);
        String baseline = render(pfr, original, before, after);
        Set<String> seen = new HashSet<>(); seen.add(baseline);

        if (Boolean.parseBoolean(System.getProperty("pst.cockroachdb.valueEquivalence", "true"))) {
            Map<String, List<String>> valueVariants =
                    CockroachDB_PST_ValueEquivalenceRegistry.generate(pfr.funcName, original);
            for (Map.Entry<String, List<String>> entry : valueVariants.entrySet()) {
                add(mutations, seen, entry.getKey(), render(pfr, entry.getValue(), before, after));
            }
        }

        String functionIdentitySetting = System.getProperty("pst.cockroachdb.functionIdentity",
                System.getProperty("pst.cockroachdb.semanticParameters", "true"));
        if (Boolean.parseBoolean(functionIdentitySetting)) {
            addFunctionIdentityMutations(pfr, original, before, after, mutations, seen);
        }

        // Columns come only from the target's parameter scope metadata. Never
        // discover correlations in JOIN predicates, other projections or inner FROMs.
        List<String> columns = pfr.safeCorrelationColumns == null ? Collections.<String>emptyList()
                : new ArrayList<>(new LinkedHashSet<>(pfr.safeCorrelationColumns));
        boolean[] safe = new boolean[argc];
        for (int i = 0; i < argc; i++) safe[i] = isSafeExpression(original.get(i));
        boolean[] mutable = new boolean[argc];
        String[] conditions = new String[argc];
        int mutableCount = 0;
        for (int i = 0; i < argc; i++) {
            ActivityStatus activity = model.getParameterActivity(i);
            if (activity != ActivityStatus.ACTIVE) {
                lastSkipReasons.add("Parameter " + i + " retained: " + activity); continue;
            }
            if (!safe[i]) {
                lastSkipReasons.add("Parameter " + i + " retained: unsafe/unsupported expression"); continue;
            }
            mutable[i] = true; mutableCount++;
            conditions[i] = CockroachDB_PST_ConditionGenerator.generateAlwaysTrue(columns);
        }
        if (mutableCount > 0) {
            List<String> stage1 = new ArrayList<>(original);
            for (int i = 0; i < argc; i++) if (mutable[i]) stage1.set(i, wrapper(original.get(i), conditions[i]));
            add(mutations, seen, "Stage1_Active", render(pfr, stage1, before, after));

            List<String> complex = new ArrayList<>(original);
            for (int i = 0; i < argc; i++) if (mutable[i]) {
                String predicate = "(" + conditions[i] + ") OR ("
                        + CockroachDB_PST_ConditionGenerator.generateIdentityPreservedDeadZone(columns) + ")";
                if (RANDOM.nextBoolean()) predicate += " OR ("
                        + CockroachDB_PST_ConditionGenerator.generateIdentityPreservedDeadZone(columns) + ")";
                complex.set(i, wrapper(original.get(i), predicate));
            }
            add(mutations, seen, "Stage2_IdentityComplex", render(pfr, complex, before, after));

            int perRound = Math.max(0, Math.min(6, Integer.getInteger("pst.cockroachdb.stage23Variants", 3)));
            int depth = Math.max(1, Math.min(3, Integer.getInteger("pst.cockroachdb.stage2Depth", 2)));
            int start = (int) Math.floorMod(FAMILY_CURSOR.getAndAdd(perRound), 6L);
            for (int n = 0; n < perRound; n++) {
                int family = (start + n) % 6;
                List<String> args = new ArrayList<>(original);
                for (int i = 0; i < argc; i++) if (mutable[i]) {
                    String expression = original.get(i);
                    for (int d = 0; d < depth; d++) {
                        expression = wrapper(expression, "(" + conditions[i] + ") AND (" + identity(family) + ")");
                    }
                    args.set(i, expression);
                }
                add(mutations, seen, "Stage2_IdentityFamily_" + family, render(pfr, args, before, after));
            }
        }

        // Preserve evaluation-sensitive/conditional arguments. No arbitrary errors
        // are injected into a branch merely assumed to be inactive.
        List<Set<Integer>> symmetric = new ArrayList<>(model.symmetricSubsets);
        if ((pfr.funcName.equals("NUM_NONNULLS") || pfr.funcName.equals("NUM_NULLS")) && argc > 1) {
            // Counts of NULL/non-NULL arguments are independent of argument order.
            Set<Integer> all = new LinkedHashSet<>(); for (int i = 0; i < argc; i++) all.add(i);
            symmetric.add(all);
        }
        int budget = Math.max(0, Integer.getInteger("pst.cockroachdb.stage3Variants", 3));
        int emitted = 0;
        for (Set<Integer> subset : symmetric) {
            List<Integer> indices = new ArrayList<>();
            for (Integer index : subset) if (index != null && index >= 0 && index < argc) indices.add(index);
            Collections.sort(indices);
            for (int i = 0; i < indices.size() && emitted < budget; i++) {
                for (int j = i + 1; j < indices.size() && emitted < budget; j++) {
                    int left = indices.get(i), right = indices.get(j);
                    if (!safe[left] || !safe[right]) continue;
                    List<String> args = new ArrayList<>(original);
                    Collections.swap(args, left, right);
                    if (add(mutations, seen, "Stage3_ReorderAndPermute_" + emitted, render(pfr, args, before, after))) emitted++;
                }
            }
        }
        int cap = Math.max(0, Integer.getInteger("pst.cockroachdb.maxMutations", 12));
        if (mutations.size() > cap) {
            // Keep the global budget balanced across mutation families. Truncating
            // insertion order lets value-equivalence rules consume the whole budget
            // before structural and symmetry rules are reached.
            Map<String, List<Map.Entry<String, String>>> families = new LinkedHashMap<>();
            for (Map.Entry<String, String> entry : mutations.entrySet()) {
                families.computeIfAbsent(mutationFamily(entry.getKey()), ignored -> new ArrayList<>()).add(entry);
            }
            Map<String, String> balanced = new LinkedHashMap<>();
            int round = 0;
            boolean added;
            do {
                added = false;
                for (List<Map.Entry<String, String>> family : families.values()) {
                    if (balanced.size() >= cap) break;
                    if (round < family.size()) {
                        Map.Entry<String, String> entry = family.get(round);
                        balanced.put(entry.getKey(), entry.getValue());
                        added = true;
                    }
                }
                round++;
            } while (balanced.size() < cap && added);
            mutations.clear();
            mutations.putAll(balanced);
        }
        if (mutations.isEmpty()) lastSkipReasons.add("No safe distinct mutation within configured budget");
        return mutations;
    }

    private static String render(ParameterFoldResult pfr, List<String> args, String before, String after) {
        return before + pfr.funcName + "(" + (pfr.argumentPrefix == null ? "" : pfr.argumentPrefix)
                + String.join(", ", args)
                + (pfr.argumentOrderBy == null || pfr.argumentOrderBy.isEmpty() ? "" : " " + pfr.argumentOrderBy)
                + ")" + after;
    }

    /** Function-specific metamorphic relations that change the representation of
     * a parameter while preserving the target function's result. Keep this list
     * deliberately conservative: each rule is NULL-preserving and idempotent or
     * uses a neutral element under CockroachDB's documented function semantics. */
    private static void addFunctionIdentityMutations(ParameterFoldResult pfr, List<String> original,
            String before, String after, Map<String, String> mutations, Set<String> seen) {
        String function = pfr.funcName.toUpperCase(Locale.ROOT);
        int argc = original.size();

        Set<String> idempotent = new HashSet<>(Arrays.asList(
                "ABS", "SIGN", "LOWER", "UPPER", "CEIL", "CEILING", "FLOOR",
                "BTRIM", "TRIM", "LTRIM", "RTRIM", "ROUND", "TRUNC", "TRUNCATE"));
        if (idempotent.contains(function) && argc > 0) {
            List<String> args = new ArrayList<>(original);
            args.set(0, function + "(" + String.join(", ", original) + ")");
            add(mutations, seen, "StageFunctionIdentity_IdempotentArgument",
                    render(pfr, args, before, after));
        }

        if (Arrays.asList("LENGTH", "CHAR_LENGTH", "CHARACTER_LENGTH").contains(function)
                && argc == 1) {
            List<String> args = new ArrayList<>(original);
            args.set(0, "(" + original.get(0) + " || ''::STRING)");
            add(mutations, seen, "StageFunctionIdentity_TextNeutralElement",
                    render(pfr, args, before, after));
        }

        if ((function.equals("GREATEST") || function.equals("LEAST")) && argc > 0) {
            List<String> args = new ArrayList<>(original);
            args.add(original.get(0));
            add(mutations, seen, "StageFunctionIdentity_DuplicateIdempotentArgument",
                    render(pfr, args, before, after));
        }

        if (function.equals("CONCAT") && argc > 0) {
            List<String> args = new ArrayList<>(original);
            args.add("''::STRING");
            add(mutations, seen, "StageFunctionIdentity_ConcatEmptyString",
                    render(pfr, args, before, after));
        }
    }

    private static String mutationFamily(String tag) {
        if (tag.startsWith("StageValueEquivalent")) return "VALUE_EQUIVALENT";
        if (tag.startsWith("StageFunctionIdentity")) return "FUNCTION_IDENTITY";
        if (tag.startsWith("Stage1")) return "ACTIVE";
        if (tag.startsWith("Stage2_IdentityFamily")) return "IDENTITY_FAMILY";
        if (tag.startsWith("Stage2")) return "IDENTITY_COMPLEX";
        if (tag.startsWith("Stage3")) return "SYMMETRY";
        return tag;
    }
    private static boolean add(Map<String, String> variants, Set<String> seen, String tag, String sql) {
        if (!seen.add(sql)) return false;
        variants.put(tag, sql); return true;
    }
    private static String wrapper(String expression, String predicate) {
        return "(SELECT " + expression + " WHERE (" + predicate + "))";
    }
    private static String identity(int family) {
        switch (family) {
            case 0: return "TRUE AND (1 = 1)";
            case 1: return "FALSE OR (2 > 1)";
            case 2: return "NOT FALSE AND (NULL IS NULL)";
            case 3: return "CASE WHEN TRUE THEN TRUE ELSE FALSE END";
            case 4: return "COALESCE(NULL::BOOL, TRUE)";
            default: return "1 IS DISTINCT FROM 2";
        }
    }
    private static boolean isSafeExpression(String expression) {
        String code = codeOnly(expression);
        if (code == null || code.trim().isEmpty()) {
            // A quoted literal is a safe expression; malformed quotes return null.
            return code != null && expression != null && !expression.trim().isEmpty();
        }
        String upper = code.toUpperCase(Locale.ROOT).trim();
        if (upper.startsWith("SELECT ") || upper.startsWith("WITH ")
                || OVER.matcher(code).find()
                || TIME.matcher(code).find()) return false;
        Matcher calls = CALL.matcher(code);
        while (calls.find()) {
            String name = calls.group(1).toUpperCase(Locale.ROOT);
            if (UNSAFE_CALLS.contains(name)) return false;
            FunctionSemanticModel nested = CockroachDB_PST_FPSMRegistry.getModel(name);
            if (nested != null && (nested.getKind() == FunctionKind.AGGREGATE || nested.getKind() == FunctionKind.WINDOW
                    || nested.getVolatility(nested.getMinArgs()) == Volatility.VOLATILE)) return false;
        }
        // Conservatively reject nested time-dependent AGE overloads too.
        if (AGE.matcher(code).find()) return false;
        return true;
    }

    private static boolean containsVolatileCode(String code) {
        if (code == null) return false;
        if (TIME.matcher(code).find() || AGE.matcher(code).find()) return true;
        Matcher calls = CALL.matcher(code);
        while (calls.find()) {
            String name = calls.group(1).toUpperCase(Locale.ROOT);
            FunctionSemanticModel model = CockroachDB_PST_FPSMRegistry.getModel(name);
            if (UNSAFE_CALLS.contains(name) || (model != null
                    && model.getVolatility(model.getMinArgs()) == Volatility.VOLATILE)) return true;
        }
        return false;
    }

    /** Code mask for eligibility checks only; rendering always uses the original expression. */
    private static String codeOnly(String sql) {
        if (sql == null) return null;
        StringBuilder masked = new StringBuilder(sql);
        for (int i = 0; i < sql.length();) {
            char c = sql.charAt(i), next = i + 1 < sql.length() ? sql.charAt(i + 1) : 0;
            int end = -1;
            if (c == '\'' || c == '"') {
                boolean escaped = c == '\'' && i > 0 && (sql.charAt(i - 1) == 'E' || sql.charAt(i - 1) == 'e')
                        && (i < 2 || !Character.isJavaIdentifierPart(sql.charAt(i - 2)));
                int j = i + 1; boolean closed = false;
                while (j < sql.length()) {
                    char q = sql.charAt(j);
                    if (escaped && q == '\\') { j += 2; continue; }
                    if (q == c) {
                        if (j + 1 < sql.length() && sql.charAt(j + 1) == c) { j += 2; continue; }
                        j++; closed = true; break;
                    }
                    j++;
                }
                if (!closed) return null; end = j;
            } else if (c == '-' && next == '-') {
                end = sql.indexOf('\n', i + 2); if (end < 0) end = sql.length();
            } else if (c == '/' && next == '*') {
                int j = i + 2, depth = 1;
                while (j < sql.length() && depth > 0) {
                    char x = sql.charAt(j), y = j + 1 < sql.length() ? sql.charAt(j + 1) : 0;
                    if (x == '/' && y == '*') { depth++; j += 2; }
                    else if (x == '*' && y == '/') { depth--; j += 2; }
                    else j++;
                }
                if (depth != 0) return null; end = j;
            } else if (c == '$' && (i == 0 || !Character.isJavaIdentifierPart(sql.charAt(i - 1)))) {
                Matcher tag = DOLLAR.matcher(sql);
                tag.region(i, sql.length());
                if (tag.lookingAt()) {
                    int close = sql.indexOf(tag.group(), tag.end());
                    if (close < 0) return null; end = close + tag.group().length();
                }
            }
            if (end >= 0) { for (int j = i; j < end; j++) masked.setCharAt(j, ' '); i = end; }
            else i++;
        }
        return masked.toString();
    }
}
