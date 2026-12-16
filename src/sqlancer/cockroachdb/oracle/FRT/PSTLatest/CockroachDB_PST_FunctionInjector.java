package sqlancer.cockroachdb.oracle.FRT.PSTLatest;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import sqlancer.cockroachdb.CockroachDBProvider.CockroachDBGlobalState;
import sqlancer.cockroachdb.CockroachDBSchema.CockroachDBColumn;
import sqlancer.cockroachdb.CockroachDBSchema.CockroachDBTable;
import sqlancer.cockroachdb.oracle.FRT.PSTLatest.CockroachDB_PST_FPSMRegistry.FunctionKind;
import sqlancer.cockroachdb.oracle.FRT.PSTLatest.CockroachDB_PST_FPSMRegistry.FunctionSemanticModel;
import sqlancer.cockroachdb.oracle.FRT.PSTLatest.CockroachDB_PST_FPSMRegistry.Volatility;

/** Function-specific candidate construction. Registry presence is not runtime support. */
public final class CockroachDB_PST_FunctionInjector {
    private static final Random RANDOM = new Random();
    private static final Pattern COLUMN = Pattern.compile("\\b[a-zA-Z_]\\w*\\.(?:c\\d+|rowid)\\b");
    private static final Set<String> NUMERIC = new HashSet<>(Arrays.asList("INT", "SERIAL", "DECIMAL", "FLOAT"));
    private static final Set<String> UNARY_NUMERIC = new HashSet<>(Arrays.asList("ABS", "SIGN", "CEIL", "CEILING",
            "FLOOR", "ACOS", "ACOSH", "ASIN", "ASINH", "ATAN", "ATANH", "COS", "COSH", "DEGREES",
            "EXP", "LN", "LOG", "RADIANS", "SIN", "SINH", "SQRT", "TAN", "TANH"));
    private static final Set<String> UNARY_TEXT = new HashSet<>(Arrays.asList("LENGTH", "CHAR_LENGTH", "CHARACTER_LENGTH",
            "LOWER", "UPPER", "MD5", "SHA256", "SHA512", "REVERSE"));
    private static final Set<String> UNARY_JSON = new HashSet<>(Arrays.asList("JSON_TYPEOF", "JSONB_TYPEOF",
            "JSON_ARRAY_LENGTH", "JSONB_ARRAY_LENGTH", "JSONB_ARRAY_TO_STRING_ARRAY"));
    private static final Set<String> ARRAY_FUNCTIONS = new HashSet<>(Arrays.asList("ARRAY_APPEND", "ARRAY_PREPEND", "ARRAY_CAT",
            "ARRAY_LENGTH", "ARRAY_LOWER", "ARRAY_UPPER", "CARDINALITY", "ARRAY_POSITION", "ARRAY_POSITIONS",
            "ARRAY_REMOVE", "ARRAY_REPLACE", "ARRAY_TO_STRING", "STRING_TO_ARRAY"));
    private static final Set<String> TEMPORAL = new HashSet<>(Arrays.asList("AGE", "DATE_PART", "DATE_TRUNC",
            "EXPERIMENTAL_STRFTIME", "HLC_TO_TIMESTAMP", "TO_CHAR", "TO_DATE", "TO_TIMESTAMP"));
    private static final Set<String> CRYPTO = new HashSet<>(Arrays.asList("CRYPT", "DIGEST", "HMAC", "ENCRYPT",
            "DECRYPT", "ENCRYPT_IV", "DECRYPT_IV"));
    private static final Set<String> NETWORK = new HashSet<>(Arrays.asList("INET_CONTAINED_BY_OR_EQUALS",
            "INET_CONTAINS_OR_EQUALS", "INET_SAME_FAMILY"));
    private static final Set<String> SPATIAL = new HashSet<>(Arrays.asList("ST_ASTEXT", "ST_ASWKT", "ST_ASBINARY",
            "ST_ASWKB", "ST_ASGEOJSON", "ST_CENTROID", "ST_AREA", "ST_LENGTH", "ST_SRID", "ST_DISTANCE",
            "ST_CROSSES", "ST_DISJOINT", "ST_EQUALS", "ST_INTERSECTS", "ST_TOUCHES", "ST_OVERLAPS",
            "ST_CONTAINS", "ST_WITHIN", "ST_GEOMFROMTEXT"));
    private static final Map<CockroachDBGlobalState, SessionCoverage> SESSIONS =
            Collections.synchronizedMap(new WeakHashMap<CockroachDBGlobalState, SessionCoverage>());
    private CockroachDB_PST_FunctionInjector() { }

    public static final class InjectionResult {
        public final String sql;
        public final String injectedFuncName;
        public final List<String> injectedFuncNames;
        public final FunctionKind functionKind;
        public final int argumentCount;
        public InjectionResult(String sql, String name) {
            this(sql, name, name == null ? -1 : 0);
        }
        public InjectionResult(String sql, List<String> names) {
            this.sql = sql;
            injectedFuncNames = names == null ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(names));
            injectedFuncName = injectedFuncNames.isEmpty() ? null : injectedFuncNames.get(0);
            FunctionSemanticModel model = CockroachDB_PST_FPSMRegistry.getModel(injectedFuncName);
            functionKind = model == null ? null : model.getKind();
            argumentCount = -1;
        }
        private InjectionResult(String sql, String name, int argc) {
            this.sql = sql; injectedFuncName = name; argumentCount = argc;
            injectedFuncNames = name == null ? Collections.<String>emptyList() : Collections.singletonList(name);
            FunctionSemanticModel model = CockroachDB_PST_FPSMRegistry.getModel(name);
            functionKind = model == null ? null : model.getKind();
        }
    }
    private static final class SessionCoverage {
        final Map<String, AtomicLong> generated = new ConcurrentHashMap<>();
        final Map<String, String> exclusions = new ConcurrentHashMap<>();
        final Set<String> probed = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    }
    private static SessionCoverage coverage(CockroachDBGlobalState state) {
        synchronized (SESSIONS) {
            SessionCoverage c = SESSIONS.get(state);
            if (c == null) { c = new SessionCoverage(); SESSIONS.put(state, c); }
            return c;
        }
    }
    /** Construction counts only; they must not be reported as successful execution coverage. */
    public static Map<String, Long> getGeneratedCounts(CockroachDBGlobalState state) {
        Map<String, Long> result = new TreeMap<>();
        for (Map.Entry<String, AtomicLong> e : coverage(state).generated.entrySet()) result.put(e.getKey(), e.getValue().get());
        return Collections.unmodifiableMap(result);
    }
    public static Map<String, String> getExclusionReasons(CockroachDBGlobalState state) {
        return Collections.unmodifiableMap(new TreeMap<>(coverage(state).exclusions));
    }
    private static final class Call {
        final String name;
        final List<String> args;
        final FunctionKind kind;
        Call(String name, FunctionKind kind, String... args) { this.name = name; this.kind = kind; this.args = Arrays.asList(args); }
        String render(Context c) {
            return render(c, true);
        }
        String render(Context c, boolean includeAnchor) {
            String result = name + (includeAnchor ? "/*PST_ANCHOR:" + name + "*/" : "")
                    + "(" + String.join(", ", args) + ")";
            // Aggregate windows keep existing scalar/group-key projections legal.
            // ORDER BY covers every visible input field, using deterministic hex
            // strings so original text collations cannot introduce distinct-value ties.
            if (kind == FunctionKind.AGGREGATE || kind == FunctionKind.WINDOW) {
                result += " OVER (ORDER BY " + c.ordering()
                        + " ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING)";
            }
            return result;
        }
    }
    private static final class Context {
        final List<String> columns;
        final Map<String, String> types;
        final boolean nested;
        final Set<String> used = new HashSet<>();
        Context(List<String> columns, Map<String, String> types, boolean nested) {
            this.columns = columns; this.types = types; this.nested = nested;
        }
        String pick(Set<String> wanted) {
            List<String> eligible = new ArrayList<>();
            for (String col : columns) if (wanted == null || wanted.contains(types.get(col))) eligible.add(col);
            if (eligible.isEmpty()) return null;
            List<String> unused = new ArrayList<>();
            for (String col : eligible) if (!used.contains(col)) unused.add(col);
            if (!unused.isEmpty()) eligible = unused;
            String selected = eligible.get(RANDOM.nextInt(eligible.size())); used.add(selected); return selected;
        }
        String pickType(String type) { return pick(Collections.singleton(type)); }
        String rawText() {
            String col = pick(null);
            return col == null ? "'pst'::STRING" : "(" + col + ")::STRING";
        }
        String text() { return mixed(rawText(), false, nested); }
        String number() {
            String col = pick(NUMERIC);
            String x;
            if (col == null) x = "LENGTH(" + rawText() + ")::DECIMAL";
            else if ("FLOAT".equals(types.get(col))) {
                x = "(CASE WHEN (" + col + ")::STRING IN ('NaN','Infinity','-Infinity','Inf','-Inf')"
                        + " THEN NULL::DECIMAL ELSE (" + col + ")::DECIMAL END)";
            } else x = "(" + col + ")::DECIMAL";
            return mixed(x, true, nested);
        }
        String boundedNumber() { return "(" + number() + " % 1000::DECIMAL)"; }
        String integer(int bound) { return "ABS((" + boundedNumber() + " % " + bound + "::DECIMAL)::INT8)"; }
        String bool() {
            String col = pickType("BOOL");
            return col == null ? "(" + integer(2) + " = 0)" : "(" + col + ")";
        }
        String nullableText() {
            String x = rawText();
            switch (RANDOM.nextInt(3)) {
                case 0: return "NULLIF(" + x + ", '')";
                case 1: return "(CASE WHEN LENGTH(" + x + ") % 2 = 0 THEN NULL::STRING ELSE REVERSE(" + x + ") END)";
                default: return mixed(x, false, nested);
            }
        }
        String bytes() {
            String col = pickType("BYTES");
            return col == null ? "decode(MD5(" + text() + "), 'hex')" : "(" + col + ")";
        }
        String stringArray() {
            // Construct homogeneous arrays from independent actual column values.
            return "ARRAY[" + nullableText() + ", " + nullableText() + ", NULL::STRING]";
        }
        String json() {
            String col = pickType("JSONB");
            return col == null ? "jsonb_build_object('k', " + nullableText() + ", 'n', " + boundedNumber() + ")" : "(" + col + ")";
        }
        String jsonArray() { return "jsonb_build_array(" + nullableText() + ", " + boundedNumber() + ", NULL::STRING)"; }
        String timestamp() {
            if (RANDOM.nextInt(5) == 0) {
                List<String> boundaries = Arrays.asList(
                        "TIMESTAMP '-0001-12-31 24:00:00'",
                        "TIMESTAMP '0000-01-01 00:00:00'",
                        "TIMESTAMP '2024-02-29 24:00:00'",
                        "TIMESTAMP '2024-03-01 00:00:00'",
                        "TIMESTAMP '2000-12-31 24:00:00'",
                        "TIMESTAMP '2001-01-01 00:00:00'");
                return boundaries.get(RANDOM.nextInt(boundaries.size()));
            }
            String col = pick(new HashSet<>(Arrays.asList("TIMESTAMP", "TIMESTAMPTZ")));
            return col == null ? "(TIMESTAMP '2020-01-01 00:00:00' + (" + boundedNumber() + ")::INT8 * INTERVAL '1 second')"
                    : "(" + col + ")::TIMESTAMP";
        }
        String date() { return "(" + timestamp() + ")::DATE"; }
        String inet() {
            String n = integer(250);
            return "(CASE WHEN " + n + " IS NULL THEN NULL::INET ELSE CONCAT('10.0.0.', (" + n + ")::STRING, '/24')::INET END)";
        }
        String wkt() {
            String x = integer(100), y = integer(100);
            return "('POINT (' || (" + x + ")::STRING || ' ' || (" + y + ")::STRING || ')')";
        }
        String coordinate(String x, String y) {
            return "((" + x + ")::STRING || ' ' || (" + y + ")::STRING)";
        }
        String geometry() {
            int shape = RANDOM.nextInt(3);
            if (shape == 0) return "ST_GEOMFROMTEXT(" + wkt() + ", 0)";
            String x = integer(100), y = integer(100);
            String x2 = "(" + x + " + 1 + " + integer(9) + ")";
            String y2 = "(" + y + " + 1 + " + integer(9) + ")";
            String wkt;
            if (shape == 1) {
                wkt = "('LINESTRING (' || " + coordinate(x, y) + " || ', ' || " + coordinate(x2, y2) + " || ')')";
            } else {
                wkt = "('POLYGON ((' || " + coordinate(x, y) + " || ', ' || " + coordinate(x2, y)
                        + " || ', ' || " + coordinate(x2, y2) + " || ', ' || " + coordinate(x, y2)
                        + " || ', ' || " + coordinate(x, y) + " || '))')";
            }
            // || propagates NULL; missing coordinates cannot form malformed WKT.
            return "ST_GEOMFROMTEXT(" + wkt + ", 0)";
        }
        String ordering() {
            List<String> keys = new ArrayList<>();
            for (String col : columns) {
                keys.add("(" + col + " IS NULL)");
                keys.add("encode(convert_to((" + col + ")::STRING, 'UTF8'), 'hex')");
            }
            return keys.isEmpty() ? "1" : String.join(", ", keys);
        }
    }
    // Lexical mask keeps offsets and ignores quoted text and comments.
    private static String mask(String sql) {
        StringBuilder b = new StringBuilder(sql);
        int state = 0, blocks = 0;
        for (int i = 0; i < sql.length(); i++) {
            char c = sql.charAt(i), n = i + 1 < sql.length() ? sql.charAt(i + 1) : 0;
            if (state == 0) {
                if (c == '\'' || c == '"') state = c == '\'' ? 1 : 2;
                else if (c == '-' && n == '-') { state = 3; b.setCharAt(i++, ' '); }
                else if (c == '/' && n == '*') { state = 4; blocks = 1; b.setCharAt(i++, ' '); }
                else continue;
            } else if (state == 1 || state == 2) {
                char q = state == 1 ? '\'' : '"';
                if (c == q) {
                    if (n == q) { b.setCharAt(i++, ' '); }
                    else state = 0;
                }
            } else if (state == 3) {
                if (c == '\n') state = 0;
            } else {
                if (c == '/' && n == '*') { blocks++; b.setCharAt(i++, ' '); }
                else if (c == '*' && n == '/') { if (--blocks == 0) state = 0; b.setCharAt(i++, ' '); }
            }
            b.setCharAt(i, ' ');
        }
        return b.toString();
    }
    private static int outerFrom(String sql) {
        String code = mask(sql); int depth = 0;
        for (int i = 0; i + 4 <= code.length(); i++) {
            char c = code.charAt(i);
            if (c == '(' || c == '[') depth++;
            else if (c == ')' || c == ']') depth--;
            else if (depth == 0 && code.regionMatches(true, i, "FROM", 0, 4)
                    && (i == 0 || !Character.isJavaIdentifierPart(code.charAt(i - 1)))
                    && (i + 4 == code.length() || !Character.isJavaIdentifierPart(code.charAt(i + 4)))) return i;
        }
        return -1;
    }
    public static List<String> extractSelectColumns(String sql) {
        if (sql == null) return Collections.emptyList();
        int from = outerFrom(sql);
        if (from < 0 || !sql.trim().toUpperCase(Locale.ROOT).startsWith("SELECT")) return Collections.emptyList();
        String clause = sql.substring(sql.toUpperCase(Locale.ROOT).indexOf("SELECT") + 6, from)
                .replaceFirst("(?is)^\\s*(?:ALL|DISTINCT)\\s+", "");
        return CockroachDB_PST_ParameterFolder.splitArguments(clause);
    }
    public static int findMatchingParen(String sql, int open) {
        String code = mask(sql); int depth = 0;
        for (int i = open; i < code.length(); i++) {
            if (code.charAt(i) == '(') depth++;
            else if (code.charAt(i) == ')' && --depth == 0) return i;
        }
        return -1;
    }
    private static String mixed(String x, boolean number, boolean enabled) {
        int maximum = Math.max(0, Math.min(3, Integer.getInteger("pst.cockroachdb.expressionDepth", 2)));
        int depth = enabled ? RANDOM.nextInt(maximum + 1) : 0;
        for (int i = 0; i < depth; i++) {
            if (number) {
                switch (RANDOM.nextInt(4)) {
                    case 0: x = "ROUND(" + x + ", " + RANDOM.nextInt(4) + ")"; break;
                    case 1: x = "NULLIF(" + x + ", " + RANDOM.nextInt(4) + "::DECIMAL)"; break;
                    case 2: x = "(" + x + " + " + (RANDOM.nextInt(7) - 3) + "::DECIMAL)"; break;
                    default: x = "(" + x + " % 1000::DECIMAL)"; break;
                }
            } else {
                switch (RANDOM.nextInt(5)) {
                    case 0: x = "LOWER(" + x + ")"; break;
                    case 1: x = "REVERSE(" + x + ")"; break;
                    case 2: x = "NULLIF(" + x + ", '')"; break;
                    case 3: x = "REPLACE(" + x + ", 'a', 'xy')"; break;
                    default: x = "SUBSTRING(" + x + ", 1, 24)"; break;
                }
            }
        }
        return enabled && RANDOM.nextInt(5) == 0 ? "(SELECT " + x + " WHERE TRUE)" : x;
    }
    private static Call scalar(String f, String... args) { return new Call(f, FunctionKind.SCALAR, args); }
    private static Call construct(String f, Context c) {
        FunctionSemanticModel model = CockroachDB_PST_FPSMRegistry.getModel(f);
        if (model == null || model.getKind() == FunctionKind.INTERNAL) return null;
        if (model.getKind() == FunctionKind.AGGREGATE) {
            if (f.equals("STRING_AGG")) return new Call(f, model.getKind(), c.text(), "'|'::STRING");
            if (f.equals("JSON_OBJECT_AGG") || f.equals("JSONB_OBJECT_AGG"))
                return new Call(f, model.getKind(), "COALESCE(" + c.rawText() + ", 'null_key')", c.json());
            if (f.equals("ARRAY_AGG")) return new Call(f, model.getKind(), c.nullableText());
            if (f.equals("JSON_AGG") || f.equals("JSONB_AGG")) return new Call(f, model.getKind(), c.json());
            return new Call(f, model.getKind(), c.boundedNumber());
        }
        if (model.getKind() == FunctionKind.WINDOW) {
            if (model.getMaxArgs() == 0) return new Call(f, model.getKind());
            if (f.equals("NTILE")) return new Call(f, model.getKind(), "4::INT8");
            if (f.equals("NTH_VALUE")) return new Call(f, model.getKind(), c.nullableText(), "2::INT8");
            if (f.equals("LEAD") || f.equals("LAG")) return new Call(f, model.getKind(), c.nullableText(), "2::INT8", c.nullableText());
            return new Call(f, model.getKind(), c.nullableText());
        }
        if (UNARY_NUMERIC.contains(f)) {
            String n = c.boundedNumber();
            if (f.equals("ABS") || f.equals("SIGN") || f.equals("CEIL") || f.equals("CEILING") || f.equals("FLOOR")) return scalar(f, n);
            if (f.equals("LOG") && RANDOM.nextBoolean()) return scalar(f, "2::DECIMAL", "(ABS(" + n + ") + 1::DECIMAL)");
            if (f.equals("LN") || f.equals("LOG")) return scalar(f, "(ABS(" + n + ") + 1::DECIMAL)");
            if (f.equals("SQRT")) n = "ABS(" + n + ")";
            else if (f.equals("ACOS") || f.equals("ASIN")) n = "(" + n + " / 1001::DECIMAL)";
            else if (f.equals("ATANH")) n = "(" + n + " / 1001::DECIMAL)";
            else if (f.equals("ACOSH")) n = "(ABS(" + n + ") + 1::DECIMAL)";
            else if (f.equals("EXP") || f.equals("COSH") || f.equals("SINH")) n = "(" + n + " % 10::DECIMAL)";
            return scalar(f, "(" + n + ")::FLOAT8");
        }
        if (UNARY_TEXT.contains(f)) return scalar(f, c.text());
        if (UNARY_JSON.contains(f)) return scalar(f, f.equals("JSONB_ARRAY_TO_STRING_ARRAY")
                ? "jsonb_build_array(" + c.nullableText() + ", " + c.nullableText() + ", NULL::STRING)"
                : f.contains("ARRAY") ? c.jsonArray() : c.json());
        if (ARRAY_FUNCTIONS.contains(f)) return arrayCall(f, c);
        if (TEMPORAL.contains(f)) return temporalCall(f, c);
        if (CRYPTO.contains(f)) return cryptoCall(f, c);
        if (NETWORK.contains(f)) return scalar(f, c.inet(), c.inet());
        if (SPATIAL.contains(f)) {
            if (f.equals("ST_GEOMFROMTEXT")) return scalar(f, c.wkt(), "0::INT8");
            return model.getMinArgs() == 2 ? scalar(f, c.geometry(), c.geometry()) : scalar(f, c.geometry());
        }
        switch (f) {
            case "ROUND": case "TRUNC": case "TRUNCATE": return scalar(f, c.number(), Integer.toString(RANDOM.nextInt(7) - 3));
            case "MOD": return scalar(f, c.boundedNumber(), "7::DECIMAL");
            case "ATAN2": return scalar(f, "(" + c.boundedNumber() + ")::FLOAT8", "(" + c.boundedNumber() + ")::FLOAT8");
            case "POW": case "POWER": return scalar(f, "(ABS(" + c.boundedNumber() + ") + 1)::FLOAT8", "2::FLOAT8");
            case "CHR": case "CHAR": return scalar(f, "(1 + " + c.integer(126) + ")::INT8");
            case "BTRIM": case "LTRIM": case "RTRIM": case "TRIM": return RANDOM.nextBoolean() ? scalar(f, c.text()) : scalar(f, c.text(), "' ab0'");
            case "LEFT": case "RIGHT": return scalar(f, c.text(), "(1 + " + c.integer(16) + ")::INT8");
            case "SUBSTR": case "SUBSTRING": return scalar(f, c.text(), "1::INT8", "(1 + " + c.integer(16) + ")::INT8");
            case "LPAD": case "RPAD": return scalar(f, c.text(), "(1 + " + c.integer(32) + ")::INT8", c.text());
            case "REPEAT": return scalar(f, c.text(), "(" + c.integer(4) + ")::INT8");
            case "STRPOS": case "INSTR": return scalar(f, c.text(), c.text());
            case "REPLACE": return scalar(f, c.text(), "'a'", c.text());
            case "CONCAT": return scalar(f, c.text(), c.text(), c.nullableText());
            case "CONCAT_WS": return scalar(f, "'|'::STRING", c.nullableText(), c.nullableText());
            case "COALESCE": return scalar(f, c.nullableText(), c.nullableText(), "'fallback'::STRING");
            case "IFNULL": return scalar(f, c.nullableText(), c.nullableText());
            case "NULLIF": return scalar(f, c.text(), c.text());
            case "IF": return scalar(f, c.bool(), c.nullableText(), c.nullableText());
            case "GREATEST": case "LEAST": return scalar(f, c.number(), c.number());
            case "NUM_NONNULLS": case "NUM_NULLS": return scalar(f, c.nullableText(), c.nullableText(), c.nullableText());
            case "LIKE_ESCAPE": case "ILIKE_ESCAPE": case "NOT_LIKE_ESCAPE": case "NOT_ILIKE_ESCAPE": case "NOT_SIMILAR_TO_ESCAPE":
                return scalar(f, c.text(), "'%a%'::STRING", "''::STRING");
            case "JSON_BUILD_ARRAY": case "JSONB_BUILD_ARRAY": return scalar(f, c.nullableText(), c.boundedNumber(), c.bool());
            case "JSON_BUILD_OBJECT": case "JSONB_BUILD_OBJECT": return scalar(f, "'a'", c.nullableText(), "'b'", c.boundedNumber());
            case "JSONB_SET": return scalar(f, c.json(), "ARRAY['k']::STRING[]", "jsonb_build_array(" + c.nullableText() + ")", "TRUE");
            case "JSONB_INSERT": return scalar(f, "jsonb_build_object('old', " + c.nullableText() + ")", "ARRAY['new']::STRING[]", c.json(), "FALSE");
            case "JSONB_EXTRACT_PATH": return scalar(f, c.json(), "'k'::STRING");
            default: return null;
        }
    }
    private static Call arrayCall(String f, Context c) {
        String array = c.stringArray();
        switch (f) {
            case "ARRAY_APPEND": return scalar(f, array, c.nullableText());
            case "ARRAY_PREPEND": return scalar(f, c.nullableText(), array);
            case "ARRAY_CAT": return scalar(f, array, c.stringArray());
            case "ARRAY_LENGTH": case "ARRAY_LOWER": case "ARRAY_UPPER": return scalar(f, array, "1::INT8");
            case "CARDINALITY": return scalar(f, array);
            case "ARRAY_POSITION": return scalar(f, array, c.nullableText(), "1::INT8");
            case "ARRAY_POSITIONS": case "ARRAY_REMOVE": return scalar(f, array, c.nullableText());
            case "ARRAY_REPLACE": return scalar(f, array, c.nullableText(), c.nullableText());
            case "ARRAY_TO_STRING": return scalar(f, array, "'|'::STRING", "'NULL'::STRING");
            case "STRING_TO_ARRAY": return scalar(f, c.text(), "'|'::STRING", "'NULL'::STRING");
            default: return null;
        }
    }
    private static Call temporalCall(String f, Context c) {
        switch (f) {
            case "AGE": return scalar(f, "(" + c.timestamp() + ")::TIMESTAMPTZ", "(" + c.timestamp() + ")::TIMESTAMPTZ");
            case "DATE_PART": return scalar(f, "'year'", c.timestamp());
            case "DATE_TRUNC": return scalar(f, "'day'", c.timestamp());
            case "EXPERIMENTAL_STRFTIME": return scalar(f, c.date(), "'%Y-%m-%d'::STRING");
            case "TO_CHAR": return scalar(f, c.timestamp(), "'YYYY-MM-DD HH24:MI:SS'::STRING");
            case "TO_DATE": return scalar(f, "to_char(" + c.timestamp() + ", 'YYYY-MM-DD')", "'YYYY-MM-DD'::STRING");
            case "TO_TIMESTAMP": return scalar(f, "to_char(" + c.timestamp() + ", 'YYYY-MM-DD HH24:MI:SS')", "'YYYY-MM-DD HH24:MI:SS'::STRING");
            case "HLC_TO_TIMESTAMP": return scalar(f, "(ABS(" + c.boundedNumber() + ") * 1000000000::DECIMAL)");
            default: return null;
        }
    }
    private static Call cryptoCall(String f, Context c) {
        String key = "decode('00112233445566778899aabbccddeeff', 'hex')";
        String iv = "decode('000102030405060708090a0b0c0d0e0f', 'hex')";
        String data = c.bytes();
        switch (f) {
            case "CRYPT": return scalar(f, c.text(), "'$1$psttest$'::STRING");
            case "DIGEST": return scalar(f, data, "'sha256'::STRING");
            case "HMAC": return scalar(f, data, key, "'sha256'::STRING");
            case "ENCRYPT": return scalar(f, data, key, "'aes-cbc/pad:pkcs'::STRING");
            case "DECRYPT": return scalar(f, "encrypt(" + data + ", " + key + ", 'aes-cbc/pad:pkcs')", key, "'aes-cbc/pad:pkcs'::STRING");
            case "ENCRYPT_IV": return scalar(f, data, key, iv, "'aes-cbc/pad:pkcs'::STRING");
            case "DECRYPT_IV": return scalar(f, "encrypt_iv(" + data + ", " + key + ", " + iv + ", 'aes-cbc/pad:pkcs')", key, iv, "'aes-cbc/pad:pkcs'::STRING");
            default: return null;
        }
    }
    private static String exclusion(String f) {
        FunctionSemanticModel model = CockroachDB_PST_FPSMRegistry.getModel(f);
        if (model == null) return "No semantic model";
        if (SPATIAL.contains(f) && !Boolean.parseBoolean(
                System.getProperty("pst.cockroachdb.spatialFunctions", "false"))) {
            return "Spatial functions disabled because this CockroachDB installation has no GEOS runtime";
        }
        if (model.getKind() == FunctionKind.INTERNAL) return "Internal model, not SQL function";
        if (f.equals("LIKE")) return "LIKE is operator syntax; requires operator-aware folding";
        if (model.getVolatility(model.getMinArgs()) == Volatility.VOLATILE) return "Volatile function requires a dedicated oracle";
        if (model.getMaxArgs() == 0) return "No parameters; requires execution/property coverage";
        return null;
    }
    /** Static construction audit for every registry entry, independent of server support. */
    public static Map<String, String> getConstructionStatus() {
        Map<String, String> result = new TreeMap<>();
        List<String> cols = Arrays.asList("_pst_probe.c0", "_pst_probe.c1");
        Map<String, String> types = new HashMap<>(); types.put(cols.get(0), "DECIMAL"); types.put(cols.get(1), "STRING");
        for (String f : CockroachDB_PST_FPSMRegistry.getAllRegisteredFunctions()) {
            String reason = exclusion(f);
            if (reason != null) { result.put(f, reason); continue; }
            Call call = construct(f, new Context(cols, types, false));
            FunctionSemanticModel model = CockroachDB_PST_FPSMRegistry.getModel(f);
            result.put(f, call == null ? "No argument factory" : !model.acceptsArgumentCount(call.args.size())
                    ? "Factory/model argument-count mismatch" : "FACTORY_READY_" + call.kind);
        }
        return Collections.unmodifiableMap(result);
    }
    private static boolean probe(CockroachDBGlobalState state, String f, SessionCoverage coverage) {
        if (coverage.exclusions.containsKey(f)) return false;
        if (coverage.probed.contains(f) || !Boolean.parseBoolean(System.getProperty("pst.cockroachdb.probeFunctions", "true"))) return true;
        List<String> columns = Arrays.asList("_pst_probe.c0", "_pst_probe.c1");
        Map<String, String> types = new HashMap<>(); types.put(columns.get(0), "DECIMAL"); types.put(columns.get(1), "STRING");
        Context context = new Context(columns, types, false);
        Call call = construct(f, context);
        if (call == null) return false;
        // Probe server support with executable SQL. The anchor is internal PST
        // metadata and some CockroachDB function syntaxes reject it here.
        String sql = "EXPLAIN SELECT " + call.render(context, false)
                + " FROM (VALUES (2::DECIMAL, 'ab'::STRING)) AS _pst_probe(c0,c1)";
        try (Statement st = state.getConnection().createStatement()) {
            st.setQueryTimeout(Math.max(1, Integer.getInteger("pst.cockroachdb.probeTimeoutSeconds", 3)));
            try (ResultSet rs = st.executeQuery(sql)) { while (rs.next()) { /* Consume planning output. */ } }
            coverage.probed.add(f); return true;
        } catch (SQLException ex) {
            String code = ex.getSQLState();
            String message = ex.getMessage() == null ? "" : ex.getMessage();
            boolean permanent = "42883".equals(code) || "42601".equals(code) || "0A000".equals(code)
                    || "42501".equals(code) || message.toLowerCase(Locale.ROOT).contains("license");
            if (permanent) {
                String reason = "Probe unavailable: SQLState=" + code + "; " + message;
                coverage.exclusions.put(f, reason);
                System.out.println("[PST FUNCTION EXCLUDED] " + f + " | " + reason);
                return false;
            }
            // A timeout, bad probe input or a server/internal error is not evidence
            // that a function is unsupported. The baseline executor will inspect it.
            System.err.println("[PST FUNCTION PROBE INCONCLUSIVE] " + f + " | SQLState=" + code + "; " + message);
            coverage.probed.add(f);
            return true;
        }
    }
    private static List<String> visibleColumns(String sql) {
        List<String> result = new ArrayList<>();
        for (String item : extractSelectColumns(sql)) {
            String col = item.trim();
            // In grouped baselines these plain projections are grouping keys.
            // Do not pull arbitrary columns out of WHERE/JOIN/inner subqueries.
            if (COLUMN.matcher(col).matches() && !result.contains(col)) result.add(col);
        }
        return result;
    }
    public static InjectionResult injectSmartAggFunctionWithMeta(String sql, int count, CockroachDBGlobalState state) {
        Map<String, String> types = new HashMap<>();
        for (CockroachDBTable table : state.getSchema().getDatabaseTables()) {
            for (CockroachDBColumn col : table.getColumns()) {
                types.put(table.getName() + "." + col.getName(), col.getType().getPrimitiveDataType().name());
            }
        }
        return injectTyped(sql, count, types, state);
    }
    public static InjectionResult injectSmartAggFunctionWithMeta(String sql, int count) {
        return injectTyped(sql, count, Collections.<String, String>emptyMap(), null);
    }
    private static InjectionResult injectTyped(String sql, int count, Map<String, String> types, CockroachDBGlobalState state) {
        if (sql == null || count <= 0) return new InjectionResult(sql, (String) null);
        List<String> columns = visibleColumns(sql);
        int from = outerFrom(sql);
        if (columns.isEmpty() || from < 0) return new InjectionResult(sql, (String) null);
        SessionCoverage tracking = state == null ? new SessionCoverage() : coverage(state);
        List<String> candidates = new ArrayList<>();
        for (String f : CockroachDB_PST_FPSMRegistry.getAllRegisteredFunctions()) {
            String reason = exclusion(f);
            if (reason != null) { tracking.exclusions.putIfAbsent(f, reason); continue; }
            if (!tracking.exclusions.containsKey(f)) candidates.add(f);
        }
        Collections.shuffle(candidates, RANDOM);
        // Least-generated first: all eligible names are reached before a small
        // easy subset dominates the run. Count is not an execution-success claim.
        candidates.sort(Comparator.comparingLong(f -> {
            AtomicLong n = tracking.generated.get(f); return n == null ? 0L : n.get();
        }));
        for (String f : candidates) {
            Context context = new Context(columns, types, true);
            Call call = construct(f, context);
            if (call == null) { tracking.exclusions.putIfAbsent(f, "No argument factory"); continue; }
            if (!CockroachDB_PST_FPSMRegistry.getModel(f).acceptsArgumentCount(call.args.size())) {
                throw new IllegalStateException("Factory/model arity mismatch for " + f);
            }
            if (state != null && !probe(state, f, tracking)) continue;
            String target = call.render(context);
            String injected = sql.substring(0, from).trim() + ", " + target + " " + sql.substring(from);
            tracking.generated.computeIfAbsent(f, key -> new AtomicLong()).incrementAndGet();
            return new InjectionResult(injected, f, call.args.size());
        }
        return new InjectionResult(sql, (String) null);
    }
    public static String inject(String sql) { return injectSmartAggFunction(sql, 1); }
    public static String injectSmartAggFunction(String sql, int count) {
        return injectSmartAggFunctionWithMeta(sql, count).sql;
    }
}
