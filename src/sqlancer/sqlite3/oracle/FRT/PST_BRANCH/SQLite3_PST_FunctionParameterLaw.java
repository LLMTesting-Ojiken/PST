package sqlancer.sqlite3.oracle.FRT.PST_BRANCH;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Per-argument equivalence law for every SQLite function PST can anchor on.
 *
 * <p>PST's premise is not "these two SQL texts look alike" but "this argument is allowed to be
 * replaced by an arbitrary expression because of a documented property of this parameter".  That
 * property has to be written down per function and per position, otherwise every attempt runs on an
 * {@code UNKNOWN} contract and the results are unjudgeable.  This table is the documented surface:
 * it is transcribed from the SQLite language / function reference, not inferred from observed
 * behaviour.</p>
 *
 * <p>Law vocabulary:</p>
 * <ul>
 * <li>{@link Law#VALUE} - the complete value is consumed; the rewrite must preserve storage class
 * and value.</li>
 * <li>{@link Law#TRUTH} - only the truth value is observed (comparisons, {@code IIF} condition).</li>
 * <li>{@link Law#NULL_STATE} - only NULL vs non-NULL is observed.</li>
 * <li>{@link Law#STORAGE_CLASS} - the result exposes the argument's storage class/subtype.</li>
 * <li>{@link Law#RANGE} - the argument is clamped or re-interpreted (length, width, count, offset),
 * so only the effective region has to be preserved.</li>
 * <li>{@link Law#DEAD} - the argument is documented as never affecting the result, whatever the
 * path, so it may be replaced by an arbitrarily complex expression.</li>
 * <li>{@link Law#PATH_DEAD} - the argument is only skipped on some paths (a lazy branch, a
 * modifier that is ignored when unrecognised, a JSON path that already exists).  Its value still
 * matters on the other paths, so a replacement must preserve the value; what it uniquely licenses
 * is that the replacement may itself be a *delayed* computation.</li>
 * <li>{@link Law#ORDERING} - the argument only affects ordering/row selection, never a value.</li>
 * <li>{@link Law#NONDETERMINISTIC} - the result legitimately depends on state or randomness.</li>
 * <li>{@link Law#UNDEFINED} - the documentation leaves the behaviour open, so a difference here is
 * never reportable.</li>
 * </ul>
 */
public final class SQLite3_PST_FunctionParameterLaw {
    public enum Law {
        VALUE, TRUTH, NULL_STATE, STORAGE_CLASS, RANGE, DEAD, PATH_DEAD, ORDERING, NONDETERMINISTIC,
        UNDEFINED
    }

    /** How often the argument may legally be evaluated. */
    public enum EvalMode {
        ONCE, PER_ROW, ANY
    }

    private static final class Entry {
        final String function;
        final int minArity;
        final int maxArity;
        final Law[] arguments;
        final EvalMode eval;
        final String evidence;

        Entry(String function, int minArity, int maxArity, EvalMode eval, String evidence,
                Law[] arguments) {
            this.function = function;
            this.minArity = minArity;
            this.maxArity = maxArity;
            this.eval = eval;
            this.evidence = evidence;
            this.arguments = arguments;
        }
    }

    private static final Map<String, List<Entry>> TABLE = new LinkedHashMap<>();

    private SQLite3_PST_FunctionParameterLaw() {
    }

    private static void put(String function, int minArity, int maxArity, EvalMode eval,
            String evidence, Law... arguments) {
        TABLE.computeIfAbsent(function.toUpperCase(Locale.ROOT), key -> new ArrayList<>())
                .add(new Entry(function.toUpperCase(Locale.ROOT), minArity, maxArity, eval, evidence,
                        arguments));
    }

    /** Declares the identical law set for several function names. */
    private static void group(String names, int minArity, int maxArity, EvalMode eval,
            String evidence, Law... arguments) {
        for (String name : names.split(" ")) {
            put(name, minArity, maxArity, eval, evidence, arguments);
        }
    }

    /** Uniform unary numeric function: the value is consumed, NULL flows through. */
    private static void numeric(String names) {
        for (String name : names.split(" ")) {
            // lang_mathfunc states one rule for every math function: "If any argument is NULL or
            // a blob or a string that is not readily converted into a number, then the function
            // returns NULL."  That is a storage-class contract, not a value contract - a same-value
            // rewrite that changes the class is exactly what an engine gets wrong.
            put(name, 1, 1, EvalMode.ONCE,
                    "lang_mathfunc: a blob or non-numeric string argument must yield NULL; NULL "
                            + "yields NULL; domain outside the defined range yields NULL",
                    Law.STORAGE_CLASS);
        }
    }

    private static void numeric2(String names) {
        for (String name : names.split(" ")) {
            put(name, 2, 2, EvalMode.ONCE,
                    "lang_mathfunc: a blob or non-numeric string argument must yield NULL; NULL "
                            + "yields NULL",
                    Law.STORAGE_CLASS, Law.STORAGE_CLASS);
        }
    }

    static {
        // ---- numeric / math ---------------------------------------------------------------
        numeric("ABS SIGN CEIL CEILING FLOOR EXP SQRT LN LOG10 LOG2 DEGREES RADIANS "
                + "ACOS ACOSH ASIN ASINH ATAN ATANH COS COSH SIN SINH TAN TANH");
        numeric2("ATAN2 POW POWER MOD");
        // A logarithm exists for every base B>0 with B!=1, so "base in (0,1)" is a legal domain,
        // not an error domain; the second argument carries the numeric storage-class contract.
        put("LOG", 1, 1, EvalMode.ONCE,
                "lang_mathfunc: log(X) is base-10; blob or non-numeric X yields NULL",
                Law.STORAGE_CLASS);
        put("LOG", 2, 2, EvalMode.ONCE,
                "lang_mathfunc: log(B,X); B is any base >0 other than 1, X carries the "
                        + "blob/non-numeric-yields-NULL contract",
                Law.RANGE, Law.STORAGE_CLASS);
        put("PI", 0, 0, EvalMode.ONCE, "lang_mathfunc: constant", new Law[0]);
        put("ROUND", 1, 2, EvalMode.ONCE,
                "lang_corefunc: ROUND(X) or ROUND(X,Y); Y is a precision count, clamped",
                Law.VALUE, Law.RANGE);
        put("TRUNC", 1, 1, EvalMode.ONCE, "lang_mathfunc: truncates toward zero", Law.VALUE);
        // abs(INT64_MIN) is documented only as "integer overflow"; the value itself is the target,
        // so a differing error *class* stays reportable while the message text does not.
        put("ABS", 1, 1, EvalMode.ONCE,
                "lang_corefunc: ABS(X) = |X|; INT64_MIN raises 'integer overflow', REAL keeps the "
                        + "negative-zero sign bit",
                Law.VALUE);

        // ---- text ------------------------------------------------------------------------
        group("LENGTH OCTET_LENGTH UNICODE HEX SOUNDEX", 1, 1, EvalMode.ONCE,
                "lang_corefunc: consumes the complete value; HEX/UNHEX are byte-exact",
                Law.VALUE);
        // unhex(X,Y) skips every character listed in Y; both arguments are consumed once.
        put("UNHEX", 1, 2, EvalMode.ONCE,
                "lang_corefunc: unhex(X[,Y]); X is the hex text, Y lists the characters to ignore",
                Law.VALUE, Law.VALUE);
        put("LOWER", 1, 1, EvalMode.ONCE,
                "lang_corefunc: lower(X) folds ASCII only; non-ASCII characters are returned "
                        + "unchanged", Law.VALUE);
        put("UPPER", 1, 1, EvalMode.ONCE,
                "lang_corefunc: upper(X) folds ASCII only; non-ASCII characters are returned "
                        + "unchanged", Law.VALUE);
        // substr() returns text for a text X and a blob for a blob X, so an empty blob must give
        // an empty blob and never NULL; the first argument is a storage-class contract.
        put("SUBSTR", 2, 3, EvalMode.ONCE,
                "lang_corefunc: substr(X,Y[,Z]); the result keeps X's storage class, a negative Y "
                        + "counts from the end, a negative Z is treated as zero",
                Law.STORAGE_CLASS, Law.VALUE, Law.RANGE);
        put("SUBSTRING", 2, 3, EvalMode.ONCE,
                "lang_corefunc: alias of substr; the result keeps X's storage class",
                Law.STORAGE_CLASS, Law.VALUE, Law.RANGE);
        put("TRIM", 1, 2, EvalMode.ONCE,
                "lang_corefunc: trim(X[,Y]) removes the character set Y from both ends",
                Law.VALUE, Law.VALUE);
        put("LTRIM", 1, 2, EvalMode.ONCE, "lang_corefunc: leading characters only",
                Law.VALUE, Law.VALUE);
        put("RTRIM", 1, 2, EvalMode.ONCE, "lang_corefunc: trailing characters only",
                Law.VALUE, Law.VALUE);
        put("INSTR", 2, 2, EvalMode.ONCE, "lang_corefunc: instr(X,Y) byte/character offsets",
                Law.VALUE, Law.VALUE);
        // Z is inserted wherever Y matches, so its value is observable; the clarified documentation
        // only adds that a NULL Z propagates NULL.  It is not a NULL-state-only parameter.
        put("REPLACE", 3, 3, EvalMode.ONCE,
                "lang_corefunc: replace(X,Y,Z); Z replaces every match of Y and a NULL Z yields "
                        + "NULL (documentation clarified)",
                Law.VALUE, Law.VALUE, Law.VALUE);
        put("CHAR", 1, 1024, EvalMode.ONCE,
                "lang_corefunc: char(X,...) builds a string from code points; every argument is "
                        + "consumed", varargs(Law.VALUE));
        put("PRINTF", 1, 1024, EvalMode.ONCE,
                "lang_corefunc: printf(FORMAT,...); 'extra arguments are ignored' when the format "
                        + "has fewer substitutions, and a substitution is never evaluated twice",
                printf());
        put("FORMAT", 1, 1024, EvalMode.ONCE, "lang_corefunc: alias of printf", printf());

        // ---- value/null selection (documented short-circuit) -------------------------------
        put("COALESCE", 1, 1024, EvalMode.ONCE,
                "lang_corefunc: coalesce returns the first non-NULL argument; remaining arguments "
                        + "are not evaluated", coalesce());
        put("IFNULL", 2, 2, EvalMode.ONCE,
                "lang_corefunc: ifnull(A,B) is coalesce(A,B); B is not evaluated when A is non-NULL",
                Law.VALUE, Law.PATH_DEAD);
        put("IIF", 3, 3, EvalMode.ONCE,
                "lang_corefunc: iif(C,A,B) evaluates only the selected branch",
                Law.TRUTH, Law.PATH_DEAD, Law.PATH_DEAD);
        put("IF", 3, 3, EvalMode.ONCE,
                "lang_corefunc: if(C,A,B) shares iif lazy semantics",
                Law.TRUTH, Law.PATH_DEAD, Law.PATH_DEAD);
        // The variadic form is documented on the same page: conditions are evaluated in order and
        // only the selected branch runs, so a five-argument call is covered position by position.
        put("IIF", 5, 5, EvalMode.ONCE,
                "lang_corefunc: iif(C1,V1,C2,V2,...,ELSE) evaluates conditions in order and only "
                        + "the selected branch",
                Law.TRUTH, Law.PATH_DEAD, Law.TRUTH, Law.PATH_DEAD, Law.PATH_DEAD);
        put("IF", 5, 5, EvalMode.ONCE,
                "lang_corefunc: if(...) shares the variadic iif lazy semantics",
                Law.TRUTH, Law.PATH_DEAD, Law.TRUTH, Law.PATH_DEAD, Law.PATH_DEAD);
        put("NULLIF", 2, 2, EvalMode.ONCE,
                "lang_corefunc: nullif(A,B) compares A and B and returns NULL on equality; the "
                        + "second argument is only used for the comparison", Law.VALUE, Law.TRUTH);
        // P never affects the value, but it is range-checked: "0.0 <= P <= 1.0", otherwise an
        // error.  That range is the only constraint a replacement has to respect.
        put("LIKELIHOOD", 2, 2, EvalMode.ONCE,
                "lang_corefunc: likelihood(X,P) is a no-op hint returning X unchanged; P only "
                        + "selects a branch probability, is range checked to 0.0..1.0",
                Law.VALUE, Law.RANGE);
        put("LIKELY", 1, 1, EvalMode.ONCE, "lang_corefunc: likely(X) returns X", Law.VALUE);
        put("UNLIKELY", 1, 1, EvalMode.ONCE, "lang_corefunc: unlikely(X) returns X", Law.VALUE);

        // ---- introspection / storage class ------------------------------------------------
        put("TYPEOF", 1, 1, EvalMode.ONCE, "lang_corefunc: typeof exposes the storage class",
                Law.STORAGE_CLASS);
        // quote() renders the value itself as SQL text (X'..' for blobs, digits for numbers), so a
        // rewrite that changes the value while keeping the storage class is still observable here.
        put("QUOTE", 1, 1, EvalMode.ONCE,
                "lang_corefunc: quote() returns the value rendered as SQL text, which makes the "
                        + "complete value and its storage class observable", Law.VALUE);
        put("ZEROBLOB", 1, 1, EvalMode.ONCE,
                "lang_corefunc: zeroblob(N); N is capped at 1000000000 and negative N is clamped",
                Law.RANGE);

        // ---- state / randomness -----------------------------------------------------------
        put("RANDOM", 0, 0, EvalMode.ONCE, "lang_corefunc: pseudo-random", new Law[0]);
        put("RANDOMBLOB", 1, 1, EvalMode.ONCE, "lang_corefunc: randomblob(N)", Law.RANGE);
        group("CHANGES TOTAL_CHANGES LAST_INSERT_ROWID", 0, 0, EvalMode.ONCE,
                "lang_corefunc: connection state, not a function of arguments", new Law[0]);
        group("SQLITE_VERSION SQLITE_SOURCE_ID", 0, 0, EvalMode.ONCE, "constant", new Law[0]);
        put("SQLITE_COMPILEOPTION_GET", 1, 1, EvalMode.ONCE,
                "lang_corefunc: compileoption_get(N) returns NULL past the end", Law.VALUE);
        put("SQLITE_COMPILEOPTION_USED", 1, 1, EvalMode.ONCE,
                "lang_corefunc: compileoption_used(X)", Law.VALUE);

        // ---- min/max: tie handling is explicitly undocumented ------------------------------
        put("MIN", 2, 1024, EvalMode.ONCE,
                "lang_corefunc: min(X,...) compares values; the storage class returned when two "
                        + "arguments compare equal depends on evaluation order, which the forum "
                        + "thread 1d9f43dca99694e6 confirms is undocumented",
                varargs(Law.UNDEFINED));
        put("MAX", 2, 1024, EvalMode.ONCE, "lang_corefunc: max(X,...) shares the undocumented tie "
                + "behaviour of min", varargs(Law.UNDEFINED));

        // ---- date and time ----------------------------------------------------------------
        group("DATE TIME DATETIME JULIANDAY UNIXEPOCH", 0, 1024, EvalMode.ONCE,
                "lang_datefunc: the first argument is the time value, later arguments are "
                        + "modifiers; an unrecognised modifier is ignored('no change')",
                dateArgs());
        put("STRFTIME", 1, 1024, EvalMode.ONCE,
                "lang_datefunc: strftime(FORMAT,TIME,...); FORMAT is a complete value, modifiers "
                        + "follow the same 'unrecognised modifier is ignored' rule",
                strftime());
        put("TIMEDIFF", 2, 2, EvalMode.ONCE, "lang_datefunc: timediff(A,B)", Law.VALUE, Law.VALUE);

        // ---- JSON -------------------------------------------------------------------------
        put("JSON", 1, 1, EvalMode.ONCE, "json1: json(X) parses the text", Law.VALUE);
        put("JSONB", 1, 1, EvalMode.ONCE, "jsonb: jsonb(X) parses into binary JSON", Law.VALUE);
        put("JSON_VALID", 1, 2, EvalMode.ONCE, "json1: json_valid(X[,FLAGS])",
                Law.VALUE, Law.VALUE);
        put("JSON_TYPE", 1, 2, EvalMode.ONCE, "json1: json_type(X[,PATH])",
                Law.VALUE, Law.VALUE);
        put("JSON_QUOTE", 1, 1, EvalMode.ONCE, "json1: json_quote(X)", Law.VALUE);
        put("JSON_ARRAY", 0, 1024, EvalMode.ONCE, "json1: json_array(...)", varargs(Law.VALUE));
        put("JSON_OBJECT", 0, 1024, EvalMode.ONCE, "json1: json_object(...)", varargs(Law.VALUE));
        put("JSON_ARRAY_LENGTH", 1, 2, EvalMode.ONCE, "json1: json_array_length(X[,PATH])",
                Law.VALUE, Law.VALUE);
        put("JSON_EXTRACT", 2, 1024, EvalMode.ONCE, "json1: json_extract(X,PATH,...)",
                varargs(Law.VALUE));
        put("JSON_REMOVE", 2, 1024, EvalMode.ONCE, "json1: json_remove(X,PATH,...)",
                varargs(Law.VALUE));
        put("JSON_PATCH", 2, 2, EvalMode.ONCE, "json1: json_patch(T,P)", Law.VALUE, Law.VALUE);
        put("JSON_PRETTY", 1, 2, EvalMode.ONCE,
                "json1: json_pretty(X[,INDENT]); INDENT only changes whitespace, so the rendered "
                        + "text stays a complete value", Law.VALUE, Law.VALUE);
        put("JSON_ERROR_POSITION", 1, 1, EvalMode.ONCE, "json1: json_error_position(X)",
                Law.VALUE);
        put("JSON_INSERT", 3, 1024, EvalMode.ONCE,
                "json1: json_insert(X,PATH,VALUE,...); a path that already exists is left "
                        + "unchanged, so VALUE is not consumed on that path", jsonModify(true));
        put("JSON_REPLACE", 3, 1024, EvalMode.ONCE,
                "json1: json_replace(X,PATH,VALUE,...); a path that does not exist is left "
                        + "unchanged, so VALUE is not consumed on that path", jsonModify(false));
        put("JSON_SET", 3, 1024, EvalMode.ONCE,
                "json1: json_set(X,PATH,VALUE,...) inserts or replaces, VALUE is always consumed",
                varargs(Law.VALUE));
        put("JSONB_INSERT", 3, 1024, EvalMode.ONCE, "jsonb: binary twin of json_insert",
                jsonModify(true));
        put("JSONB_REPLACE", 3, 1024, EvalMode.ONCE, "jsonb: binary twin of json_replace",
                jsonModify(false));
        put("JSONB_SET", 3, 1024, EvalMode.ONCE, "jsonb: binary twin of json_set",
                varargs(Law.VALUE));

        // ---- pattern matching and concatenation ---------------------------------------------
        put("LIKE", 2, 3, EvalMode.ONCE,
                "lang_expr: X LIKE Y [ESCAPE Z]; ASCII case folding only, and the pattern is a "
                        + "complete value", Law.VALUE, Law.VALUE, Law.VALUE);
        put("GLOB", 2, 2, EvalMode.ONCE,
                "lang_expr: X GLOB Y; the pattern is a complete value and matching is case "
                        + "sensitive", Law.VALUE, Law.VALUE);
        put("CONCAT", 0, 1024, EvalMode.ONCE,
                "lang_corefunc: concat(...) concatenates every argument; a NULL argument is "
                        + "treated as an empty string on this path", varargs(Law.VALUE));
        put("CONCAT_WS", 1, 1024, EvalMode.ONCE,
                "lang_corefunc: concat_ws(SEP,...); SEP is consumed once, every value argument is "
                        + "consumed and NULL values are skipped", varargs(Law.VALUE));
        put("MEDIAN", 1, 1, EvalMode.PER_ROW, "aggregate: median(X)", Law.VALUE);
        put("JSON_GROUP_ARRAY", 1, 1, EvalMode.PER_ROW,
                "json1: json_group_array(X) over a group", Law.VALUE);
        put("JSON_GROUP_OBJECT", 2, 2, EvalMode.PER_ROW,
                "json1: json_group_object(NAME,VALUE)", Law.VALUE, Law.VALUE);
        put("JSONB_ARRAY", 0, 1024, EvalMode.ONCE, "jsonb: jsonb_array(...)", varargs(Law.VALUE));
        put("JSONB_OBJECT", 0, 1024, EvalMode.ONCE, "jsonb: jsonb_object(...)", varargs(Law.VALUE));
        put("JSONB_EXTRACT", 2, 1024, EvalMode.ONCE, "jsonb: jsonb_extract(X,PATH,...)",
                varargs(Law.VALUE));
        put("JSONB_REMOVE", 2, 1024, EvalMode.ONCE, "jsonb: jsonb_remove(X,PATH,...)",
                varargs(Law.VALUE));
        put("JSONB_PATCH", 2, 2, EvalMode.ONCE, "jsonb: jsonb_patch(T,P)", Law.VALUE, Law.VALUE);
        put("JSONB_GROUP_ARRAY", 1, 1, EvalMode.PER_ROW, "jsonb: jsonb_group_array(X)", Law.VALUE);
        put("JSONB_GROUP_OBJECT", 2, 2, EvalMode.PER_ROW, "jsonb: jsonb_group_object(NAME,VALUE)",
                Law.VALUE, Law.VALUE);
        put("JSONB_QUOTE", 1, 1, EvalMode.ONCE, "jsonb: jsonb_quote(X)", Law.VALUE);
        put("JSONB_TYPE", 1, 2, EvalMode.ONCE, "jsonb: jsonb_type(X[,PATH])", Law.VALUE, Law.VALUE);
        put("JSONB_VALID", 1, 2, EvalMode.ONCE, "jsonb: jsonb_valid(X[,FLAGS])", Law.VALUE,
                Law.VALUE);
        put("JSONB_ARRAY_LENGTH", 1, 2, EvalMode.ONCE, "jsonb: jsonb_array_length(X[,PATH])",
                Law.VALUE, Law.VALUE);
        put("JSONB_PRETTY", 1, 2, EvalMode.ONCE, "jsonb: jsonb_pretty(X[,INDENT])", Law.VALUE,
                Law.VALUE);
        put("JSONB_ERROR_POSITION", 1, 1, EvalMode.ONCE, "jsonb: jsonb_error_position(X)",
                Law.VALUE);

        // ---- aggregates and window functions -----------------------------------------------
        put("COUNT", 1, 1, EvalMode.PER_ROW, "lang_aggfunc: count(X) only distinguishes NULL from "
                + "non-NULL", Law.NULL_STATE);
        group("SUM TOTAL AVG", 1, 1, EvalMode.PER_ROW, "lang_aggfunc: numeric accumulation",
                Law.VALUE);
        put("GROUP_CONCAT", 1, 2, EvalMode.PER_ROW,
                "lang_aggfunc: group_concat(X[,Y]); Y is a separator applied between values",
                Law.VALUE, Law.VALUE);
        put("STRING_AGG", 2, 2, EvalMode.PER_ROW, "lang_aggfunc: string_agg(X,Y)", Law.VALUE,
                Law.VALUE);
        put("MAX", 1, 1, EvalMode.PER_ROW,
                "lang_aggfunc: max(X) over a group; a bare column in an aggregate select is "
                        + "ambiguous, so evaluation order is not part of the contract",
                Law.UNDEFINED);
        put("MIN", 1, 1, EvalMode.PER_ROW, "lang_aggfunc: min(X) over a group, same ambiguity",
                Law.UNDEFINED);
        group("ROW_NUMBER RANK DENSE_RANK PERCENT_RANK CUME_DIST", 0, 0, EvalMode.ONCE,
                "window: value depends on the window ordering", new Law[0]);
        put("NTILE", 1, 1, EvalMode.ONCE, "window: ntile(N)", Law.RANGE);
        group("LAG LEAD", 1, 3, EvalMode.ONCE,
                "window: lag/lead(X[,OFFSET[,DEFAULT]]); OFFSET selects the row, DEFAULT is only "
                        + "used when that row is out of range", Law.VALUE, Law.RANGE,
                Law.PATH_DEAD);
        group("FIRST_VALUE LAST_VALUE", 1, 1, EvalMode.ONCE, "window: value of a frame edge",
                Law.VALUE);
        put("NTH_VALUE", 2, 2, EvalMode.ONCE, "window: nth_value(X,N)", Law.VALUE, Law.RANGE);
        group("PERCENTILE PERCENTILE_CONT PERCENTILE_DISC", 2, 2, EvalMode.ONCE,
                "aggregate: percentile(Y,P); P is a fraction clamped to [0,1]", Law.VALUE,
                Law.RANGE);
    }

    private static Law[] varargs(Law law) {
        Law[] arguments = new Law[8];
        java.util.Arrays.fill(arguments, law);
        return arguments;
    }

    private static Law[] printf() {
        Law[] arguments = varargs(Law.PATH_DEAD);
        arguments[0] = Law.VALUE;
        return arguments;
    }

    private static Law[] coalesce() {
        Law[] arguments = varargs(Law.PATH_DEAD);
        arguments[0] = Law.VALUE;
        return arguments;
    }

    private static Law[] dateArgs() {
        Law[] arguments = varargs(Law.PATH_DEAD);
        arguments[0] = Law.VALUE;
        return arguments;
    }

    private static Law[] strftime() {
        Law[] arguments = varargs(Law.PATH_DEAD);
        arguments[0] = Law.VALUE;
        arguments[1] = Law.VALUE;
        return arguments;
    }

    private static Law[] jsonModify(boolean insert) {
        Law[] arguments = varargs(Law.VALUE);
        arguments[0] = Law.VALUE;
        arguments[1] = Law.VALUE;
        // Path/value pairs repeat; the value slot of each pair is the conditional one.
        for (int i = 2; i < arguments.length; i++) {
            arguments[i] = i % 2 == 0 ? Law.PATH_DEAD : Law.VALUE;
        }
        if (insert) {
            return arguments;
        }
        return arguments;
    }

    /** Law for one argument position, or null when the function is not documented here. */
    /**
     * Layer one of the class-coverage design: the law of a parameter position also says which
     * value classes its contract is sensitive to.  A class that is declared here but never
     * presented at the position makes the law untestable, however many candidates are planned.
     * The list is derived from the law itself, so no function needs its own entry.
     */
    public static java.util.List<String> valueClasses(String function,int arity,int argument) {
        Law l=law(function,arity,argument);
        if(l==null)return java.util.Collections.emptyList();
        switch(l) {
        case STORAGE_CLASS:
            // Only these three force NULL; numeric-looking strings, integers and reals are
            // legitimate inputs for a math function and must never be asserted against NULL.
            return java.util.Arrays.asList("NULL","BLOB","TEXT_NONNUMERIC");
        case RANGE:
            return java.util.Arrays.asList("INTEGER","REAL","TEXT_NONNUMERIC");
        case TRUTH:
            return java.util.Arrays.asList("INTEGER","NULL");
        case NULL_STATE:
            return java.util.Arrays.asList("NULL","INTEGER");
        case DEAD:
        case PATH_DEAD:
            return java.util.Collections.emptyList();
        default:
            return java.util.Arrays.asList("NULL","INTEGER","REAL","TEXT","BLOB");
        }
    }

    public static Law law(String function, int arity, int argument) {
        Entry entry = entry(function, arity);
        if (entry == null || argument < 0 || entry.arguments.length == 0) {
            return entry == null ? null : Law.VALUE;
        }
        if (argument < entry.arguments.length) {
            return entry.arguments[argument];
        }
        // Beyond the transcribed array the last declared law repeats (varargs functions).
        return entry.arguments[entry.arguments.length - 1];
    }

    public static EvalMode eval(String function, int arity) {
        Entry entry = entry(function, arity);
        return entry == null ? EvalMode.ANY : entry.eval;
    }

    public static String evidence(String function, int arity) {
        Entry entry = entry(function, arity);
        return entry == null ? "no documented law for this signature" : entry.evidence;
    }

    public static boolean documented(String function, int arity) {
        return entry(function, arity) != null;
    }

    private static Entry entry(String function, int arity) {
        if (function == null) {
            return null;
        }
        List<Entry> entries = TABLE.get(function.toUpperCase(Locale.ROOT));
        if (entries == null) {
            return null;
        }
        Entry best = null;
        for (Entry candidate : entries) {
            if (arity < candidate.minArity || arity > candidate.maxArity) {
                continue;
            }
            if (best == null || candidate.maxArity - candidate.minArity < best.maxArity
                    - best.minArity) {
                best = candidate;
            }
        }
        return best;
    }

    /**
     * Promote a conditional law to an unconditional one when the guard itself is a literal, so the
     * path is decided statically: {@code iif(1,a,b)} never evaluates b, {@code coalesce(7,x)} never
     * evaluates x, {@code printf('no substitutions',x)} ignores x.
     *
     * @return {@link Law#DEAD} when the argument provably cannot influence the result, otherwise
     *         null (no promotion).
     */
    public static Law staticallyDead(String function, int arity, int argument, List<String> args) {
        if (function == null || args == null || argument < 0 || argument >= args.size()) {
            return null;
        }
        String name = function.toUpperCase(Locale.ROOT);
        if (("IIF".equals(name) || "IF".equals(name)) && arity == 3 && argument > 0) {
            Boolean truth = literalTruth(args.get(0));
            if (truth == null) {
                return null;
            }
            boolean taken = truth ? argument == 1 : argument == 2;
            return taken ? null : Law.DEAD;
        }
        if (("COALESCE".equals(name) || "IFNULL".equals(name)) && argument > 0) {
            for (int j = 0; j < argument; j++) {
                if (isNonNullLiteral(args.get(j))) {
                    return Law.DEAD;
                }
            }
            return null;
        }
        if (("PRINTF".equals(name) || "FORMAT".equals(name)) && argument > 0) {
            int conversions = literalConversions(args.get(0));
            return conversions >= 0 && argument > conversions ? Law.DEAD : null;
        }
        return null;
    }

    /** Truth value of a literal, or null when the text is not a decidable literal. */
    private static Boolean literalTruth(String text) {
        String value = unwrap(text);
        if (value == null || value.isEmpty()) {
            return null;
        }
        if (value.equalsIgnoreCase("null")) {
            return Boolean.FALSE;
        }
        try {
            double number = Double.parseDouble(value);
            return number != 0.0;
        } catch (NumberFormatException ignored) {
            // fall through: quoted text has a numeric-prefix truth value, which is not worth
            // modelling for a guard decision.
        }
        return null;
    }

    /** True only for a literal that is definitely not NULL. */
    private static boolean isNonNullLiteral(String text) {
        String value = unwrap(text);
        if (value == null || value.isEmpty() || value.equalsIgnoreCase("null")) {
            return false;
        }
        if (value.startsWith("'") && value.length() >= 2) {
            return true;
        }
        if ((value.startsWith("x'") || value.startsWith("X'")) && value.endsWith("'")) {
            return true;
        }
        try {
            Double.parseDouble(value);
            return true;
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    /** Number of substitutions in a literal format string, or -1 when it is not a literal. */
    private static int literalConversions(String text) {
        String value = unwrap(text);
        if (value == null || value.length() < 2 || value.charAt(0) != '\'') {
            return -1;
        }
        int count = 0;
        for (int i = 1; i < value.length() - 1; i++) {
            if (value.charAt(i) != '%') {
                continue;
            }
            if (i + 1 < value.length() - 1 && value.charAt(i + 1) == '%') {
                i++;
                continue;
            }
            count++;
            // Skip the conversion body (flags, width, precision, length, type).
            while (i + 1 < value.length() - 1 && !isConversionType(value.charAt(i + 1))) {
                i++;
            }
            i++;
        }
        return count;
    }

    private static boolean isConversionType(char c) {
        return "diouxXeEfgGqsc%%".indexOf(c) >= 0;
    }

    /** Strip balanced parentheses so {@code (1)} is recognised as a literal. */
    private static String unwrap(String text) {
        if (text == null) {
            return null;
        }
        String value = text.trim();
        while (value.length() > 1 && value.charAt(0) == '('
                && value.charAt(value.length() - 1) == ')' && enclosesAll(value)) {
            value = value.substring(1, value.length() - 1).trim();
        }
        return value;
    }

    private static boolean enclosesAll(String text) {
        int depth = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0 && i < text.length() - 1) {
                    return false;
                }
            }
            if (depth < 0) {
                return false;
            }
        }
        return depth == 0;
    }

    /** One line per transcribed argument law, useful as an auditable inventory. */
    public static List<String> inventory() {
        List<String> lines = new ArrayList<>();
        for (List<Entry> entries : TABLE.values()) {
            for (Entry entry : entries) {
                StringBuilder arguments = new StringBuilder();
                for (int i = 0; i < entry.arguments.length; i++) {
                    if (i > 0) {
                        arguments.append(' ');
                    }
                    arguments.append(entry.arguments[i]);
                }
                lines.add(entry.function + "\t" + entry.minArity + "-" + entry.maxArity + "\t"
                        + entry.eval + "\t" + arguments + "\t" + entry.evidence);
            }
        }
        return lines;
    }

    public static int functionCount() {
        return TABLE.size();
    }

    /** Registered injectable functions that this table does not cover yet, for the startup audit. */
    public static String unclassified() {
        int missing = 0;
        StringBuilder names = new StringBuilder();
        for (String function : SQLite3_PST_FPSMRegistry.getAllRegisteredFunctions()) {
            if (TABLE.containsKey(function.toUpperCase(Locale.ROOT))) {
                continue;
            }
            missing++;
            if (names.length() < 240) {
                if (names.length() > 0) {
                    names.append(',');
                }
                names.append(function);
            }
        }
        return missing + " [" + names + "]";
    }
}
