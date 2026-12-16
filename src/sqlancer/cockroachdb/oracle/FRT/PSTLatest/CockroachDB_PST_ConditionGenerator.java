package sqlancer.cockroachdb.oracle.FRT.PSTLatest;

import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * Generates SQL three-valued-logic-safe predicates for PST transformations.
 *
 * The predicates deliberately avoid evaluating arbitrary column expressions:
 * casts, overflow, volatile functions and type-specific operators can fail even
 * inside an apparently redundant branch. Keeping the identities constant-only
 * prevents those failures from being misclassified as DBMS bugs.
 */
public final class CockroachDB_PST_ConditionGenerator {

    private static final Random RANDOM = new Random();
    private static final int MAX_DEPTH = Math.max(0,
            Math.min(4, Integer.getInteger("pst.cockroachdb.conditionDepth", 2)));

    private CockroachDB_PST_ConditionGenerator() {
    }

    public static String generateAlwaysTrue(List<String> availableColumns) {
        return generate(true, 0, availableColumns);
    }

    public static String generateAlwaysFalse(List<String> availableColumns) {
        return generate(false, 0, availableColumns);
    }

    private static String generate(boolean truth, int depth, List<String> cols) {
        if (depth >= MAX_DEPTH || RANDOM.nextInt(4) == 0) {
            return atom(truth, cols);
        }
        switch (RANDOM.nextInt(6)) {
            case 0:
                return "(NOT (" + generate(!truth, depth + 1, cols) + "))";
            case 1:
                return truth
                        ? "(" + generate(true, depth + 1, cols) + " AND " + generate(true, depth + 1, cols) + ")"
                        : "(" + generate(false, depth + 1, cols) + " AND " + generate(true, depth + 1, cols) + ")";
            case 2:
                return truth
                        ? "(" + generate(true, depth + 1, cols) + " OR " + generate(false, depth + 1, cols) + ")"
                        : "(" + generate(false, depth + 1, cols) + " OR " + generate(false, depth + 1, cols) + ")";
            case 3:
                return "(CASE WHEN " + generate(true, depth + 1, cols)
                        + " THEN " + (truth ? "TRUE" : "FALSE") + " ELSE NULL END)";
            case 4:
                return "(COALESCE(NULL::BOOL, " + generate(truth, depth + 1, cols) + "))";
            default:
                return "(" + generate(truth, depth + 1, cols) + " IS TRUE)";
        }
    }

    private static String atom(boolean truth, List<String> cols) {
        if (cols != null && !cols.isEmpty() && RANDOM.nextInt(3) == 0) {
            String col = cols.get(RANDOM.nextInt(cols.size()));
            // Both branches are total for any SQL column type, including NULL.
            String x = "(CASE WHEN (" + col + ") IS NULL THEN TRUE ELSE (" + col + ") IS NOT NULL END)";
            String complex = "(LENGTH(COALESCE((" + x + ")::STRING, '')) >= 0)";
            return truth ? "(" + complex + " AND ((" + col + ") IS NULL OR (" + col + ") IS NOT NULL))"
                    : "(NOT (" + complex + "))";
        }
        int n = RANDOM.nextInt(100) + 1;
        switch (RANDOM.nextInt(10)) {
            case 0:
                return truth ? "TRUE" : "FALSE";
            case 1:
                return truth ? "(1 = 1)" : "(1 = 0)";
            case 2:
                return truth ? "(NULL IS NULL)" : "(NULL IS NOT NULL)";
            case 3:
                return truth ? "(NULL IS NOT DISTINCT FROM NULL)"
                        : "(NULL IS DISTINCT FROM NULL)";
            case 4:
                return truth ? "(" + n + " BETWEEN " + (n - 1) + " AND " + (n + 1) + ")"
                        : "(" + n + " BETWEEN " + (n + 1) + " AND " + (n + 2) + ")";
            case 5:
                return truth ? "(COALESCE(NULL::INT8, " + n + ") = " + n + ")"
                        : "(COALESCE(NULL::INT8, " + n + ") <> " + n + ")";
            case 6:
                return truth ? "(ABS(-" + n + ") >= 0)" : "(ABS(-" + n + ") < 0)";
            case 7:
                return truth ? "(LENGTH('abc') = 3)" : "(LENGTH('abc') < 0)";
            case 8:
                return truth ? "(CASE WHEN TRUE THEN 1 ELSE 0 END = 1)"
                        : "(CASE WHEN TRUE THEN 1 ELSE 0 END = 0)";
            default:
                return truth
                        ? "((NOT (NULL::BOOL)) IS NOT TRUE)"
                        : "((NULL::BOOL) IS TRUE)";
        }
    }

    /** A true predicate containing a dead, semantically false branch. */
    public static String generateIdentityPreservedDeadZone(List<String> availableColumns) {
        String t = generateAlwaysTrue(availableColumns);
        String f = generateAlwaysFalse(availableColumns);
        switch (RANDOM.nextInt(4)) {
            case 0:
                return "((" + t + ") OR (" + f + "))";
            case 1:
                return "(CASE WHEN " + f + " THEN FALSE ELSE " + t + " END)";
            case 2:
                return "(COALESCE(NULL::BOOL, " + t + ") AND NOT (" + f + "))";
            default:
                return "((" + t + ") AND (" + f + " IS FALSE))";
        }
    }

    /**
     * Reorders only a simple, explicitly parenthesized boolean conjunction or
     * disjunction. More complex SQL is returned unchanged: textual rewrites
     * across subqueries, strings or function calls are not reliably safe.
     */
    public static String reorderPredicateTree(String sql) {
        if (sql == null || sql.isEmpty()) {
            return sql;
        }
        String upper = sql.toUpperCase(Locale.ROOT);
        int where = upper.indexOf(" WHERE ");
        if (where < 0) {
            return sql;
        }
        int start = where + 7;
        while (start < sql.length() && Character.isWhitespace(sql.charAt(start))) {
            start++;
        }
        if (start >= sql.length() || sql.charAt(start) != '(') {
            return sql;
        }
        int close = matchingParen(sql, start);
        if (close < 0) {
            return sql;
        }
        String inside = sql.substring(start + 1, close).trim();
        String reordered = reorderSimple(inside);
        if (reordered == null) {
            return sql;
        }
        return sql.substring(0, start + 1) + reordered + sql.substring(close);
    }

    private static String reorderSimple(String input) {
        // Only constant boolean atoms: no side effects, casts or SQL errors.
        String s = input.trim();
        for (String operator : new String[] { " AND ", " OR " }) {
            int at = s.toUpperCase(Locale.ROOT).indexOf(operator);
            if (at < 0 || s.toUpperCase(Locale.ROOT).indexOf(operator, at + operator.length()) >= 0) {
                continue;
            }
            String left = s.substring(0, at).trim();
            String right = s.substring(at + operator.length()).trim();
            if (booleanLiteral(left) && booleanLiteral(right)) {
                return right + operator + left;
            }
        }
        return null;
    }

    private static boolean booleanLiteral(String s) {
        return "TRUE".equalsIgnoreCase(s) || "FALSE".equalsIgnoreCase(s);
    }

    private static int matchingParen(String s, int start) {
        int depth = 0;
        boolean single = false;
        boolean quoted = false;
        for (int i = start; i < s.length(); i++) {
            char c = s.charAt(i);
            if (single) {
                if (c == '\'') {
                    if (i + 1 < s.length() && s.charAt(i + 1) == '\'') {
                        i++;
                    } else {
                        single = false;
                    }
                }
            } else if (quoted) {
                if (c == '"') {
                    quoted = false;
                }
            } else if (c == '\'') {
                single = true;
            } else if (c == '"') {
                quoted = true;
            } else if (c == '(') {
                depth++;
            } else if (c == ')' && --depth == 0) {
                return i;
            }
        }
        return -1;
    }
}
