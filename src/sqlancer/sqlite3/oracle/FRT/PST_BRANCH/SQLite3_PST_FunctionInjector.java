package sqlancer.sqlite3.oracle.FRT.PST_BRANCH;

import java.util.ArrayList;
import java.util.Collections;
import java.util.concurrent.ThreadLocalRandom;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sqlancer.sqlite3.oracle.FRT.PST_BRANCH.SQLite3_PST_FPSMRegistry.InjectionSpec;

/** Builds a target call in a query context chosen by SelectGenerator. */
public final class SQLite3_PST_FunctionInjector {
    private SQLite3_PST_FunctionInjector() { }
    private static final int INITIAL_SUBQUERY_PERCENT = Math.max(0,Math.min(100,
            Integer.getInteger("pst.sqlite.initialSubqueryPercent",20)));
    private static final int INITIAL_FILTER_PERCENT = Math.max(0,Math.min(100,
            Integer.getInteger("pst.sqlite.initialFilterPercent",25)));
    public static final class InjectionResult {
        public final String sql, injectedFuncName;
        public final List<String> injectedFuncNames;
        public InjectionResult(String sql, String name) {
            this.sql = sql; injectedFuncName = name;
            injectedFuncNames = name == null ? Collections.emptyList() : Collections.singletonList(name);
        }
    }
    /** Preserve the selected source's storage class for value-consuming text functions.
     * JSON, conditional/comparison functions retain their separately proven constructors. */
    public static String resolveTarget(InjectionSpec spec, String template, String column, String key) {
        if (template.equals("{text}") && SQLite3_PST_ParameterFolder.permitsScalarBoundary(spec.name,column)) return column;
        return resolve(template,column,key);
    }
    /** Compatibility entry for a single initial argument; no generic domain normalization. */
    public static String resolveArgument(InjectionSpec spec, int index, String column, String key) {
        SQLite3_PST_FPSMRegistry.ParameterSpec parameter = SQLite3_PST_FPSMRegistry.getModel(spec.name)
                .parameterAt(spec.kind, spec.arity, index);
        return initialArgument(spec, index, parameter, column, key, index == carrierIndex(spec), RegisteredPool.VALUE);
    }
    /** Initial generation only. Rule baselines and equivalence mutation keep their own constructors.
     * Numeric domain failures are legitimate NULL scenarios; do not clamp a selected column.
     * Specialized syntactic domains and allocation sizes are the exceptions, not generic coercions.
     */
    private static final java.util.concurrent.ConcurrentHashMap<String,Long> DEBUG_ARG_SHOWN =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final Pattern BARE_LITERAL = Pattern.compile(
            "(?i)NULL|TRUE|FALSE|[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)"
            + "(?:[eE][+-]?[0-9]+)?|'(?:(?:'')|[^'])*'");
    private static final boolean DEBUG_ARG_BUILD = Boolean.parseBoolean(
            System.getProperty("pst.sqlite.debugArgBuild","false"));

    public static List<String> buildInitialArguments(InjectionSpec spec, String selectedValue,
            List<String> visibleValues, String key) {
        return buildInitialArguments(spec, selectedValue, visibleValues, key, RegisteredPool.VALUE);
    }
    /** Pass the connection-filtered pool in production; no capability probes occur per expression. */
    public static List<String> buildInitialArguments(InjectionSpec spec, String selectedValue,
            List<String> visibleValues, String key, InitialExpressionPool pool) {
        List<String> args = new ArrayList<>();
        int carrier = carrierIndex(spec);
        for (int index = 0; index < spec.arity; index++) {
            SQLite3_PST_FPSMRegistry.ParameterSpec parameter = SQLite3_PST_FPSMRegistry.getModel(spec.name)
                    .parameterAt(spec.kind, spec.arity, index);
            String source = index == carrier ? selectedValue : secondarySource(selectedValue, visibleValues);
            String initialArgument = initialArgument(spec, index, parameter, source, key, index == carrier, pool);
            args.add(initialArgument);
        }
        if (DEBUG_ARG_BUILD && (spec.name.equals("REPLACE") || spec.name.equals("CONCAT_WS") || spec.name.equals("POW") || spec.name.equals("POWER"))) {
            Long shown = DEBUG_ARG_SHOWN.merge(spec.name + "/" + spec.arity, 1L, Long::sum);
            if (shown <= 3) System.out.println("[PST args] " + spec.name + "/" + spec.arity + " " + args);
        }
        addInitialSubquery(spec, args, selectedValue, visibleValues, carrier);
        return args;
    }

    /** At most one one-row/no-FROM subquery; no recursive generation or extra table scan. */
    private static void addInitialSubquery(InjectionSpec spec,List<String> args,String selectedValue,
            List<String> visibleValues,int carrier) {
        if (ThreadLocalRandom.current().nextInt(100)>=INITIAL_SUBQUERY_PERCENT) return;
        List<Integer> eligible=new ArrayList<>();
        for (int index=0;index<args.size();index++) {
            SQLite3_PST_FPSMRegistry.ParameterSpec parameter=SQLite3_PST_FPSMRegistry.getModel(spec.name)
                    .parameterAt(spec.kind,spec.arity,index);
            if (!parameter.allowsInitialSubquery() || args.get(index).length()>384) continue;
            String mask=SQLite3_PST_ParameterFolder.maskSQL(args.get(index));
            if (Pattern.compile("(?i)\\b(?:SELECT|WITH|COLLATE|JSON[A-Z_0-9]*)\\b").matcher(mask).find()) continue;
            eligible.add(index);
        }
        if (eligible.size()>1) eligible.remove(Integer.valueOf(carrier));
        if (eligible.isEmpty()) return;
        int index=eligible.get(ThreadLocalRandom.current().nextInt(eligible.size()));
        SQLite3_PST_FPSMRegistry.ParameterSpec parameter=SQLite3_PST_FPSMRegistry.getModel(spec.name)
                .parameterAt(spec.kind,spec.arity,index);
        String value=args.get(index),source=secondarySource(selectedValue,visibleValues);
        if (parameter.allowsInitialNullResult()
                && ThreadLocalRandom.current().nextInt(100)<INITIAL_FILTER_PERCENT) {
            args.set(index,"(SELECT "+value+" WHERE "+source+" IS "
                    +(ThreadLocalRandom.current().nextBoolean()?"NOT ":"")+"NULL)");
        } else if (ThreadLocalRandom.current().nextBoolean()) {
            args.set(index,"(SELECT "+value+" WHERE ("+source+" IS NULL OR "+source+" IS NOT NULL))");
        } else args.set(index,"(SELECT "+value+")");
    }

    private static String initialArgument(InjectionSpec spec, int index,
            SQLite3_PST_FPSMRegistry.ParameterSpec parameter, String source, String key, boolean carrier, InitialExpressionPool pool) {
        String template = spec.defaults[index];
        // A bare literal default (number, quoted string, NULL/TRUE/FALSE) is the value the
        // registry declared, so it is reproduced verbatim on a non-carrier argument. Rules
        // keyed to an exact literal (zero exponent, empty search string, an ignored separator)
        // otherwise never see that shape, because every non-carrier argument is synthesized.
        if (!carrier && template != null && BARE_LITERAL.matcher(template.trim()).matches())
            return template.trim();
        if (index == 0 && (spec.name.equals("MEDIAN") || spec.name.startsWith("PERCENTILE"))) {
            // These aggregates reject nonnumeric non-NULL inputs rather than coercing them.
            return "CAST(" + source + " AS REAL)";
        }
        switch (parameter.role) {
        case PROBABILITY:
            return choose("0.0", "1.0", Double.toString(ThreadLocalRandom.current().nextDouble()));
        case PERCENTILE:
            // PERCENTILE uses 0..100, CONT/DISC use 0..1. One literal per group.
            return Double.toString(ThreadLocalRandom.current().nextDouble()
                    * (spec.name.equals("PERCENTILE") ? 100.0 : 1.0));
        case POSITION: case BUCKET_COUNT:
            return domainChoice(source,Integer.toString(ThreadLocalRandom.current().nextInt(1,33)),
                    Integer.toString(ThreadLocalRandom.current().nextInt(1,33)));
        case OFFSET:
            return domainChoice(source,Integer.toString(ThreadLocalRandom.current().nextInt(0,17)),
                    Integer.toString(ThreadLocalRandom.current().nextInt(0,17)));
        case START: case LENGTH:
            return ThreadLocalRandom.current().nextInt(100) < 80 ? numericExpression(source, pool)
                    : choose("0", "-1", "1", smallInteger());
        case DEFAULT_VALUE:
            return secondaryValue(source, false, pool);
        case CONDITION:
            return carrier ? source : choose(source, "(" + source + " > " + smallInteger() + ")");
        case PATTERN:
            if (ThreadLocalRandom.current().nextInt(100) < 65) {
                String wildcard = spec.name.equals("GLOB") ? "'*'" : "'%'";
                return choose(textExpression(source, pool), "(" + source + " || " + wildcard + ")",
                        "(" + wildcard + " || " + source + ")");
            }
            return spec.name.equals("GLOB") ? choose("'*'", "'?*'", "'[a-z]*'", randomText())
                    : choose("'%'", "'_%'", "'%a%'", randomText());
        case ESCAPE:
            return domainChoice(source,choose("'!'", "'~'", "'\\'"),choose("'!'", "'~'", "'\\'"));
        case SEPARATOR:
            return ThreadLocalRandom.current().nextInt(100) < 80 ? textExpression(source, pool)
                    : choose("''", "','", "'|'", randomText());
        case JSON_PATH:
            return domainChoice(source,choose("'$.a'", "'$.b'", "'$'", "'$[0]'"),
                    "'$.pst_"+ThreadLocalRandom.current().nextInt(1000000)+"'");
        case FLAGS:
            return domainChoice(source,Integer.toString(ThreadLocalRandom.current().nextInt(1,16)),
                    Integer.toString(ThreadLocalRandom.current().nextInt(1,16)));
        case JSON_DOCUMENT:
            // Malformed-document consumers keep their raw scenarios. Valid-document roles
            // can bind a real column even when the registered capability probe used a literal.
            if (parameter.constraints.contains(SQLite3_PST_FPSMRegistry.ParameterConstraint.VALID_JSON_DOCUMENT)
                    && !template.matches("(?s).*\\{(?:value|text|number|integer|jsondoc|key)\\}.*")) {
                return "('{\"a\":' || JSON_QUOTE(CAST("+source+" AS TEXT)) || ',\"b\":"
                        +smallInteger()+"}')";
            }
            return resolveTarget(spec, template, source, key);
        case JSON_KEY:
            // Nullable arbitrary columns are not valid object labels in every SQLite version.
            if (template.contains("{key}")) return resolve(template, source, key);
            return "CASE WHEN "+source+" IS NULL THEN "+randomText()+" ELSE CAST("+source+" AS TEXT) END";
        case JSON_VALUE:
            if (template.contains("JSON(") || template.contains("JSONB("))
                return resolveTarget(spec, template, source, key);
            if (template.contains("{text}") || template.startsWith("CAST("))
                return "CAST(" + source + " AS TEXT)";
            if (carrier) return source;
            // JSON scalar values cannot consume an arbitrary BLOB returned by e.g. UNHEX.
            if (ThreadLocalRandom.current().nextInt(100) < 85) {
                if (source.length() > 160) return "CAST(" + source + " AS TEXT)";
                return shallowCall(source, ThreadLocalRandom.current().nextBoolean()
                        ? SQLite3_PST_FPSMRegistry.InitialResultKind.TEXT
                        : SQLite3_PST_FPSMRegistry.InitialResultKind.NUMBER, pool);
            }
            return choose("NULL", smallInteger(), randomText());
        case FORMAT: case TIME_VALUE: case MODIFIER:
            // Preserve the registered format/conversion pairing and deterministic date domain.
            return resolveTarget(spec, template, source, key);
        default:
            break;
        }
        if (spec.name.equals("ZEROBLOB")) {
            // A raw fuzzed column can request gigabytes. This is an allocation budget only.
            return "ABS(CAST(" + source + " AS INTEGER) % 257)";
        }
        if (spec.name.equals("ROUND") && index == 1)
            return ThreadLocalRandom.current().nextInt(100) < 80 ? numericExpression(source, pool) : smallInteger();
        if (spec.name.equals("CHAR")) return "CAST(" + source + " AS INTEGER)";
        if (carrier) return source;
        boolean numeric = template.contains("{number}") || template.contains("{integer}")
                || spec.name.equals("POW") || spec.name.equals("POWER") || spec.name.equals("ATAN2")
                || spec.name.equals("MOD") || spec.name.equals("LOG");
        return secondaryValue(source, numeric, pool);
    }

    /** Both branches independently satisfy the domain; no sampled data is assumed. */
    private static String domainChoice(String source,String whenNull,String otherwise) {
        if (ThreadLocalRandom.current().nextInt(100)>=80) return choose(whenNull,otherwise);
        return "CASE WHEN "+source+" IS NULL THEN "+whenNull+" ELSE "+otherwise+" END";
    }

    /** The promoted expression occupies the consuming argument, not LIKE's pattern or PRINTF's format. */
    private static int carrierIndex(InjectionSpec spec) {
        if (spec.arity > 1 && (spec.name.equals("LIKE") || spec.name.equals("GLOB")
                || spec.name.equals("PRINTF") || spec.name.equals("FORMAT")
                || spec.name.equals("CONCAT_WS") || spec.name.equals("STRFTIME")
                || spec.name.equals("JSON_OBJECT") || spec.name.equals("JSONB_OBJECT")
                || spec.name.equals("JSON_GROUP_OBJECT") || spec.name.equals("JSONB_GROUP_OBJECT"))) return 1;
        return 0;
    }

    /**
     * Whether the carrier slot can ever hold the selected parameter. Date/time consumers resolve their
     * argument from the registered template, and when that template is a bare date literal there is no
     * placeholder to substitute: every attempt with such a spec is thrown away as "value-not-carried".
     * Those specs are filtered out of the draw pool instead of being retried.
     */
    public static boolean carrierAcceptsSource(InjectionSpec spec) {
        int carrier = carrierIndex(spec);
        if (carrier < 0 || carrier >= spec.arity) return false;
        String template = spec.defaults == null || carrier >= spec.defaults.length ? null : spec.defaults[carrier];
        SQLite3_PST_FPSMRegistry.ParameterSpec parameter = SQLite3_PST_FPSMRegistry.getModel(spec.name)
                .parameterAt(spec.kind, spec.arity, carrier);
        if (parameter != null && (parameter.role == SQLite3_PST_FPSMRegistry.ParameterRole.TIME_VALUE
                || parameter.role == SQLite3_PST_FPSMRegistry.ParameterRole.FORMAT
                || parameter.role == SQLite3_PST_FPSMRegistry.ParameterRole.MODIFIER)) {
            return template != null && java.util.regex.Pattern
                    .compile("\\{(?:value|text|number|integer|jsondoc|key)\\}").matcher(template).find();
        }
        return true;
    }

    private static String secondarySource(String selectedValue, List<String> visibleValues) {
        List<String> alternatives = new ArrayList<>();
        String selected = normalizedReference(selectedValue);
        for (String value : visibleValues) {
            if (!normalizedReference(value).equals(selected)) alternatives.add(value);
        }
        if (!alternatives.isEmpty() && ThreadLocalRandom.current().nextInt(100) < 85)
            return alternatives.get(ThreadLocalRandom.current().nextInt(alternatives.size()));
        return visibleValues.isEmpty() ? selectedValue
                : visibleValues.get(ThreadLocalRandom.current().nextInt(visibleValues.size()));
    }
    private static String normalizedReference(String value) {
        StringBuilder normalized = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch != '"' && ch != '`' && ch != '[' && ch != ']' && ch != '(' && ch != ')'
                    && !Character.isWhitespace(ch)) normalized.append(Character.toLowerCase(ch));
        }
        return normalized.toString();
    }
    /** 85% column-based values; within that route 60% receive one shallow expression. */
    private static String secondaryValue(String source, boolean numeric, InitialExpressionPool pool) {
        int choice = ThreadLocalRandom.current().nextInt(100);
        if (choice < 85) {
            if (source.length() > 160 || ThreadLocalRandom.current().nextInt(100) >= 60) return source;
            if (numeric) return numericExpression(source, pool);
            return ThreadLocalRandom.current().nextInt(100) < 80
                    ? shallowCall(source, SQLite3_PST_FPSMRegistry.InitialResultKind.ANY, pool)
                    : "(" + source + " + " + smallInteger() + ")";
        }
        if (choice < 95) return numeric ? smallInteger() : choose(smallInteger(), randomText());
        return "NULL";
    }
    private static String numericExpression(String source, InitialExpressionPool pool) {
        if (source.length() > 160) return source;
        if (ThreadLocalRandom.current().nextInt(100) < 80)
            return shallowCall(source, SQLite3_PST_FPSMRegistry.InitialResultKind.NUMBER, pool);
        return choose("(" + source + " + " + smallInteger() + ")",
                "(" + source + " % " + ThreadLocalRandom.current().nextInt(2, 65) + ")");
    }
    private static String textExpression(String source, InitialExpressionPool pool) {
        if (source.length() > 160) return source;
        return shallowCall(source, SQLite3_PST_FPSMRegistry.InitialResultKind.TEXT, pool);
    }

    /** Signature buckets avoid weighting functions by their number of registered templates. */
    public static final class InitialExpressionPool {
        private final java.util.Map<SQLite3_PST_FPSMRegistry.InitialResultKind,List<List<InjectionSpec>>> buckets
                = new java.util.EnumMap<>(SQLite3_PST_FPSMRegistry.InitialResultKind.class);
        public InitialExpressionPool(java.util.Collection<InjectionSpec> supported) {
            for (SQLite3_PST_FPSMRegistry.InitialResultKind kind : SQLite3_PST_FPSMRegistry.InitialResultKind.values()) {
                java.util.Map<String,List<InjectionSpec>> byName = new java.util.LinkedHashMap<>();
                for (InjectionSpec signature : supported) {
                    SQLite3_PST_FPSMRegistry.InitialExpressionPolicy policy =
                            SQLite3_PST_FPSMRegistry.initialExpressionPolicy(signature);
                    if (policy == null || kind != SQLite3_PST_FPSMRegistry.InitialResultKind.ANY
                            && policy.resultKind != kind) continue;
                    byName.computeIfAbsent(signature.name, ignored -> new ArrayList<>()).add(signature);
                }
                buckets.put(kind,new ArrayList<>(byName.values()));
            }
        }
        public java.util.Set<String> functionNames() {
            java.util.Set<String> names = new java.util.LinkedHashSet<>();
            for (List<InjectionSpec> signatures : buckets.get(SQLite3_PST_FPSMRegistry.InitialResultKind.ANY))
                names.add(signatures.get(0).name);
            return Collections.unmodifiableSet(names);
        }
        private InjectionSpec sample(SQLite3_PST_FPSMRegistry.InitialResultKind kind) {
            List<List<InjectionSpec>> functions = buckets.get(kind);
            if (functions.isEmpty()) return null;
            List<InjectionSpec> signatures = functions.get(ThreadLocalRandom.current().nextInt(functions.size()));
            return signatures.get(ThreadLocalRandom.current().nextInt(signatures.size()));
        }
    }
    private static final class RegisteredPool {
        // Compatibility API for callers without a state. Production uses supportedSpecs(state).
        static final InitialExpressionPool VALUE = new InitialExpressionPool(SQLite3_PST_FPSMRegistry.getInjectionSpecs());
    }
    /** One registered scalar call; all arguments are leaves, never recursive shallowCall calls. */
    public static String shallowCall(String source, SQLite3_PST_FPSMRegistry.InitialResultKind kind,
            InitialExpressionPool pool) {
        InjectionSpec signature = pool.sample(kind);
        if (signature == null) return kind == SQLite3_PST_FPSMRegistry.InitialResultKind.TEXT
                ? "CAST(" + source + " AS TEXT)" : kind == SQLite3_PST_FPSMRegistry.InitialResultKind.NUMBER
                ? "CAST(" + source + " AS REAL)" : source;
        return shallowCallForSpec(signature,source);
    }
    /** Returns null for signatures without explicit Registry permission. Also used for validation. */
    public static String shallowCallForSpec(InjectionSpec signature,String source) {
        SQLite3_PST_FPSMRegistry.InitialExpressionPolicy policy =
                SQLite3_PST_FPSMRegistry.initialExpressionPolicy(signature);
        if (policy == null) return null;
        int carrier = carrierIndex(signature);
        List<String> arguments = new ArrayList<>();
        for (int index=0;index<signature.arity;index++) {
            SQLite3_PST_FPSMRegistry.ParameterSpec parameter = SQLite3_PST_FPSMRegistry.getModel(signature.name)
                    .parameterAt(signature.kind,signature.arity,index);
            if (index == carrier) {
                arguments.add(policy.realCarrier ? "CAST(" + source + " AS REAL)" : source);
                continue;
            }
            switch (parameter.role) {
            case FORMAT:
                arguments.add(signature.defaults[index]);break;
            case PROBABILITY:
                arguments.add(Double.toString(ThreadLocalRandom.current().nextDouble()));break;
            case FLAGS:
                arguments.add(Integer.toString(ThreadLocalRandom.current().nextInt(1,16)));break;
            case ESCAPE:
                arguments.add(choose("'!'","'~'","'\\'"));break;
            case PATTERN:
                arguments.add(signature.name.equals("GLOB") ? "'*pst_"+ThreadLocalRandom.current().nextInt(1000)+"*'"
                        : "'%pst_"+ThreadLocalRandom.current().nextInt(1000)+"%'");break;
            case START: case LENGTH:
                arguments.add(smallInteger());break;
            case SEPARATOR:
                arguments.add(randomText());break;
            case CONDITION:
                arguments.add(choose(source,"NULL",smallInteger()));break;
            default:
                boolean numeric = signature.name.equals("ROUND") || signature.name.equals("POW")
                        || signature.name.equals("POWER") || signature.name.equals("MOD")
                        || signature.name.equals("LOG") || signature.name.equals("ATAN2")
                        || signature.name.equals("CHAR") || signature.defaults[index].contains("{number}")
                        || signature.defaults[index].contains("{integer}");
                arguments.add(numeric ? choose(source,smallInteger()) : choose(source,"NULL",smallInteger(),randomText()));
                break;
            }
        }
        return buildCall(signature,arguments,"",false);
    }

    private static String choose(String... values) {
        return values[ThreadLocalRandom.current().nextInt(values.length)];
    }
    private static String smallInteger() {
        return Integer.toString(ThreadLocalRandom.current().nextInt(-64, 65));
    }
    private static String randomText() {
        return "'pst_" + ThreadLocalRandom.current().nextInt(1000000) + "'";
    }

    /** Registered constructor expansion for capability probes and specialized domains.
     * Ordinary initial VALUE arguments bypass this legacy expansion. */
    public static String resolve(String template, String column, String key) {
        return template.replace("{jsondoc}",
                        "('{\"a\":' || JSON_QUOTE(CAST(" + column + " AS TEXT)) || ',\"b\":0}')")
                .replace("{value}", column)
                .replace("{text}", "CAST(" + column + " AS TEXT)")
                .replace("{integer}", "(CAST(" + column + " AS INTEGER) % 1000)")
                .replace("{number}", "(CAST(" + column + " AS REAL) / (1.0 + ABS(CAST(" + column + " AS REAL) / 1000.0)))")
                .replace("{key}", "CAST(" + key + " AS TEXT)");
    }
    public static String buildCall(InjectionSpec spec, List<String> args, String aggregateOrder, boolean anchor) {
        return spec.name + (anchor ? "/*PST_ANCHOR:" + spec.name + "*/" : "")
                + "(" + String.join(", ", args)
                + (spec.orderedAggregate ? " ORDER BY " + aggregateOrder : "") + ")";
    }
    /** Compatibility entry: generated seeds already carry exactly one verified anchor. */
    public static InjectionResult injectRandomFunctionWithMeta(String sql, int count) {
        if (sql == null || count <= 0) { return null; }
        Matcher m = Pattern.compile("/\\*PST_ANCHOR:([A-Z_0-9]+)\\*/", Pattern.CASE_INSENSITIVE).matcher(sql);
        if (!m.find()) { return null; }
        String name = m.group(1).toUpperCase(Locale.ROOT);
        if (!SQLite3_PST_FPSMRegistry.hasModel(name) || m.find()) { return null; }
        return new InjectionResult(sql, name);
    }
}
