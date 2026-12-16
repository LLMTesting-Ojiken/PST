package sqlancer.sqlite3.oracle.FRT.PST_BRANCH;

import java.util.Collections;
import java.util.List;

import sqlancer.Randomly;

/** NULL-safe Boolean identities and expression-rich seed predicates, adapted from TiDB PST. */
public final class SQLite3_PST_ConditionGenerator {
    private SQLite3_PST_ConditionGenerator() { }
    private static final int MAX_DEPTH = Math.max(0, Math.min(4, Integer.getInteger("pst.sqlite.predicateDepth", 1)));
    public static String generateAlwaysTrue() { return generateAlwaysTrue(Collections.emptyList()); }
    public static String generateAlwaysFalse() { return generateAlwaysFalse(Collections.emptyList()); }
    public static String generateAlwaysTrue(List<String> columns) { return tree(true, columns, 0); }
    public static String generateAlwaysFalse(List<String> columns) { return tree(false, columns, 0); }
    private static String tree(boolean truth, List<String> columns, int depth) {
        if (depth >= MAX_DEPTH || Randomly.getBoolean()) { return leaf(truth, columns); }
        int kind = Randomly.fromOptions(0, 1, 2);
        if (kind == 0) { return "(NOT " + tree(!truth, columns, depth + 1) + ")"; }
        if (kind == 1) {
            return "(" + tree(truth, columns, depth + 1) + (truth ? " AND " : " OR ")
                    + tree(truth, columns, depth + 1) + ")";
        }
        return "(" + tree(truth, columns, depth + 1) + (truth ? " OR " : " AND ")
                + tree(!truth, columns, depth + 1) + ")";
    }
    private static final int EXPRESSION_DEPTH = Math.max(1, Math.min(4,
            Integer.getInteger("pst.sqlite.identityExpressionDepth", 1)));

    private static List<String> validColumns(List<String> columns) {
        List<String> result = new java.util.ArrayList<>();
        if (columns != null) for (String column : columns) {
            if (column != null && column.matches("[A-Za-z_][A-Za-z_0-9]*\\.(?:[A-Za-z_][A-Za-z_0-9]*|\"(?:[^\"]|\"\")+\")")
                    && !result.contains(column)) result.add(column);
        }
        return result;
    }

    /** Total, deterministic expression vocabulary. Numeric operands are bounded
     * before ABS/arithmetic; text operands use bounded ASCII hex, including BLOBs. */
    public static String mixedExpression(List<String> columns, boolean numeric) {
        List<String> safe = validColumns(columns);
        String column = safe.isEmpty() ? null : Randomly.fromList(safe);
        String value = numeric
                ? (column == null ? Integer.toString(Randomly.fromOptions(-37, 0, 13, 91))
                : "COALESCE(CAST(" + column + " AS INTEGER) % 1000, 0)")
                : (column == null ? "'pst_" + Randomly.fromOptions(13, 29, 47) + "'"
                : "SUBSTR(HEX(" + column + "), 1, 64)");
        int levels = (int) Randomly.getNotCachedInteger(1, EXPRESSION_DEPTH + 1);
        for (int depth = 0; depth < levels; depth++) {
            String other = safe.isEmpty() ? "17" : "COALESCE(CAST("
                    + Randomly.fromList(safe) + " AS INTEGER) % 1000, 0)";
            int salt = Randomly.fromOptions(3, 7, 11, 19);
            if (numeric) switch (Randomly.fromOptions(0, 1, 2, 3, 4, 5)) {
                case 0: value = "ABS((" + value + ") % 1000)"; break;
                case 1: value = "((" + value + ") % 1000 + (" + other + ") % " + salt + ")"; break;
                case 2: value = "LENGTH(HEX(" + value + "))"; break;
                case 3: value = "COALESCE(NULLIF((" + value + "), " + salt + "), " + other + ")"; break;
                case 4: value = "CASE WHEN (" + other + ") < 0 THEN -(" + value + ") ELSE (" + value + ") END"; break;
                default: value = "ROUND((" + value + ") / " + salt + ".0, 2)"; break;
            } else switch (Randomly.fromOptions(0, 1, 2, 3, 4, 5)) {
                case 0: value = "LOWER(" + value + ")"; break;
                case 1: value = "UPPER(TRIM(" + value + ", '0 '))"; break;
                case 2: value = "SUBSTR(" + value + ", 1, 1 + ABS((" + other + ") % 32))"; break;
                case 3: value = "REPLACE(" + value + ", '" + salt + "', 'x')"; break;
                case 4: value = "COALESCE(NULLIF(" + value + ", ''), HEX(" + other + "))"; break;
                default: value = "(" + value + " || SUBSTR(HEX(" + other + "), 1, 8))"; break;
            }
        }
        return value;
    }

    private static String leaf(boolean truth, List<String> columns) {
        String a = mixedExpression(columns, Randomly.getBoolean());
        String b = mixedExpression(columns, Randomly.getBoolean());
        String identity;
        switch (Randomly.fromOptions(0, 1, 2, 3, 4, 5)) {
            case 0: identity = "((" + a + ") IS (" + b + ") OR (" + a + ") IS NOT (" + b + "))"; break;
            case 1: identity = "((" + a + ") IS NULL OR (" + a + ") IS NOT NULL)"; break;
            case 2: identity = "(CASE WHEN (" + a + ") IS (" + b + ") THEN 1 ELSE 1 END = 1)"; break;
            case 3: identity = "(COALESCE(NULLIF((" + a + "), (" + a + ")), 1) IS 1)"; break;
            case 4: identity = "EXISTS (SELECT 1 WHERE (" + a + ") IS (" + a + "))"; break;
            default: identity = "(LENGTH(HEX(" + a + ")) >= 0 AND (" + b + ") IS (" + b + "))"; break;
        }
        return truth ? identity : "(NOT (" + identity + "))";
    }

    /** A Boolean tree keeps strings, identifiers and scalar expressions in opaque leaves. */
    public static final class PredicateNode {
        private final String operator;
        private final String atom;
        private final PredicateNode left, right;
        private PredicateNode(String operator, String atom, PredicateNode left, PredicateNode right) {
            this.operator = operator; this.atom = atom; this.left = left; this.right = right;
        }
        public String sql() {
            if (operator == null) { return "(" + atom + ")"; }
            if ("NOT".equals(operator)) { return "(NOT " + left.sql() + ")"; }
            return "(" + left.sql() + " " + operator + " " + right.sql() + ")";
        }
    }
    public static PredicateNode atom(String sql) { return new PredicateNode(null, sql, null, null); }
    public static PredicateNode and(PredicateNode a, PredicateNode b) { return binary("AND", a, b); }
    public static PredicateNode or(PredicateNode a, PredicateNode b) { return binary("OR", a, b); }
    public static PredicateNode not(PredicateNode a) { return new PredicateNode("NOT", null, a, null); }
    private static PredicateNode binary(String op, PredicateNode a, PredicateNode b) {
        return new PredicateNode(op, null, a, b);
    }

    /** True/false expressions remain total under SQLite's three-valued Boolean semantics. */
    public static PredicateNode identityTree(boolean truth, List<String> columns) {
        return parsePredicate(tree(truth, columns, 0));
    }

    /** Diverse tautologies containing CASE, EXISTS, NOT and inactive branches. */
    public static PredicateNode complexIdentity(List<String> columns, int strategy) {
        PredicateNode t = identityTree(true, columns), f = identityTree(false, columns);
        String dead = inactiveExpression(columns, strategy);
        switch (Math.floorMod(strategy, 6)) {
            case 0: return or(t, and(f, atom("(" + dead + ") IS NOT NULL")));
            case 1: return and(t, atom("CASE WHEN " + f.sql() + " THEN " + dead + " ELSE 1 END = 1"));
            case 2: return atom("EXISTS (SELECT 1 WHERE " + t.sql() + ")");
            case 3: return not(and(f, not(t)));
            case 4: return atom("COALESCE((SELECT 1 WHERE " + f.sql() + "), 1) = 1");
            default: return and(or(t, f), not(or(f, and(f, t))));
        }
    }

    /** Built-in-only inactive payloads: no undefined functions, volatility or external state. */
    public static String inactiveExpression(List<String> columns, int strategy) {
        String value = mixedExpression(columns, Math.floorMod(strategy, 2) == 0);
        switch (Math.floorMod(strategy, 6)) {
            case 0: return "COALESCE(LENGTH(HEX(" + value + ")), 17)";
            case 1: return "(SELECT " + value + " WHERE " + generateAlwaysFalse(columns) + ")";
            case 2: return "CASE WHEN (" + value + ") IS NULL THEN 'inactive' ELSE TYPEOF(" + value + ") END";
            case 3: return "(SELECT LENGTH(HEX(" + value + ")) WHERE " + generateAlwaysTrue(columns) + ")";
            case 4: return "SUBSTR(QUOTE(" + value + "), 1, 8)";
            default: return "COALESCE(NULLIF((" + value + "), (" + value + ")), X'00FF')";
        }
    }

    /**
     * A scoped Boolean parser, not a complete SQL parser. CASE and BETWEEN stay opaque;
     * parentheses in strings, identifiers, comments and subqueries are masked or skipped.
     */
    public static PredicateNode parsePredicate(String predicate) {
        return parsePredicate(predicate.trim(), 0);
    }
    private static PredicateNode parsePredicate(String predicate, int depth) {
        String s = predicate.trim();
        while (s.startsWith("(") && SQLite3_PST_ParameterFolder.findMatchingParen(s, 0) == s.length() - 1) {
            s = s.substring(1, s.length() - 1).trim();
        }
        if (depth >= 16 || s.isEmpty()) { return atom(s.isEmpty() ? "1" : s); }
        if (SQLite3_PST_ParameterFolder.topLevelKeyword(s, "CASE") >= 0
                || SQLite3_PST_ParameterFolder.topLevelKeyword(s, "BETWEEN") >= 0) { return atom(s); }
        for (String op : new String[] { "OR", "AND" }) {
            int split = SQLite3_PST_ParameterFolder.topLevelKeyword(s, op);
            if (split > 0 && split + op.length() < s.length()) {
                return binary(op, parsePredicate(s.substring(0, split), depth + 1),
                        parsePredicate(s.substring(split + op.length()), depth + 1));
            }
        }
        if (SQLite3_PST_ParameterFolder.topLevelKeyword(s, "NOT") == 0) {
            return not(parsePredicate(s.substring(3), depth + 1));
        }
        return atom(s);
    }

    public static PredicateNode transform(PredicateNode node, int strategy) {
        switch (Math.floorMod(strategy, 5)) {
            case 0: return reverse(node, 0);
            case 1: return reassociate(node, 0);
            case 2: return deMorgan(node, false, 0);
            case 3: return distribute(node);
            default: return not(not(reverse(reassociate(node, 0), 0)));
        }
    }
    private static PredicateNode reverse(PredicateNode n, int depth) {
        if (n.operator == null || depth >= 16) { return n; }
        if ("NOT".equals(n.operator)) { return not(reverse(n.left, depth + 1)); }
        return binary(n.operator, reverse(n.right, depth + 1), reverse(n.left, depth + 1));
    }
    private static PredicateNode reassociate(PredicateNode n, int depth) {
        if (n.operator == null || depth >= 16) { return n; }
        if ("NOT".equals(n.operator)) { return not(reassociate(n.left, depth + 1)); }
        List<PredicateNode> parts = new java.util.ArrayList<>();
        collect(n, n.operator, parts, depth);
        PredicateNode out = reassociate(parts.get(parts.size() - 1), depth + 1);
        for (int i = parts.size() - 2; i >= 0; i--) {
            out = binary(n.operator, reassociate(parts.get(i), depth + 1), out);
        }
        return out;
    }
    private static void collect(PredicateNode n, String op, List<PredicateNode> out, int depth) {
        if (op.equals(n.operator) && depth < 16) {
            collect(n.left, op, out, depth + 1); collect(n.right, op, out, depth + 1);
        } else { out.add(n); }
    }
    private static PredicateNode deMorgan(PredicateNode n, boolean negated, int depth) {
        if (n.operator == null || depth >= 16) { return negated ? not(n) : n; }
        if ("NOT".equals(n.operator)) { return deMorgan(n.left, !negated, depth + 1); }
        if (negated) {
            return binary("AND".equals(n.operator) ? "OR" : "AND",
                    deMorgan(n.left, true, depth + 1), deMorgan(n.right, true, depth + 1));
        }
        // Introduce the dual form, rather than merely simplifying an existing NOT.
        return not(binary("AND".equals(n.operator) ? "OR" : "AND",
                deMorgan(n.left, true, depth + 1), deMorgan(n.right, true, depth + 1)));
    }
    private static PredicateNode distribute(PredicateNode n) {
        if (n.operator == null || "NOT".equals(n.operator)) { return n; }
        String opposite = "AND".equals(n.operator) ? "OR" : "AND";
        if (opposite.equals(n.right.operator)) {
            return binary(opposite, binary(n.operator, n.left, n.right.left),
                    binary(n.operator, n.left, n.right.right));
        }
        if (opposite.equals(n.left.operator)) {
            return binary(opposite, binary(n.operator, n.left.left, n.right),
                    binary(n.operator, n.left.right, n.right));
        }
        return binary(n.operator, reverse(n.left, 0), reverse(n.right, 0));
    }

    /** These predicates may filter rows; they are seed context, never used as rewrite identities. */
    public static String generatePredicate(List<String> columns) {
        if (columns == null || columns.isEmpty()) { return generateAlwaysTrue(); }
        String c = Randomly.fromList(columns);
        switch (Randomly.fromOptions(0, 1, 2, 3, 4, 5, 6)) {
            case 0: return generateAlwaysTrue(columns);
            case 1: return "(" + c + " IS NOT NULL)";
            case 2: return "(COALESCE(CAST(" + c + " AS REAL), 0) BETWEEN -1000 AND 1000)";
            case 3: return "(CAST(" + c + " AS TEXT) LIKE '%0%' OR " + c + " IS NULL)";
            case 4: return "(TYPEOF(" + c + ") IN ('integer', 'real', 'null'))";
            case 5: return "(CASE WHEN " + c + " IS NULL THEN 1 ELSE LENGTH(CAST(" + c + " AS TEXT)) > 0 END)";
            default: return "((" + c + " IS NULL) OR (COALESCE(CAST(" + c + " AS INTEGER), 0) % 3 IN (0, 1)))";
        }
    }
}
