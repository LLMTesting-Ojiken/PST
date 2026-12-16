package sqlancer.sqlite3.oracle.FRT.PST_BRANCH;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Executable templates. Optional functions and arities are probed per JDBC connection. */
public final class SQLite3_PST_FPSMRegistry {
    private SQLite3_PST_FPSMRegistry() { }
    public enum ActivityStatus { ACTIVE, CONDITIONALLY_INACTIVE, INACTIVE }
    public enum InjectionKind { SCALAR, AGGREGATE, WINDOW, SPECIAL }

    public static final class FunctionSemanticModel {
        public final String funcName;
        public final int minArgs, maxArgs;
        public final List<Set<Integer>> symmetricSubsets;
        FunctionSemanticModel(String name, int min, int max) {
            funcName = name; minArgs = min; maxArgs = max;
            // Runtime permutation guards additionally require the same proven numeric storage class.
            symmetricSubsets = "MIN".equals(name) || "MAX".equals(name)
                    ? Collections.singletonList(Collections.unmodifiableSet(
                    new java.util.LinkedHashSet<>(Arrays.asList(0, 1))))
                    : Collections.emptyList();
        }
        public ParameterSpec parameterAt(InjectionKind kind, int arity, int index) {
            return describeParameter(funcName, kind, arity, index);
        }
        public List<SemanticRule> rulesFor(InjectionKind kind) {
            Map<InjectionKind, List<SemanticRule>> byKind = RULE_INDEX.get(funcName);
            return byKind == null ? Collections.emptyList() : byKind.getOrDefault(kind, Collections.emptyList());
        }
        public boolean acceptsArity(int n) { return n >= minArgs && (maxArgs < 0 || n <= maxArgs); }
        public ActivityStatus getParameterActivity(int i) {
            if (i < 0 || ("LIKELIHOOD".equals(funcName) && i == 1)) { return ActivityStatus.INACTIVE; }
            if (("IFNULL".equals(funcName) || "COALESCE".equals(funcName)) && i > 0) {
                return ActivityStatus.CONDITIONALLY_INACTIVE;
            }
            if (("IF".equals(funcName) || "IIF".equals(funcName)) && i > 0) {
                return ActivityStatus.CONDITIONALLY_INACTIVE;
            }
            return ActivityStatus.ACTIVE;
        }
    }
    public static final class InjectionSpec {
        public final String name;
        public final InjectionKind kind;
        public final int arity, targetIndex;
        public final String[] defaults;
        public final boolean orderedAggregate;
        InjectionSpec(String name, InjectionKind kind, boolean ordered, String... args) {
            this.name = name; this.kind = kind; arity = args.length;
            targetIndex = 0; // Compatibility field: the generator samples every eligible position.
            defaults = args.clone(); orderedAggregate = ordered;
        }
    }
    private static final Map<String, FunctionSemanticModel> MODELS = new LinkedHashMap<>();
    private static final List<InjectionSpec> SPECS = new ArrayList<>();
    private static void model(String n, int min, int max) {
        MODELS.put(n, new FunctionSemanticModel(n, min, max));
    }
    private static void spec(String n, InjectionKind k, boolean ordered, String... args) {
        if (!MODELS.containsKey(n)) { model(n, args.length, args.length); }
        if (!MODELS.get(n).acceptsArity(args.length)) { throw new IllegalStateException("Invalid template: " + n); }
        SPECS.add(new InjectionSpec(n, k, ordered, args));
    }
    private static void scalar(String n, String... args) { spec(n, InjectionKind.SCALAR, false, args); }
    private static void unary(String names, String arg) {
        for (String n : names.split(" ")) { scalar(n, arg); }
    }
    static {
        model("ROUND", 1, 2); model("LIKE", 2, 3);
        for (String n : Arrays.asList("TRIM", "LTRIM", "RTRIM", "UNHEX", "JSON_ARRAY_LENGTH", "JSON_TYPE",
                "JSON_VALID", "JSON_PRETTY", "LOG")) { model(n, 1, 2); }
        model("SUBSTR", 2, 3); model("SUBSTRING", 2, 3);
        model("COALESCE", 2, -1); model("CONCAT", 1, -1); model("CHAR", 1, -1);
        model("MIN", 1, -1); model("MAX", 1, -1);
        model("CONCAT_WS", 2, -1); model("PRINTF", 1, -1); model("FORMAT", 1, -1);
        for (String n : Arrays.asList("DATE", "TIME", "DATETIME", "JULIANDAY", "UNIXEPOCH")) { model(n, 0, -1); }
        model("STRFTIME", 1, -1); model("IF", 2, -1); model("IIF", 2, -1);
        for (String n : Arrays.asList("JSON_ARRAY", "JSONB_ARRAY", "JSON_OBJECT", "JSONB_OBJECT")) { model(n, 0, -1); }
        for (String n : Arrays.asList("JSON_EXTRACT", "JSONB_EXTRACT", "JSON_REMOVE", "JSONB_REMOVE")) {
            model(n, 2, -1);
        }
        for (String n : Arrays.asList("JSON_SET", "JSONB_SET", "JSON_INSERT", "JSONB_INSERT", "JSON_REPLACE",
                "JSONB_REPLACE")) { model(n, 3, -1); }
        model("GROUP_CONCAT", 1, 2); model("LEAD", 1, 3); model("LAG", 1, 3);
        unary("ABS SIGN", "{number}");
        unary("LENGTH OCTET_LENGTH LOWER UPPER UNICODE", "{text}");
        unary("HEX QUOTE TYPEOF", "{value}"); unary("ZEROBLOB", "8"); unary("UNHEX", "'4142'");
        scalar("UNHEX", "'41-42'", "'-'");
        scalar("ROUND", "{number}"); scalar("ROUND", "{number}", "2");
        for (String n : Arrays.asList("TRIM", "LTRIM", "RTRIM")) {
            scalar(n, "{text}"); scalar(n, "{text}", "' ab'");
        }
        scalar("IFNULL", "{value}", "'fallback'"); scalar("NULLIF", "{value}", "0");
        scalar("COALESCE", "{value}", "'fallback'");
        scalar("COALESCE", "NULL", "{value}", "'fallback'");
        scalar("COALESCE", "NULL", "NULL", "{value}", "'fallback'");
        for (String n : Arrays.asList("IIF", "IF")) {
            scalar(n, "{value} IS NOT NULL", "{value}", "NULL");
            scalar(n, "0", "'dead'", "{value}");
            scalar(n, "0", "'dead'", "1", "{value}", "'fallback'");
            scalar(n, "1", "{value}");
        }
        scalar("INSTR", "{text}", "'a'");
        for (String n : Arrays.asList("SUBSTR", "SUBSTRING")) {
            scalar(n, "{text}", "1"); scalar(n, "{text}", "-3", "2"); scalar(n, "{text}", "2", "-1");
        }
        scalar("REPLACE", "{text}", "'a'", "'xy'"); scalar("CHAR", "65", "66", "0");
        // An empty search string makes REPLACE return its input unchanged, so the replacement
        // argument becomes unobservable.
        scalar("REPLACE", "{text}", "''", "'xy'");
        // Additional empty-needle spellings; the dominant 'a' needle above otherwise starves the
        // empty-search-string rule.
        scalar("REPLACE", "{text}", "''", "{value}");
        scalar("REPLACE", "{value}", "''", "'pst'");
        scalar("CONCAT", "{text}", "'-'", "NULL"); scalar("CONCAT_WS", "'|'", "{text}", "NULL", "'tail'");
        // Three arguments: the separator stays unobserved while the single item is NULL.
        scalar("CONCAT_WS", "'|'", "{text}", "NULL");
        // Three-argument form with a different separator literal: the separator value is still
        // unobserved because only one content item is non-NULL.
        scalar("CONCAT_WS", "','", "{text}", "NULL");
        for (String n : Arrays.asList("PRINTF", "FORMAT")) {
            scalar(n, "'%s'", "{text}"); scalar(n, "'%d:%.2f:%s'", "{integer}", "{number}", "{text}");
            // One substitution plus an inert extra argument: surplus arguments are ignored.
            scalar(n, "'%s'", "{text}", "NULL");
        }
        scalar("LIKE", "'%a%'", "{text}"); scalar("LIKE", "'%a%'", "{text}", "'\\'");
        scalar("GLOB", "'*a*'", "{text}"); unary("LIKELY UNLIKELY", "{value} IS NOT NULL");
        scalar("LIKELIHOOD", "{value} IS NOT NULL", "0.5");
        scalar("MIN", "{integer}", "0", "7"); scalar("MAX", "{integer}", "0", "7");
        unary("ACOS ASIN ATAN ATANH", "0.5"); unary("ACOSH", "2.0");
        unary("ASINH CEIL CEILING COS COSH DEGREES EXP FLOOR RADIANS SIN SINH TAN TANH TRUNC", "0.5");
        unary("LN LOG10 LOG2 SQRT", "2.0"); scalar("LOG", "2.0"); scalar("LOG", "2.0", "8.0");
        scalar("ATAN2", "{number}", "2.0"); scalar("MOD", "{number}", "3.0");
        scalar("POW", "2.0", "3.0"); scalar("POWER", "2.0", "3.0");
        // A syntactic zero exponent: x^0 is 1 for every safely evaluated base, so the second
        // argument can be replaced without touching the first one's value.
        // A syntactic zero exponent: x^0 is 1 for every safely evaluated base. The base is
        // coalesced because a NULL base would make the whole call NULL and hide the pair.
        scalar("POW", "COALESCE({number}, 1.0)", "0"); scalar("POWER", "COALESCE({number}, 1.0)", "0");
        // Extra zero-exponent spellings so the strict zero-power rule has enough seed mass next to
        // the non-zero exponents above; all of them keep the exponent a literal zero.
        scalar("POW", "COALESCE({number}, 1.0)", "0.0"); scalar("POWER", "COALESCE({number}, 1.0)", "0.0");
        scalar("POW", "COALESCE({number}, 1.0)", "(0)"); scalar("POWER", "COALESCE({number}, 1.0)", "(0)");
        scalar("POW", "1.0 + ABS(COALESCE({number}, 0))", "0"); scalar("POWER", "1.0 + ABS(COALESCE({number}, 0))", "0");
        for (String n : Arrays.asList("JSON", "JSONB", "JSON_PRETTY")) {
            scalar(n, "'{\"a\":[1,2],\"b\":null}'");
        }
        // A column-carried document whose first byte is always an invalid token, so the only
        // observable output is the error position.
        scalar("JSON_ERROR_POSITION", "'x'||COALESCE({text}, '')");
        scalar("JSON_PRETTY", "'{\"a\":1}'", "'  '");
        scalar("JSON_QUOTE", "{text}"); scalar("JSON_VALID", "{text}");
        scalar("JSON_VALID", "'{\"a\":1}'", "6");
        scalar("JSON_ARRAY_LENGTH", "'[1,2]'"); scalar("JSON_ARRAY_LENGTH", "'{\"a\":[1,2]}'", "'$.a'");
        scalar("JSON_TYPE", "'{\"a\":1}'"); scalar("JSON_TYPE", "'{\"a\":1}'", "'$.a'");
        for (String prefix : Arrays.asList("JSON", "JSONB")) {
            scalar(prefix + "_ARRAY", "{text}", "1", "NULL");
            scalar(prefix + "_OBJECT", "'a'", "{text}", "'b'", "NULL");
            scalar(prefix + "_EXTRACT", "'{\"a\":[1,2]}'", "'$.a[0]'");
            scalar(prefix + "_EXTRACT", "'{\"a\":1,\"b\":2}'", "'$.a'", "'$.b'");
            scalar(prefix + "_REMOVE", "'{\"a\":1,\"b\":2}'", "'$.a'");
            scalar(prefix + "_PATCH", "'{\"a\":1}'", "'{\"b\":2}'");
            for (String op : Arrays.asList("SET", "INSERT", "REPLACE")) {
                scalar(prefix + "_" + op, "'{\"a\":1}'", "'$.a'", "{text}");
                scalar(prefix + "_" + op, "'{\"a\":1}'", "'$.a'", "{text}", "'$.b'", "2");
            }
        }
        for (String n : Arrays.asList("DATE", "TIME", "DATETIME", "JULIANDAY", "UNIXEPOCH")) {
            scalar(n, "'2000-02-29 12:34:56'");
            scalar(n, "'2000-02-29 12:34:56'", "'+1 day'", "'start of month'");
        }
        scalar("STRFTIME", "'%Y-%m-%d %H:%M:%f'", "'2000-02-29 12:34:56'", "'+1 day'");
        scalar("TIMEDIFF", "'2001-03-01'", "'2000-02-29'");
        for (String n : Arrays.asList("COUNT", "SUM", "TOTAL", "AVG", "MIN", "MAX", "MEDIAN")) {
            spec(n, InjectionKind.AGGREGATE, false, "{integer}");
        }
        spec("GROUP_CONCAT", InjectionKind.AGGREGATE, true, "{text}");
        spec("GROUP_CONCAT", InjectionKind.AGGREGATE, true, "{text}", "'|'");
        spec("STRING_AGG", InjectionKind.AGGREGATE, true, "{text}", "'|'");
        for (String n : Arrays.asList("JSON_GROUP_ARRAY", "JSONB_GROUP_ARRAY")) {
            spec(n, InjectionKind.AGGREGATE, true, "{text}");
        }
        for (String n : Arrays.asList("JSON_GROUP_OBJECT", "JSONB_GROUP_OBJECT")) {
            spec(n, InjectionKind.AGGREGATE, true, "{key}", "{text}");
        }
        spec("PERCENTILE", InjectionKind.AGGREGATE, false, "{integer}", "50.0");
        spec("PERCENTILE_CONT", InjectionKind.AGGREGATE, false, "{integer}", "0.5");
        spec("PERCENTILE_DISC", InjectionKind.AGGREGATE, false, "{integer}", "0.5");
        for (String n : Arrays.asList("FIRST_VALUE", "LAST_VALUE")) { spec(n, InjectionKind.WINDOW, false, "{value}"); }
        spec("NTH_VALUE", InjectionKind.WINDOW, false, "{value}", "2");
        spec("NTILE", InjectionKind.WINDOW, false, "3");
        for (String n : Arrays.asList("LEAD", "LAG")) {
            spec(n, InjectionKind.WINDOW, false, "{value}");
            spec(n, InjectionKind.WINDOW, false, "{value}", "1");
            spec(n, InjectionKind.WINDOW, false, "{value}", "2", "'fallback'");
            // Offset zero always selects the current row, so the default becomes unobservable.
            spec(n, InjectionKind.WINDOW, false, "{value}", "0", "'fallback'");
        }
    }
    static {
        // Explicit collation is preserved by the existing predicate-only safety path.
        scalar("NULLIF", "{text} COLLATE NOCASE", "'a'");
        scalar("MIN", "{text} COLLATE NOCASE", "'A'");
        scalar("MAX", "{text} COLLATE RTRIM", "'a '");
        for (String boundary : Arrays.asList("0", "-1", "9223372036854775807", "-9223372036854775808", "1e-300", "1e300")) {
            scalar("QUOTE", boundary);
            scalar("TYPEOF", boundary);
            scalar("ROUND", boundary, "2");
        }
        // Data-dependent non-NULL numeric template; raw/NULL templates remain available.
        for (String n : Arrays.asList("SUM", "TOTAL", "AVG", "MEDIAN")) {
            spec(n, InjectionKind.AGGREGATE, false, "COALESCE({integer}, 0)");
        }
        unary("LENGTH OCTET_LENGTH LOWER UPPER UNICODE", "{value}");
        unary("ABS SIGN ROUND", "{value}");
        unary("ASINH CEIL CEILING COS COSH DEGREES FLOOR RADIANS SIN SINH TAN TANH TRUNC", "{number}");
        unary("LN LOG10 LOG2 SQRT ACOSH", "ABS({number}) + 1.0");
        for (String n : Arrays.asList("POW", "POWER")) {
            scalar(n, "{number}", "2.0");
            scalar(n, "ABS({number}) + 1.0", "0.5");
            scalar(n, "{value}", "2");
        }
        for (String n : Arrays.asList("COUNT", "SUM", "TOTAL", "AVG", "MIN", "MAX")) {
            spec(n, InjectionKind.AGGREGATE, false, "{value}");
        }
        for (String n : Arrays.asList("JSON_GROUP_ARRAY", "JSONB_GROUP_ARRAY")) {
            spec(n, InjectionKind.AGGREGATE, true, "{value}");
            spec(n, InjectionKind.AGGREGATE, true, "JSON({jsondoc})");
            spec(n, InjectionKind.AGGREGATE, true, "CAST(JSON({jsondoc}) AS TEXT)");
        }
        for (String n : Arrays.asList("JSON_GROUP_OBJECT", "JSONB_GROUP_OBJECT")) {
            spec(n, InjectionKind.AGGREGATE, true, "{key}", "JSON({jsondoc})");
            spec(n, InjectionKind.AGGREGATE, true, "{key}", "CAST(JSON({jsondoc}) AS TEXT)");
        }
        for (String prefix : Arrays.asList("JSON", "JSONB")) {
            scalar(prefix, "{jsondoc}");
            scalar(prefix + "_EXTRACT", "{jsondoc}", "'$.a'");
            scalar(prefix + "_ARRAY", "JSON({jsondoc})", "{value}");
            scalar(prefix + "_OBJECT", "'a'", "JSON({jsondoc})");
            scalar(prefix + "_REPLACE", "'{\"a\":1,\"b\":0}'", "'$.a'", "{value}", "'$.b'", "2");
        }
    }
    /** Additional compact data-driven templates; fixed templates remain boundary/control cases. */
    static {
        String integer = "COALESCE({integer}, 0)";
        String positive = "1 + ABS(COALESCE({integer}, 0) % 8)";
        String fraction = "(ABS(COALESCE({number}, 0)) / (1000.0 + ABS(COALESCE({number}, 0))))";
        unary("ACOS ASIN ATAN ATANH", "(" + fraction + ") / 2.0");
        unary("EXP", "(" + integer + " % 20) / 2.0");
        scalar("LOG", "ABS(COALESCE({number}, 0)) + 1.0");
        scalar("LOG", "ABS(COALESCE({number}, 0)) + 2.0", "ABS(COALESCE({number}, 0)) + 1.0");
        for (String n : Arrays.asList("POW", "POWER")) {
            scalar(n, "ABS(COALESCE({number}, 0)) + 1.0", "(" + integer + " % 7) / 2.0");
        }
        scalar("ATAN2", "{number}", "{number}");
        scalar("MOD", "{number}", positive);
        scalar("ROUND", "{value}", "(" + integer + " % 12)");
        scalar("ZEROBLOB", "ABS(" + integer + " % 65)");
        scalar("CHAR", "ABS(" + integer + " % 128)");
        scalar("INSTR", "{value}", "SUBSTR(COALESCE({text}, ''), 1, 1)");
        for (String n : Arrays.asList("SUBSTR", "SUBSTRING")) {
            scalar(n, "{value}", "(" + integer + " % 16)");
            scalar(n, "{text}", "(" + integer + " % 16)", "(" + integer + " % 32)");
        }
        for (String n : Arrays.asList("TRIM", "LTRIM", "RTRIM")) {
            scalar(n, "{value}", "SUBSTR(COALESCE({text}, ''), 1, 4)");
        }
        scalar("REPLACE", "{value}", "SUBSTR(COALESCE({text}, ''), 1, 1)", "{text}");
        scalar("LIKE", "'%' || SUBSTR(COALESCE({text}, ''), 1, 1) || '%'", "{text}");
        scalar("GLOB", "'*' || SUBSTR(COALESCE({text}, ''), 1, 1) || '*'", "{text}");
        scalar("MIN", "{value}", "{value}");
        scalar("MAX", "{value}", "{value}");
        scalar("NULLIF", "{value}", "{value}");
        scalar("IFNULL", "{value}", "{value}");
        scalar("COALESCE", "{value}", "{value}", "{value}");
        for (String n : Arrays.asList("GROUP_CONCAT", "STRING_AGG")) {
            spec(n, InjectionKind.AGGREGATE, true, "{text}", "SUBSTR(COALESCE({text}, '|'), 1, 4)");
        }
        for (String n : Arrays.asList("LAG", "LEAD")) {
            spec(n, InjectionKind.WINDOW, false, "{value}", "ABS(" + integer + " % 3)", "{value}");
        }
        spec("NTH_VALUE", InjectionKind.WINDOW, false, "{value}", positive);
        spec("NTILE", InjectionKind.WINDOW, false, positive);
        for (String n : Arrays.asList("DATE", "TIME", "DATETIME", "JULIANDAY")) {
            // One-argument form carried by a column expression: the fold needs an anchored
            // parameter, and a fully literal call never becomes an injection candidate.
            scalar(n, integer);
        }
        for (String n : Arrays.asList("DATE", "TIME", "DATETIME", "JULIANDAY", "UNIXEPOCH")) {
            scalar(n, integer, "'unixepoch'");
            scalar(n, "'2000-02-29'", "PRINTF('%+d days', " + integer + ")");
        }
        scalar("STRFTIME", "'%Y-%m-%d %H:%M:%f'", integer, "'unixepoch'");
        scalar("TIMEDIFF", "DATETIME(" + integer + ", 'unixepoch')", "'2000-02-29'");
        scalar("JSON_VALID", "{jsondoc}", "1 + ABS(" + integer + " % 15)");
        scalar("JSON_PRETTY", "{jsondoc}", "SUBSTR('    ', 1, ABS(" + integer + " % 5))");
        String path = "CASE WHEN (" + integer + " % 2) = 0 THEN '$.a' ELSE '$.b' END";
        for (String prefix : Arrays.asList("JSON", "JSONB")) {
            scalar(prefix + "_ARRAY", "{value}", "{value}", "{value}");
            scalar(prefix + "_OBJECT", "COALESCE({text}, 'null')", "{value}", "'b'", "{value}");
            scalar(prefix + "_EXTRACT", "{jsondoc}", path);
            scalar(prefix + "_REMOVE", "{jsondoc}", path);
            scalar(prefix + "_PATCH", "{jsondoc}", "{jsondoc}");
            for (String op : Arrays.asList("SET", "INSERT", "REPLACE")) {
                scalar(prefix + "_" + op, "{jsondoc}", path, "{value}");
            }
        }
        // Percentile P must remain constant across an aggregate group; LIKELIHOOD P
        // requires a literal. Do not replace these constrained arguments with row values.
    }
    public static Collection<InjectionSpec> getInjectionSpecs() { return Collections.unmodifiableList(SPECS); }
    public static InjectionSpec getInjectionSpec(String name) {
        if (name != null) { for (InjectionSpec s : SPECS) { if (s.name.equalsIgnoreCase(name)) { return s; } } }
        return null;
    }
    public static FunctionSemanticModel getModel(String name) {
        return name == null ? null : MODELS.get(name.toUpperCase(Locale.ROOT));
    }
    public static boolean hasModel(String name) { return getModel(name) != null; }
    public static Set<String> getAllRegisteredFunctions() { return Collections.unmodifiableSet(MODELS.keySet()); }

    /** Semantic categories are independent of the legacy syntactic mutation stages. */
    public enum SemanticCategory {
        CONDITIONAL_SELECTION, NULL_BEHAVIOR, CONSUMPTION_RANGE, VALUE_EQUIVALENCE,
        ARGUMENT_ORDER, SOURCE_AND_METADATA, GROUP_AND_WINDOW, EXECUTION_HINT
    }
    public enum ParameterRole {
        VALUE, CONDITION, DEFAULT_VALUE, PATTERN, ESCAPE, FORMAT, START, LENGTH,
        SEPARATOR, JSON_DOCUMENT, JSON_PATH, JSON_KEY, JSON_VALUE, FLAGS,
        TIME_VALUE, MODIFIER, OFFSET, POSITION, BUCKET_COUNT, PERCENTILE, PROBABILITY
    }
    /** Initial shallow-call eligibility is separate from semantic equivalence rules. */
    public enum InitialResultKind { ANY, NUMBER, TEXT, BLOB }
    public static final class InitialExpressionPolicy {
        public final InitialResultKind resultKind;
        public final boolean realCarrier;
        private InitialExpressionPolicy(InitialResultKind kind, boolean real) { resultKind=kind;realCarrier=real; }
    }
    private static final Map<String,InitialExpressionPolicy> INITIAL_EXPRESSIONS=new LinkedHashMap<>();
    private static void initialExpressions(InitialResultKind kind, String names) {
        for(String name:names.split(" ")) INITIAL_EXPRESSIONS.put(name,new InitialExpressionPolicy(kind,false));
    }
    static {
        initialExpressions(InitialResultKind.NUMBER,
                "SIGN LENGTH OCTET_LENGTH UNICODE ROUND INSTR LIKE GLOB "
                + "ACOS ASIN ATAN ATANH ACOSH ASINH CEIL CEILING COS COSH DEGREES EXP FLOOR RADIANS "
                + "SIN SINH TAN TANH TRUNC LN LOG10 LOG2 SQRT LOG ATAN2 MOD POW POWER "
                + "JSON_VALID JSON_ERROR_POSITION");
        // REAL avoids ABS(INT64_MIN)'s integer-overflow exception in a supplemental expression.
        INITIAL_EXPRESSIONS.put("ABS",new InitialExpressionPolicy(InitialResultKind.NUMBER,true));
        initialExpressions(InitialResultKind.TEXT,
                "LOWER UPPER TRIM LTRIM RTRIM HEX QUOTE TYPEOF SUBSTR SUBSTRING REPLACE CHAR "
                + "CONCAT CONCAT_WS PRINTF FORMAT");
        initialExpressions(InitialResultKind.ANY,"IFNULL NULLIF COALESCE IF IIF MIN MAX LIKELY UNLIKELY LIKELIHOOD");
        initialExpressions(InitialResultKind.BLOB,"UNHEX");
    }
    public static InitialExpressionPolicy initialExpressionPolicy(InjectionSpec spec) {
        if(spec.kind!=InjectionKind.SCALAR || spec.arity<1 || spec.arity>5) return null;
        // Unknown functions, allocation constructors, date/time and JSON subtype producers are
        // deliberately not granted generic insertion permission by a default policy.
        return INITIAL_EXPRESSIONS.get(spec.name);
    }

    public enum ParameterConstraint {
        LITERAL_ONLY, GROUP_CONSTANT, NON_NEGATIVE_INTEGER, POSITIVE_INTEGER,
        VALID_JSON_PATH, VALID_JSON_DOCUMENT
    }
    public static final class ParameterSpec {
        public final int index;
        public final ParameterRole role;
        public final Set<ParameterConstraint> constraints;
        private ParameterSpec(int i, ParameterRole r, Set<ParameterConstraint> c) {
            index = i; role = r; constraints = Collections.unmodifiableSet(c);
        }
        /** Initial-query construction permission, not a semantic equivalence assertion. */
        public boolean allowsInitialSubquery() {
            if (constraints.contains(ParameterConstraint.LITERAL_ONLY)
                    || constraints.contains(ParameterConstraint.GROUP_CONSTANT)) return false;
            switch (role) {
            case FORMAT: case TIME_VALUE: case MODIFIER: case JSON_DOCUMENT: case JSON_KEY:
                return false;
            default:
                return true;
            }
        }
        /** Optional row filtering may produce NULL; never apply to constrained domains. */
        public boolean allowsInitialNullResult() {
            switch (role) {
            case VALUE: case DEFAULT_VALUE: case CONDITION: case PATTERN: case START: case LENGTH:
            case SEPARATOR: case JSON_VALUE:
                return constraints.isEmpty();
            default:
                return false;
            }
        }
    }
    private static ParameterSpec describeParameter(String name, InjectionKind kind, int arity, int i) {
        ParameterRole r = ParameterRole.VALUE;
        Set<ParameterConstraint> c = java.util.EnumSet.noneOf(ParameterConstraint.class);
        if ("IF".equals(name) || "IIF".equals(name)) {
            r = arity % 2 == 1 && i == arity - 1 ? ParameterRole.DEFAULT_VALUE
                    : i % 2 == 0 ? ParameterRole.CONDITION : ParameterRole.VALUE;
        } else if ("IFNULL".equals(name) || "COALESCE".equals(name)) {
            r = i > 0 ? ParameterRole.DEFAULT_VALUE : ParameterRole.VALUE;
        } else if ("LIKELIHOOD".equals(name) && i == 1) {
            r = ParameterRole.PROBABILITY; c.add(ParameterConstraint.LITERAL_ONLY);
        } else if (name.startsWith("PERCENTILE") && i == 1) {
            r = ParameterRole.PERCENTILE; c.add(ParameterConstraint.GROUP_CONSTANT);
        } else if ("LAG".equals(name) || "LEAD".equals(name)) {
            r = i == 1 ? ParameterRole.OFFSET : i == 2 ? ParameterRole.DEFAULT_VALUE : ParameterRole.VALUE;
            if (i == 1) c.add(ParameterConstraint.NON_NEGATIVE_INTEGER);
        } else if ("NTILE".equals(name) || "NTH_VALUE".equals(name) && i == 1) {
            r = "NTILE".equals(name) ? ParameterRole.BUCKET_COUNT : ParameterRole.POSITION;
            c.add(ParameterConstraint.POSITIVE_INTEGER);
        } else if ("PRINTF".equals(name) || "FORMAT".equals(name)) {
            if (i == 0) r = ParameterRole.FORMAT;
        } else if ("LIKE".equals(name) || "GLOB".equals(name)) {
            r = i == 0 ? ParameterRole.PATTERN : i == 2 ? ParameterRole.ESCAPE : ParameterRole.VALUE;
        } else if ("SUBSTR".equals(name) || "SUBSTRING".equals(name)) {
            r = i == 1 ? ParameterRole.START : i == 2 ? ParameterRole.LENGTH : ParameterRole.VALUE;
        } else if (("CONCAT_WS".equals(name) && i == 0)
                || (("GROUP_CONCAT".equals(name) || "STRING_AGG".equals(name)) && i == 1)) {
            r = ParameterRole.SEPARATOR;
        } else if (name.equals("STRFTIME")) {
            r = i == 0 ? ParameterRole.FORMAT : i == 1 ? ParameterRole.TIME_VALUE : ParameterRole.MODIFIER;
        } else if (Arrays.asList("DATE", "TIME", "DATETIME", "JULIANDAY", "UNIXEPOCH", "TIMEDIFF").contains(name)) {
            r = i == 0 || name.equals("TIMEDIFF") ? ParameterRole.TIME_VALUE : ParameterRole.MODIFIER;
        } else if (name.startsWith("JSON")) {
            if (name.endsWith("_GROUP_OBJECT") || name.endsWith("_OBJECT")) {
                r = kind == InjectionKind.AGGREGATE ? (i == 0 ? ParameterRole.JSON_KEY : ParameterRole.JSON_VALUE)
                        : i % 2 == 0 ? ParameterRole.JSON_KEY : ParameterRole.JSON_VALUE;
            } else if (name.endsWith("_ARRAY") || name.equals("JSON_QUOTE")) {
                r = ParameterRole.JSON_VALUE;
            } else if (name.endsWith("_PATCH")) {
                r = ParameterRole.JSON_DOCUMENT;
            } else if (name.endsWith("_SET") || name.endsWith("_INSERT") || name.endsWith("_REPLACE")) {
                r = i == 0 ? ParameterRole.JSON_DOCUMENT : i % 2 == 1 ? ParameterRole.JSON_PATH : ParameterRole.JSON_VALUE;
            } else if (name.equals("JSON_VALID") && i == 1) {
                r = ParameterRole.FLAGS;
            } else if (name.equals("JSON_PRETTY") && i == 1) {
                r = ParameterRole.VALUE;
            } else {
                r = i == 0 ? ParameterRole.JSON_DOCUMENT : ParameterRole.JSON_PATH;
            }
            if (r == ParameterRole.JSON_PATH) c.add(ParameterConstraint.VALID_JSON_PATH);
            // Validity/error-position functions intentionally accept malformed documents.
            if (r == ParameterRole.JSON_DOCUMENT && !name.equals("JSON_VALID") && !name.equals("JSON_ERROR_POSITION"))
                c.add(ParameterConstraint.VALID_JSON_DOCUMENT);
        }
        return new ParameterSpec(i, r, c);
    }

    public enum MutationRole {
        PRESERVE_VALUE, PRESERVE_NULL, PRESERVE_NON_NULL, PRESERVE_SELECTION,
        PRESERVE_NULLNESS, PRESERVE_TYPE, NOT_EVALUATED, VALUE_FREE_EVALUATED, JOINT_RELATION
    }
    public enum StructureOperation { NULL_CONSTRUCTOR, SINGLETON_RELATION, BOUNDED_VALUE,
        SELECTED_VALUE_RELATION, REGISTERED_JOINT_TEMPLATE }
    public enum Preservation { NONE, NULL_STATE, STORAGE_CLASS, VALUE_AND_RELEVANT_METADATA,
        SELECTION, REGISTERED_RELATION }
    public enum ObservationMode { DIRECT_VALUE, ORIGINAL_CONTEXT }

    public static final class RuleContract {
        public final String caseId, roles, transformations, forbidden, proof, restriction;
        public final boolean controlledContext;
        private RuleContract(String c,String roles,String transforms,String forbidden,
                String proof,String restriction,boolean controlled) {
            caseId=c;this.roles=roles;transformations=transforms;this.forbidden=forbidden;
            this.proof=proof;this.restriction=restriction;controlledContext=controlled;
        }
        /** Permissions are scenario-specific; JOINT_RELATION never grants independent rewrites. */
        public Set<StructureOperation> operations(MutationRole role) {
            switch (role) {
            case NOT_EVALUATED: case VALUE_FREE_EVALUATED:
                return Collections.singleton(StructureOperation.BOUNDED_VALUE);
            case PRESERVE_NULL: case PRESERVE_NULLNESS:
                return Collections.singleton(StructureOperation.NULL_CONSTRUCTOR);
            case PRESERVE_NON_NULL:
                return Collections.singleton(StructureOperation.SELECTED_VALUE_RELATION);
            case PRESERVE_VALUE:
                return Collections.singleton(StructureOperation.SINGLETON_RELATION);
            case PRESERVE_TYPE:
                return Collections.singleton(StructureOperation.BOUNDED_VALUE);
            default: return Collections.singleton(StructureOperation.REGISTERED_JOINT_TEMPLATE);
            }
        }
        public Preservation preservation(MutationRole role) {
            if (role == MutationRole.NOT_EVALUATED || role == MutationRole.VALUE_FREE_EVALUATED) return Preservation.NONE;
            if (role == MutationRole.PRESERVE_NULL) return Preservation.NULL_STATE;
            if (role == MutationRole.PRESERVE_NULLNESS) return Preservation.NULL_STATE;
            if (role == MutationRole.PRESERVE_TYPE) return Preservation.STORAGE_CLASS;
            if (role == MutationRole.PRESERVE_SELECTION) return Preservation.SELECTION;
            if (role == MutationRole.JOINT_RELATION) return Preservation.REGISTERED_RELATION;
            return Preservation.VALUE_AND_RELEVANT_METADATA;
        }
        /** Roles describe this constructed scenario, never all calls to the function. */
        public MutationRole roleAt(String rule,int index,int arity) {
            switch(rule) {
            case "N07":return index==(caseId.equals("P070")?1:0)
                ?MutationRole.PRESERVE_NULL:MutationRole.JOINT_RELATION;
            // C07/P021 spends its value freedom while constructing P': the replacement argument
            // becomes a guarded CASE that preserves NULL propagation.  P' -> P* must preserve
            // that complete expression value; treating it as free again destroys the guard.
            case "C07":return index==2?MutationRole.PRESERVE_VALUE:MutationRole.JOINT_RELATION;
            case "C08":return index==2?MutationRole.PRESERVE_VALUE:MutationRole.JOINT_RELATION;
            case "C09":return index>=2?MutationRole.VALUE_FREE_EVALUATED:MutationRole.PRESERVE_VALUE;
            // A NULL separator forces NULL even with a single content item. P024
            // has already varied its non-NULL separator in P'; preserve it in P*.
            case "C10":return MutationRole.PRESERVE_VALUE;
            case "G05":return index==1?MutationRole.VALUE_FREE_EVALUATED:MutationRole.JOINT_RELATION;
            // Strict in-place P001 embeds the row-dependent consumption guard in P'.  Once that
            // guarded argument exists, P' -> P* must preserve the whole expression.
            case "S01":return index==0?MutationRole.JOINT_RELATION:MutationRole.PRESERVE_VALUE;
            case "S02":return index==0?MutationRole.PRESERVE_NULL:MutationRole.PRESERVE_VALUE;
            case "S03":return MutationRole.JOINT_RELATION;
            case "S04":return index==0?MutationRole.PRESERVE_NULL:index==1?MutationRole.PRESERVE_NON_NULL:MutationRole.NOT_EVALUATED;
            case "S05":return MutationRole.JOINT_RELATION;
            // Strict in-place variadic IIF/IF has already encoded row-dependent consumption
            // in guarded value arguments.  No argument is globally free afterwards: a second
            // static role rewrite would be unsound when different rows select different pairs.
            case "S06":case "S07":case "S08":return MutationRole.JOINT_RELATION;
            case "O02":return index==0?MutationRole.PRESERVE_SELECTION:index==1?MutationRole.PRESERVE_VALUE:MutationRole.NOT_EVALUATED;
            // P' already carries the row-dependent NULL-dominance guard.  Preserve the
            // registered relation as a unit during P' -> P* instead of freeing an argument twice.
            case "N02":case "N03":case "N04":case "N05":case "N06":return MutationRole.JOINT_RELATION;
            case "J01":case "J02":return index==2?MutationRole.VALUE_FREE_EVALUATED:MutationRole.JOINT_RELATION;
            case "W01":case "W03":return index==2?MutationRole.VALUE_FREE_EVALUATED:MutationRole.PRESERVE_VALUE;
            case "W02":case "W05":return index==0?MutationRole.VALUE_FREE_EVALUATED:MutationRole.JOINT_RELATION;
            default:return MutationRole.JOINT_RELATION;
            }
        }
    }
    private static RuleContract contractFor(String caseId,String proof,String restriction,boolean controlled) {
        switch(caseId) {
        case "P001":return new RuleContract(caseId,"arg0:保值且非NULL；arg1:不求值","选中值的配对子查询内部重构；未选中参数独立复杂化","不得只保证非NULL而改变arg0值",proof,restriction,controlled);
        case "P002":return new RuleContract(caseId,"arg0:恒NULL；arg1:保值","恒NULL构造替换；回退值等价重构","不得让零行/聚合作用域变化改变回退值",proof,restriction,controlled);
        case "P003":return new RuleContract(caseId,"按模板确定NULL前缀、首个非NULL选中值和不求值后缀","NULL前缀构造；选中值重构；后缀独立复杂化","不能把未知列当作NULL；arity与首个非NULL位置保持",proof,restriction,controlled);
        case "P004":return new RuleContract(caseId,"按模板确定NULL前缀、首个非NULL选中值和不求值后缀","NULL前缀构造；选中值重构；后缀独立复杂化","不能把未知列当作NULL；arity与首个非NULL位置保持",proof,restriction,controlled);
        case "P005":return new RuleContract(caseId,"按实际arity与模板条件确定条件真值、选中分支、不求值分支","条件三值状态保持；选中值重构；未选分支复杂化","不能按固定参数下标覆盖全部IIF签名；保持NULL条件的分支行为",proof,restriction,controlled);
        case "P006":return new RuleContract(caseId,"按实际arity与模板条件确定条件真值、选中分支、不求值分支","条件三值状态保持；选中值重构；未选分支复杂化","不能按固定参数下标覆盖全部IIF签名；保持NULL条件的分支行为",proof,restriction,controlled);
        case "P007":return new RuleContract(caseId,"按实际arity与模板条件确定条件真值、选中分支、不求值分支","条件三值状态保持；选中值重构；未选分支复杂化","不能按固定参数下标覆盖全部IIF签名；保持NULL条件的分支行为",proof,restriction,controlled);
        case "P008":return new RuleContract(caseId,"按实际arity与模板条件确定条件真值、选中分支、不求值分支","条件三值状态保持；选中值重构；未选分支复杂化","不能按固定参数下标覆盖全部IIF签名；保持NULL条件的分支行为",proof,restriction,controlled);
        case "P009":return new RuleContract(caseId,"NULL内容项保持NULL；非NULL内容顺序保持；CONCAT_WS分隔符保持","NULL表达式变形；各内容保值重构","不声称NULL内容不求值；禁止重排非NULL内容",proof,restriction,controlled);
        case "P010":return new RuleContract(caseId,"NULL内容项保持NULL；非NULL内容顺序保持；CONCAT_WS分隔符保持","NULL表达式变形；各内容保值重构","不声称NULL内容不求值；禁止重排非NULL内容",proof,restriction,controlled);
        case "P011":return new RuleContract(caseId,"分隔符恒NULL；内容值无关但可能求值","分隔符恒NULL构造；安全有界内容复杂化","不得引入运行时错误或副作用",proof,restriction,controlled);
        case "P012":return new RuleContract(caseId,"标量MIN/MAX中登记位置恒NULL；其他值无关但可能求值","NULL构造；其他参数安全复杂化","不得变为单参数聚合；不得推断短路",proof,restriction,controlled);
        case "P013":return new RuleContract(caseId,"arg0恒NULL；arg1值无关但可能求值","NULL构造；第二参数安全复杂化","禁止把第二参数当作不求值",proof,restriction,controlled);
        case "P014":return new RuleContract(caseId,"零行/显式NULL为IFNULL回退来源；回退项保值","保留零行条件或显式NULL；回退项等价重构","仅批准IFNULL消费者；禁止将该证明迁移至JSON/COLLATE",proof,restriction,controlled);
        case "P015":return new RuleContract(caseId,"保留被消费前缀/首次匹配/切片；范围外内容允许按模板变化","安全前后缀复杂化；索引边界联合生成","不得改变字符位置、编码或新增更早匹配；负索引另证",proof,restriction,controlled);
        case "P016":return new RuleContract(caseId,"BLOB长度保持；字节内容可按规则变化","同长度BLOB构造；有界字节子查询","不得直接推广到TEXT/NUL/编码路径",proof,restriction,controlled);
        case "P017":return new RuleContract(caseId,"BLOB长度保持；字节内容可按规则变化","同长度BLOB构造；有界字节子查询","不得直接推广到TEXT/NUL/编码路径",proof,restriction,controlled);
        case "P018":return new RuleContract(caseId,"输入保值；trim字符集保持集合等价","字符集顺序/重复多样化；输入保值重构","LTRIM/RTRIM签名分别验证；字符集不等价不得使用",proof,restriction,controlled);
        case "P019":return new RuleContract(caseId,"保留被消费前缀/首次匹配/切片；范围外内容允许按模板变化","安全前后缀复杂化；索引边界联合生成","不得改变字符位置、编码或新增更早匹配；负索引另证",proof,restriction,controlled);
        case "P020":return new RuleContract(caseId,"保留被消费前缀/首次匹配/切片；范围外内容允许按模板变化","安全前后缀复杂化；索引边界联合生成","不得改变字符位置、编码或新增更早匹配；负索引另证",proof,restriction,controlled);
        case "P021":return new RuleContract(caseId,"原输入保值；匹配串满足不存在/空串条件；替换值无影响但可求值","维持匹配前提；复杂化替换值及安全输入来源","不能引入匹配；不把替换值当作短路参数",proof,restriction,controlled);
        case "P022":return new RuleContract(caseId,"原输入保值；匹配串满足不存在/空串条件；替换值无影响但可求值","维持匹配前提；复杂化替换值及安全输入来源","不能引入匹配；不把替换值当作短路参数",proof,restriction,controlled);
        case "P023":return new RuleContract(caseId,"格式与已消费参数保持；尾部参数值无关但可能求值","固定受控格式的尾部参数复杂化","任意格式必须先解析；%n等特殊语义不自动继承",proof,restriction,controlled);
        case "P024":return new RuleContract(caseId,"唯一内容项保值；分隔符非NULL且值无关","保值内容重构；合法非NULL分隔符多样化","不可增加第二内容项后继续声称分隔符无关",proof,restriction,controlled);
        case "P025":return new RuleContract(caseId,"解码字节保持；忽略字符集合满足模板约束","同字节HEX构造；受限忽略集复杂化","不能扩展到任意输入或无效编码",proof,restriction,controlled);
        case "P026":return new RuleContract(caseId,"解码字节保持；忽略字符集合满足模板约束","同字节HEX构造；受限忽略集复杂化","不能扩展到任意输入或无效编码",proof,restriction,controlled);
        case "P027":return new RuleContract(caseId,"维持函数结果所在的符号/取整/舍入等价类与类型","在已证明区间内联动随机取值；保值来源重构","不使用任意浮点恒等式；排除溢出与区间边界穿越",proof,restriction,controlled);
        case "P028":return new RuleContract(caseId,"维持函数结果所在的符号/取整/舍入等价类与类型","在已证明区间内联动随机取值；保值来源重构","不使用任意浮点恒等式；排除溢出与区间边界穿越",proof,restriction,controlled);
        case "P029":return new RuleContract(caseId,"维持函数结果所在的符号/取整/舍入等价类与类型","在已证明区间内联动随机取值；保值来源重构","不使用任意浮点恒等式；排除溢出与区间边界穿越",proof,restriction,controlled);
        case "P030":return new RuleContract(caseId,"维持函数结果所在的符号/取整/舍入等价类与类型","在已证明区间内联动随机取值；保值来源重构","不使用任意浮点恒等式；排除溢出与区间边界穿越",proof,restriction,controlled);
        case "P031":return new RuleContract(caseId,"维持函数结果所在的符号/取整/舍入等价类与类型","在已证明区间内联动随机取值；保值来源重构","不使用任意浮点恒等式；排除溢出与区间边界穿越",proof,restriction,controlled);
        case "P032":return new RuleContract(caseId,"维持函数结果所在的符号/取整/舍入等价类与类型","在已证明区间内联动随机取值；保值来源重构","不使用任意浮点恒等式；排除溢出与区间边界穿越",proof,restriction,controlled);
        case "P033":return new RuleContract(caseId,"保持ASCII受控大小写关系与结果类型","ASCII构造与安全来源复杂化","不得推及Unicode任意大小写",proof,restriction,controlled);
        case "P034":return new RuleContract(caseId,"长度值与正整数合法域保持","长度表达式保值重构","分配规模严格有界",proof,restriction,controlled);
        case "P035":return new RuleContract(caseId,"文档均满足受控合法性；flags保持","不同合法文档构造及合法来源复杂化","不得以本轮执行成功代替构造合法性证明",proof,restriction,controlled);
        case "P036":return new RuleContract(caseId,"极值、类型和唯一性保持；非极值受控","非极值区间内变化；允许的参数排列","混合类型/COLLATE不继承整数比较证明",proof,restriction,controlled);
        case "P037":return new RuleContract(caseId,"按实际arity与模板条件确定条件真值、选中分支、不求值分支","条件三值状态保持；选中值重构；未选分支复杂化","不能按固定参数下标覆盖全部IIF签名；保持NULL条件的分支行为",proof,restriction,controlled);
        case "P038":return new RuleContract(caseId,"JSON键值配对、键序、重复键约束与值解释保持","普通标量值保值来源重构","JSON subtype边界不得自动插入或消除",proof,restriction,controlled);
        case "P039":return new RuleContract(caseId,"独立对象路径及顺序依赖条件保持","受限编辑排列；成组随机路径","数组下标移动、父子路径、重复键禁止通用交换",proof,restriction,controlled);
        case "P040":return new RuleContract(caseId,"独立对象路径及顺序依赖条件保持","受限编辑排列；成组随机路径","数组下标移动、父子路径、重复键禁止通用交换",proof,restriction,controlled);
        case "P041":return new RuleContract(caseId,"路径值、输出位置和解释保持","路径来源受限保值重构","不可重排多路径输出；JSONB表示独立验证",proof,restriction,controlled);
        case "P042":return new RuleContract(caseId,"受控日期与整数天修饰关系保持","合法范围内成组日期和修饰值构造","不通用交换月份、时区或其他修饰符",proof,restriction,controlled);
        case "P043":return new RuleContract(caseId,"内容值和顺序保持","各参数保值来源重构","不得跨函数继承CONCAT约束",proof,restriction,controlled);
        case "P044":return new RuleContract(caseId,"零行/显式NULL为IFNULL回退来源；回退项保值","保留零行条件或显式NULL；回退项等价重构","仅批准IFNULL消费者；禁止将该证明迁移至JSON/COLLATE",proof,restriction,controlled);
        case "P045":return new RuleContract(caseId,"值表达式与结果确定性保持；概率为合法常量","值表达式/过滤结构重构；合法概率字面量随机化","概率不能替换为子查询；H03唯一排序保持",proof,restriction,controlled);
        case "P046":return new RuleContract(caseId,"按规则指定跨函数对应提示关系","保持值与属性的局部重构","不将跨函数替换当成同函数参数变异",proof,restriction,controlled);
        case "P047":return new RuleContract(caseId,"路径存在性/不存在性保持；编辑值无结果影响但求值可能发生","合法编辑值复杂化；路径前提保留","非短路；多编辑顺序需重新检查",proof,restriction,controlled);
        case "P048":return new RuleContract(caseId,"路径存在性/不存在性保持；编辑值无结果影响但求值可能发生","合法编辑值复杂化；路径前提保留","非短路；多编辑顺序需重新检查",proof,restriction,controlled);
        case "P049":return new RuleContract(caseId,"追加路径无匹配；原编辑效果与表示保持","随机无匹配路径；合法路径表达式重构","不改变现有路径匹配及JSONB表示约束",proof,restriction,controlled);
        case "P050":return new RuleContract(caseId,"所选子树内容及表示保持；未选结构按模板变化","受控文档其他字段复杂化","重复键和JSONB子树表示不能忽略",proof,restriction,controlled);
        case "P051":return new RuleContract(caseId,"所选值JSON类型保持为INTEGER","受控整数值多样化与来源复杂化","不把SQLite任意数值推断为JSON INTEGER",proof,restriction,controlled);
        case "P052":return new RuleContract(caseId,"数组元素数量保持；元素内容可变但安全","元素复杂化；固定长度数组构造","不增删元素；不引入错误",proof,restriction,controlled);
        case "P053":return new RuleContract(caseId,"文档均满足受控合法性；flags保持","不同合法文档构造及合法来源复杂化","不得以本轮执行成功代替构造合法性证明",proof,restriction,controlled);
        case "P054":return new RuleContract(caseId,"普通INTEGER值与类型保持","有界整数来源重构","TEXT/BLOB/JSON subtype不继承",proof,restriction,controlled);
        case "P055":return new RuleContract(caseId,"覆盖路径、键序、最终文档保持；只批准现有TEXT JSON_PATCH模板","被覆盖值安全复杂化","JSONB_PATCH一般覆盖关系仍隔离；不恢复已排除模板",proof,restriction,controlled);
        case "P056":return new RuleContract(caseId,"普通INTEGER值与类型保持","有界整数来源重构","TEXT/BLOB/JSON subtype不继承",proof,restriction,controlled);
        case "P057":return new RuleContract(caseId,"JSON键值配对、键序、重复键约束与值解释保持","普通标量值保值来源重构","JSON subtype边界不得自动插入或消除",proof,restriction,controlled);
        case "P058":return new RuleContract(caseId,"相同合法文档内容；普通TEXT来源及缩进保持","不改变解释的来源重构","JSONB/JSON_QUOTE分别验证；不得改变缩进",proof,restriction,controlled);
        case "P059":return new RuleContract(caseId,"相同合法文档内容；普通TEXT来源及缩进保持","不改变解释的来源重构","JSONB/JSON_QUOTE分别验证；不得改变缩进",proof,restriction,controlled);
        case "P060":return new RuleContract(caseId,"TEXT首字节非法及首错误位置保持","尾部受控内容复杂化","UTF8/输入类型和非法起点保持",proof,restriction,controlled);
        case "P061":return new RuleContract(caseId,"被输出日期分量保持；其余分量受合法日期范围约束","同日小时/合法月份等受控构造","禁止跨日、无效日期、未知格式依赖",proof,restriction,controlled);
        case "P062":return new RuleContract(caseId,"被输出日期分量保持；其余分量受合法日期范围约束","同日小时/合法月份等受控构造","禁止跨日、无效日期、未知格式依赖",proof,restriction,controlled);
        case "P063":return new RuleContract(caseId,"解释、修饰顺序、方向和返回类型保持","合法日期/秒数/修饰字符串保值来源重构","now/localtime等不稳定输入排除；禁止近似秒差替代",proof,restriction,controlled);
        case "P064":return new RuleContract(caseId,"解释、修饰顺序、方向和返回类型保持","合法日期/秒数/修饰字符串保值来源重构","now/localtime等不稳定输入排除；禁止近似秒差替代",proof,restriction,controlled);
        case "P065":return new RuleContract(caseId,"解释、修饰顺序、方向和返回类型保持","合法日期/秒数/修饰字符串保值来源重构","now/localtime等不稳定输入排除；禁止近似秒差替代",proof,restriction,controlled);
        case "P066":return new RuleContract(caseId,"解释、修饰顺序、方向和返回类型保持","合法日期/秒数/修饰字符串保值来源重构","now/localtime等不稳定输入排除；禁止近似秒差替代",proof,restriction,controlled);
        case "P067":return new RuleContract(caseId,"组内逐行NULL状态/非NULL数量保持","保持NULL分类的逐行表达式复杂化","聚合输入行数不可由JOIN/过滤改变",proof,restriction,controlled);
        case "P068":return new RuleContract(caseId,"组内逐行NULL状态/非NULL数量保持","保持NULL分类的逐行表达式复杂化","聚合输入行数不可由JOIN/过滤改变",proof,restriction,controlled);
        case "P069":return new RuleContract(caseId,"具体函数/arity/指定NULL位置保持；其余参数按签名约束","恒NULL构造；其余参数只用已验证合法域表达式","不能跨函数继承NULL传播；不可泛化为短路",proof,restriction,controlled);
        case "P070":return new RuleContract(caseId,"具体函数/arity/指定NULL位置保持；其余参数按签名约束","恒NULL构造；其余参数只用已验证合法域表达式","不能跨函数继承NULL传播；不可泛化为短路",proof,restriction,controlled);
        case "P071":return new RuleContract(caseId,"具体函数/arity/指定NULL位置保持；其余参数按签名约束","恒NULL构造；其余参数只用已验证合法域表达式","不能跨函数继承NULL传播；不可泛化为短路",proof,restriction,controlled);
        case "P072":return new RuleContract(caseId,"具体函数/arity/指定NULL位置保持；其余参数按签名约束","恒NULL构造；其余参数只用已验证合法域表达式","不能跨函数继承NULL传播；不可泛化为短路",proof,restriction,controlled);
        case "P073":return new RuleContract(caseId,"各登记数学函数的值与存储类型保持","首参数唯一行SELECT内部等价重构","不做近似数学公式替换；能力逐函数探测",proof,restriction,controlled);
        case "P074":return new RuleContract(caseId,"各登记数学函数的值与存储类型保持","首参数唯一行SELECT内部等价重构","不做近似数学公式替换；能力逐函数探测",proof,restriction,controlled);
        case "P075":return new RuleContract(caseId,"各登记数学函数的值与存储类型保持","首参数唯一行SELECT内部等价重构","不做近似数学公式替换；能力逐函数探测",proof,restriction,controlled);
        case "P076":return new RuleContract(caseId,"各登记数学函数的值与存储类型保持","首参数唯一行SELECT内部等价重构","不做近似数学公式替换；能力逐函数探测",proof,restriction,controlled);
        case "P077":return new RuleContract(caseId,"各登记数学函数的值与存储类型保持","首参数唯一行SELECT内部等价重构","不做近似数学公式替换；能力逐函数探测",proof,restriction,controlled);
        case "P078":return new RuleContract(caseId,"各登记数学函数的值与存储类型保持","首参数唯一行SELECT内部等价重构","不做近似数学公式替换；能力逐函数探测",proof,restriction,controlled);
        case "P079":return new RuleContract(caseId,"各登记数学函数的值与存储类型保持","首参数唯一行SELECT内部等价重构","不做近似数学公式替换；能力逐函数探测",proof,restriction,controlled);
        case "P080":return new RuleContract(caseId,"各登记数学函数的值与存储类型保持","首参数唯一行SELECT内部等价重构","不做近似数学公式替换；能力逐函数探测",proof,restriction,controlled);
        case "P081":return new RuleContract(caseId,"各登记数学函数的值与存储类型保持","首参数唯一行SELECT内部等价重构","不做近似数学公式替换；能力逐函数探测",proof,restriction,controlled);
        case "P082":return new RuleContract(caseId,"各登记数学函数的值与存储类型保持","首参数唯一行SELECT内部等价重构","不做近似数学公式替换；能力逐函数探测",proof,restriction,controlled);
        case "P083":return new RuleContract(caseId,"各登记数学函数的值与存储类型保持","首参数唯一行SELECT内部等价重构","不做近似数学公式替换；能力逐函数探测",proof,restriction,controlled);
        case "P084":return new RuleContract(caseId,"各登记数学函数的值与存储类型保持","首参数唯一行SELECT内部等价重构","不做近似数学公式替换；能力逐函数探测",proof,restriction,controlled);
        case "P085":return new RuleContract(caseId,"各登记数学函数的值与存储类型保持","首参数唯一行SELECT内部等价重构","不做近似数学公式替换；能力逐函数探测",proof,restriction,controlled);
        case "P086":return new RuleContract(caseId,"各登记数学函数的值与存储类型保持","首参数唯一行SELECT内部等价重构","不做近似数学公式替换；能力逐函数探测",proof,restriction,controlled);
        case "P087":return new RuleContract(caseId,"各登记数学函数的值与存储类型保持","首参数唯一行SELECT内部等价重构","不做近似数学公式替换；能力逐函数探测",proof,restriction,controlled);
        case "P088":return new RuleContract(caseId,"各登记数学函数的值与存储类型保持","首参数唯一行SELECT内部等价重构","不做近似数学公式替换；能力逐函数探测",proof,restriction,controlled);
        case "P089":return new RuleContract(caseId,"各登记数学函数的值与存储类型保持","首参数唯一行SELECT内部等价重构","不做近似数学公式替换；能力逐函数探测",proof,restriction,controlled);
        case "P090":return new RuleContract(caseId,"各登记数学函数的值与存储类型保持","首参数唯一行SELECT内部等价重构","不做近似数学公式替换；能力逐函数探测",proof,restriction,controlled);
        case "P091":return new RuleContract(caseId,"各登记数学函数的值与存储类型保持","首参数唯一行SELECT内部等价重构","不做近似数学公式替换；能力逐函数探测",proof,restriction,controlled);
        case "P092":return new RuleContract(caseId,"各登记数学函数的值与存储类型保持","首参数唯一行SELECT内部等价重构","不做近似数学公式替换；能力逐函数探测",proof,restriction,controlled);
        case "P093":return new RuleContract(caseId,"各登记数学函数的值与存储类型保持","首参数唯一行SELECT内部等价重构","不做近似数学公式替换；能力逐函数探测",proof,restriction,controlled);
        case "P094":return new RuleContract(caseId,"各登记数学函数的值与存储类型保持","首参数唯一行SELECT内部等价重构","不做近似数学公式替换；能力逐函数探测",proof,restriction,controlled);
        case "P095":return new RuleContract(caseId,"各登记数学函数的值与存储类型保持","首参数唯一行SELECT内部等价重构","不做近似数学公式替换；能力逐函数探测",proof,restriction,controlled);
        case "P096":return new RuleContract(caseId,"各登记数学函数的值与存储类型保持","首参数唯一行SELECT内部等价重构","不做近似数学公式替换；能力逐函数探测",proof,restriction,controlled);
        case "P097":return new RuleContract(caseId,"每层标量SELECT恰好一行；受控INTEGER值保持","子查询内部FROM/JOIN/CTE重构","不能任意改变行数或引入元数据敏感值",proof,restriction,controlled);
        case "P098":return new RuleContract(caseId,"受限NULL/INTEGER或非NULL整数；消费者白名单保持","白名单内表达式/来源重构","不推广裸列、CAST、JSON和COLLATE；排除ABS溢出",proof,restriction,controlled);
        case "P099":return new RuleContract(caseId,"同一rowid来源、唯一匹配存在、整数值保持","唯一键关联条件内部复杂化","不能从t0.c0直接推断内外行对应；别名遮蔽必须检查",proof,restriction,controlled);
        case "P100":return new RuleContract(caseId,"每层标量SELECT恰好一行；受控INTEGER值保持","子查询内部FROM/JOIN/CTE重构","不能任意改变行数或引入元数据敏感值",proof,restriction,controlled);
        case "P101":return new RuleContract(caseId,"原行选择与唯一排序保持","谓词、唯一关系和确定LIMIT重构","不得改变首行或去掉必要排序",proof,restriction,controlled);
        case "P102":return new RuleContract(caseId,"包括零行在内的筛选行为保持","A -> A AND 恒真式及已证明布尔重写","不得要求A恒真；保持三值逻辑与求值约束",proof,restriction,controlled);
        case "P103":return new RuleContract(caseId,"受限NULL/INTEGER或非NULL整数；消费者白名单保持","白名单内表达式/来源重构","不推广裸列、CAST、JSON和COLLATE；排除ABS溢出",proof,restriction,controlled);
        case "P104":return new RuleContract(caseId,"每层标量SELECT恰好一行；受控INTEGER值保持","子查询内部FROM/JOIN/CTE重构","不能任意改变行数或引入元数据敏感值",proof,restriction,controlled);
        case "P105":return new RuleContract(caseId,"受限NULL/INTEGER或非NULL整数；消费者白名单保持","白名单内表达式/来源重构","不推广裸列、CAST、JSON和COLLATE；排除ABS溢出",proof,restriction,controlled);
        case "P106":return new RuleContract(caseId,"同一rowid来源、唯一匹配存在、整数值保持","唯一键关联条件内部复杂化","不能从t0.c0直接推断内外行对应；别名遮蔽必须检查",proof,restriction,controlled);
        case "P107":return new RuleContract(caseId,"每层标量SELECT恰好一行；受控INTEGER值保持","子查询内部FROM/JOIN/CTE重构","不能任意改变行数或引入元数据敏感值",proof,restriction,controlled);
        case "P108":return new RuleContract(caseId,"原行选择与唯一排序保持","谓词、唯一关系和确定LIMIT重构","不得改变首行或去掉必要排序",proof,restriction,controlled);
        case "P109":return new RuleContract(caseId,"包括零行在内的筛选行为保持","A -> A AND 恒真式及已证明布尔重写","不得要求A恒真；保持三值逻辑与求值约束",proof,restriction,controlled);
        case "P110":return new RuleContract(caseId,"受限NULL/INTEGER或非NULL整数；消费者白名单保持","白名单内表达式/来源重构","不推广裸列、CAST、JSON和COLLATE；排除ABS溢出",proof,restriction,controlled);
        case "P111":return new RuleContract(caseId,"每层标量SELECT恰好一行；受控INTEGER值保持","子查询内部FROM/JOIN/CTE重构","不能任意改变行数或引入元数据敏感值",proof,restriction,controlled);
        case "P112":return new RuleContract(caseId,"受限NULL/INTEGER或非NULL整数；消费者白名单保持","白名单内表达式/来源重构","不推广裸列、CAST、JSON和COLLATE；排除ABS溢出",proof,restriction,controlled);
        case "P113":return new RuleContract(caseId,"同一rowid来源、唯一匹配存在、整数值保持","唯一键关联条件内部复杂化","不能从t0.c0直接推断内外行对应；别名遮蔽必须检查",proof,restriction,controlled);
        case "P114":return new RuleContract(caseId,"每层标量SELECT恰好一行；受控INTEGER值保持","子查询内部FROM/JOIN/CTE重构","不能任意改变行数或引入元数据敏感值",proof,restriction,controlled);
        case "P115":return new RuleContract(caseId,"原行选择与唯一排序保持","谓词、唯一关系和确定LIMIT重构","不得改变首行或去掉必要排序",proof,restriction,controlled);
        case "P116":return new RuleContract(caseId,"包括零行在内的筛选行为保持","A -> A AND 恒真式及已证明布尔重写","不得要求A恒真；保持三值逻辑与求值约束",proof,restriction,controlled);
        case "P117":return new RuleContract(caseId,"受限NULL/INTEGER或非NULL整数；消费者白名单保持","白名单内表达式/来源重构","不推广裸列、CAST、JSON和COLLATE；排除ABS溢出",proof,restriction,controlled);
        case "P118":return new RuleContract(caseId,"逐行INTEGER、聚合顺序、规模与分组保持","聚合输入表达式保值重构","不得复制输入行或改溢出/顺序条件",proof,restriction,controlled);
        case "P119":return new RuleContract(caseId,"逐行INTEGER、聚合顺序、规模与分组保持","聚合输入表达式保值重构","不得复制输入行或改溢出/顺序条件",proof,restriction,controlled);
        case "P120":return new RuleContract(caseId,"逐行INTEGER、聚合顺序、规模与分组保持","聚合输入表达式保值重构","不得复制输入行或改溢出/顺序条件",proof,restriction,controlled);
        case "P121":return new RuleContract(caseId,"指定极值/中间值及受控组规模保持","非选中值在合法范围内复杂化","G04中间值0..31；禁止JOIN/过滤破坏选择位置",proof,restriction,controlled);
        case "P122":return new RuleContract(caseId,"指定极值/中间值及受控组规模保持","非选中值在合法范围内复杂化","G04中间值0..31；禁止JOIN/过滤破坏选择位置",proof,restriction,controlled);
        case "P123":return new RuleContract(caseId,"指定极值/中间值及受控组规模保持","非选中值在合法范围内复杂化","G04中间值0..31；禁止JOIN/过滤破坏选择位置",proof,restriction,controlled);
        case "P124":return new RuleContract(caseId,"唯一非NULL内容项保持；分隔符值无影响但可求值","内容保值；安全分隔符复杂化","不得增加其他非NULL项",proof,restriction,controlled);
        case "P125":return new RuleContract(caseId,"组内值、明确全序与分隔/键关系保持","普通TEXT来源重构","JSON subtype分支不继承；不去掉聚合内部排序",proof,restriction,controlled);
        case "P126":return new RuleContract(caseId,"唯一非NULL内容项保持；分隔符值无影响但可求值","内容保值；安全分隔符复杂化","不得增加其他非NULL项",proof,restriction,controlled);
        case "P127":return new RuleContract(caseId,"组内值、明确全序与分隔/键关系保持","普通TEXT来源重构","JSON subtype分支不继承；不去掉聚合内部排序",proof,restriction,controlled);
        case "P128":return new RuleContract(caseId,"组内值、明确全序与分隔/键关系保持","普通TEXT来源重构","JSON subtype分支不继承；不去掉聚合内部排序",proof,restriction,controlled);
        case "P129":return new RuleContract(caseId,"组内值、明确全序与分隔/键关系保持","普通TEXT来源重构","JSON subtype分支不继承；不去掉聚合内部排序",proof,restriction,controlled);
        case "P130":return new RuleContract(caseId,"组内值、明确全序与分隔/键关系保持","普通TEXT来源重构","JSON subtype分支不继承；不去掉聚合内部排序",proof,restriction,controlled);
        case "P131":return new RuleContract(caseId,"组内值、明确全序与分隔/键关系保持","普通TEXT来源重构","JSON subtype分支不继承；不去掉聚合内部排序",proof,restriction,controlled);
        case "P132":return new RuleContract(caseId,"P组内常量且合法；有界INTEGER输入保持","P字面量成组随机化；输入保值重构","不能令P随行变化或改变两侧P",proof,restriction,controlled);
        case "P133":return new RuleContract(caseId,"P组内常量且合法；有界INTEGER输入保持","P字面量成组随机化；输入保值重构","不能令P随行变化或改变两侧P",proof,restriction,controlled);
        case "P134":return new RuleContract(caseId,"P组内常量且合法；有界INTEGER输入保持","P字面量成组随机化；输入保值重构","不能令P随行变化或改变两侧P",proof,restriction,controlled);
        case "P135":return new RuleContract(caseId,"offset0保持；当前值保值；default值无关但可能求值","当前值保值；安全default复杂化","不声称default不求值；一般offset未证明",proof,restriction,controlled);
        case "P136":return new RuleContract(caseId,"offset0保持；当前值保值；default值无关但可能求值","当前值保值；安全default复杂化","不声称default不求值；一般offset未证明",proof,restriction,controlled);
        case "P137":return new RuleContract(caseId,"受控分区规模与越界offset关系保持；default保值","未被选择输入安全复杂化；default重构","未知规模分区不得套用；offset与规模联动",proof,restriction,controlled);
        case "P138":return new RuleContract(caseId,"offset0保持；当前值保值；default值无关但可能求值","当前值保值；安全default复杂化","不声称default不求值；一般offset未证明",proof,restriction,controlled);
        case "P139":return new RuleContract(caseId,"offset0保持；当前值保值；default值无关但可能求值","当前值保值；安全default复杂化","不声称default不求值；一般offset未证明",proof,restriction,controlled);
        case "P140":return new RuleContract(caseId,"受控分区规模与越界offset关系保持；default保值","未被选择输入安全复杂化；default重构","未知规模分区不得套用；offset与规模联动",proof,restriction,controlled);
        case "P141":return new RuleContract(caseId,"全帧端点值保持；其他行值允许受限变化","非端点行条件化复杂化","必须保持分区、帧、端点存在及全序",proof,restriction,controlled);
        case "P142":return new RuleContract(caseId,"全帧端点值保持；其他行值允许受限变化","非端点行条件化复杂化","必须保持分区、帧、端点存在及全序",proof,restriction,controlled);
        case "P143":return new RuleContract(caseId,"受控全帧规模与越界N关系保持","输入安全复杂化；N按关系生成","不得应用到未知分区/帧",proof,restriction,controlled);
        case "P144":return new RuleContract(caseId,"全序与分区规模保持；N均不小于分区行数","N与分区规模联动随机化","禁止在未知规模上仅凭大常量判断",proof,restriction,controlled);
        case "P145":return new RuleContract(caseId,"逐行值、分区、排序与帧保持","逐行输入保值重构","不改变窗口结构或输入行数",proof,restriction,controlled);
        case "P146":return new RuleContract(caseId,"逐行值、分区、排序与帧保持","逐行输入保值重构","不改变窗口结构或输入行数",proof,restriction,controlled);
        case "P147":return new RuleContract(caseId,"逐行值、分区、排序与帧保持","逐行输入保值重构","不改变窗口结构或输入行数",proof,restriction,controlled);
        case "P148":return new RuleContract(caseId,"逐行值、分区、排序与帧保持","逐行输入保值重构","不改变窗口结构或输入行数",proof,restriction,controlled);
        case "P149":return new RuleContract(caseId,"逐行值、分区、排序与帧保持","逐行输入保值重构","不改变窗口结构或输入行数",proof,restriction,controlled);
        case "P150":return new RuleContract(caseId,"逐行值、分区、排序与帧保持","逐行输入保值重构","不改变窗口结构或输入行数",proof,restriction,controlled);
        case "P151":return new RuleContract(caseId,"值表达式与结果确定性保持；概率为合法常量","值表达式/过滤结构重构；合法概率字面量随机化","概率不能替换为子查询；H03唯一排序保持",proof,restriction,controlled);
        case "P152":return new RuleContract(caseId,"按实际arity与模板条件确定条件真值、选中分支、不求值分支","条件三值状态保持；选中值重构；未选分支复杂化","不能按固定参数下标覆盖全部IIF签名；保持NULL条件的分支行为",proof,restriction,controlled);
        case "P153":return new RuleContract(caseId,"按实际arity与模板条件确定条件真值、选中分支、不求值分支","条件三值状态保持；选中值重构；未选分支复杂化","不能按固定参数下标覆盖全部IIF签名；保持NULL条件的分支行为",proof,restriction,controlled);
        case "P154":return new RuleContract(caseId,"按实际arity与模板条件确定条件真值、选中分支、不求值分支","条件三值状态保持；选中值重构；未选分支复杂化","不能按固定参数下标覆盖全部IIF签名；保持NULL条件的分支行为",proof,restriction,controlled);
        case "P155":return new RuleContract(caseId,"按实际arity与模板条件确定条件真值、选中分支、不求值分支","条件三值状态保持；选中值重构；未选分支复杂化","不能按固定参数下标覆盖全部IIF签名；保持NULL条件的分支行为",proof,restriction,controlled);
        case "P156":return new RuleContract(caseId,"标量MIN/MAX中登记位置恒NULL；其他值无关但可能求值","NULL构造；其他参数安全复杂化","不得变为单参数聚合；不得推断短路",proof,restriction,controlled);
        case "P157":return new RuleContract(caseId,"输入保值；trim字符集保持集合等价","字符集顺序/重复多样化；输入保值重构","LTRIM/RTRIM签名分别验证；字符集不等价不得使用",proof,restriction,controlled);
        case "P158":return new RuleContract(caseId,"输入保值；trim字符集保持集合等价","字符集顺序/重复多样化；输入保值重构","LTRIM/RTRIM签名分别验证；字符集不等价不得使用",proof,restriction,controlled);
        case "P159":return new RuleContract(caseId,"保留被消费前缀/首次匹配/切片；范围外内容允许按模板变化","安全前后缀复杂化；索引边界联合生成","不得改变字符位置、编码或新增更早匹配；负索引另证",proof,restriction,controlled);
        case "P160":return new RuleContract(caseId,"格式与已消费参数保持；尾部参数值无关但可能求值","固定受控格式的尾部参数复杂化","任意格式必须先解析；%n等特殊语义不自动继承",proof,restriction,controlled);
        case "P161":return new RuleContract(caseId,"维持函数结果所在的符号/取整/舍入等价类与类型","在已证明区间内联动随机取值；保值来源重构","不使用任意浮点恒等式；排除溢出与区间边界穿越",proof,restriction,controlled);
        case "P162":return new RuleContract(caseId,"保持ASCII受控大小写关系与结果类型","ASCII构造与安全来源复杂化","不得推及Unicode任意大小写",proof,restriction,controlled);
        case "P163":return new RuleContract(caseId,"极值、类型和唯一性保持；非极值受控","非极值区间内变化；允许的参数排列","混合类型/COLLATE不继承整数比较证明",proof,restriction,controlled);
        case "P164":return new RuleContract(caseId,"JSON键值配对、键序、重复键约束与值解释保持","普通标量值保值来源重构","JSON subtype边界不得自动插入或消除",proof,restriction,controlled);
        case "P165":return new RuleContract(caseId,"独立对象路径及顺序依赖条件保持","受限编辑排列；成组随机路径","数组下标移动、父子路径、重复键禁止通用交换",proof,restriction,controlled);
        case "P166":return new RuleContract(caseId,"独立对象路径及顺序依赖条件保持","受限编辑排列；成组随机路径","数组下标移动、父子路径、重复键禁止通用交换",proof,restriction,controlled);
        case "P167":return new RuleContract(caseId,"独立对象路径及顺序依赖条件保持","受限编辑排列；成组随机路径","数组下标移动、父子路径、重复键禁止通用交换",proof,restriction,controlled);
        case "P168":return new RuleContract(caseId,"路径值、输出位置和解释保持","路径来源受限保值重构","不可重排多路径输出；JSONB表示独立验证",proof,restriction,controlled);
        case "P169":return new RuleContract(caseId,"路径值、输出位置和解释保持","路径来源受限保值重构","不可重排多路径输出；JSONB表示独立验证",proof,restriction,controlled);
        case "P170":return new RuleContract(caseId,"路径存在性/不存在性保持；编辑值无结果影响但求值可能发生","合法编辑值复杂化；路径前提保留","非短路；多编辑顺序需重新检查",proof,restriction,controlled);
        case "P171":return new RuleContract(caseId,"路径存在性/不存在性保持；编辑值无结果影响但求值可能发生","合法编辑值复杂化；路径前提保留","非短路；多编辑顺序需重新检查",proof,restriction,controlled);
        case "P172":return new RuleContract(caseId,"路径存在性/不存在性保持；编辑值无结果影响但求值可能发生","合法编辑值复杂化；路径前提保留","非短路；多编辑顺序需重新检查",proof,restriction,controlled);
        case "P173":return new RuleContract(caseId,"路径存在性/不存在性保持；编辑值无结果影响但求值可能发生","合法编辑值复杂化；路径前提保留","非短路；多编辑顺序需重新检查",proof,restriction,controlled);
        case "P174":return new RuleContract(caseId,"追加路径无匹配；原编辑效果与表示保持","随机无匹配路径；合法路径表达式重构","不改变现有路径匹配及JSONB表示约束",proof,restriction,controlled);
        case "P175":return new RuleContract(caseId,"追加路径无匹配；原编辑效果与表示保持","随机无匹配路径；合法路径表达式重构","不改变现有路径匹配及JSONB表示约束",proof,restriction,controlled);
        case "P176":return new RuleContract(caseId,"所选子树内容及表示保持；未选结构按模板变化","受控文档其他字段复杂化","重复键和JSONB子树表示不能忽略",proof,restriction,controlled);
        case "P177":return new RuleContract(caseId,"所选子树内容及表示保持；未选结构按模板变化","受控文档其他字段复杂化","重复键和JSONB子树表示不能忽略",proof,restriction,controlled);
        case "P178":return new RuleContract(caseId,"所选值JSON类型保持为INTEGER","受控整数值多样化与来源复杂化","不把SQLite任意数值推断为JSON INTEGER",proof,restriction,controlled);
        case "P179":return new RuleContract(caseId,"数组元素数量保持；元素内容可变但安全","元素复杂化；固定长度数组构造","不增删元素；不引入错误",proof,restriction,controlled);
        case "P180":return new RuleContract(caseId,"文档均满足受控合法性；flags保持","不同合法文档构造及合法来源复杂化","不得以本轮执行成功代替构造合法性证明",proof,restriction,controlled);
        case "P181":return new RuleContract(caseId,"普通INTEGER值与类型保持","有界整数来源重构","TEXT/BLOB/JSON subtype不继承",proof,restriction,controlled);
        case "P182":return new RuleContract(caseId,"普通INTEGER值与类型保持","有界整数来源重构","TEXT/BLOB/JSON subtype不继承",proof,restriction,controlled);
        case "P183":return new RuleContract(caseId,"覆盖路径、键序、最终文档保持；只批准现有TEXT JSON_PATCH模板","被覆盖值安全复杂化","JSONB_PATCH一般覆盖关系仍隔离；不恢复已排除模板",proof,restriction,controlled);
        case "P184":return new RuleContract(caseId,"普通INTEGER值与类型保持","有界整数来源重构","TEXT/BLOB/JSON subtype不继承",proof,restriction,controlled);
        case "P185":return new RuleContract(caseId,"JSON键值配对、键序、重复键约束与值解释保持","普通标量值保值来源重构","JSON subtype边界不得自动插入或消除",proof,restriction,controlled);
        case "P186":return new RuleContract(caseId,"相同合法文档内容；普通TEXT来源及缩进保持","不改变解释的来源重构","JSONB/JSON_QUOTE分别验证；不得改变缩进",proof,restriction,controlled);
        case "P187":return new RuleContract(caseId,"相同合法文档内容；普通TEXT来源及缩进保持","不改变解释的来源重构","JSONB/JSON_QUOTE分别验证；不得改变缩进",proof,restriction,controlled);
        case "P188":return new RuleContract(caseId,"相同合法文档内容；普通TEXT来源及缩进保持","不改变解释的来源重构","JSONB/JSON_QUOTE分别验证；不得改变缩进",proof,restriction,controlled);
        case "P189":return new RuleContract(caseId,"每层标量SELECT恰好一行；受控INTEGER值保持","子查询内部FROM/JOIN/CTE重构","不能任意改变行数或引入元数据敏感值",proof,restriction,controlled);
        case "P190":return new RuleContract(caseId,"每层标量SELECT恰好一行；受控INTEGER值保持","子查询内部FROM/JOIN/CTE重构","不能任意改变行数或引入元数据敏感值",proof,restriction,controlled);
        case "P191":return new RuleContract(caseId,"每层标量SELECT恰好一行；受控INTEGER值保持","子查询内部FROM/JOIN/CTE重构","不能任意改变行数或引入元数据敏感值",proof,restriction,controlled);
        case "P192":return new RuleContract(caseId,"每层标量SELECT恰好一行；受控INTEGER值保持","子查询内部FROM/JOIN/CTE重构","不能任意改变行数或引入元数据敏感值",proof,restriction,controlled);
        case "P193":return new RuleContract(caseId,"解释、修饰顺序、方向和返回类型保持","合法日期/秒数/修饰字符串保值来源重构","now/localtime等不稳定输入排除；禁止近似秒差替代",proof,restriction,controlled);
        case "P194":return new RuleContract(caseId,"解释、修饰顺序、方向和返回类型保持","合法日期/秒数/修饰字符串保值来源重构","now/localtime等不稳定输入排除；禁止近似秒差替代",proof,restriction,controlled);
        case "P195":return new RuleContract(caseId,"按规则指定跨函数对应提示关系","保持值与属性的局部重构","不将跨函数替换当成同函数参数变异",proof,restriction,controlled);
        case "P196":return new RuleContract(caseId,"相同合法文档内容；普通TEXT来源及缩进保持","不改变解释的来源重构","JSONB/JSON_QUOTE分别验证；不得改变缩进",proof,restriction,controlled);
        case "P197":return new RuleContract(caseId,"相同合法文档内容；普通TEXT来源及缩进保持","不改变解释的来源重构","JSONB/JSON_QUOTE分别验证；不得改变缩进",proof,restriction,controlled);
        case "P198":return new RuleContract(caseId,"唯一连续行号、帧边界和输入顺序完全相同","移动窗口与逐帧有序普通聚合比较","仅受控ROWS帧，至多11行；不推广RANGE/GROUPS",proof,restriction,controlled);
        case "P199":case "P200":case "P201":case "P202":case "P203":case "P204":
        case "P205":case "P206":case "P207":case "P208":case "P209":case "P210":case "P211":
        case "P212":case "P213":case "P214":case "P215":case "P216":case "P217":case "P218":
        case "P219":case "P220":case "P221":case "P222":case "P223":case "P224":case "P225":
        case "P226":case "P227":case "P228":case "P229":
        case "P230":case "P231":case "P232":case "P233":case "P234":case "P235":
        case "P236":case "P237":case "P238":case "P239":case "P240":case "P241":
        case "P242":case "P243":case "P244":case "P245":
            return new RuleContract(caseId,"函数名与arity保持；参数按已登记函数解释关系联合变化",
                    "只执行登记的参数语义模板；随后允许现有保值复杂化",
                    "不得改写函数名、在函数外补偿结果或越过探测/类型/求值次数前提",
                    proof,restriction,controlled);
        case "P246":return new RuleContract(caseId,"参数集合、arity与各参数的求值结果保持；仅交换其一与第二种参数的位置",
                "交换前两个参数位置，其余参数不动",
                "仅当所有参数为数值且无COLLATE时才可推定等价；混合存储类平局返回项的类型可能随顺序变化，此即探测目标",
                proof,restriction,controlled);
        case "P247":return new RuleContract(caseId,"参数集合、arity与各参数的求值结果保持；仅交换首末两个参数位置",
                "交换首个与末个参数位置，中间参数不动",
                "仅当所有参数为数值且无COLLATE时才可推定等价；三参数以上平局枚举顺序同样依赖实参顺序",
                proof,restriction,controlled);
        default:throw new IllegalArgumentException("Unregistered PST contract: "+caseId);
        }
    }

    /** A curated, bounded construction, not a claim about arbitrary expressions. */
    public static final class SemanticRule {
        public final String caseId, id, function, label, baselineTemplate, mutatedTemplate, proof, restriction;
        public final InjectionKind kind;
        public final SemanticCategory category;
        public final boolean controlledInput;
        public final boolean parameterSemantic;
        public final boolean requiresSingleEvaluation;
        public final Set<String> requiredFunctions;
        public final String capabilityProbeSQL;
        public final RuleContract contract;
        private SemanticRule(String caseId, String id, String function, InjectionKind kind,
                SemanticCategory category, boolean controlled, String label, String a, String b,
                String proof, String restriction, boolean parameterRule, boolean singleEvaluation,
                Set<String> dependencies, String probeSQL) {
            this.caseId=caseId; this.id=id; this.function=function; this.kind=kind; this.category=category;
            controlledInput=controlled; this.label=label; baselineTemplate=a; mutatedTemplate=b;
            this.proof=proof; this.restriction=restriction;
            parameterSemantic=parameterRule || PROMOTED_PARAMETER_RULES.contains(caseId);
            requiresSingleEvaluation=singleEvaluation || PROMOTED_PARAMETER_RULES.contains(caseId);
            requiredFunctions=Collections.unmodifiableSet(new java.util.LinkedHashSet<>(dependencies));
            capabilityProbeSQL=probeSQL;
            contract=contractFor(caseId,proof,restriction,controlled);
        }
    }
    private static final Set<String> PROMOTED_PARAMETER_RULES=Collections.unmodifiableSet(
            new java.util.LinkedHashSet<>(java.util.Arrays.asList(
                    // Function-specific selection/NULL semantics. P002/P004/P014 remain generic
                    // value-preserving rules because their transformed arguments are already NULL-equivalent.
                    "P001","P003","P005","P006","P007","P008","P009","P010","P011","P012","P013",
                    // Function-specific consumption-range semantics.
                    "P015","P016","P017","P018","P019","P020","P021","P022","P023","P024","P025","P026",
                    // Function-specific value buckets and argument-order semantics. P034 remains generic
                    // because its scalar subquery preserves the ZEROBLOB length parameter itself.
                    "P027","P028","P029","P030","P031","P032","P033","P035","P036",
                    // Argument interaction and ignored-parameter semantics. Source-only P038/P041/P043/P044
                    // and cross-function P046 remain outside strict PST.
                    "P037","P039","P040","P042","P045","P047","P048","P049","P050",
                    // Observed JSON/date fields, COUNT's NULL mask and function-position NULL propagation.
                    // P054/P056-P059/P063-P066 and P073-P096 only preserve argument values/sources.
                    "P051","P052","P053","P055","P060","P061","P062","P067","P068","P069","P070",
                    "P071","P072",
                    // Aggregate/window parameters whose ignored range or unique selected value is controlled.
                    // P097-P120, P125 and P127-P134 preserve their argument values and remain generic.
                    "P121","P122","P123","P124","P126","P135","P136","P137","P138","P139","P140",
                    // Window endpoints/buckets, aliases with independent same-function semantics, and JSONB edits.
                    // P145-P150/P164/P168-P169 are source-preserving generic rules.
                    "P141","P142","P143","P144","P151","P152","P153","P154","P155","P156","P157",
                    "P158","P159","P160","P161","P162","P163","P165","P166","P167","P170",
                    // Remaining JSON/JSONB ignored-path, observed-field and overwrite semantics.
                    // P181-P197 are source/FRT rules; P198 is a cross-shape window reference, not strict PST.
                    "P171","P172","P173","P174","P175","P176","P177","P178","P179","P180","P183",
                    // Strict in-place implementations added after the original catalog audit.
                    "P046","P075","P078","P081","P082","P083","P084","P085","P086","P087","P195",
                    // Registered late but with strict per-parameter semantics: numeric root/bucket rules,
                    // the date-time family's field observation, and the JSON aggregate/JSONB pair family.
                    "P217","P218","P222","P223","P224","P236","P237","P238","P239")));
    private static final List<SemanticRule> RULES = new ArrayList<>();
    private static final Map<String, Map<InjectionKind, List<SemanticRule>>> RULE_INDEX = new LinkedHashMap<>();
    private static void rule(String caseId, String id, String function, InjectionKind kind,
            SemanticCategory category, boolean controlled, String label, String a, String b,
            String proof, String restriction) {
        boolean promoted=PROMOTED_PARAMETER_RULES.contains(caseId);
        register(new SemanticRule(caseId,id,function,kind,category,controlled,label,a,b,proof,restriction,
                promoted,promoted,Collections.emptySet(),null));
    }
    private static void parameterRule(String caseId, String id, String function, InjectionKind kind,
            SemanticCategory category, boolean controlled, boolean singleEvaluation,
            Set<String> dependencies, String probeSQL, String label, String a, String b,
            String proof, String restriction) {
        register(new SemanticRule(caseId,id,function,kind,category,controlled,label,a,b,proof,restriction,
                true,singleEvaluation,dependencies,probeSQL));
    }
    private static void register(SemanticRule rule) {
        RULES.add(rule);
        RULE_INDEX.computeIfAbsent(rule.function,k -> new java.util.EnumMap<>(InjectionKind.class))
                .computeIfAbsent(rule.kind,k -> new ArrayList<>()).add(rule);
    }
    public static List<SemanticRule> getSemanticRules() { return Collections.unmodifiableList(RULES); }
    /** W08 is a regression for the already identified empty-string moving-window defect.
     * Keep it available for explicit regression runs, not for default novel-bug discovery. */
    public static boolean enabledForDiscovery(SemanticRule rule) {
        // P242's strict in-place implementation only mutates arguments dominated by a NULL
        // input document; it no longer relies on non-unique JSONB byte encodings.
        return !rule.id.equals("W08") || !Boolean.parseBoolean(
                System.getProperty("pst.sqlite.skipKnownMovingConcatEmpty", "true"));
    }

    public static SemanticRule semanticRule(String caseId) {
        for (SemanticRule rule : RULES) if (rule.caseId.equals(caseId)) return rule;
        return null;
    }

    static {
        rule("P001", "S01", "IFNULL", InjectionKind.SCALAR, SemanticCategory.CONDITIONAL_SELECTION, false, "主标量实例", "SELECT p0.k AS row_key, IFNULL((COALESCE(p0.c,7)),((COALESCE(CAST(p0.c AS INTEGER)%997,0)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, IFNULL((COALESCE(p0.c,7)),((COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "COALESCE的非NULL后备值保证第一参数非NULL", "NN_RAW两侧保持一致；E2合法；改变值不等于可引入副作用");
        rule("P002", "S02", "IFNULL", InjectionKind.SCALAR, SemanticCategory.CONDITIONAL_SELECTION, false, "主标量实例", "SELECT p0.k AS row_key, IFNULL(((CASE WHEN p0.c IS NULL THEN NULL ELSE NULL END)),((COALESCE(CAST(p0.c AS INTEGER)%997,0)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, IFNULL((NULLIF(p0.c IS NULL,p0.c IS NULL)),((COALESCE(CAST(p0.c AS INTEGER)%997,0)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "Z1、Z2均逐行返回NULL", "保持V和外围查询；禁止在NULL外再加可能改变基数的包装");
        rule("P003", "S03", "COALESCE", InjectionKind.SCALAR, SemanticCategory.CONDITIONAL_SELECTION, false, "主标量实例", "SELECT p0.k AS row_key, COALESCE(((CASE WHEN p0.c IS NULL THEN NULL ELSE NULL END)),(COALESCE(p0.c,7)),((COALESCE(CAST(p0.c AS INTEGER)%997,0)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, COALESCE(((CASE WHEN p0.c IS NULL THEN NULL ELSE NULL END)),(COALESCE(p0.c,7)),((COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "第二项非NULL，后续项不参与结果", "保持前缀及选中项；arity限制检查");
        rule("P004", "S04", "COALESCE", InjectionKind.SCALAR, SemanticCategory.CONDITIONAL_SELECTION, false, "主标量实例", "SELECT p0.k AS row_key, COALESCE(((CASE WHEN p0.c IS NULL THEN NULL ELSE NULL END)),(COALESCE(p0.c,7)),((COALESCE(CAST(p0.c AS INTEGER)%997,0)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, COALESCE((NULLIF(p0.c IS NULL,p0.c IS NULL)),(COALESCE(p0.c,7)),((COALESCE(CAST(p0.c AS INTEGER)%997,0)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "前缀均NULL，选中项一致", "不对未知列直接声称NULL");
        rule("P005", "S05", "IIF", InjectionKind.SCALAR, SemanticCategory.CONDITIONAL_SELECTION, false, "主标量实例", "SELECT p0.k AS row_key, IIF(((p0.c IS NULL OR p0.c IS NOT NULL)),((COALESCE(CAST(p0.c AS INTEGER)%997,0))),((COALESCE(CAST(p0.c AS INTEGER)%997,0)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, IIF(((p0.c IS NULL OR p0.c IS NOT NULL)),((COALESCE(CAST(p0.c AS INTEGER)%997,0))),((COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "T为逐行真，选择V", "保持V及其属性；值参数变化合法");
        rule("P006", "S06", "IIF", InjectionKind.SCALAR, SemanticCategory.CONDITIONAL_SELECTION, false, "主标量实例", "SELECT p0.k AS row_key, IIF(((p0.c IS NULL OR p0.c IS NOT NULL)),((COALESCE(CAST(p0.c AS INTEGER)%997,0))),((p0.c IS NULL AND p0.c IS NOT NULL)),((COALESCE(CAST(p0.c AS INTEGER)%997,0))),((COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, IIF(((p0.c IS NULL OR p0.c IS NOT NULL)),((COALESCE(CAST(p0.c AS INTEGER)%997,0))),((p0.c IS NULL OR p0.c IS NOT NULL)),(((COALESCE(CAST(p0.c AS INTEGER)%997,0))+1)),(((1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32))))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "第一条件已真，后续条件与值不求值", "实际SQLite需支持该arity；名称解析仍须合法");
        rule("P007", "S07", "IIF", InjectionKind.SCALAR, SemanticCategory.CONDITIONAL_SELECTION, false, "主标量实例", "SELECT p0.k AS row_key, IIF(((p0.c IS NULL AND p0.c IS NOT NULL)),((COALESCE(CAST(p0.c AS INTEGER)%997,0))),((p0.c IS NULL OR p0.c IS NOT NULL)),((COALESCE(CAST(p0.c AS INTEGER)%997,0))),((COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, IIF(((p0.c IS NULL AND p0.c IS NOT NULL)),(((COALESCE(CAST(p0.c AS INTEGER)%997,0))+1)),((p0.c IS NULL OR p0.c IS NOT NULL)),((COALESCE(CAST(p0.c AS INTEGER)%997,0))),((COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "第一值不被选择，第二值被选择", "保持其他选择关系；按实际arity计算角色");
        rule("P008", "S08", "IIF", InjectionKind.SCALAR, SemanticCategory.CONDITIONAL_SELECTION, false, "主标量实例", "SELECT p0.k AS row_key, IIF(((p0.c IS NULL AND p0.c IS NOT NULL)),((COALESCE(CAST(p0.c AS INTEGER)%997,0))),((p0.c IS NULL AND p0.c IS NOT NULL)),((COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))),((COALESCE(CAST(p0.c AS INTEGER)%997,0)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, IIF(((p0.c IS NULL AND p0.c IS NOT NULL)),(((COALESCE(CAST(p0.c AS INTEGER)%997,0))+1)),((p0.c IS NULL AND p0.c IS NOT NULL)),(((1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32)))),((COALESCE(CAST(p0.c AS INTEGER)%997,0)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "全部条件不真，选择同一V", "偶数arity另设无默认NULL场景，不能混淆");
        rule("P009", "N02", "CONCAT", InjectionKind.SCALAR, SemanticCategory.NULL_BEHAVIOR, false, "主标量实例", "SELECT p0.k AS row_key, CONCAT((COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')),((CASE WHEN p0.c IS NULL THEN NULL ELSE NULL END)),'x') AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, CONCAT((COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')),'x') AS ref0 FROM t AS p0 ORDER BY p0.k;", "Z1为NULL，非NULL参数顺序保持", "不将其他函数的NULL行为迁移过来");
        rule("P010", "N03", "CONCAT_WS", InjectionKind.SCALAR, SemanticCategory.NULL_BEHAVIOR, false, "主标量实例", "SELECT p0.k AS row_key, CONCAT_WS('|',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')),((CASE WHEN p0.c IS NULL THEN NULL ELSE NULL END)),'x') AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, CONCAT_WS('|',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')),'x') AS ref0 FROM t AS p0 ORDER BY p0.k;", "NULL内容不参与连接", "分隔符非NULL；非NULL内容顺序保持");
        rule("P011", "N04", "CONCAT_WS", InjectionKind.SCALAR, SemanticCategory.NULL_BEHAVIOR, false, "主标量实例", "SELECT p0.k AS row_key, CONCAT_WS(((CASE WHEN p0.c IS NULL THEN NULL ELSE NULL END)),(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')),((COALESCE(CAST(p0.c AS INTEGER)%997,0)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, CONCAT_WS((NULLIF(p0.c IS NULL,p0.c IS NULL)),((COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))),(((COALESCE(CAST(p0.c AS INTEGER)%997,0))+1))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "两侧分隔符NULL", "其他参数安全且资源有界；不声称其不求值");
        rule("P012", "N05", "MIN", InjectionKind.SCALAR, SemanticCategory.NULL_BEHAVIOR, false, "主标量实例", "SELECT p0.k AS row_key, MIN(((CASE WHEN p0.c IS NULL THEN NULL ELSE NULL END)),(COALESCE(CAST(p0.c AS INTEGER)%997,0)),2) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, MIN((NULLIF(p0.c IS NULL,p0.c IS NULL)),(COALESCE(CAST(p0.c AS INTEGER)%997,0))+1,3) AS ref0 FROM t AS p0 ORDER BY p0.k;", "多参数标量MIN含NULL", "MAX同理；不能切换为单参数聚合");
        rule("P013", "N06", "NULLIF", InjectionKind.SCALAR, SemanticCategory.NULL_BEHAVIOR, false, "主标量实例", "SELECT p0.k AS row_key, NULLIF(((CASE WHEN p0.c IS NULL THEN NULL ELSE NULL END)),((COALESCE(CAST(p0.c AS INTEGER)%997,0)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, NULLIF((NULLIF(p0.c IS NULL,p0.c IS NULL)),((COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "第一参数始终NULL", "E1/E2合法确定，无运行时错误");
        rule("P014", "N08", "IFNULL", InjectionKind.SCALAR, SemanticCategory.NULL_BEHAVIOR, false, "主标量实例", "SELECT p0.k AS row_key, IFNULL((SELECT ((COALESCE(CAST(p0.c AS INTEGER)%997,0))) WHERE ((p0.c IS NULL AND p0.c IS NOT NULL))),(COALESCE(p0.c,7))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, IFNULL((SELECT ((CASE WHEN p0.c IS NULL THEN NULL ELSE NULL END)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))),(COALESCE(p0.c,7))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "零行标量NULL与显式NULL在IFNULL中选择相同回退项", "限定该消费者；排除聚合及其他元数据敏感上下文");
        rule("P015", "C01", "UNICODE", InjectionKind.SCALAR, SemanticCategory.CONSUMPTION_RANGE, false, "主标量实例", "SELECT p0.k AS row_key, UNICODE('A'||(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, UNICODE('A'||(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))||'tail') AS ref0 FROM t AS p0 ORDER BY p0.k;", "首字符恒为A", "TXT保证非NULL；不测试无效编码");
        rule("P016", "C02", "LENGTH", InjectionKind.SCALAR, SemanticCategory.CONSUMPTION_RANGE, false, "主标量实例", "SELECT p0.k AS row_key, LENGTH((COALESCE(SUBSTR(CAST(COALESCE(p0.c,'') AS BLOB),1,32),ZEROBLOB(0)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, LENGTH(ZEROBLOB(LENGTH((COALESCE(SUBSTR(CAST(COALESCE(p0.c,'') AS BLOB),1,32),ZEROBLOB(0)))))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "两个BLOB长度相同", "明确限定BLOB分支；TEXT/NUL规则独立实现");
        rule("P017", "C03", "OCTET_LENGTH", InjectionKind.SCALAR, SemanticCategory.CONSUMPTION_RANGE, false, "主标量实例", "SELECT p0.k AS row_key, OCTET_LENGTH((COALESCE(SUBSTR(CAST(COALESCE(p0.c,'') AS BLOB),1,32),ZEROBLOB(0)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, OCTET_LENGTH(ZEROBLOB(LENGTH((COALESCE(SUBSTR(CAST(COALESCE(p0.c,'') AS BLOB),1,32),ZEROBLOB(0)))))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "BLOB字节数相同", "TEXT路径必须额外证明编码字节数");
        rule("P018", "C04", "TRIM", InjectionKind.SCALAR, SemanticCategory.CONSUMPTION_RANGE, false, "主标量实例", "SELECT p0.k AS row_key, TRIM(' ab'||(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))||'ba ',' ab') AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, TRIM(' ab'||(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))||'ba ','b aa') AS ref0 FROM t AS p0 ORDER BY p0.k;", "字符集合均为空格、a、b", "LTRIM/RTRIM分别同构；不改变输入");
        rule("P019", "C05", "INSTR", InjectionKind.SCALAR, SemanticCategory.CONSUMPTION_RANGE, false, "主标量实例", "SELECT p0.k AS row_key, INSTR('q'||(HEX((COALESCE(SUBSTR(CAST(COALESCE(p0.c,'') AS BLOB),1,32),ZEROBLOB(0))))),'q') AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, INSTR('q'||(HEX((COALESCE(SUBSTR(CAST(COALESCE(p0.c,'') AS BLOB),1,32),ZEROBLOB(0)))))||'tail','q') AS ref0 FROM t AS p0 ORDER BY p0.k;", "首次q位置恒1", "这里只覆盖有明确首匹配的场景");
        rule("P020", "C06", "SUBSTR", InjectionKind.SCALAR, SemanticCategory.CONSUMPTION_RANGE, false, "主标量实例", "SELECT p0.k AS row_key, SUBSTR('AB'||(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')),1,2) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, SUBSTR('AB'||(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))||'tail',1,2) AS ref0 FROM t AS p0 ORDER BY p0.k;", "正起点正长度仅选AB", "负数和零起点需各自的专用模板");
        parameterRule("P021", "C07", "REPLACE", InjectionKind.SCALAR,
                SemanticCategory.CONSUMPTION_RANGE, false, true,
                Collections.singleton("REPLACE"),
                "SELECT REPLACE('abcdef','z',NULL) IS NULL "
                        +"AND REPLACE('abcdef','z','left')=REPLACE('abcdef','z','right')",
                "主标量实例",
                "SELECT p0.k AS row_key, REPLACE((HEX((COALESCE(SUBSTR(CAST(COALESCE(p0.c,'') AS BLOB),1,32),ZEROBLOB(0))))),'q',((COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))) AS ref0 FROM t AS p0 ORDER BY p0.k;",
                "SELECT p0.k AS row_key, REPLACE((HEX((COALESCE(SUBSTR(CAST(COALESCE(p0.c,'') AS BLOB),1,32),ZEROBLOB(0))))),'q',('changed')) AS ref0 FROM t AS p0 ORDER BY p0.k;",
                "实现语义探测确认NULL替换项传播NULL；仅在未匹配且替换项非NULL时改变其值",
                "必须保持替换项NULL状态；输入两侧相同；连接启动时能力探测");
        rule("P022", "C08", "REPLACE", InjectionKind.SCALAR, SemanticCategory.CONSUMPTION_RANGE, false, "主标量实例", "SELECT p0.k AS row_key, REPLACE((COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')),'',((COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, REPLACE((COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')),'',('changed')) AS ref0 FROM t AS p0 ORDER BY p0.k;", "空匹配串不替换文本", "限定合法文本替换参数");
        rule("P023", "C09", "PRINTF", InjectionKind.SCALAR, SemanticCategory.CONSUMPTION_RANGE, false, "主标量实例", "SELECT p0.k AS row_key, PRINTF('%s',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')),((COALESCE(CAST(p0.c AS INTEGER)%997,0)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, PRINTF('%s',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')),((COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "格式只消费TXT，尾部参数未消费", "FORMAT同理；复杂格式需格式解析器");
        rule("P024", "C10", "CONCAT_WS", InjectionKind.SCALAR, SemanticCategory.CONSUMPTION_RANGE, false, "主标量实例", "SELECT p0.k AS row_key, CONCAT_WS('|',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')),((CASE WHEN p0.c IS NULL THEN NULL ELSE NULL END))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, CONCAT_WS(',',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')),(NULLIF(p0.c IS NULL,p0.c IS NULL))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "无第二内容项需要分隔符", "TXT非NULL；两个分隔符均非NULL");
        rule("P025", "C11", "UNHEX", InjectionKind.SCALAR, SemanticCategory.CONSUMPTION_RANGE, false, "主标量实例", "SELECT p0.k AS row_key, UNHEX((HEX((COALESCE(SUBSTR(CAST(COALESCE(p0.c,'') AS BLOB),1,32),ZEROBLOB(0)))))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, UNHEX(LOWER((HEX((COALESCE(SUBSTR(CAST(COALESCE(p0.c,'') AS BLOB),1,32),ZEROBLOB(0))))))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "HEX输出的字符对解码相同", "UNHEX可用性；保持BLOB字节");
        rule("P026", "C12", "UNHEX", InjectionKind.SCALAR, SemanticCategory.CONSUMPTION_RANGE, false, "主标量实例", "SELECT p0.k AS row_key, UNHEX((HEX((COALESCE(SUBSTR(CAST(COALESCE(p0.c,'') AS BLOB),1,32),ZEROBLOB(0))))),'-') AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, UNHEX((HEX((COALESCE(SUBSTR(CAST(COALESCE(p0.c,'') AS BLOB),1,32),ZEROBLOB(0))))),':') AS ref0 FROM t AS p0 ORDER BY p0.k;", "忽略集合不影响输入字符", "只针对该受控编码；不能推广任意输入");
        rule("P027", "V01", "ABS", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "主标量实例", "SELECT p0.k AS row_key, ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, ABS(-(COALESCE(CAST(p0.c AS INTEGER)%997,0))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "I在-996到996，取负和ABS安全", "无TEXT转换歧义；不覆盖最小整数");
        rule("P028", "V02", "SIGN", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "主标量实例", "SELECT p0.k AS row_key, SIGN(((1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, SIGN(((1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32)))+1) AS ref0 FROM t AS p0 ORDER BY p0.k;", "两侧均正整数", "负数和零类别独立构造");
        rule("P029", "V03", "CEIL", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "主标量实例", "SELECT p0.k AS row_key, CEIL((COALESCE(CAST(p0.c AS INTEGER)%997,0))+0.25) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, CEIL((COALESCE(CAST(p0.c AS INTEGER)%997,0))+0.75) AS ref0 FROM t AS p0 ORDER BY p0.k;", "I为小整数，分数可精确表示", "CEILING同理；固定输入/输出类型");
        rule("P030", "V04", "FLOOR", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "主标量实例", "SELECT p0.k AS row_key, FLOOR((COALESCE(CAST(p0.c AS INTEGER)%997,0))+0.25) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, FLOOR((COALESCE(CAST(p0.c AS INTEGER)%997,0))+0.75) AS ref0 FROM t AS p0 ORDER BY p0.k;", "两输入位于同一整数区间", "有界整数及精确二进制分数");
        rule("P031", "V05", "TRUNC", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "主标量实例", "SELECT p0.k AS row_key, TRUNC(((1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32)))+0.25) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, TRUNC(((1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32)))+0.75) AS ref0 FROM t AS p0 ORDER BY p0.k;", "同一正截断区间", "负数另设证明");
        rule("P032", "V06", "ROUND", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "主标量实例", "SELECT p0.k AS row_key, ROUND((COALESCE(CAST(p0.c AS INTEGER)%997,0))+0.125,0) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, ROUND((COALESCE(CAST(p0.c AS INTEGER)%997,0))+0.25,0) AS ref0 FROM t AS p0 ORDER BY p0.k;", "两侧舍入为同一整数值，输出REAL", "严格表示需版本回归；不使用任意浮点区间");
        rule("P033", "V07", "LOWER", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "主标量实例", "SELECT p0.k AS row_key, LOWER((HEX((COALESCE(SUBSTR(CAST(COALESCE(p0.c,'') AS BLOB),1,32),ZEROBLOB(0)))))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, LOWER(LOWER((HEX((COALESCE(SUBSTR(CAST(COALESCE(p0.c,'') AS BLOB),1,32),ZEROBLOB(0))))))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "HEX只含ASCII字母与数字", "UPPER有对应模板；固定内置实现");
        rule("P034", "V08", "ZEROBLOB", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "主标量实例", "SELECT p0.k AS row_key, ZEROBLOB(((1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, ZEROBLOB((SELECT ((1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32))) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "同一正整数长度", "POS实际宏展开后保持单行与有界");
        rule("P035", "V09", "JSON_VALID", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "主标量实例", "SELECT p0.k AS row_key, JSON_VALID((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),1) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSON_VALID((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0))+1,'b','other')),1) AS ref0 FROM t AS p0 ORDER BY p0.k;", "两个文档均由受控合法构造产生", "不是用执行结果反推合法性；flags固定");
        rule("P036", "O01", "MIN", InjectionKind.SCALAR, SemanticCategory.ARGUMENT_ORDER, false, "主标量实例", "SELECT p0.k AS row_key, MIN((COALESCE(CAST(p0.c AS INTEGER)%997,0)),(COALESCE(CAST(p0.c AS INTEGER)%997,0))+1) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, MIN((COALESCE(CAST(p0.c AS INTEGER)%997,0))+1,(COALESCE(CAST(p0.c AS INTEGER)%997,0))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "整数比较、唯一最小值", "MAX同理；排除COLLATE/混合类型");
        rule("P037", "O02", "IIF", InjectionKind.SCALAR, SemanticCategory.ARGUMENT_ORDER, false, "主标量实例", "SELECT p0.k AS row_key, IIF(((p0.c IS NULL OR p0.c IS NOT NULL)),((COALESCE(CAST(p0.c AS INTEGER)%997,0))),((p0.c IS NULL AND p0.c IS NOT NULL)),((COALESCE(CAST(p0.c AS INTEGER)%997,0))),((COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, IIF(((p0.c IS NULL OR p0.c IS NOT NULL)),((COALESCE(CAST(p0.c AS INTEGER)%997,0))),((p0.c IS NULL AND p0.c IS NOT NULL)),(((COALESCE(CAST(p0.c AS INTEGER)%997,0))+1)),(((1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32))))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "第一对必选，后续组不生效", "与S06关联；不宣称任意组可交换");
        rule("P038", "O03", "JSON_OBJECT", InjectionKind.SCALAR, SemanticCategory.ARGUMENT_ORDER, false, "主标量实例", "SELECT p0.k AS row_key, JSON_OBJECT('a',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')),'b',(COALESCE(CAST(p0.c AS INTEGER)%997,0))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSON_OBJECT('a',(SELECT (COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))),'b',(COALESCE(CAST(p0.c AS INTEGER)%997,0))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "名称和值始终保持配对", "键顺序不变，值来源属性需验证；非排列规则");
        rule("P039", "O04", "JSON_SET", InjectionKind.SCALAR, SemanticCategory.ARGUMENT_ORDER, false, "主标量实例", "SELECT p0.k AS row_key, JSON_SET('{\"a\":0,\"b\":0}','$.a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'$.b',((1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSON_SET('{\"a\":0,\"b\":0}','$.b',((1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32))),'$.a',(COALESCE(CAST(p0.c AS INTEGER)%997,0))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "两个已有顶层键且非父子路径", "仍需严格输出及JSONB二进制验证；不同操作分别证明");
        rule("P040", "O05", "JSON_REMOVE", InjectionKind.SCALAR, SemanticCategory.ARGUMENT_ORDER, false, "主标量实例", "SELECT p0.k AS row_key, JSON_REMOVE((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',((1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32))),'c',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.a','$.b') AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSON_REMOVE((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',((1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32))),'c',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.b','$.a') AS ref0 FROM t AS p0 ORDER BY p0.k;", "独立对象键，无数组下标移动", "TEXT/JSONB严格表示需各自验证");
        rule("P041", "O06", "JSON_EXTRACT", InjectionKind.SCALAR, SemanticCategory.ARGUMENT_ORDER, false, "主标量实例", "SELECT p0.k AS row_key, JSON_EXTRACT((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.a','$.b') AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSON_EXTRACT((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),(SELECT '$.a' WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))),'$.b') AS ref0 FROM t AS p0 ORDER BY p0.k;", "路径值与顺序保持", "不交换输出位置；JSONB分开验证");
        rule("P042", "O07", "DATE", InjectionKind.SCALAR, SemanticCategory.ARGUMENT_ORDER, false, "主标量实例", "SELECT p0.k AS row_key, DATE('2000-01-01','+1 day','+1 day') AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, DATE('2000-01-01','+2 days') AS ref0 FROM t AS p0 ORDER BY p0.k;", "示例为固定日期与整数天增量", "示例不包含列；扩展需证明范围，禁止通用交换");
        rule("P043", "O08", "CONCAT", InjectionKind.SCALAR, SemanticCategory.ARGUMENT_ORDER, false, "主标量实例", "SELECT p0.k AS row_key, CONCAT((COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')),'x') AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, CONCAT((SELECT (COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))),'x') AS ref0 FROM t AS p0 ORDER BY p0.k;", "只变来源，不变顺序", "框架项；CHAR/格式函数需分别绑定参数约束");
        rule("P044", "B08", "IFNULL", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "主标量实例", "SELECT p0.k AS row_key, IFNULL((SELECT ((COALESCE(CAST(p0.c AS INTEGER)%997,0))) WHERE ((p0.c IS NULL AND p0.c IS NOT NULL))),(COALESCE(p0.c,7))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, IFNULL(((CASE WHEN p0.c IS NULL THEN NULL ELSE NULL END)),(COALESCE(p0.c,7))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "两侧均选同一非NULL回退项", "与N08关联；其他消费者需单独证明");
        rule("P045", "H01", "LIKELIHOOD", InjectionKind.SCALAR, SemanticCategory.EXECUTION_HINT, false, "主标量实例", "SELECT p0.k AS row_key, LIKELIHOOD((COALESCE(CAST(p0.c AS INTEGER)%997,0)),0.1) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, LIKELIHOOD((COALESCE(CAST(p0.c AS INTEGER)%997,0)),0.9) AS ref0 FROM t AS p0 ORDER BY p0.k;", "p只提供提示且均合法字面量", "外围查询结果确定，不能替换p为子查询");
        rule("P046", "H02", "LIKELY", InjectionKind.SCALAR, SemanticCategory.EXECUTION_HINT, false, "主标量实例", "SELECT p0.k AS row_key, LIKELY((COALESCE(CAST(p0.c AS INTEGER)%997,0))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, LIKELIHOOD((COALESCE(CAST(p0.c AS INTEGER)%997,0)),0.9375) AS ref0 FROM t AS p0 ORDER BY p0.k;", "内置函数的对应提示定义", "跨函数关系单独标识；属性保持需检查");
        rule("P047", "J01", "JSON_INSERT", InjectionKind.SCALAR, SemanticCategory.CONDITIONAL_SELECTION, false, "主标量实例", "SELECT p0.k AS row_key, JSON_INSERT((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.a',(COALESCE(CAST(p0.c AS INTEGER)%997,0))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSON_INSERT((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.a',((1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "a已存在，INSERT不覆盖", "新值仍需合法安全；非不求值声明");
        rule("P048", "J02", "JSON_REPLACE", InjectionKind.SCALAR, SemanticCategory.CONDITIONAL_SELECTION, false, "主标量实例", "SELECT p0.k AS row_key, JSON_REPLACE((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.missing',(COALESCE(CAST(p0.c AS INTEGER)%997,0))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSON_REPLACE((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.missing',((1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "目标不存在，REPLACE不新增", "多个编辑时按顺序重新证明存在性");
        rule("P049", "J03", "JSON_REMOVE", InjectionKind.SCALAR, SemanticCategory.ARGUMENT_ORDER, false, "主标量实例", "SELECT p0.k AS row_key, JSON_REMOVE((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.a') AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSON_REMOVE((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.a','$.missing') AS ref0 FROM t AS p0 ORDER BY p0.k;", "追加删除无匹配且无其他编辑副作用", "增加arity及subtype/表示需版本验证");
        rule("P050", "J04", "JSON_EXTRACT", InjectionKind.SCALAR, SemanticCategory.CONSUMPTION_RANGE, false, "主标量实例", "SELECT p0.k AS row_key, JSON_EXTRACT((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.a') AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSON_EXTRACT((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b','changed')),'$.a') AS ref0 FROM t AS p0 ORDER BY p0.k;", "a的结构和值完全相同", "对象无重复键，所选子树表示相同");
        rule("P051", "J05", "JSON_TYPE", InjectionKind.SCALAR, SemanticCategory.CONSUMPTION_RANGE, false, "主标量实例", "SELECT p0.k AS row_key, JSON_TYPE(JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0))),'$.a') AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSON_TYPE(JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0))+1),'$.a') AS ref0 FROM t AS p0 ORDER BY p0.k;", "I及I+1始终INTEGER", "不是对未知任意值推断JSON类型");
        rule("P052", "J06", "JSON_ARRAY_LENGTH", InjectionKind.SCALAR, SemanticCategory.CONSUMPTION_RANGE, false, "主标量实例", "SELECT p0.k AS row_key, JSON_ARRAY_LENGTH(JSON_ARRAY((COALESCE(CAST(p0.c AS INTEGER)%997,0)),(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSON_ARRAY_LENGTH(JSON_ARRAY(((1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32))),'tail')) AS ref0 FROM t AS p0 ORDER BY p0.k;", "两侧都是两元素数组", "元素表达式合法，不触发额外错误");
        rule("P053", "J07", "JSON_VALID", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "主标量实例", "SELECT p0.k AS row_key, JSON_VALID((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),1) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSON_VALID((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0))+1,'b','other')),1) AS ref0 FROM t AS p0 ORDER BY p0.k;", "由JSON_OBJECT构造合法文档", "与V09同一关系；分开统计视图而非独立规则");
        rule("P054", "J08", "JSON_SET", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "主标量实例", "SELECT p0.k AS row_key, JSON_SET((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.a',(COALESCE(CAST(p0.c AS INTEGER)%997,0))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSON_SET((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.a',(SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "普通整数同值、同类型", "JSON值与JSON subtype来源不能混用");
        rule("P055", "J09", "JSON_PATCH", InjectionKind.SCALAR, SemanticCategory.CONDITIONAL_SELECTION, false, "主标量实例", "SELECT p0.k AS row_key, JSON_PATCH(JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))),'{\"a\":7}') AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSON_PATCH(JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0))+1,'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))),'{\"a\":7}') AS ref0 FROM t AS p0 ORDER BY p0.k;", "a最终均被7覆盖，键序相同", "重复键、数组、JSONB表示分别检查");
        rule("P056", "J10", "JSON_ARRAY", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "主标量实例", "SELECT p0.k AS row_key, JSON_ARRAY((COALESCE(CAST(p0.c AS INTEGER)%997,0)),(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSON_ARRAY((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))),(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "普通整数来源同值同类型", "TEXT/BLOB/JSON输入不得统一套用");
        rule("P057", "J11", "JSON_OBJECT", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "主标量实例", "SELECT p0.k AS row_key, JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSON_OBJECT('a',(SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "键序、值解释保持", "避免重复键及已知subtype问题");
        rule("P058", "J12", "JSON", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "主标量实例", "SELECT p0.k AS row_key, JSON((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSON((SELECT (JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "DOC是普通TEXT且同一合法内容", "JSONB/JSON_QUOTE分别证明，不跨函数替换");
        rule("P059", "J13", "JSON_PRETTY", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "主标量实例", "SELECT p0.k AS row_key, JSON_PRETTY((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'  ') AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSON_PRETTY((SELECT (JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))),'  ') AS ref0 FROM t AS p0 ORDER BY p0.k;", "同文档同缩进", "函数/arity可用性；不能改变缩进");
        rule("P060", "J14", "JSON_ERROR_POSITION", InjectionKind.SCALAR, SemanticCategory.CONSUMPTION_RANGE, false, "主标量实例", "SELECT p0.k AS row_key, JSON_ERROR_POSITION('x'||(HEX((COALESCE(SUBSTR(CAST(COALESCE(p0.c,'') AS BLOB),1,32),ZEROBLOB(0)))))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSON_ERROR_POSITION('x'||(HEX((COALESCE(SUBSTR(CAST(COALESCE(p0.c,'') AS BLOB),1,32),ZEROBLOB(0)))))||'tail') AS ref0 FROM t AS p0 ORDER BY p0.k;", "固定首字节x非法，首错误位置为1", "UTF8和输入TEXT固定；候选需版本回归");
        rule("P061", "D01", "DATE", InjectionKind.SCALAR, SemanticCategory.CONSUMPTION_RANGE, false, "主标量实例", "SELECT p0.k AS row_key, DATE('2000-02-29 '||PRINTF('%02d:00:00',(ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%24)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, DATE('2000-02-29 '||PRINTF('%02d:30:00',(ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%24)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "小时0到23，同一天，无时区修饰", "不推广带时区或跨日修饰输入");
        rule("P062", "D02", "STRFTIME", InjectionKind.SCALAR, SemanticCategory.CONSUMPTION_RANGE, false, "主标量实例", "SELECT p0.k AS row_key, STRFTIME('%Y','2000-'||(PRINTF('%02d',1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%12)))||'-01') AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, STRFTIME('%Y','2000-'||(PRINTF('%02d',1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%12)))||'-02') AS ref0 FROM t AS p0 ORDER BY p0.k;", "MONTH为01到12，日期合法", "复杂格式依赖需解析，非任意未输出分量");
        rule("P063", "D03", "DATETIME", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "主标量实例", "SELECT p0.k AS row_key, DATETIME((('2000-02-29 '||PRINTF('%02d:00:00',(ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%24)))))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, DATETIME((SELECT (('2000-02-29 '||PRINTF('%02d:00:00',(ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%24))))) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "合法同值时间文本", "TIME同理；禁用now/localtime等不稳定路径");
        rule("P064", "D04", "UNIXEPOCH", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "主标量实例", "SELECT p0.k AS row_key, UNIXEPOCH((COALESCE(CAST(p0.c AS INTEGER)%997,0)),'unixepoch') AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, UNIXEPOCH((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))),'unixepoch') AS ref0 FROM t AS p0 ORDER BY p0.k;", "同INTEGER秒与相同解释", "JULIANDAY保留浮点结果严格比较");
        rule("P065", "D05", "DATE", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "主标量实例", "SELECT p0.k AS row_key, DATE('2000-01-01',(PRINTF('%+d days',(COALESCE(CAST(p0.c AS INTEGER)%997,0))%32))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, DATE('2000-01-01',(SELECT (PRINTF('%+d days',(COALESCE(CAST(p0.c AS INTEGER)%997,0))%32)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "同一合法修饰字符串", "顺序和值不变，不做任意修饰符交换");
        rule("P066", "D06", "TIMEDIFF", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "主标量实例", "SELECT p0.k AS row_key, TIMEDIFF((('2000-02-29 '||PRINTF('%02d:00:00',(ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%24))))),'2000-01-01') AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, TIMEDIFF((SELECT (('2000-02-29 '||PRINTF('%02d:00:00',(ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%24))))) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))),'2000-01-01') AS ref0 FROM t AS p0 ORDER BY p0.k;", "两个参数解释和方向保持", "不套用简单秒差或交换取负关系");
        rule("P067", "N01", "COUNT", InjectionKind.AGGREGATE, SemanticCategory.NULL_BEHAVIOR, true, "NULL掩码计数", "SELECT p0.k%3 AS g,COUNT(CASE WHEN ((p0.c IS NULL)) THEN NULL ELSE (COALESCE(CAST(p0.c AS INTEGER)%997,0)) END) AS ref0 FROM t p0 GROUP BY p0.k%3 ORDER BY g;", "SELECT p0.k%3 AS g,COUNT(CASE WHEN ((p0.c IS NULL)) THEN NULL ELSE (COALESCE(CAST(p0.c AS INTEGER)%997,0))+1 END) AS ref0 FROM t p0 GROUP BY p0.k%3 ORDER BY g;", "逐行NULL状态相同，组内非NULL数量相同", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P068", "G01", "COUNT", InjectionKind.AGGREGATE, SemanticCategory.GROUP_AND_WINDOW, true, "NULL掩码计数", "SELECT p0.k%3 AS g,COUNT(CASE WHEN ((p0.c IS NULL)) THEN NULL ELSE (COALESCE(CAST(p0.c AS INTEGER)%997,0)) END) AS ref0 FROM t p0 GROUP BY p0.k%3 ORDER BY g;", "SELECT p0.k%3 AS g,COUNT(CASE WHEN ((p0.c IS NULL)) THEN NULL ELSE (COALESCE(CAST(p0.c AS INTEGER)%997,0))+1 END) AS ref0 FROM t p0 GROUP BY p0.k%3 ORDER BY g;", "逐行NULL状态相同，组内非NULL数量相同", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P069", "N07", "INSTR", InjectionKind.SCALAR, SemanticCategory.NULL_BEHAVIOR, false, "INSTR特定位置NULL", "SELECT p0.k,INSTR(NULL,(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,INSTR(NULL,'changed') FROM t p0 ORDER BY p0.k;", "只登记该函数、该arity和该NULL参数位置", "框架拆为显式签名；其他函数/位置不继承");
        rule("P070", "N07", "SUBSTR", InjectionKind.SCALAR, SemanticCategory.NULL_BEHAVIOR, false, "SUBSTR特定位置NULL", "SELECT p0.k,SUBSTR((COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')),NULL,2) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,SUBSTR('changed',NULL,3) FROM t p0 ORDER BY p0.k;", "只登记该函数、该arity和该NULL参数位置", "框架拆为显式签名；其他函数/位置不继承");
        rule("P071", "N07", "ROUND", InjectionKind.SCALAR, SemanticCategory.NULL_BEHAVIOR, false, "ROUND特定位置NULL", "SELECT p0.k,ROUND(NULL,2) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,ROUND(NULL,3) FROM t p0 ORDER BY p0.k;", "只登记该函数、该arity和该NULL参数位置", "框架拆为显式签名；其他函数/位置不继承");
        rule("P072", "N07", "UNHEX", InjectionKind.SCALAR, SemanticCategory.NULL_BEHAVIOR, false, "UNHEX特定位置NULL", "SELECT p0.k,UNHEX(NULL,'-') FROM t p0 ORDER BY p0.k;", "SELECT p0.k,UNHEX(NULL,':') FROM t p0 ORDER BY p0.k;", "只登记该函数、该arity和该NULL参数位置", "框架拆为显式签名；其他函数/位置不继承");
        rule("P073", "V10", "ACOS", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "ACOS安全定义域保值", "SELECT p0.k,ACOS(0.5) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,ACOS((SELECT 0.5 WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "只改变首参数单行SELECT来源，输入值和存储类型不变", "不引入三角/对数/幂等数学近似关系；每个函数单独探测可用性");
        rule("P074", "V10", "ASIN", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "ASIN安全定义域保值", "SELECT p0.k,ASIN(0.5) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,ASIN((SELECT 0.5 WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "只改变首参数单行SELECT来源，输入值和存储类型不变", "不引入三角/对数/幂等数学近似关系；每个函数单独探测可用性");
        rule("P075", "V10", "ATAN", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "ATAN安全定义域保值", "SELECT p0.k,ATAN((COALESCE(CAST(p0.c AS INTEGER)%997,0))) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,ATAN((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "只改变首参数单行SELECT来源，输入值和存储类型不变", "不引入三角/对数/幂等数学近似关系；每个函数单独探测可用性");
        rule("P076", "V10", "ATANH", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "ATANH安全定义域保值", "SELECT p0.k,ATANH(0.5) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,ATANH((SELECT 0.5 WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "只改变首参数单行SELECT来源，输入值和存储类型不变", "不引入三角/对数/幂等数学近似关系；每个函数单独探测可用性");
        rule("P077", "V10", "ACOSH", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "ACOSH安全定义域保值", "SELECT p0.k,ACOSH(2.0) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,ACOSH((SELECT 2.0 WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "只改变首参数单行SELECT来源，输入值和存储类型不变", "不引入三角/对数/幂等数学近似关系；每个函数单独探测可用性");
        rule("P078", "V10", "ASINH", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "ASINH安全定义域保值", "SELECT p0.k,ASINH((COALESCE(CAST(p0.c AS INTEGER)%997,0))) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,ASINH((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "只改变首参数单行SELECT来源，输入值和存储类型不变", "不引入三角/对数/幂等数学近似关系；每个函数单独探测可用性");
        rule("P079", "V10", "COS", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "COS安全定义域保值", "SELECT p0.k,COS((COALESCE(CAST(p0.c AS INTEGER)%997,0))) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,COS((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "只改变首参数单行SELECT来源，输入值和存储类型不变", "不引入三角/对数/幂等数学近似关系；每个函数单独探测可用性");
        rule("P080", "V10", "COSH", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "COSH安全定义域保值", "SELECT p0.k,COSH(0.5) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,COSH((SELECT 0.5 WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "只改变首参数单行SELECT来源，输入值和存储类型不变", "不引入三角/对数/幂等数学近似关系；每个函数单独探测可用性");
        rule("P081", "V10", "DEGREES", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "DEGREES安全定义域保值", "SELECT p0.k,DEGREES((COALESCE(CAST(p0.c AS INTEGER)%997,0))) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,DEGREES((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "只改变首参数单行SELECT来源，输入值和存储类型不变", "不引入三角/对数/幂等数学近似关系；每个函数单独探测可用性");
        rule("P082", "V10", "EXP", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "EXP安全定义域保值", "SELECT p0.k,EXP(0.5) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,EXP((SELECT 0.5 WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "只改变首参数单行SELECT来源，输入值和存储类型不变", "不引入三角/对数/幂等数学近似关系；每个函数单独探测可用性");
        rule("P083", "V10", "RADIANS", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "RADIANS安全定义域保值", "SELECT p0.k,RADIANS((COALESCE(CAST(p0.c AS INTEGER)%997,0))) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,RADIANS((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "只改变首参数单行SELECT来源，输入值和存储类型不变", "不引入三角/对数/幂等数学近似关系；每个函数单独探测可用性");
        rule("P084", "V10", "SIN", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "SIN安全定义域保值", "SELECT p0.k,SIN((COALESCE(CAST(p0.c AS INTEGER)%997,0))) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,SIN((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "只改变首参数单行SELECT来源，输入值和存储类型不变", "不引入三角/对数/幂等数学近似关系；每个函数单独探测可用性");
        rule("P085", "V10", "SINH", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "SINH安全定义域保值", "SELECT p0.k,SINH(0.5) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,SINH((SELECT 0.5 WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "只改变首参数单行SELECT来源，输入值和存储类型不变", "不引入三角/对数/幂等数学近似关系；每个函数单独探测可用性");
        rule("P086", "V10", "TAN", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "TAN安全定义域保值", "SELECT p0.k,TAN((COALESCE(CAST(p0.c AS INTEGER)%997,0))) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,TAN((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "只改变首参数单行SELECT来源，输入值和存储类型不变", "不引入三角/对数/幂等数学近似关系；每个函数单独探测可用性");
        rule("P087", "V10", "TANH", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "TANH安全定义域保值", "SELECT p0.k,TANH((COALESCE(CAST(p0.c AS INTEGER)%997,0))) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,TANH((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "只改变首参数单行SELECT来源，输入值和存储类型不变", "不引入三角/对数/幂等数学近似关系；每个函数单独探测可用性");
        rule("P088", "V10", "LN", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "LN安全定义域保值", "SELECT p0.k,LN(2.0) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,LN((SELECT 2.0 WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "只改变首参数单行SELECT来源，输入值和存储类型不变", "不引入三角/对数/幂等数学近似关系；每个函数单独探测可用性");
        rule("P089", "V10", "LOG10", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "LOG10安全定义域保值", "SELECT p0.k,LOG10(2.0) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,LOG10((SELECT 2.0 WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "只改变首参数单行SELECT来源，输入值和存储类型不变", "不引入三角/对数/幂等数学近似关系；每个函数单独探测可用性");
        rule("P090", "V10", "LOG2", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "LOG2安全定义域保值", "SELECT p0.k,LOG2(2.0) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,LOG2((SELECT 2.0 WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "只改变首参数单行SELECT来源，输入值和存储类型不变", "不引入三角/对数/幂等数学近似关系；每个函数单独探测可用性");
        rule("P091", "V10", "SQRT", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "SQRT安全定义域保值", "SELECT p0.k,SQRT(2.0) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,SQRT((SELECT 2.0 WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "只改变首参数单行SELECT来源，输入值和存储类型不变", "不引入三角/对数/幂等数学近似关系；每个函数单独探测可用性");
        rule("P092", "V10", "LOG", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "LOG安全定义域保值", "SELECT p0.k,LOG(2.0) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,LOG((SELECT 2.0 WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "只改变首参数单行SELECT来源，输入值和存储类型不变", "不引入三角/对数/幂等数学近似关系；每个函数单独探测可用性");
        rule("P093", "V10", "ATAN2", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "ATAN2安全定义域保值", "SELECT p0.k,ATAN2((COALESCE(CAST(p0.c AS INTEGER)%997,0)),2.0) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,ATAN2((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))) ,2.0) FROM t p0 ORDER BY p0.k;", "只改变首参数单行SELECT来源，输入值和存储类型不变", "不引入三角/对数/幂等数学近似关系；每个函数单独探测可用性");
        rule("P094", "V10", "MOD", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "MOD安全定义域保值", "SELECT p0.k,MOD((COALESCE(CAST(p0.c AS INTEGER)%997,0)),3.0) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,MOD((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))) ,3.0) FROM t p0 ORDER BY p0.k;", "只改变首参数单行SELECT来源，输入值和存储类型不变", "不引入三角/对数/幂等数学近似关系；每个函数单独探测可用性");
        rule("P095", "V10", "POW", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "POW安全定义域保值", "SELECT p0.k,POW(2.0,3.0) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,POW((SELECT 2.0 WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))) ,3.0) FROM t p0 ORDER BY p0.k;", "只改变首参数单行SELECT来源，输入值和存储类型不变", "不引入三角/对数/幂等数学近似关系；每个函数单独探测可用性");
        rule("P096", "V10", "POWER", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "POWER安全定义域保值", "SELECT p0.k,POWER(2.0,3.0) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,POWER((SELECT 2.0 WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))) ,3.0) FROM t p0 ORDER BY p0.k;", "只改变首参数单行SELECT来源，输入值和存储类型不变", "不引入三角/对数/幂等数学近似关系；每个函数单独探测可用性");
        rule("P097", "B01", "ABS", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "ABS常量来源", "SELECT p0.k,ABS(7) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,ABS((SELECT 7 WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "每个参数SELECT恰好一行，返回INTEGER7", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P098", "B02", "ABS", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, true, "ABS外层列来源", "SELECT p0.k,ABS(p0.c) FROM t p0 WHERE typeof(p0.c) IN ('null','integer') AND COALESCE(p0.c,0)!=-9223372036854775808 ORDER BY p0.k;", "SELECT p0.k,ABS((SELECT p0.c WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 WHERE typeof(p0.c) IN ('null','integer') AND COALESCE(p0.c,0)!=-9223372036854775808 ORDER BY p0.k;", "限制NULL/INTEGER并排除ABS溢出值；消费者白名单", "不得推广到比较表达式、COLLATE或JSON消费者");
        rule("P099", "B03", "ABS", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, true, "ABS同来源唯一行", "SELECT p0.k,ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,ABS((SELECT COALESCE(CAST(s.c AS INTEGER)%997,0) FROM t s WHERE s.rowid=p0.rowid)) FROM t p0 ORDER BY p0.k;", "p0来自同一rowid表，唯一匹配存在；同一有界INTEGER值", "只支持本rowid来源，不覆盖别名遮蔽、视图、虚拟表或不完整来源关系");
        rule("P100", "B04", "ABS", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "ABS单行多层边界", "SELECT p0.k,ABS((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,ABS((SELECT (SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "每层SELECT一行，同一受控INTEGER", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P101", "B05", "ABS", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, true, "ABS固定首行来源", "SELECT p0.k,ABS((SELECT COALESCE(CAST(s.c AS INTEGER)%997,0) FROM t s ORDER BY s.rowid LIMIT 1)) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,ABS((SELECT COALESCE(CAST(s.c AS INTEGER)%997,0) FROM t s WHERE s.c IS NULL OR s.c IS NOT NULL ORDER BY s.rowid LIMIT 1)) FROM t p0 ORDER BY p0.k;", "同一来源和唯一rowid排序；没有改变首行选择", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P102", "B06", "ABS", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "ABS过滤条件保值", "SELECT p0.k,ABS((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE p0.c IS NOT NULL)) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,ABS((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE p0.c IS NOT NULL AND ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "AND恒真条件保持包括零行在内的过滤行为", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P103", "B07", "ABS", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "ABS内部整数投影", "SELECT p0.k,ABS((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,ABS((SELECT COALESCE((COALESCE(CAST(p0.c AS INTEGER)%997,0)),(COALESCE(CAST(p0.c AS INTEGER)%997,0))) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "I为非NULL确定INTEGER，没有亲和性/COLLATE/subtype需求", "不将此规则推广至裸列、CAST或JSON结果");
        rule("P104", "B01", "TYPEOF", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "TYPEOF常量来源", "SELECT p0.k,TYPEOF(7) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,TYPEOF((SELECT 7 WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "每个参数SELECT恰好一行，返回INTEGER7", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P105", "B02", "TYPEOF", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, true, "TYPEOF外层列来源", "SELECT p0.k,TYPEOF(p0.c) FROM t p0 WHERE typeof(p0.c) IN ('null','integer') AND COALESCE(p0.c,0)!=-9223372036854775808 ORDER BY p0.k;", "SELECT p0.k,TYPEOF((SELECT p0.c WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 WHERE typeof(p0.c) IN ('null','integer') AND COALESCE(p0.c,0)!=-9223372036854775808 ORDER BY p0.k;", "限制NULL/INTEGER并排除ABS溢出值；消费者白名单", "不得推广到比较表达式、COLLATE或JSON消费者");
        rule("P106", "B03", "TYPEOF", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, true, "TYPEOF同来源唯一行", "SELECT p0.k,TYPEOF((COALESCE(CAST(p0.c AS INTEGER)%997,0))) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,TYPEOF((SELECT COALESCE(CAST(s.c AS INTEGER)%997,0) FROM t s WHERE s.rowid=p0.rowid)) FROM t p0 ORDER BY p0.k;", "p0来自同一rowid表，唯一匹配存在；同一有界INTEGER值", "只支持本rowid来源，不覆盖别名遮蔽、视图、虚拟表或不完整来源关系");
        rule("P107", "B04", "TYPEOF", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "TYPEOF单行多层边界", "SELECT p0.k,TYPEOF((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,TYPEOF((SELECT (SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "每层SELECT一行，同一受控INTEGER", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P108", "B05", "TYPEOF", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, true, "TYPEOF固定首行来源", "SELECT p0.k,TYPEOF((SELECT COALESCE(CAST(s.c AS INTEGER)%997,0) FROM t s ORDER BY s.rowid LIMIT 1)) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,TYPEOF((SELECT COALESCE(CAST(s.c AS INTEGER)%997,0) FROM t s WHERE s.c IS NULL OR s.c IS NOT NULL ORDER BY s.rowid LIMIT 1)) FROM t p0 ORDER BY p0.k;", "同一来源和唯一rowid排序；没有改变首行选择", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P109", "B06", "TYPEOF", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "TYPEOF过滤条件保值", "SELECT p0.k,TYPEOF((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE p0.c IS NOT NULL)) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,TYPEOF((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE p0.c IS NOT NULL AND ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "AND恒真条件保持包括零行在内的过滤行为", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P110", "B07", "TYPEOF", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "TYPEOF内部整数投影", "SELECT p0.k,TYPEOF((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,TYPEOF((SELECT COALESCE((COALESCE(CAST(p0.c AS INTEGER)%997,0)),(COALESCE(CAST(p0.c AS INTEGER)%997,0))) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "I为非NULL确定INTEGER，没有亲和性/COLLATE/subtype需求", "不将此规则推广至裸列、CAST或JSON结果");
        rule("P111", "B01", "QUOTE", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "QUOTE常量来源", "SELECT p0.k,QUOTE(7) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,QUOTE((SELECT 7 WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "每个参数SELECT恰好一行，返回INTEGER7", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P112", "B02", "QUOTE", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, true, "QUOTE外层列来源", "SELECT p0.k,QUOTE(p0.c) FROM t p0 WHERE typeof(p0.c) IN ('null','integer') AND COALESCE(p0.c,0)!=-9223372036854775808 ORDER BY p0.k;", "SELECT p0.k,QUOTE((SELECT p0.c WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 WHERE typeof(p0.c) IN ('null','integer') AND COALESCE(p0.c,0)!=-9223372036854775808 ORDER BY p0.k;", "限制NULL/INTEGER并排除ABS溢出值；消费者白名单", "不得推广到比较表达式、COLLATE或JSON消费者");
        rule("P113", "B03", "QUOTE", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, true, "QUOTE同来源唯一行", "SELECT p0.k,QUOTE((COALESCE(CAST(p0.c AS INTEGER)%997,0))) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,QUOTE((SELECT COALESCE(CAST(s.c AS INTEGER)%997,0) FROM t s WHERE s.rowid=p0.rowid)) FROM t p0 ORDER BY p0.k;", "p0来自同一rowid表，唯一匹配存在；同一有界INTEGER值", "只支持本rowid来源，不覆盖别名遮蔽、视图、虚拟表或不完整来源关系");
        rule("P114", "B04", "QUOTE", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "QUOTE单行多层边界", "SELECT p0.k,QUOTE((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,QUOTE((SELECT (SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "每层SELECT一行，同一受控INTEGER", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P115", "B05", "QUOTE", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, true, "QUOTE固定首行来源", "SELECT p0.k,QUOTE((SELECT COALESCE(CAST(s.c AS INTEGER)%997,0) FROM t s ORDER BY s.rowid LIMIT 1)) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,QUOTE((SELECT COALESCE(CAST(s.c AS INTEGER)%997,0) FROM t s WHERE s.c IS NULL OR s.c IS NOT NULL ORDER BY s.rowid LIMIT 1)) FROM t p0 ORDER BY p0.k;", "同一来源和唯一rowid排序；没有改变首行选择", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P116", "B06", "QUOTE", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "QUOTE过滤条件保值", "SELECT p0.k,QUOTE((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE p0.c IS NOT NULL)) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,QUOTE((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE p0.c IS NOT NULL AND ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "AND恒真条件保持包括零行在内的过滤行为", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P117", "B07", "QUOTE", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "QUOTE内部整数投影", "SELECT p0.k,QUOTE((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,QUOTE((SELECT COALESCE((COALESCE(CAST(p0.c AS INTEGER)%997,0)),(COALESCE(CAST(p0.c AS INTEGER)%997,0))) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "I为非NULL确定INTEGER，没有亲和性/COLLATE/subtype需求", "不将此规则推广至裸列、CAST或JSON结果");
        rule("P118", "G02", "SUM", InjectionKind.AGGREGATE, SemanticCategory.GROUP_AND_WINDOW, true, "SUM有界整数保值", "SELECT p0.k%3 AS g,SUM((COALESCE(CAST(p0.c AS INTEGER)%997,0)) ORDER BY p0.k) FROM t p0 GROUP BY p0.k%3 ORDER BY g;", "SELECT p0.k%3 AS g,SUM((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))) ORDER BY p0.k) FROM t p0 GROUP BY p0.k%3 ORDER BY g;", "逐行INTEGER输入及组内顺序一致，聚合输入规模有界", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P119", "G02", "TOTAL", InjectionKind.AGGREGATE, SemanticCategory.GROUP_AND_WINDOW, true, "TOTAL有界整数保值", "SELECT p0.k%3 AS g,TOTAL((COALESCE(CAST(p0.c AS INTEGER)%997,0)) ORDER BY p0.k) FROM t p0 GROUP BY p0.k%3 ORDER BY g;", "SELECT p0.k%3 AS g,TOTAL((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))) ORDER BY p0.k) FROM t p0 GROUP BY p0.k%3 ORDER BY g;", "逐行INTEGER输入及组内顺序一致，聚合输入规模有界", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P120", "G02", "AVG", InjectionKind.AGGREGATE, SemanticCategory.GROUP_AND_WINDOW, true, "AVG有界整数保值", "SELECT p0.k%3 AS g,AVG((COALESCE(CAST(p0.c AS INTEGER)%997,0)) ORDER BY p0.k) FROM t p0 GROUP BY p0.k%3 ORDER BY g;", "SELECT p0.k%3 AS g,AVG((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))) ORDER BY p0.k) FROM t p0 GROUP BY p0.k%3 ORDER BY g;", "逐行INTEGER输入及组内顺序一致，聚合输入规模有界", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P121", "G03", "MIN", InjectionKind.AGGREGATE, SemanticCategory.GROUP_AND_WINDOW, true, "MIN唯一极值", "SELECT p0.k AS g,MIN(CASE WHEN q.k=1 THEN -100 ELSE 1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32) END) FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q GROUP BY p0.k ORDER BY g;", "SELECT p0.k AS g,MIN(CASE WHEN q.k=1 THEN -100 ELSE 1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32)+1 END) FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q GROUP BY p0.k ORDER BY g;", "每组4行、k1唯一极值，其余值受控且非NULL", "构造后不得加过滤或JOIN破坏k1存在性");
        rule("P122", "G03", "MAX", InjectionKind.AGGREGATE, SemanticCategory.GROUP_AND_WINDOW, true, "MAX唯一极值", "SELECT p0.k AS g,MAX(CASE WHEN q.k=1 THEN 100 ELSE -1-ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32) END) FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q GROUP BY p0.k ORDER BY g;", "SELECT p0.k AS g,MAX(CASE WHEN q.k=1 THEN 100 ELSE -1-ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32)-1 END) FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q GROUP BY p0.k ORDER BY g;", "每组4行、k1唯一极值，其余值受控且非NULL", "构造后不得加过滤或JOIN破坏k1存在性");
        rule("P123", "G04", "MEDIAN", InjectionKind.AGGREGATE, SemanticCategory.GROUP_AND_WINDOW, true, "三行固定中位", "SELECT p0.k AS g,MEDIAN(CASE q.k WHEN 1 THEN -10 WHEN 2 THEN ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32) ELSE 1000 END) FROM t p0 CROSS JOIN (SELECT 1 k UNION ALL SELECT 2 UNION ALL SELECT 3) q GROUP BY p0.k ORDER BY g;", "SELECT p0.k AS g,MEDIAN(CASE q.k WHEN 1 THEN -20 WHEN 2 THEN ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32) ELSE 1001 END) FROM t p0 CROSS JOIN (SELECT 1 k UNION ALL SELECT 2 UNION ALL SELECT 3) q GROUP BY p0.k ORDER BY g;", "每组3行，唯一中间值0到31不变", "必须将原I限制到0..31；原模板只写I不足，已修订");
        rule("P124", "G05", "GROUP_CONCAT", InjectionKind.AGGREGATE, SemanticCategory.GROUP_AND_WINDOW, true, "GROUP_CONCAT单非NULL内容", "SELECT p0.k AS g,GROUP_CONCAT(CASE WHEN q.k=1 THEN (COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')) ELSE NULL END,'|' ORDER BY q.k) FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q GROUP BY p0.k ORDER BY g;", "SELECT p0.k AS g,GROUP_CONCAT(CASE WHEN q.k=1 THEN (COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')) ELSE NULL END,',' ORDER BY q.k) FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q GROUP BY p0.k ORDER BY g;", "每组4行，k1唯一非NULL内容，分隔符无连接作用", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P125", "G06", "GROUP_CONCAT", InjectionKind.AGGREGATE, SemanticCategory.GROUP_AND_WINDOW, true, "GROUP_CONCAT有序文本来源", "SELECT p0.k%3 AS g,GROUP_CONCAT((COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')),'|' ORDER BY p0.k) FROM t p0 GROUP BY p0.k%3 ORDER BY g;", "SELECT p0.k%3 AS g,GROUP_CONCAT((SELECT (COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))),'|' ORDER BY p0.k) FROM t p0 GROUP BY p0.k%3 ORDER BY g;", "普通TEXT、同一值和全序；分隔符不变", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P126", "G05", "STRING_AGG", InjectionKind.AGGREGATE, SemanticCategory.GROUP_AND_WINDOW, true, "STRING_AGG单非NULL内容", "SELECT p0.k AS g,STRING_AGG(CASE WHEN q.k=1 THEN (COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')) ELSE NULL END,'|' ORDER BY q.k) FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q GROUP BY p0.k ORDER BY g;", "SELECT p0.k AS g,STRING_AGG(CASE WHEN q.k=1 THEN (COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')) ELSE NULL END,',' ORDER BY q.k) FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q GROUP BY p0.k ORDER BY g;", "每组4行，k1唯一非NULL内容，分隔符无连接作用", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P127", "G06", "STRING_AGG", InjectionKind.AGGREGATE, SemanticCategory.GROUP_AND_WINDOW, true, "STRING_AGG有序文本来源", "SELECT p0.k%3 AS g,STRING_AGG((COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')),'|' ORDER BY p0.k) FROM t p0 GROUP BY p0.k%3 ORDER BY g;", "SELECT p0.k%3 AS g,STRING_AGG((SELECT (COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))),'|' ORDER BY p0.k) FROM t p0 GROUP BY p0.k%3 ORDER BY g;", "普通TEXT、同一值和全序；分隔符不变", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P128", "G07", "JSON_GROUP_ARRAY", InjectionKind.AGGREGATE, SemanticCategory.GROUP_AND_WINDOW, true, "JSON_GROUP_ARRAY普通文本来源", "SELECT p0.k%3 AS g,JSON_GROUP_ARRAY((COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')) ORDER BY p0.k) FROM t p0 GROUP BY p0.k%3 ORDER BY g;", "SELECT p0.k%3 AS g,JSON_GROUP_ARRAY((SELECT (COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))) ORDER BY p0.k) FROM t p0 GROUP BY p0.k%3 ORDER BY g;", "普通TEXT值无JSON subtype，键为唯一rowid文本，顺序保持", "只批准普通TEXT分支；JSON(...)子类型分支不由此测试背书");
        rule("P129", "G07", "JSONB_GROUP_ARRAY", InjectionKind.AGGREGATE, SemanticCategory.GROUP_AND_WINDOW, true, "JSONB_GROUP_ARRAY普通文本来源", "SELECT p0.k%3 AS g,JSONB_GROUP_ARRAY((COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')) ORDER BY p0.k) FROM t p0 GROUP BY p0.k%3 ORDER BY g;", "SELECT p0.k%3 AS g,JSONB_GROUP_ARRAY((SELECT (COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))) ORDER BY p0.k) FROM t p0 GROUP BY p0.k%3 ORDER BY g;", "普通TEXT值无JSON subtype，键为唯一rowid文本，顺序保持", "只批准普通TEXT分支；JSON(...)子类型分支不由此测试背书");
        rule("P130", "G07", "JSON_GROUP_OBJECT", InjectionKind.AGGREGATE, SemanticCategory.GROUP_AND_WINDOW, true, "JSON_GROUP_OBJECT普通文本来源", "SELECT p0.k%3 AS g,JSON_GROUP_OBJECT(CAST(p0.k AS TEXT),(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')) ORDER BY p0.k) FROM t p0 GROUP BY p0.k%3 ORDER BY g;", "SELECT p0.k%3 AS g,JSON_GROUP_OBJECT(CAST(p0.k AS TEXT),(SELECT (COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))) ORDER BY p0.k) FROM t p0 GROUP BY p0.k%3 ORDER BY g;", "普通TEXT值无JSON subtype，键为唯一rowid文本，顺序保持", "只批准普通TEXT分支；JSON(...)子类型分支不由此测试背书");
        rule("P131", "G07", "JSONB_GROUP_OBJECT", InjectionKind.AGGREGATE, SemanticCategory.GROUP_AND_WINDOW, true, "JSONB_GROUP_OBJECT普通文本来源", "SELECT p0.k%3 AS g,JSONB_GROUP_OBJECT(CAST(p0.k AS TEXT),(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')) ORDER BY p0.k) FROM t p0 GROUP BY p0.k%3 ORDER BY g;", "SELECT p0.k%3 AS g,JSONB_GROUP_OBJECT(CAST(p0.k AS TEXT),(SELECT (COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))) ORDER BY p0.k) FROM t p0 GROUP BY p0.k%3 ORDER BY g;", "普通TEXT值无JSON subtype，键为唯一rowid文本，顺序保持", "只批准普通TEXT分支；JSON(...)子类型分支不由此测试背书");
        rule("P132", "G08", "PERCENTILE", InjectionKind.AGGREGATE, SemanticCategory.GROUP_AND_WINDOW, true, "PERCENTILE组内固定P", "SELECT p0.k%3 AS g,PERCENTILE((COALESCE(CAST(p0.c AS INTEGER)%997,0)),50.0 ORDER BY p0.k) FROM t p0 GROUP BY p0.k%3 ORDER BY g;", "SELECT p0.k%3 AS g,PERCENTILE((COALESCE(CAST(p0.c AS INTEGER)%997,0)),(SELECT 50.0 WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))) ORDER BY p0.k) FROM t p0 GROUP BY p0.k%3 ORDER BY g;", "P每组值相同且合法，I为有界INTEGER", "需percentile编译能力；不改变P值");
        rule("P133", "G08", "PERCENTILE_CONT", InjectionKind.AGGREGATE, SemanticCategory.GROUP_AND_WINDOW, true, "PERCENTILE_CONT组内固定P", "SELECT p0.k%3 AS g,PERCENTILE_CONT((COALESCE(CAST(p0.c AS INTEGER)%997,0)),0.5 ORDER BY p0.k) FROM t p0 GROUP BY p0.k%3 ORDER BY g;", "SELECT p0.k%3 AS g,PERCENTILE_CONT((COALESCE(CAST(p0.c AS INTEGER)%997,0)),(SELECT 0.5 WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))) ORDER BY p0.k) FROM t p0 GROUP BY p0.k%3 ORDER BY g;", "P每组值相同且合法，I为有界INTEGER", "需percentile编译能力；不改变P值");
        rule("P134", "G08", "PERCENTILE_DISC", InjectionKind.AGGREGATE, SemanticCategory.GROUP_AND_WINDOW, true, "PERCENTILE_DISC组内固定P", "SELECT p0.k%3 AS g,PERCENTILE_DISC((COALESCE(CAST(p0.c AS INTEGER)%997,0)),0.5 ORDER BY p0.k) FROM t p0 GROUP BY p0.k%3 ORDER BY g;", "SELECT p0.k%3 AS g,PERCENTILE_DISC((COALESCE(CAST(p0.c AS INTEGER)%997,0)),(SELECT 0.5 WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))) ORDER BY p0.k) FROM t p0 GROUP BY p0.k%3 ORDER BY g;", "P每组值相同且合法，I为有界INTEGER", "需percentile编译能力；不改变P值");
        rule("P135", "W01", "LEAD", InjectionKind.WINDOW, SemanticCategory.GROUP_AND_WINDOW, true, "LEAD偏移0", "SELECT p0.k AS part_key,q.k AS pos,LEAD((COALESCE(CAST(p0.c AS INTEGER)%997,0)),0,'a') OVER (PARTITION BY p0.k ORDER BY q.k) AS ref0 FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q ORDER BY p0.k,q.k;", "SELECT p0.k AS part_key,q.k AS pos,LEAD((COALESCE(CAST(p0.c AS INTEGER)%997,0)),0,'changed') OVER (PARTITION BY p0.k ORDER BY q.k) AS ref0 FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q ORDER BY p0.k,q.k;", "偏移0总选当前行，default不参与结果", "W01一般offset场景未证明；当前仅覆盖offset0，与W03去重");
        rule("P136", "W03", "LEAD", InjectionKind.WINDOW, SemanticCategory.GROUP_AND_WINDOW, true, "LEAD偏移0", "SELECT p0.k AS part_key,q.k AS pos,LEAD((COALESCE(CAST(p0.c AS INTEGER)%997,0)),0,'a') OVER (PARTITION BY p0.k ORDER BY q.k) AS ref0 FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q ORDER BY p0.k,q.k;", "SELECT p0.k AS part_key,q.k AS pos,LEAD((COALESCE(CAST(p0.c AS INTEGER)%997,0)),0,'changed') OVER (PARTITION BY p0.k ORDER BY q.k) AS ref0 FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q ORDER BY p0.k,q.k;", "偏移0总选当前行，default不参与结果", "W01一般offset场景未证明；当前仅覆盖offset0，与W03去重");
        rule("P137", "W02", "LEAD", InjectionKind.WINDOW, SemanticCategory.GROUP_AND_WINDOW, true, "LEAD全部目标越界", "SELECT p0.k AS part_key,q.k AS pos,LEAD((COALESCE(CAST(p0.c AS INTEGER)%997,0)),5,(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))) OVER (PARTITION BY p0.k ORDER BY q.k) AS ref0 FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q ORDER BY p0.k,q.k;", "SELECT p0.k AS part_key,q.k AS pos,LEAD((COALESCE(CAST(p0.c AS INTEGER)%997,0))+1,5,(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))) OVER (PARTITION BY p0.k ORDER BY q.k) AS ref0 FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q ORDER BY p0.k,q.k;", "每分区恰好4行，offset5对全部行越界，default保持", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P138", "W01", "LAG", InjectionKind.WINDOW, SemanticCategory.GROUP_AND_WINDOW, true, "LAG偏移0", "SELECT p0.k AS part_key,q.k AS pos,LAG((COALESCE(CAST(p0.c AS INTEGER)%997,0)),0,'a') OVER (PARTITION BY p0.k ORDER BY q.k) AS ref0 FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q ORDER BY p0.k,q.k;", "SELECT p0.k AS part_key,q.k AS pos,LAG((COALESCE(CAST(p0.c AS INTEGER)%997,0)),0,'changed') OVER (PARTITION BY p0.k ORDER BY q.k) AS ref0 FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q ORDER BY p0.k,q.k;", "偏移0总选当前行，default不参与结果", "W01一般offset场景未证明；当前仅覆盖offset0，与W03去重");
        rule("P139", "W03", "LAG", InjectionKind.WINDOW, SemanticCategory.GROUP_AND_WINDOW, true, "LAG偏移0", "SELECT p0.k AS part_key,q.k AS pos,LAG((COALESCE(CAST(p0.c AS INTEGER)%997,0)),0,'a') OVER (PARTITION BY p0.k ORDER BY q.k) AS ref0 FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q ORDER BY p0.k,q.k;", "SELECT p0.k AS part_key,q.k AS pos,LAG((COALESCE(CAST(p0.c AS INTEGER)%997,0)),0,'changed') OVER (PARTITION BY p0.k ORDER BY q.k) AS ref0 FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q ORDER BY p0.k,q.k;", "偏移0总选当前行，default不参与结果", "W01一般offset场景未证明；当前仅覆盖offset0，与W03去重");
        rule("P140", "W02", "LAG", InjectionKind.WINDOW, SemanticCategory.GROUP_AND_WINDOW, true, "LAG全部目标越界", "SELECT p0.k AS part_key,q.k AS pos,LAG((COALESCE(CAST(p0.c AS INTEGER)%997,0)),5,(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))) OVER (PARTITION BY p0.k ORDER BY q.k) AS ref0 FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q ORDER BY p0.k,q.k;", "SELECT p0.k AS part_key,q.k AS pos,LAG((COALESCE(CAST(p0.c AS INTEGER)%997,0))+1,5,(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))) OVER (PARTITION BY p0.k ORDER BY q.k) AS ref0 FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q ORDER BY p0.k,q.k;", "每分区恰好4行，offset5对全部行越界，default保持", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P141", "W04", "FIRST_VALUE", InjectionKind.WINDOW, SemanticCategory.GROUP_AND_WINDOW, true, "FIRST_VALUE固定全帧端点", "SELECT p0.k AS part_key,q.k AS pos,FIRST_VALUE(CASE WHEN q.k=1 THEN (COALESCE(CAST(p0.c AS INTEGER)%997,0)) ELSE 3 END) OVER (PARTITION BY p0.k ORDER BY q.k ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING) AS ref0 FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q ORDER BY p0.k,q.k;", "SELECT p0.k AS part_key,q.k AS pos,FIRST_VALUE(CASE WHEN q.k=1 THEN (COALESCE(CAST(p0.c AS INTEGER)%997,0)) ELSE 9 END) OVER (PARTITION BY p0.k ORDER BY q.k ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING) AS ref0 FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q ORDER BY p0.k,q.k;", "全帧端点输入保持，其他位置不被任何输出选择", "不推广CURRENT ROW帧或不同排序");
        rule("P142", "W04", "LAST_VALUE", InjectionKind.WINDOW, SemanticCategory.GROUP_AND_WINDOW, true, "LAST_VALUE固定全帧端点", "SELECT p0.k AS part_key,q.k AS pos,LAST_VALUE(CASE WHEN q.k=4 THEN (COALESCE(CAST(p0.c AS INTEGER)%997,0)) ELSE 3 END) OVER (PARTITION BY p0.k ORDER BY q.k ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING) AS ref0 FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q ORDER BY p0.k,q.k;", "SELECT p0.k AS part_key,q.k AS pos,LAST_VALUE(CASE WHEN q.k=4 THEN (COALESCE(CAST(p0.c AS INTEGER)%997,0)) ELSE 9 END) OVER (PARTITION BY p0.k ORDER BY q.k ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING) AS ref0 FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q ORDER BY p0.k,q.k;", "全帧端点输入保持，其他位置不被任何输出选择", "不推广CURRENT ROW帧或不同排序");
        rule("P143", "W05", "NTH_VALUE", InjectionKind.WINDOW, SemanticCategory.GROUP_AND_WINDOW, true, "NTH_VALUE越界", "SELECT p0.k AS part_key,q.k AS pos,NTH_VALUE((COALESCE(CAST(p0.c AS INTEGER)%997,0)),5) OVER (PARTITION BY p0.k ORDER BY q.k ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING) AS ref0 FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q ORDER BY p0.k,q.k;", "SELECT p0.k AS part_key,q.k AS pos,NTH_VALUE((COALESCE(CAST(p0.c AS INTEGER)%997,0))+1,5) OVER (PARTITION BY p0.k ORDER BY q.k ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING) AS ref0 FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q ORDER BY p0.k,q.k;", "分区及全帧4行，N5合法但越界", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P144", "W06", "NTILE", InjectionKind.WINDOW, SemanticCategory.GROUP_AND_WINDOW, true, "NTILE桶数不少于行数", "SELECT p0.k AS part_key,q.k AS pos,NTILE(4) OVER (PARTITION BY p0.k ORDER BY q.k) AS ref0 FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q ORDER BY p0.k,q.k;", "SELECT p0.k AS part_key,q.k AS pos,NTILE(5) OVER (PARTITION BY p0.k ORDER BY q.k) AS ref0 FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q ORDER BY p0.k,q.k;", "分区4行且全序，两个N均不小于行数，非空桶为1到4", "不得推广到未知分区规模");
        rule("P145", "W07", "FIRST_VALUE", InjectionKind.WINDOW, SemanticCategory.GROUP_AND_WINDOW, true, "FIRST_VALUE窗口参数来源", "SELECT p0.k AS part_key,q.k AS pos,FIRST_VALUE((COALESCE(CAST(p0.c AS INTEGER)%997,0))) OVER (PARTITION BY p0.k ORDER BY q.k ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING) AS ref0 FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q ORDER BY p0.k,q.k;", "SELECT p0.k AS part_key,q.k AS pos,FIRST_VALUE((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) OVER (PARTITION BY p0.k ORDER BY q.k ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING) AS ref0 FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q ORDER BY p0.k,q.k;", "值逐行相同，分区排序帧完全保持", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P146", "W07", "LAST_VALUE", InjectionKind.WINDOW, SemanticCategory.GROUP_AND_WINDOW, true, "LAST_VALUE窗口参数来源", "SELECT p0.k AS part_key,q.k AS pos,LAST_VALUE((COALESCE(CAST(p0.c AS INTEGER)%997,0))) OVER (PARTITION BY p0.k ORDER BY q.k ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING) AS ref0 FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q ORDER BY p0.k,q.k;", "SELECT p0.k AS part_key,q.k AS pos,LAST_VALUE((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) OVER (PARTITION BY p0.k ORDER BY q.k ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING) AS ref0 FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q ORDER BY p0.k,q.k;", "值逐行相同，分区排序帧完全保持", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P147", "W07", "NTH_VALUE", InjectionKind.WINDOW, SemanticCategory.GROUP_AND_WINDOW, true, "NTH_VALUE窗口参数来源", "SELECT p0.k AS part_key,q.k AS pos,NTH_VALUE((COALESCE(CAST(p0.c AS INTEGER)%997,0)),2) OVER (PARTITION BY p0.k ORDER BY q.k ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING) AS ref0 FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q ORDER BY p0.k,q.k;", "SELECT p0.k AS part_key,q.k AS pos,NTH_VALUE((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))),2) OVER (PARTITION BY p0.k ORDER BY q.k ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING) AS ref0 FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q ORDER BY p0.k,q.k;", "值逐行相同，分区排序帧完全保持", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P148", "W07", "NTILE", InjectionKind.WINDOW, SemanticCategory.GROUP_AND_WINDOW, true, "NTILE窗口参数来源", "SELECT p0.k AS part_key,q.k AS pos,NTILE(3) OVER (PARTITION BY p0.k ORDER BY q.k ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING) AS ref0 FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q ORDER BY p0.k,q.k;", "SELECT p0.k AS part_key,q.k AS pos,NTILE((SELECT 3 WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) OVER (PARTITION BY p0.k ORDER BY q.k ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING) AS ref0 FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q ORDER BY p0.k,q.k;", "值逐行相同，分区排序帧完全保持", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P149", "W07", "LEAD", InjectionKind.WINDOW, SemanticCategory.GROUP_AND_WINDOW, true, "LEAD窗口参数来源", "SELECT p0.k AS part_key,q.k AS pos,LEAD((COALESCE(CAST(p0.c AS INTEGER)%997,0)),1) OVER (PARTITION BY p0.k ORDER BY q.k ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING) AS ref0 FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q ORDER BY p0.k,q.k;", "SELECT p0.k AS part_key,q.k AS pos,LEAD((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))),1) OVER (PARTITION BY p0.k ORDER BY q.k ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING) AS ref0 FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q ORDER BY p0.k,q.k;", "值逐行相同，分区排序帧完全保持", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P150", "W07", "LAG", InjectionKind.WINDOW, SemanticCategory.GROUP_AND_WINDOW, true, "LAG窗口参数来源", "SELECT p0.k AS part_key,q.k AS pos,LAG((COALESCE(CAST(p0.c AS INTEGER)%997,0)),1) OVER (PARTITION BY p0.k ORDER BY q.k ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING) AS ref0 FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q ORDER BY p0.k,q.k;", "SELECT p0.k AS part_key,q.k AS pos,LAG((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))),1) OVER (PARTITION BY p0.k ORDER BY q.k ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING) AS ref0 FROM t p0 CROSS JOIN (SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) q ORDER BY p0.k,q.k;", "值逐行相同，分区排序帧完全保持", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P151", "H03", "LIKELIHOOD", InjectionKind.SCALAR, SemanticCategory.EXECUTION_HINT, true, "完整过滤查询", "SELECT p0.k,(COALESCE(CAST(p0.c AS INTEGER)%997,0)) AS ref0 FROM t p0 WHERE LIKELIHOOD(((p0.c IS NULL)),0.1) ORDER BY p0.k;", "SELECT p0.k,(COALESCE(CAST(p0.c AS INTEGER)%997,0)) AS ref0 FROM t p0 WHERE LIKELIHOOD(((p0.c IS NULL)),0.9) ORDER BY p0.k;", "过滤条件相同，唯一排序且无不确定LIMIT", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P152", "S05", "IF", InjectionKind.SCALAR, SemanticCategory.CONDITIONAL_SELECTION, false, "主标量实例 / IF", "SELECT p0.k AS row_key, IF(((p0.c IS NULL OR p0.c IS NOT NULL)),((COALESCE(CAST(p0.c AS INTEGER)%997,0))),((COALESCE(CAST(p0.c AS INTEGER)%997,0)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, IF(((p0.c IS NULL OR p0.c IS NOT NULL)),((COALESCE(CAST(p0.c AS INTEGER)%997,0))),((COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "T为逐行真，选择V", "保持V及其属性；值参数变化合法");
        rule("P153", "S06", "IF", InjectionKind.SCALAR, SemanticCategory.CONDITIONAL_SELECTION, false, "主标量实例 / IF", "SELECT p0.k AS row_key, IF(((p0.c IS NULL OR p0.c IS NOT NULL)),((COALESCE(CAST(p0.c AS INTEGER)%997,0))),((p0.c IS NULL AND p0.c IS NOT NULL)),((COALESCE(CAST(p0.c AS INTEGER)%997,0))),((COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, IF(((p0.c IS NULL OR p0.c IS NOT NULL)),((COALESCE(CAST(p0.c AS INTEGER)%997,0))),((p0.c IS NULL OR p0.c IS NOT NULL)),(((COALESCE(CAST(p0.c AS INTEGER)%997,0))+1)),(((1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32))))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "第一条件已真，后续条件与值不求值", "实际SQLite需支持该arity；名称解析仍须合法");
        rule("P154", "S07", "IF", InjectionKind.SCALAR, SemanticCategory.CONDITIONAL_SELECTION, false, "主标量实例 / IF", "SELECT p0.k AS row_key, IF(((p0.c IS NULL AND p0.c IS NOT NULL)),((COALESCE(CAST(p0.c AS INTEGER)%997,0))),((p0.c IS NULL OR p0.c IS NOT NULL)),((COALESCE(CAST(p0.c AS INTEGER)%997,0))),((COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, IF(((p0.c IS NULL AND p0.c IS NOT NULL)),(((COALESCE(CAST(p0.c AS INTEGER)%997,0))+1)),((p0.c IS NULL OR p0.c IS NOT NULL)),((COALESCE(CAST(p0.c AS INTEGER)%997,0))),((COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "第一值不被选择，第二值被选择", "保持其他选择关系；按实际arity计算角色");
        rule("P155", "S08", "IF", InjectionKind.SCALAR, SemanticCategory.CONDITIONAL_SELECTION, false, "主标量实例 / IF", "SELECT p0.k AS row_key, IF(((p0.c IS NULL AND p0.c IS NOT NULL)),((COALESCE(CAST(p0.c AS INTEGER)%997,0))),((p0.c IS NULL AND p0.c IS NOT NULL)),((COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))),((COALESCE(CAST(p0.c AS INTEGER)%997,0)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, IF(((p0.c IS NULL AND p0.c IS NOT NULL)),(((COALESCE(CAST(p0.c AS INTEGER)%997,0))+1)),((p0.c IS NULL AND p0.c IS NOT NULL)),(((1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32)))),((COALESCE(CAST(p0.c AS INTEGER)%997,0)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "全部条件不真，选择同一V", "偶数arity另设无默认NULL场景，不能混淆");
        rule("P156", "N05", "MAX", InjectionKind.SCALAR, SemanticCategory.NULL_BEHAVIOR, false, "主标量实例 / MAX", "SELECT p0.k AS row_key, MAX(((CASE WHEN p0.c IS NULL THEN NULL ELSE NULL END)),(COALESCE(CAST(p0.c AS INTEGER)%997,0)),2) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, MAX((NULLIF(p0.c IS NULL,p0.c IS NULL)),(COALESCE(CAST(p0.c AS INTEGER)%997,0))+1,3) AS ref0 FROM t AS p0 ORDER BY p0.k;", "多参数标量MIN含NULL", "MAX同理；不能切换为单参数聚合");
        rule("P157", "C04", "LTRIM", InjectionKind.SCALAR, SemanticCategory.CONSUMPTION_RANGE, false, "主标量实例 / LTRIM", "SELECT p0.k AS row_key, LTRIM(' ab'||(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))||'ba ',' ab') AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, LTRIM(' ab'||(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))||'ba ','b aa') AS ref0 FROM t AS p0 ORDER BY p0.k;", "字符集合均为空格、a、b", "LTRIM/RTRIM分别同构；不改变输入");
        rule("P158", "C04", "RTRIM", InjectionKind.SCALAR, SemanticCategory.CONSUMPTION_RANGE, false, "主标量实例 / RTRIM", "SELECT p0.k AS row_key, RTRIM(' ab'||(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))||'ba ',' ab') AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, RTRIM(' ab'||(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))||'ba ','b aa') AS ref0 FROM t AS p0 ORDER BY p0.k;", "字符集合均为空格、a、b", "LTRIM/RTRIM分别同构；不改变输入");
        rule("P159", "C06", "SUBSTRING", InjectionKind.SCALAR, SemanticCategory.CONSUMPTION_RANGE, false, "主标量实例 / SUBSTRING", "SELECT p0.k AS row_key, SUBSTRING('AB'||(COALESCE(SUBSTRING(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')),1,2) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, SUBSTRING('AB'||(COALESCE(SUBSTRING(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))||'tail',1,2) AS ref0 FROM t AS p0 ORDER BY p0.k;", "正起点正长度仅选AB", "负数和零起点需各自的专用模板");
        rule("P160", "C09", "FORMAT", InjectionKind.SCALAR, SemanticCategory.CONSUMPTION_RANGE, false, "主标量实例 / FORMAT", "SELECT p0.k AS row_key, FORMAT('%s',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')),((COALESCE(CAST(p0.c AS INTEGER)%997,0)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, FORMAT('%s',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')),((COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "格式只消费TXT，尾部参数未消费", "FORMAT同理；复杂格式需格式解析器");
        rule("P161", "V03", "CEILING", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "主标量实例 / CEILING", "SELECT p0.k AS row_key, CEILING((COALESCE(CAST(p0.c AS INTEGER)%997,0))+0.25) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, CEILING((COALESCE(CAST(p0.c AS INTEGER)%997,0))+0.75) AS ref0 FROM t AS p0 ORDER BY p0.k;", "I为小整数，分数可精确表示", "CEILING同理；固定输入/输出类型");
        rule("P162", "V07", "UPPER", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "主标量实例 / UPPER", "SELECT p0.k AS row_key, UPPER((HEX((COALESCE(SUBSTR(CAST(COALESCE(p0.c,'') AS BLOB),1,32),ZEROBLOB(0)))))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, UPPER(UPPER((HEX((COALESCE(SUBSTR(CAST(COALESCE(p0.c,'') AS BLOB),1,32),ZEROBLOB(0))))))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "HEX只含ASCII字母与数字", "UPPER有对应模板；固定内置实现");
        rule("P163", "O01", "MAX", InjectionKind.SCALAR, SemanticCategory.ARGUMENT_ORDER, false, "主标量实例 / MAX", "SELECT p0.k AS row_key, MAX((COALESCE(CAST(p0.c AS INTEGER)%997,0)),(COALESCE(CAST(p0.c AS INTEGER)%997,0))+1) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, MAX((COALESCE(CAST(p0.c AS INTEGER)%997,0))+1,(COALESCE(CAST(p0.c AS INTEGER)%997,0))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "整数比较、唯一最小值", "MAX同理；排除COLLATE/混合类型");
        rule("P164", "O03", "JSONB_OBJECT", InjectionKind.SCALAR, SemanticCategory.ARGUMENT_ORDER, false, "主标量实例 / JSONB_OBJECT", "SELECT p0.k AS row_key, JSONB_OBJECT('a',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')),'b',(COALESCE(CAST(p0.c AS INTEGER)%997,0))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSONB_OBJECT('a',(SELECT (COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))),'b',(COALESCE(CAST(p0.c AS INTEGER)%997,0))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "名称和值始终保持配对", "键顺序不变，值来源属性需验证；非排列规则");
        rule("P165", "O04", "JSONB_SET", InjectionKind.SCALAR, SemanticCategory.ARGUMENT_ORDER, false, "主标量实例 / JSONB_SET", "SELECT p0.k AS row_key, JSONB_SET('{\"a\":0,\"b\":0}','$.a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'$.b',((1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSONB_SET('{\"a\":0,\"b\":0}','$.b',((1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32))),'$.a',(COALESCE(CAST(p0.c AS INTEGER)%997,0))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "两个已有顶层键且非父子路径", "仍需严格输出及JSONB二进制验证；不同操作分别证明");
        rule("P166", "O05", "JSON_REMOVE", InjectionKind.SCALAR, SemanticCategory.ARGUMENT_ORDER, false, "主标量实例 / JSONB_OBJECT", "SELECT p0.k AS row_key, JSON_REMOVE((JSONB_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',((1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32))),'c',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.a','$.b') AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSON_REMOVE((JSONB_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',((1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32))),'c',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.b','$.a') AS ref0 FROM t AS p0 ORDER BY p0.k;", "独立对象键，无数组下标移动", "TEXT/JSONB严格表示需各自验证");
        rule("P167", "O05", "JSONB_REMOVE", InjectionKind.SCALAR, SemanticCategory.ARGUMENT_ORDER, false, "主标量实例 / JSONB_REMOVE", "SELECT p0.k AS row_key, JSONB_REMOVE((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',((1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32))),'c',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.a','$.b') AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSONB_REMOVE((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',((1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32))),'c',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.b','$.a') AS ref0 FROM t AS p0 ORDER BY p0.k;", "独立对象键，无数组下标移动", "TEXT/JSONB严格表示需各自验证");
        rule("P168", "O06", "JSONB_EXTRACT", InjectionKind.SCALAR, SemanticCategory.ARGUMENT_ORDER, false, "主标量实例 / JSONB_EXTRACT", "SELECT p0.k AS row_key, JSONB_EXTRACT((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.a','$.b') AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSONB_EXTRACT((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),(SELECT '$.a' WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))),'$.b') AS ref0 FROM t AS p0 ORDER BY p0.k;", "路径值与顺序保持", "不交换输出位置；JSONB分开验证");
        rule("P169", "O06", "JSON_EXTRACT", InjectionKind.SCALAR, SemanticCategory.ARGUMENT_ORDER, false, "主标量实例 / JSONB_OBJECT", "SELECT p0.k AS row_key, JSON_EXTRACT((JSONB_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.a','$.b') AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSON_EXTRACT((JSONB_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),(SELECT '$.a' WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))),'$.b') AS ref0 FROM t AS p0 ORDER BY p0.k;", "路径值与顺序保持", "不交换输出位置；JSONB分开验证");
        rule("P170", "J01", "JSONB_INSERT", InjectionKind.SCALAR, SemanticCategory.CONDITIONAL_SELECTION, false, "主标量实例 / JSONB_INSERT", "SELECT p0.k AS row_key, JSONB_INSERT((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.a',(COALESCE(CAST(p0.c AS INTEGER)%997,0))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSONB_INSERT((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.a',((1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "a已存在，INSERT不覆盖", "新值仍需合法安全；非不求值声明");
        rule("P171", "J01", "JSON_INSERT", InjectionKind.SCALAR, SemanticCategory.CONDITIONAL_SELECTION, false, "主标量实例 / JSONB_OBJECT", "SELECT p0.k AS row_key, JSON_INSERT((JSONB_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.a',(COALESCE(CAST(p0.c AS INTEGER)%997,0))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSON_INSERT((JSONB_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.a',((1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "a已存在，INSERT不覆盖", "新值仍需合法安全；非不求值声明");
        rule("P172", "J02", "JSONB_REPLACE", InjectionKind.SCALAR, SemanticCategory.CONDITIONAL_SELECTION, false, "主标量实例 / JSONB_REPLACE", "SELECT p0.k AS row_key, JSONB_REPLACE((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.missing',(COALESCE(CAST(p0.c AS INTEGER)%997,0))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSONB_REPLACE((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.missing',((1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "目标不存在，REPLACE不新增", "多个编辑时按顺序重新证明存在性");
        rule("P173", "J02", "JSON_REPLACE", InjectionKind.SCALAR, SemanticCategory.CONDITIONAL_SELECTION, false, "主标量实例 / JSONB_OBJECT", "SELECT p0.k AS row_key, JSON_REPLACE((JSONB_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.missing',(COALESCE(CAST(p0.c AS INTEGER)%997,0))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSON_REPLACE((JSONB_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.missing',((1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "目标不存在，REPLACE不新增", "多个编辑时按顺序重新证明存在性");
        rule("P174", "J03", "JSON_REMOVE", InjectionKind.SCALAR, SemanticCategory.ARGUMENT_ORDER, false, "主标量实例 / JSONB_OBJECT", "SELECT p0.k AS row_key, JSON_REMOVE((JSONB_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.a') AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSON_REMOVE((JSONB_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.a','$.missing') AS ref0 FROM t AS p0 ORDER BY p0.k;", "追加删除无匹配且无其他编辑副作用", "增加arity及subtype/表示需版本验证");
        rule("P175", "J03", "JSONB_REMOVE", InjectionKind.SCALAR, SemanticCategory.ARGUMENT_ORDER, false, "主标量实例 / JSONB_REMOVE", "SELECT p0.k AS row_key, JSONB_REMOVE((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.a') AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSONB_REMOVE((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.a','$.missing') AS ref0 FROM t AS p0 ORDER BY p0.k;", "追加删除无匹配且无其他编辑副作用", "增加arity及subtype/表示需版本验证");
        rule("P176", "J04", "JSONB_EXTRACT", InjectionKind.SCALAR, SemanticCategory.CONSUMPTION_RANGE, false, "主标量实例 / JSONB_EXTRACT", "SELECT p0.k AS row_key, JSONB_EXTRACT((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.a') AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSONB_EXTRACT((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b','changed')),'$.a') AS ref0 FROM t AS p0 ORDER BY p0.k;", "a的结构和值完全相同", "对象无重复键，所选子树表示相同");
        rule("P177", "J04", "JSON_EXTRACT", InjectionKind.SCALAR, SemanticCategory.CONSUMPTION_RANGE, false, "主标量实例 / JSONB_OBJECT", "SELECT p0.k AS row_key, JSON_EXTRACT((JSONB_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.a') AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSON_EXTRACT((JSONB_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b','changed')),'$.a') AS ref0 FROM t AS p0 ORDER BY p0.k;", "a的结构和值完全相同", "对象无重复键，所选子树表示相同");
        rule("P178", "J05", "JSON_TYPE", InjectionKind.SCALAR, SemanticCategory.CONSUMPTION_RANGE, false, "主标量实例 / JSONB_OBJECT", "SELECT p0.k AS row_key, JSON_TYPE(JSONB_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0))),'$.a') AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSON_TYPE(JSONB_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0))+1),'$.a') AS ref0 FROM t AS p0 ORDER BY p0.k;", "I及I+1始终INTEGER", "不是对未知任意值推断JSON类型");
        rule("P179", "J06", "JSON_ARRAY_LENGTH", InjectionKind.SCALAR, SemanticCategory.CONSUMPTION_RANGE, false, "主标量实例 / JSONB_ARRAY", "SELECT p0.k AS row_key, JSON_ARRAY_LENGTH(JSONB_ARRAY((COALESCE(CAST(p0.c AS INTEGER)%997,0)),(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSON_ARRAY_LENGTH(JSONB_ARRAY(((1+ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%32))),'tail')) AS ref0 FROM t AS p0 ORDER BY p0.k;", "两侧都是两元素数组", "元素表达式合法，不触发额外错误");
        rule("P180", "J07", "JSON_VALID", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE, false, "主标量实例 / JSONB_OBJECT", "SELECT p0.k AS row_key, JSON_VALID((JSONB_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),1) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSON_VALID((JSONB_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0))+1,'b','other')),1) AS ref0 FROM t AS p0 ORDER BY p0.k;", "由JSON_OBJECT构造合法文档", "与V09同一关系；分开统计视图而非独立规则");
        rule("P181", "J08", "JSONB_SET", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "主标量实例 / JSONB_SET", "SELECT p0.k AS row_key, JSONB_SET((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.a',(COALESCE(CAST(p0.c AS INTEGER)%997,0))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSONB_SET((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.a',(SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "普通整数同值、同类型", "JSON值与JSON subtype来源不能混用");
        rule("P182", "J08", "JSON_SET", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "主标量实例 / JSONB_OBJECT", "SELECT p0.k AS row_key, JSON_SET((JSONB_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.a',(COALESCE(CAST(p0.c AS INTEGER)%997,0))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSON_SET((JSONB_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'$.a',(SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "普通整数同值、同类型", "JSON值与JSON subtype来源不能混用");
        rule("P183", "J09", "JSON_PATCH", InjectionKind.SCALAR, SemanticCategory.CONDITIONAL_SELECTION, false, "主标量实例 / JSONB_OBJECT", "SELECT p0.k AS row_key, JSON_PATCH(JSONB_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))),'{\"a\":7}') AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSON_PATCH(JSONB_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0))+1,'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))),'{\"a\":7}') AS ref0 FROM t AS p0 ORDER BY p0.k;", "a最终均被7覆盖，键序相同", "重复键、数组、JSONB表示分别检查");
        rule("P184", "J10", "JSONB_ARRAY", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "主标量实例 / JSONB_ARRAY", "SELECT p0.k AS row_key, JSONB_ARRAY((COALESCE(CAST(p0.c AS INTEGER)%997,0)),(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSONB_ARRAY((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))),(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "普通整数来源同值同类型", "TEXT/BLOB/JSON输入不得统一套用");
        rule("P185", "J11", "JSONB_OBJECT", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "主标量实例 / JSONB_OBJECT", "SELECT p0.k AS row_key, JSONB_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSONB_OBJECT('a',(SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "键序、值解释保持", "避免重复键及已知subtype问题");
        rule("P186", "J12", "JSONB", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "主标量实例 / JSONB", "SELECT p0.k AS row_key, JSONB((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSONB((SELECT (JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "DOC是普通TEXT且同一合法内容", "JSONB/JSON_QUOTE分别证明，不跨函数替换");
        rule("P187", "J12", "JSON", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "主标量实例 / JSONB_OBJECT", "SELECT p0.k AS row_key, JSON((JSONB_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSON((SELECT (JSONB_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "DOC是普通TEXT且同一合法内容", "JSONB/JSON_QUOTE分别证明，不跨函数替换");
        rule("P188", "J13", "JSON_PRETTY", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "主标量实例 / JSONB_OBJECT", "SELECT p0.k AS row_key, JSON_PRETTY((JSONB_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'  ') AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSON_PRETTY((SELECT (JSONB_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))),'  ') AS ref0 FROM t AS p0 ORDER BY p0.k;", "同文档同缩进", "函数/arity可用性；不能改变缩进");
        rule("P189", "B01", "HEX", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "HEX受控来源", "SELECT p0.k,HEX((COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,HEX((SELECT (COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "受控参数同值同类型；CHAR只保留有界整数输入", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P190", "B01", "CHAR", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "CHAR受控来源", "SELECT p0.k,CHAR((COALESCE(CAST(p0.c AS INTEGER)%997,0))) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,CHAR((SELECT (COALESCE(CAST(p0.c AS INTEGER)%997,0)) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "受控参数同值同类型；CHAR只保留有界整数输入", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P191", "B01", "LIKE", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "LIKE模式参数来源", "SELECT p0.k,LIKE('%A%',(HEX((COALESCE(SUBSTR(CAST(COALESCE(p0.c,'') AS BLOB),1,32),ZEROBLOB(0)))))) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,LIKE((SELECT '%A%' WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))),(HEX((COALESCE(SUBSTR(CAST(COALESCE(p0.c,'') AS BLOB),1,32),ZEROBLOB(0)))))) FROM t p0 ORDER BY p0.k;", "合法ASCII模式值与输入完全相同；固定内置实现", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P192", "B01", "GLOB", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "GLOB模式参数来源", "SELECT p0.k,GLOB('*A*',(HEX((COALESCE(SUBSTR(CAST(COALESCE(p0.c,'') AS BLOB),1,32),ZEROBLOB(0)))))) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,GLOB((SELECT '*A*' WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))),(HEX((COALESCE(SUBSTR(CAST(COALESCE(p0.c,'') AS BLOB),1,32),ZEROBLOB(0)))))) FROM t p0 ORDER BY p0.k;", "合法ASCII模式值与输入完全相同；固定内置实现", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P193", "D03", "TIME", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "TIME合法时间来源", "SELECT p0.k,TIME((('2000-02-29 '||PRINTF('%02d:00:00',(ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%24)))))) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,TIME((SELECT (('2000-02-29 '||PRINTF('%02d:00:00',(ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%24))))) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "固定合法时间文本，不改变精度或时间解释", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P194", "D04", "JULIANDAY", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "JULIANDAY合法时间来源", "SELECT p0.k,JULIANDAY((('2000-02-29 '||PRINTF('%02d:00:00',(ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%24)))))) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,JULIANDAY((SELECT (('2000-02-29 '||PRINTF('%02d:00:00',(ABS((COALESCE(CAST(p0.c AS INTEGER)%997,0))%24))))) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "固定合法时间文本，不改变精度或时间解释", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P195", "H02", "UNLIKELY", InjectionKind.SCALAR, SemanticCategory.EXECUTION_HINT, false, "UNLIKELY对应提示", "SELECT p0.k AS row_key, UNLIKELY((COALESCE(CAST(p0.c AS INTEGER)%997,0))) AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, LIKELIHOOD((COALESCE(CAST(p0.c AS INTEGER)%997,0)),0.0625) AS ref0 FROM t AS p0 ORDER BY p0.k;", "内置UNLIKELY定义；概率字面量合法", "仅适用于本案例的具体构造；不得扩展到任意函数、类型或上下文");
        rule("P196", "J12", "JSON_QUOTE", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "JSON_QUOTE普通TEXT来源", "SELECT p0.k,JSON_QUOTE((COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))) FROM t p0 ORDER BY p0.k;", "SELECT p0.k,JSON_QUOTE((SELECT (COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL)))) FROM t p0 ORDER BY p0.k;", "普通TEXT无JSON subtype，值与类型保持", "不推广JSON(...)或CAST(JSON(...) AS TEXT)输入");
        rule("P197", "J12", "JSONB_PATCH", InjectionKind.SCALAR, SemanticCategory.SOURCE_AND_METADATA, false, "JSONB_PATCH相同文档来源", "SELECT p0.k AS row_key, JSONB_PATCH((JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))),'{\"a\":7}') AS ref0 FROM t AS p0 ORDER BY p0.k;", "SELECT p0.k AS row_key, JSONB_PATCH((SELECT (JSON_OBJECT('a',(COALESCE(CAST(p0.c AS INTEGER)%997,0)),'b',(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')))) WHERE ((p0.c IS NULL OR p0.c IS NOT NULL))),'{\"a\":7}') AS ref0 FROM t AS p0 ORDER BY p0.k;", "文档内容及补丁完全相同，只变普通文档来源", "与禁用的J09 JSONB覆盖前值变化不同；保持实际输入不变");
        rule("P198", "W08", "GROUP_CONCAT", InjectionKind.WINDOW, SemanticCategory.GROUP_AND_WINDOW, true,
                "bounded moving frame versus ordered ordinary aggregate",
                "SELECT p0.k,GROUP_CONCAT(CAST(p0.c AS TEXT),'-') OVER (ORDER BY p0.k ROWS BETWEEN CURRENT ROW AND 1 FOLLOWING) AS ref0 FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,(SELECT GROUP_CONCAT(CAST(s.c AS TEXT),'-' ORDER BY s.k) FROM t s WHERE s.k BETWEEN p0.k AND p0.k+1) AS ref0 FROM t p0 ORDER BY p0.k;",
                "Engine builds contiguous unique row positions and exactly reconstructs ROWS bounds and input order.",
                "Only GROUP_CONCAT; <=12 rows; bounded text; not a rule for arbitrary RANGE/GROUPS/EXCLUDE.");
        parameterRule("P199", "H01", "HEX", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE,
                false, true, Collections.singleton("UNHEX"),
                "SELECT HEX(X'00FF41')=HEX(UNHEX(HEX(X'00FF41'))) AND typeof(HEX(UNHEX(HEX(X'00FF41'))))='text'",
                "HEX字节编码回环",
                "SELECT p0.k,HEX((COALESCE(SUBSTR(CAST(COALESCE(p0.c,'') AS BLOB),1,32),ZEROBLOB(0)))) AS ref0 FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,HEX(UNHEX(HEX((COALESCE(SUBSTR(CAST(COALESCE(p0.c,'') AS BLOB),1,32),ZEROBLOB(0)))))) AS ref0 FROM t p0 ORDER BY p0.k;",
                "内层HEX生成合法偶数位编码，UNHEX恢复完全相同的字节，外层函数仍为HEX",
                "UNHEX必须可用且探测通过；参数必须确定并只求值一次；输入保持有界");
        parameterRule("P200", "H02", "HEX", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE,
                false, true, Collections.emptySet(),
                "SELECT HEX(255)=HEX(CAST(255 AS TEXT)) AND HEX(-0.0)=HEX(CAST(-0.0 AS TEXT))",
                "HEX数值参数文本化",
                "SELECT p0.k,HEX((COALESCE(CAST(p0.c AS INTEGER)%997,0))) AS ref0 FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,HEX(CAST((COALESCE(CAST(p0.c AS INTEGER)%997,0)) AS TEXT)) AS ref0 FROM t p0 ORDER BY p0.k;",
                "HEX对数值先使用SQLite自身的UTF-8文本表示；显式CAST由同一连接执行",
                "仅受控INTEGER模板；REAL需独立覆盖负零、指数格式和边界探测");
        parameterRule("P201", "T02", "TYPEOF", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE,
                false, true, Collections.emptySet(), null, "TYPEOF同存储类别",
                "SELECT p0.k,TYPEOF((COALESCE(CAST(p0.c AS INTEGER)%997,0))) AS ref0 FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,TYPEOF(((COALESCE(CAST(p0.c AS INTEGER)%997,0))+1)) AS ref0 FROM t p0 ORDER BY p0.k;",
                "两个受控表达式始终是SQLite INTEGER，TYPEOF只观察存储类别而不观察数值",
                "不得跨存储类别；整数构造必须有界且不能被上下文亲和性改写");
        parameterRule("P202", "C13", "QUOTE", InjectionKind.SCALAR, SemanticCategory.CONSUMPTION_RANGE,
                false, true, Collections.emptySet(),
                "SELECT QUOTE('pst'||char(0)||'a')=QUOTE('pst'||char(0)||'b')",
                "QUOTE忽略TEXT首个NUL后的内容",
                "SELECT p0.k,QUOTE('pst'||CHAR(0)||(COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),''))) AS ref0 FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,QUOTE('pst'||CHAR(0)||HEX((COALESCE(SUBSTR(CAST(COALESCE(p0.c,'') AS BLOB),1,32),ZEROBLOB(0))))) AS ref0 FROM t p0 ORDER BY p0.k;",
                "SQLite QUOTE对TEXT只表示首个NUL之前的内容，两侧共同前缀完全相同",
                "仅TEXT输入；不得推广到BLOB；尾部表达式仍须安全可求值");
        parameterRule("P203", "V11", "ZEROBLOB", InjectionKind.SCALAR, SemanticCategory.VALUE_EQUIVALENCE,
                false, true, Collections.emptySet(),
                "SELECT HEX(ZEROBLOB(2))=HEX(ZEROBLOB(2.75)) AND length(ZEROBLOB(0))=0",
                "ZEROBLOB长度整数强制转换",
                "SELECT p0.k,ZEROBLOB((ABS(COALESCE(CAST(p0.c AS INTEGER),0)%32))) AS ref0 FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,ZEROBLOB((ABS(COALESCE(CAST(p0.c AS INTEGER),0)%32))+0.75) AS ref0 FROM t p0 ORDER BY p0.k;",
                "N与N+0.75经SQLite整数转换得到相同的0至31字节长度",
                "仅非负有界整数N；必须探测REAL到长度的转换；禁止溢出和负长度推广");
        parameterRule("P204", "N08", "CHAR", InjectionKind.SCALAR, SemanticCategory.NULL_BEHAVIOR,
                false, true, Collections.emptySet(),
                "SELECT HEX(CHAR(NULL))=HEX(CHAR(0)) AND typeof(CHAR(NULL))='text'",
                "CHAR的NULL参数按码点0解释",
                "SELECT p0.k,CHAR((CASE WHEN p0.c IS NULL THEN NULL ELSE COALESCE(CAST(p0.c AS INTEGER)%1114112,0) END)) AS ref0 FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,CHAR(COALESCE((CASE WHEN p0.c IS NULL THEN NULL ELSE COALESCE(CAST(p0.c AS INTEGER)%1114112,0) END),0)) AS ref0 FROM t p0 ORDER BY p0.k;",
                "探测通过时CHAR(NULL)与CHAR(0)产生相同NUL字节；非NULL行参数保持相同",
                "属于实现语义；必须逐连接探测；结果按TEXT类型和原始字节严格比较");
        parameterRule("P205","M02","ACOS",InjectionKind.SCALAR,SemanticCategory.VALUE_EQUIVALENCE,
                false,true,Collections.emptySet(),"SELECT ACOS(2.0) IS NULL AND ACOS(3.0) IS NULL",
                "ACOS域外参数","SELECT p0.k,ACOS(2.0) FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,ACOS(2.0+1+ABS(COALESCE(CAST(p0.c AS INTEGER),0)%32)) FROM t p0 ORDER BY p0.k;",
                "所有受控参数均大于1并返回NULL","仅域外有限输入；逐连接探测");
        parameterRule("P206","M02","ACOSH",InjectionKind.SCALAR,SemanticCategory.VALUE_EQUIVALENCE,
                false,true,Collections.emptySet(),"SELECT ACOSH(0.5) IS NULL AND ACOSH(0.0) IS NULL",
                "ACOSH域外参数","SELECT p0.k,ACOSH(0.5) FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,ACOSH(0.25/(1+ABS(COALESCE(CAST(p0.c AS INTEGER),0)%8))) FROM t p0 ORDER BY p0.k;",
                "所有受控参数小于1并返回NULL","仅有限域外输入");
        parameterRule("P207","M02","ASIN",InjectionKind.SCALAR,SemanticCategory.VALUE_EQUIVALENCE,
                false,true,Collections.emptySet(),"SELECT ASIN(2.0) IS NULL AND ASIN(3.0) IS NULL",
                "ASIN域外参数","SELECT p0.k,ASIN(2.0) FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,ASIN(2.0+ABS(COALESCE(CAST(p0.c AS INTEGER),0)%32)) FROM t p0 ORDER BY p0.k;",
                "所有受控参数大于1并返回NULL","不使用外部取负补偿");
        parameterRule("P208","M02","ATANH",InjectionKind.SCALAR,SemanticCategory.VALUE_EQUIVALENCE,
                false,true,Collections.emptySet(),"SELECT ATANH(2.0) IS NULL AND ATANH(3.0) IS NULL",
                "ATANH域外参数","SELECT p0.k,ATANH(2.0) FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,ATANH(2.0+ABS(COALESCE(CAST(p0.c AS INTEGER),0)%32)) FROM t p0 ORDER BY p0.k;",
                "所有受控参数大于1并返回NULL","仅有限域外输入");
        parameterRule("P209","M01","COS",InjectionKind.SCALAR,SemanticCategory.VALUE_EQUIVALENCE,
                false,true,Collections.emptySet(),"SELECT COS(0.75)=COS(-0.75)","COS偶函数参数",
                "SELECT p0.k,COS((COALESCE(CAST(p0.c AS INTEGER)%64,0))/8.0) FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,COS(-((COALESCE(CAST(p0.c AS INTEGER)%64,0))/8.0)) FROM t p0 ORDER BY p0.k;",
                "有限受控参数取负，COS为偶函数","平台数学库探测后启用");
        parameterRule("P210","M01","COSH",InjectionKind.SCALAR,SemanticCategory.VALUE_EQUIVALENCE,
                false,true,Collections.emptySet(),"SELECT COSH(0.75)=COSH(-0.75)","COSH偶函数参数",
                "SELECT p0.k,COSH((COALESCE(CAST(p0.c AS INTEGER)%32,0))/8.0) FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,COSH(-((COALESCE(CAST(p0.c AS INTEGER)%32,0))/8.0)) FROM t p0 ORDER BY p0.k;",
                "有界有限参数取负，COSH为偶函数","排除溢出边界");
        parameterRule("P211","M02","LN",InjectionKind.SCALAR,SemanticCategory.VALUE_EQUIVALENCE,false,true,
                Collections.emptySet(),"SELECT LN(-1.0) IS NULL AND LN(-2.0) IS NULL","LN非法定义域",
                "SELECT p0.k,LN(-1.0) FROM t p0 ORDER BY p0.k;","SELECT p0.k,LN(-1.0-ABS(COALESCE(CAST(p0.c AS INTEGER),0)%32)) FROM t p0 ORDER BY p0.k;",
                "非正有限输入返回NULL","不使用近似恒等式");
        parameterRule("P212","M02","LOG10",InjectionKind.SCALAR,SemanticCategory.VALUE_EQUIVALENCE,false,true,
                Collections.emptySet(),"SELECT LOG10(-1.0) IS NULL AND LOG10(-2.0) IS NULL","LOG10非法定义域",
                "SELECT p0.k,LOG10(-1.0) FROM t p0 ORDER BY p0.k;","SELECT p0.k,LOG10(-1.0-ABS(COALESCE(CAST(p0.c AS INTEGER),0)%32)) FROM t p0 ORDER BY p0.k;",
                "非正有限输入返回NULL","不使用换底公式");
        parameterRule("P213","M02","LOG2",InjectionKind.SCALAR,SemanticCategory.VALUE_EQUIVALENCE,false,true,
                Collections.emptySet(),"SELECT LOG2(-1.0) IS NULL AND LOG2(-2.0) IS NULL","LOG2非法定义域",
                "SELECT p0.k,LOG2(-1.0) FROM t p0 ORDER BY p0.k;","SELECT p0.k,LOG2(-1.0-ABS(COALESCE(CAST(p0.c AS INTEGER),0)%32)) FROM t p0 ORDER BY p0.k;",
                "非正有限输入返回NULL","不使用换底公式");
        parameterRule("P214","M02","LOG",InjectionKind.SCALAR,SemanticCategory.VALUE_EQUIVALENCE,false,true,
                Collections.emptySet(),"SELECT LOG(-1.0) IS NULL AND LOG(-2.0) IS NULL","LOG非法定义域",
                "SELECT p0.k,LOG(-1.0) FROM t p0 ORDER BY p0.k;","SELECT p0.k,LOG(-1.0-ABS(COALESCE(CAST(p0.c AS INTEGER),0)%32)) FROM t p0 ORDER BY p0.k;",
                "一参数LOG的非正有限输入返回NULL","二参数签名单独处理");
        parameterRule("P215","M02","SQRT",InjectionKind.SCALAR,SemanticCategory.VALUE_EQUIVALENCE,false,true,
                Collections.emptySet(),"SELECT SQRT(-1.0) IS NULL AND SQRT(-2.0) IS NULL","SQRT非法定义域",
                "SELECT p0.k,SQRT(-1.0) FROM t p0 ORDER BY p0.k;","SELECT p0.k,SQRT(-1.0-ABS(COALESCE(CAST(p0.c AS INTEGER),0)%32)) FROM t p0 ORDER BY p0.k;",
                "负有限输入返回NULL","不使用平方逆变换");
        parameterRule("P216","M04","MOD",InjectionKind.SCALAR,SemanticCategory.VALUE_EQUIVALENCE,false,true,
                Collections.emptySet(),"SELECT MOD(17,5)=MOD(17,-5)","MOD除数符号无关",
                "SELECT p0.k,MOD((COALESCE(CAST(p0.c AS INTEGER)%997,0)),5) FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,MOD((COALESCE(CAST(p0.c AS INTEGER)%997,0)),-5) FROM t p0 ORDER BY p0.k;",
                "非零整数除数取反不改变余数","零除数、混合类型单独处理");
        parameterRule("P217","M05","POW",InjectionKind.SCALAR,SemanticCategory.VALUE_EQUIVALENCE,false,true,
                Collections.emptySet(),"SELECT POW(2.0,0)=POW(3.0,0)","POW零指数",
                "SELECT p0.k,POW(1.0+ABS(COALESCE(CAST(p0.c AS INTEGER),0)%32),0) FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,POW(2.0+ABS(COALESCE(CAST(p0.c AS INTEGER),0)%32),0) FROM t p0 ORDER BY p0.k;",
                "正有限底数的零次幂均为1","排除异常底数");
        parameterRule("P218","M05","POWER",InjectionKind.SCALAR,SemanticCategory.VALUE_EQUIVALENCE,false,true,
                Collections.emptySet(),"SELECT POWER(2.0,0)=POWER(3.0,0)","POWER零指数",
                "SELECT p0.k,POWER(1.0+ABS(COALESCE(CAST(p0.c AS INTEGER),0)%32),0) FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,POWER(2.0+ABS(COALESCE(CAST(p0.c AS INTEGER),0)%32),0) FROM t p0 ORDER BY p0.k;",
                "正有限底数的零次幂均为1","不以POW别名替换");
        parameterRule("P219","M06","ATAN2",InjectionKind.SCALAR,SemanticCategory.VALUE_EQUIVALENCE,false,true,
                Collections.emptySet(),"SELECT ATAN2(3.0,4.0)=ATAN2(6.0,8.0)","ATAN2共同正缩放",
                "SELECT p0.k,ATAN2(1.0+ABS(COALESCE(CAST(p0.c AS INTEGER),0)%16),2.0) FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,ATAN2(2.0*(1.0+ABS(COALESCE(CAST(p0.c AS INTEGER),0)%16)),4.0) FROM t p0 ORDER BY p0.k;",
                "两个有限参数共同乘精确正因子2，象限与比值保持","排除零向量、溢出和下溢");
        parameterRule("P220","T03","LIKE",InjectionKind.SCALAR,SemanticCategory.CONSUMPTION_RANGE,false,true,
                Collections.emptySet(),"SELECT LIKE('%A%','xA')=LIKE('%%A%%','xA')","LIKE连续通配符归一化",
                "SELECT p0.k,LIKE('%A%',UPPER(HEX(COALESCE(p0.c,'')))) FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,LIKE('%%A%%',UPPER(HEX(COALESCE(p0.c,'')))) FROM t p0 ORDER BY p0.k;",
                "连续%与单个%匹配语言相同","无ESCAPE和字符类扩展");
        parameterRule("P221","T03","GLOB",InjectionKind.SCALAR,SemanticCategory.CONSUMPTION_RANGE,false,true,
                Collections.emptySet(),"SELECT GLOB('*A*','xA')=GLOB('**A**','xA')","GLOB连续通配符归一化",
                "SELECT p0.k,GLOB('*A*',UPPER(HEX(COALESCE(p0.c,'')))) FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,GLOB('**A**',UPPER(HEX(COALESCE(p0.c,'')))) FROM t p0 ORDER BY p0.k;",
                "连续*与单个*匹配语言相同","排除字符类和动态不可证模式");
        parameterRule("P222","D07","DATETIME",InjectionKind.SCALAR,SemanticCategory.VALUE_EQUIVALENCE,false,true,
                Collections.emptySet(),"SELECT DATETIME('2000-01-02 03:04:05')=DATETIME('2000-01-02 03:04:05','+0 days')","DATETIME零修饰符",
                "SELECT p0.k,DATETIME('2000-01-02 03:04:05') FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,DATETIME('2000-01-02 03:04:05','+0 days') FROM t p0 ORDER BY p0.k;","合法时间的零日修饰不改变结果","排除now/localtime");
        parameterRule("P223","D07","JULIANDAY",InjectionKind.SCALAR,SemanticCategory.VALUE_EQUIVALENCE,false,true,
                Collections.emptySet(),"SELECT JULIANDAY('2000-01-02 03:04:05')=JULIANDAY('2000-01-02 03:04:05','+0 days')","JULIANDAY零修饰符",
                "SELECT p0.k,JULIANDAY('2000-01-02 03:04:05') FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,JULIANDAY('2000-01-02 03:04:05','+0 days') FROM t p0 ORDER BY p0.k;","同一时间点且REAL结果严格相同","逐连接探测精度");
        parameterRule("P224","D08","TIME",InjectionKind.SCALAR,SemanticCategory.CONSUMPTION_RANGE,false,true,
                Collections.emptySet(),"SELECT TIME('2000-01-01 12:34:56')=TIME('2001-02-03 12:34:56')","TIME忽略日期分量",
                "SELECT p0.k,TIME('2000-01-01 12:34:56') FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,TIME('2001-02-03 12:34:56') FROM t p0 ORDER BY p0.k;","受控输入时间分量相同","无时区修饰");
        parameterRule("P225","D07","UNIXEPOCH",InjectionKind.SCALAR,SemanticCategory.VALUE_EQUIVALENCE,false,true,
                Collections.emptySet(),"SELECT UNIXEPOCH('2000-01-02 03:04:05')=UNIXEPOCH('2000-01-02 03:04:05','+0 seconds')","UNIXEPOCH零修饰符",
                "SELECT p0.k,UNIXEPOCH('2000-01-02 03:04:05') FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,UNIXEPOCH('2000-01-02 03:04:05','+0 seconds') FROM t p0 ORDER BY p0.k;","零秒修饰不改变时间点和返回类型","排除subsec差异");
        parameterRule("P226","D09","TIMEDIFF",InjectionKind.SCALAR,SemanticCategory.VALUE_EQUIVALENCE,false,true,
                Collections.emptySet(),"SELECT TIMEDIFF('2000-01-10','2000-01-02')=TIMEDIFF('2000-01-11','2000-01-03')","TIMEDIFF共同日平移",
                "SELECT p0.k,TIMEDIFF('2000-01-10','2000-01-02') FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,TIMEDIFF('2000-01-11','2000-01-03') FROM t p0 ORDER BY p0.k;","两个受控日期共同平移一天","避开月末、闰日和时区");
        parameterRule("P227","A01","SUM",InjectionKind.AGGREGATE,SemanticCategory.GROUP_AND_WINDOW,true,true,
                Collections.emptySet(),"WITH v(x) AS (VALUES(10),(20)) SELECT SUM(x)=30 FROM v","SUM补偿参数对",
                "SELECT p0.k AS g,SUM(CASE q.k WHEN 1 THEN 10 ELSE 20 END) FROM t p0 CROSS JOIN (SELECT 1 k UNION ALL SELECT 2) q GROUP BY p0.k ORDER BY g;",
                "SELECT p0.k AS g,SUM(CASE q.k WHEN 1 THEN 11 ELSE 19 END) FROM t p0 CROSS JOIN (SELECT 1 k UNION ALL SELECT 2) q GROUP BY p0.k ORDER BY g;","受控小整数一增一减，总和与类型保持","禁止溢出");
        parameterRule("P228","A01","TOTAL",InjectionKind.AGGREGATE,SemanticCategory.GROUP_AND_WINDOW,true,true,
                Collections.emptySet(),"WITH v(x) AS (VALUES(10),(20)) SELECT TOTAL(x)=30.0 FROM v","TOTAL补偿参数对",
                "SELECT p0.k AS g,TOTAL(CASE q.k WHEN 1 THEN 10 ELSE 20 END) FROM t p0 CROSS JOIN (SELECT 1 k UNION ALL SELECT 2) q GROUP BY p0.k ORDER BY g;",
                "SELECT p0.k AS g,TOTAL(CASE q.k WHEN 1 THEN 11 ELSE 19 END) FROM t p0 CROSS JOIN (SELECT 1 k UNION ALL SELECT 2) q GROUP BY p0.k ORDER BY g;","相同顺序的受控小整数具有相同REAL总和","空组单独处理");
        parameterRule("P229","A01","AVG",InjectionKind.AGGREGATE,SemanticCategory.GROUP_AND_WINDOW,true,true,
                Collections.emptySet(),"WITH v(x) AS (VALUES(10),(20)) SELECT AVG(x)=15.0 FROM v","AVG补偿参数对",
                "SELECT p0.k AS g,AVG(CASE q.k WHEN 1 THEN 10 ELSE 20 END) FROM t p0 CROSS JOIN (SELECT 1 k UNION ALL SELECT 2) q GROUP BY p0.k ORDER BY g;",
                "SELECT p0.k AS g,AVG(CASE q.k WHEN 1 THEN 11 ELSE 19 END) FROM t p0 CROSS JOIN (SELECT 1 k UNION ALL SELECT 2) q GROUP BY p0.k ORDER BY g;","非NULL计数和精确总和均保持","NULL行与浮点路径另证");
        parameterRule("P230","J14","JSON",InjectionKind.SCALAR,SemanticCategory.SOURCE_AND_METADATA,false,true,
                Collections.emptySet(),"SELECT JSON('{\"a\":1}')=JSON('  { \"a\" : 1 }  ')","JSON输入空白归一化",
                "SELECT p0.k,JSON(JSON_OBJECT('v',COALESCE(CAST(p0.c AS TEXT),'null'))) FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,JSON('  '||JSON_OBJECT('v',COALESCE(CAST(p0.c AS TEXT),'null'))||'  ') FROM t p0 ORDER BY p0.k;",
                "合法JSON文档仅增加文档外空白，JSON输出规范TEXT保持","严格比较TEXT、存储类型和JSON subtype；只接受合法JSON");
        parameterRule("P231","J14","JSONB",InjectionKind.SCALAR,SemanticCategory.SOURCE_AND_METADATA,false,true,
                Collections.emptySet(),"SELECT HEX(JSONB('{\"a\":1}'))=HEX(JSONB('  { \"a\" : 1 }  '))","JSONB输入空白归一化",
                "SELECT p0.k,JSONB(JSON_OBJECT('v',COALESCE(CAST(p0.c AS TEXT),'null'))) FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,JSONB('  '||JSON_OBJECT('v',COALESCE(CAST(p0.c AS TEXT),'null'))||'  ') FROM t p0 ORDER BY p0.k;",
                "探测确认同一合法文档的JSONB字节表示一致","实现语义；必须按连接探测并按BLOB原始字节比较");
        parameterRule("P232","J15","JSON_ARRAY",InjectionKind.SCALAR,SemanticCategory.SOURCE_AND_METADATA,false,true,
                Collections.singleton("JSONB"),"SELECT JSON_ARRAY(JSON('{\"a\":1}'))=JSON_ARRAY(JSONB('{\"a\":1}'))","JSON_ARRAY的JSON/JSONB值参数等价",
                "SELECT p0.k,JSON_ARRAY(JSON(JSON_OBJECT('v',COALESCE(CAST(p0.c AS TEXT),'null')))) FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,JSON_ARRAY(JSONB(JSON_OBJECT('v',COALESCE(CAST(p0.c AS TEXT),'null')))) FROM t p0 ORDER BY p0.k;",
                "外层JSON_ARRAY把两种带JSON语义的等值参数嵌入为同一元素","不得把普通TEXT当成JSON subtype；保持元素位置");
        parameterRule("P233","J15","JSONB_ARRAY",InjectionKind.SCALAR,SemanticCategory.SOURCE_AND_METADATA,false,true,
                new java.util.LinkedHashSet<>(Arrays.asList("JSON","JSONB")),"SELECT HEX(JSONB_ARRAY(JSON('{\"a\":1}')))=HEX(JSONB_ARRAY(JSONB('{\"a\":1}')))","JSONB_ARRAY的JSON/JSONB值参数等价",
                "SELECT p0.k,JSONB_ARRAY(JSON(JSON_OBJECT('v',COALESCE(CAST(p0.c AS TEXT),'null')))) FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,JSONB_ARRAY(JSONB(JSON_OBJECT('v',COALESCE(CAST(p0.c AS TEXT),'null')))) FROM t p0 ORDER BY p0.k;",
                "探测确认两种JSON语义参数形成相同JSONB数组字节","实现语义；逐连接探测并保持元素位置");
        parameterRule("P234","J16","JSON_OBJECT",InjectionKind.SCALAR,SemanticCategory.SOURCE_AND_METADATA,false,true,
                Collections.singleton("JSONB"),"SELECT JSON_OBJECT('k',JSON('{\"a\":1}'))=JSON_OBJECT('k',JSONB('{\"a\":1}'))","JSON_OBJECT值参数的JSON/JSONB等价",
                "SELECT p0.k,JSON_OBJECT('k',JSON(JSON_OBJECT('v',COALESCE(CAST(p0.c AS TEXT),'null')))) FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,JSON_OBJECT('k',JSONB(JSON_OBJECT('v',COALESCE(CAST(p0.c AS TEXT),'null')))) FROM t p0 ORDER BY p0.k;",
                "键、位置和文档值保持，外层对象解释两种JSON参数为同一子对象","唯一固定键；禁止键值错位和普通TEXT替代");
        parameterRule("P235","J16","JSONB_OBJECT",InjectionKind.SCALAR,SemanticCategory.SOURCE_AND_METADATA,false,true,
                new java.util.LinkedHashSet<>(Arrays.asList("JSON","JSONB")),"SELECT HEX(JSONB_OBJECT('k',JSON('{\"a\":1}')))=HEX(JSONB_OBJECT('k',JSONB('{\"a\":1}')))","JSONB_OBJECT值参数的JSON/JSONB等价",
                "SELECT p0.k,JSONB_OBJECT('k',JSON(JSON_OBJECT('v',COALESCE(CAST(p0.c AS TEXT),'null')))) FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,JSONB_OBJECT('k',JSONB(JSON_OBJECT('v',COALESCE(CAST(p0.c AS TEXT),'null')))) FROM t p0 ORDER BY p0.k;",
                "探测确认键值配对不变时JSONB对象字节相同","实现语义；禁止重复键并逐连接探测");
        parameterRule("P236","G09","JSON_GROUP_ARRAY",InjectionKind.AGGREGATE,SemanticCategory.GROUP_AND_WINDOW,true,true,
                Collections.singleton("JSONB"),"WITH v(x) AS (VALUES('{\"a\":1}')) SELECT JSON_GROUP_ARRAY(JSON(x))=JSON_GROUP_ARRAY(JSONB(x)) FROM v","JSON_GROUP_ARRAY的JSON/JSONB聚合值等价",
                "SELECT p0.k AS g,JSON_GROUP_ARRAY(JSON(JSON_OBJECT('v',COALESCE(CAST(p0.c AS TEXT),'null'))) ORDER BY q.k) FROM t p0 CROSS JOIN (SELECT 1 k) q GROUP BY p0.k ORDER BY g;",
                "SELECT p0.k AS g,JSON_GROUP_ARRAY(JSONB(JSON_OBJECT('v',COALESCE(CAST(p0.c AS TEXT),'null'))) ORDER BY q.k) FROM t p0 CROSS JOIN (SELECT 1 k) q GROUP BY p0.k ORDER BY g;",
                "每组行数、顺序和等值JSON参数保持","ORDER BY必须保持；能力探测确认subtype聚合表示");
        parameterRule("P237","G09","JSONB_GROUP_ARRAY",InjectionKind.AGGREGATE,SemanticCategory.GROUP_AND_WINDOW,true,true,
                new java.util.LinkedHashSet<>(Arrays.asList("JSON","JSONB")),"WITH v(x) AS (VALUES('{\"a\":1}')) SELECT HEX(JSONB_GROUP_ARRAY(JSON(x)))=HEX(JSONB_GROUP_ARRAY(JSONB(x))) FROM v","JSONB_GROUP_ARRAY的JSON/JSONB聚合值等价",
                "SELECT p0.k AS g,JSONB_GROUP_ARRAY(JSON(JSON_OBJECT('v',COALESCE(CAST(p0.c AS TEXT),'null'))) ORDER BY q.k) FROM t p0 CROSS JOIN (SELECT 1 k) q GROUP BY p0.k ORDER BY g;",
                "SELECT p0.k AS g,JSONB_GROUP_ARRAY(JSONB(JSON_OBJECT('v',COALESCE(CAST(p0.c AS TEXT),'null'))) ORDER BY q.k) FROM t p0 CROSS JOIN (SELECT 1 k) q GROUP BY p0.k ORDER BY g;",
                "探测确认有序等值JSON参数产生相同JSONB聚合字节","实现语义；保持行序行数并按BLOB比较");
        parameterRule("P238","G10","JSON_GROUP_OBJECT",InjectionKind.AGGREGATE,SemanticCategory.GROUP_AND_WINDOW,true,true,
                Collections.singleton("JSONB"),"WITH v(k,x) AS (VALUES('k','{\"a\":1}')) SELECT JSON_GROUP_OBJECT(k,JSON(x))=JSON_GROUP_OBJECT(k,JSONB(x)) FROM v","JSON_GROUP_OBJECT值参数的JSON/JSONB等价",
                "SELECT p0.k AS g,JSON_GROUP_OBJECT('k',JSON(JSON_OBJECT('v',COALESCE(CAST(p0.c AS TEXT),'null'))) ORDER BY q.k) FROM t p0 CROSS JOIN (SELECT 1 k) q GROUP BY p0.k ORDER BY g;",
                "SELECT p0.k AS g,JSON_GROUP_OBJECT('k',JSONB(JSON_OBJECT('v',COALESCE(CAST(p0.c AS TEXT),'null'))) ORDER BY q.k) FROM t p0 CROSS JOIN (SELECT 1 k) q GROUP BY p0.k ORDER BY g;",
                "唯一键、顺序和等值JSON值保持","禁止重复键；键值配对和ORDER BY必须保持");
        parameterRule("P239","G10","JSONB_GROUP_OBJECT",InjectionKind.AGGREGATE,SemanticCategory.GROUP_AND_WINDOW,true,true,
                new java.util.LinkedHashSet<>(Arrays.asList("JSON","JSONB")),"WITH v(k,x) AS (VALUES('k','{\"a\":1}')) SELECT HEX(JSONB_GROUP_OBJECT(k,JSON(x)))=HEX(JSONB_GROUP_OBJECT(k,JSONB(x))) FROM v","JSONB_GROUP_OBJECT值参数的JSON/JSONB等价",
                "SELECT p0.k AS g,JSONB_GROUP_OBJECT('k',JSON(JSON_OBJECT('v',COALESCE(CAST(p0.c AS TEXT),'null'))) ORDER BY q.k) FROM t p0 CROSS JOIN (SELECT 1 k) q GROUP BY p0.k ORDER BY g;",
                "SELECT p0.k AS g,JSONB_GROUP_OBJECT('k',JSONB(JSON_OBJECT('v',COALESCE(CAST(p0.c AS TEXT),'null'))) ORDER BY q.k) FROM t p0 CROSS JOIN (SELECT 1 k) q GROUP BY p0.k ORDER BY g;",
                "探测确认唯一键和等值JSON值产生相同JSONB对象字节","实现语义；禁止重复键并保持有序输入");
        parameterRule("P240","J17","JSON_PRETTY",InjectionKind.SCALAR,SemanticCategory.SOURCE_AND_METADATA,false,true,
                Collections.emptySet(),"SELECT JSON_PRETTY('{\"a\":1}')=JSON_PRETTY('  { \"a\" : 1 }  ')","JSON_PRETTY忽略输入文档空白",
                "SELECT p0.k,JSON_PRETTY(JSON_OBJECT('v',COALESCE(CAST(p0.c AS TEXT),'null'))) FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,JSON_PRETTY('  '||JSON_OBJECT('v',COALESCE(CAST(p0.c AS TEXT),'null'))||'  ') FROM t p0 ORDER BY p0.k;",
                "合法文档语义相同且使用相同默认缩进，漂亮打印结果一致","缩进参数不得变化；仅合法JSON");
        parameterRule("P241","J18","JSON_QUOTE",InjectionKind.SCALAR,SemanticCategory.SOURCE_AND_METADATA,false,true,
                Collections.singleton("JSONB"),"SELECT JSON_QUOTE(JSON('{\"a\":1}'))=JSON_QUOTE(JSONB('{\"a\":1}'))","JSON_QUOTE的JSON/JSONB参数等价",
                "SELECT p0.k,JSON_QUOTE(JSON(JSON_OBJECT('v',COALESCE(CAST(p0.c AS TEXT),'null')))) FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,JSON_QUOTE(JSONB(JSON_OBJECT('v',COALESCE(CAST(p0.c AS TEXT),'null')))) FROM t p0 ORDER BY p0.k;",
                "JSON_QUOTE对两种等值JSON语义参数返回相同JSON文本","普通TEXT不适用；必须探测JSONB支持");
        parameterRule("P242","J19","JSONB_PATCH",InjectionKind.SCALAR,SemanticCategory.ARGUMENT_ORDER,false,true,
                Collections.emptySet(),"SELECT HEX(JSONB_PATCH('{\"a\":1,\"b\":2}','{\"a\":7}'))=HEX(JSONB_PATCH('{\"a\":9,\"b\":2}','{\"a\":7}'))","JSONB_PATCH覆盖原字段",
                "SELECT p0.k,JSONB_PATCH(JSON_OBJECT('a',COALESCE(CAST(p0.c AS TEXT),'null'),'b',2),'{\"a\":7}') FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,JSONB_PATCH(JSON_OBJECT('a',HEX(COALESCE(p0.c,'')),'b',2),'{\"a\":7}') FROM t p0 ORDER BY p0.k;",
                "补丁最终覆盖对象字段a，未覆盖字段、键序和补丁保持","实现语义；按BLOB字节探测，禁止父子路径和重复键推广");
        parameterRule("P243","G11","PERCENTILE",InjectionKind.AGGREGATE,SemanticCategory.GROUP_AND_WINDOW,true,true,
                Collections.emptySet(),"WITH v(x) AS (VALUES(0),(10),(20)) SELECT PERCENTILE(x,50)=10 FROM v","PERCENTILE保持中位插值点",
                "SELECT p0.k AS g,PERCENTILE(CASE q.k WHEN 1 THEN 0 WHEN 2 THEN 10 ELSE 20 END,50.0) FROM t p0 CROSS JOIN (SELECT 1 k UNION ALL SELECT 2 UNION ALL SELECT 3) q GROUP BY p0.k ORDER BY g;",
                "SELECT p0.k AS g,PERCENTILE(CASE q.k WHEN 1 THEN -5 WHEN 2 THEN 10 ELSE 25 END,50.0) FROM t p0 CROSS JOIN (SELECT 1 k UNION ALL SELECT 2 UNION ALL SELECT 3) q GROUP BY p0.k ORDER BY g;",
                "有序三点的50百分位均为中点10，行数和P保持","仅受控有限数；需percentile能力探测");
        parameterRule("P244","G11","PERCENTILE_CONT",InjectionKind.AGGREGATE,SemanticCategory.GROUP_AND_WINDOW,true,true,
                Collections.emptySet(),"WITH v(x) AS (VALUES(0),(10),(20)) SELECT PERCENTILE_CONT(x,0.5)=10 FROM v","PERCENTILE_CONT保持中位插值点",
                "SELECT p0.k AS g,PERCENTILE_CONT(CASE q.k WHEN 1 THEN 0 WHEN 2 THEN 10 ELSE 20 END,0.5) FROM t p0 CROSS JOIN (SELECT 1 k UNION ALL SELECT 2 UNION ALL SELECT 3) q GROUP BY p0.k ORDER BY g;",
                "SELECT p0.k AS g,PERCENTILE_CONT(CASE q.k WHEN 1 THEN -5 WHEN 2 THEN 10 ELSE 25 END,0.5) FROM t p0 CROSS JOIN (SELECT 1 k UNION ALL SELECT 2 UNION ALL SELECT 3) q GROUP BY p0.k ORDER BY g;",
                "三点连续中位数均选择中心值10","仅P=0.5受控模板；能力探测后启用");
        parameterRule("P245","G11","PERCENTILE_DISC",InjectionKind.AGGREGATE,SemanticCategory.GROUP_AND_WINDOW,true,true,
                Collections.emptySet(),"WITH v(x) AS (VALUES(0),(10),(20)) SELECT PERCENTILE_DISC(x,0.5)=10 FROM v","PERCENTILE_DISC保持离散选择点",
                "SELECT p0.k AS g,PERCENTILE_DISC(CASE q.k WHEN 1 THEN 0 WHEN 2 THEN 10 ELSE 20 END,0.5) FROM t p0 CROSS JOIN (SELECT 1 k UNION ALL SELECT 2 UNION ALL SELECT 3) q GROUP BY p0.k ORDER BY g;",
                "SELECT p0.k AS g,PERCENTILE_DISC(CASE q.k WHEN 1 THEN -5 WHEN 2 THEN 10 ELSE 25 END,0.5) FROM t p0 CROSS JOIN (SELECT 1 k UNION ALL SELECT 2 UNION ALL SELECT 3) q GROUP BY p0.k ORDER BY g;",
                "排序后离散选择位置和值10保持","仅受控奇数基数；能力探测后启用");
        parameterRule("P246","O07","MIN",InjectionKind.SCALAR,SemanticCategory.ARGUMENT_ORDER,false,true,
                Collections.emptySet(),"SELECT MIN(1,1.0)=1 AND typeof(MIN(1,1.0))='real' AND typeof(MIN(1.0,1))='integer'","标量MIN实参顺序与平局类型",
                "SELECT p0.k,MIN((COALESCE(CAST(p0.c AS INTEGER)%997,0)),((COALESCE(CAST(p0.c AS INTEGER)%997,0)))*1.0) FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,MIN(((COALESCE(CAST(p0.c AS INTEGER)%997,0))*1.0),(COALESCE(CAST(p0.c AS INTEGER)%997,0))) FROM t p0 ORDER BY p0.k;",
                "两参数数值相等，数学最小值不变，仅返回项随实参顺序改变","混合INTEGER/REAL平局时返回项的类型取决于首个达到极值的参数；无COLLATE无聚合");
        parameterRule("P247","O07","MAX",InjectionKind.SCALAR,SemanticCategory.ARGUMENT_ORDER,false,true,
                Collections.emptySet(),"SELECT MAX(1,1.0)=1 AND typeof(MAX(1,1.0))='integer' AND typeof(MAX(1.0,1))='real'","标量MAX实参顺序与平局类型",
                "SELECT p0.k,MAX((COALESCE(CAST(p0.c AS INTEGER)%997,0)),((COALESCE(CAST(p0.c AS INTEGER)%997,0)))*1.0,((COALESCE(CAST(p0.c AS INTEGER)%997,0)))*1.0) FROM t p0 ORDER BY p0.k;",
                "SELECT p0.k,MAX(((COALESCE(CAST(p0.c AS INTEGER)%997,0))*1.0),((COALESCE(CAST(p0.c AS INTEGER)%997,0)))*1.0,(COALESCE(CAST(p0.c AS INTEGER)%997,0))) FROM t p0 ORDER BY p0.k;",
                "三参数数值相等，数学最大值不变，仅首末返回项位置互换","混合INTEGER/REAL平局时返回项的类型取决于顺序；无COLLATE无聚合");
        for (Map<InjectionKind, List<SemanticRule>> byKind : RULE_INDEX.values()) {
            for (Map.Entry<InjectionKind, List<SemanticRule>> entry : byKind.entrySet())
                entry.setValue(Collections.unmodifiableList(entry.getValue()));
        }
    }

}
