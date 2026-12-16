package sqlancer.sqlite3.oracle.FRT.PST_F;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import sqlancer.Randomly;
import sqlancer.sqlite3.oracle.FRT.PST_F.SQLite3_PST_F_Laws.Law;

/** 在 S 的投影里随机挑一个列引用，把目标函数嵌套到该列上；函数按使用次数均匀轮流选中。 */
public final class SQLite3_PST_F_Injector {

    public static final class Injection {
        public final String sql;
        public final String func;
        public final String call;
        public final List<String> args;
        public final int callStart;
        public final int callEnd;

        Injection(String body, String func, String call, List<String> args, int callStart) {
            this.func = func;
            this.call = call;
            this.args = args;
            this.callStart = OUTER.length() + callStart;
            this.callEnd = this.callStart + call.length();
            this.sql = OUTER + body + ") LIMIT " + SQLite3_PST_F_Seed.MAX_ROWS;
        }
    }

    static final String OUTER = "SELECT * FROM (";

    private static final Map<String, Integer> USED = new HashMap<>();
    private static final Map<String, List<Law>> BY_NAME = new HashMap<>();

    private SQLite3_PST_F_Injector() {
    }

    public static Injection inject(SQLite3_PST_F_Seed.Seed seed) {
        if (BY_NAME.isEmpty()) {
            for (Law law : SQLite3_PST_F_Laws.scalars()) {
                BY_NAME.computeIfAbsent(law.name, k -> new ArrayList<>()).add(law);
            }
        }
        if (BY_NAME.isEmpty() || seed == null) {
            return null;
        }
        String body = seed.body;
        int select = indexOfKeyword(body, "SELECT", 0);
        if (select < 0) {
            return null;
        }
        int projectionStart = select + "SELECT".length();
        int from = indexOfKeyword(body, "FROM", projectionStart);
        if (from < 0) {
            return null;
        }
        List<int[]> references = columnReferences(body, projectionStart, from);
        if (references.isEmpty()) {
            return null;
        }
        boolean multiTable = !seed.singleTable;
        int[] pick = null;
        String name = null;
        for (int attempt = 0; attempt < 4 && pick == null; attempt++) {
            int[] candidate = references.get((int) Randomly.getNotCachedInteger(0, references.size()));
            String candidateName = nextName(candidate[2] > 0, multiTable);
            if (candidateName == null) {
                return null;
            }
            if (isOperatorName(candidateName) && !operandFree(body, candidate[0])) {
                continue;
            }
            pick = candidate;
            name = candidateName;
        }
        if (pick == null) {
            return null;
        }
        if (multiTable && SQLite3_PST_F_Laws.isAggOrWindow(name)) {
            return null;
        }
        USED.merge(name, 1, Integer::sum);
        List<Law> rows = BY_NAME.get(name);
        Law law = rows.get((int) Randomly.getNotCachedInteger(0, rows.size()));
        int lo = law.min();
        int arity = lo + (int) Randomly.getNotCachedInteger(0, Math.max(1, law.arity() - lo + 1));
        if (name.startsWith("JSON_OBJECT") || name.startsWith("JSONB_OBJECT")) {
            arity = arity % 2 == 0 ? arity : arity - 1;
        } else if (name.contains("_INSERT") || name.contains("_REPLACE") || name.contains("_SET")) {
            arity = arity % 2 == 1 ? arity : arity - 1;
        }
        arity = Math.max(arity, lo);
        List<String> args = new ArrayList<>();
        String carrier = body.substring(pick[0], pick[1]);
        boolean labelled = name.startsWith("JSON_OBJECT") || name.startsWith("JSONB_OBJECT");
        if ("NTILE".equals(name)) {
            carrier = Randomly.getBoolean()
                    ? "COALESCE(ABS(CAST(" + carrier + " AS INTEGER)) % 1024 + 1, 1)"
                    : "CAST(" + carrier + " AS INTEGER) % 1024";
        }
        if ("ZEROBLOB".equals(name) || "REPLICATE".equals(name) || "PADL".equals(name) || "PADR".equals(name)
                || "PADC".equals(name)) {
            carrier = "(CASE WHEN typeof(" + carrier + ")='integer' AND (" + carrier + ") BETWEEN 0 AND 2000 THEN ("
                    + carrier + ") ELSE 2000 END)";
        }
        if ("RANDOMBLOB".equals(name)) {
            // 实参压到 0..64：randomblob(N) 逐行生成 N 字节，N 过大会在聚合/窗口里把堆撑爆。
            carrier = "(CASE WHEN typeof(" + carrier + ")='integer' AND (" + carrier + ") BETWEEN 0 AND 64 THEN ("
                    + carrier + ") ELSE 32 END)";
        }
        args.add(labelled ? "CAST(" + carrier + " AS TEXT)" : carrier);
        for (int i = 1; i < arity; i++) {
            String literal = restricted(name, i);
            if (literal != null) {
                args.add(literal);
            } else {
                int[] other = references.get((int) Randomly.getNotCachedInteger(0, references.size()));
                String ref = body.substring(other[0], other[1]);
                args.add(labelled && i % 2 == 0 ? "CAST(" + ref + " AS TEXT)" : ref);
            }
        }
        String bare = name + "(" + String.join(", ", args) + ")";
        String call = bare + (law.over ? " OVER ()" : "");
        String newBody = body.substring(0, pick[0]) + call + body.substring(pick[1]);
        return new Injection(newBody, name, bare, args, pick[0]);
    }

    /** LIKE/GLOB 在中缀位置是运算符，把同名函数调用塞进它的右操作数会变成语法错。 */
    private static boolean isOperatorName(String name) {
        return "LIKE".equals(name) || "GLOB".equals(name);
    }

    private static boolean operandFree(String body, int at) {
        int i = at - 1;
        while (i >= 0 && Character.isWhitespace(body.charAt(i))) {
            i--;
        }
        if (i < 0) {
            return false;
        }
        char c = body.charAt(i);
        if ("(,=<>|+*%".indexOf(c) >= 0) {
            return true;
        }
        int end = i + 1;
        while (i >= 0 && isWordChar(body.charAt(i))) {
            i--;
        }
        String previous = body.substring(i + 1, end).toUpperCase(Locale.ROOT);
        return "SELECT".equals(previous) || "AND".equals(previous) || "OR".equals(previous)
                || "WHEN".equals(previous) || "THEN".equals(previous) || "DISTINCT".equals(previous);
    }

    /** 均匀插入：在已用次数最少的函数里随机取一个；嵌套位置只允许标量函数。
     *  多表笛卡尔载体上进一步排除聚合/窗口族，避免乘积爆炸。 */
    private static String nextName(boolean nested, boolean multiTable) {
        int min = Integer.MAX_VALUE;
        List<String> candidates = new ArrayList<>();
        for (Map.Entry<String, List<Law>> entry : BY_NAME.entrySet()) {
            if (nested && entry.getValue().stream().anyMatch(law -> law.over)) {
                continue;
            }
            if (multiTable && SQLite3_PST_F_Laws.isAggOrWindow(entry.getKey())) {
                continue;
            }
            int used = USED.getOrDefault(entry.getKey(), 0);
            if (used < min) {
                min = used;
                candidates.clear();
            }
            if (used == min) {
                candidates.add(entry.getKey());
            }
        }
        return candidates.isEmpty() ? null : candidates.get((int) Randomly.getNotCachedInteger(0, candidates.size()));
    }

    private static final int BOUNDARY_PERCENT = 40;

    /** 域约束槽的字面量：一定是随机生成而非固定表；BOUNDARY_PERCENT 比例故意越界以覆盖非法参数面。 */
    private static String restricted(String name, int index) {
        boolean boundary = Randomly.getNotCachedInteger(0, 100) < BOUNDARY_PERCENT;
        String measured = SQLite3_PST_F_Ranges.pick(name, index, boundary);
        if (measured != null) {
            return measured;
        }
        if (index >= 1 && "JSON_VALID".equals(name)) {
            return boundary ? Long.toString(Randomly.getNotCachedInteger(16, 4096))
                    : Long.toString(Randomly.getNotCachedInteger(0, 16));
        }
        if (index >= 1 && "JSON_PATCH".equals(name)) {
            return boundary ? "'not json'" : (Randomly.getBoolean() ? "'{}'" : "'[]'");
        }
        if (index >= 1 && ("LIKE".equals(name) || "GLOB".equals(name))) {
            return index == 1 ? pattern(boundary) : (boundary ? "'!!'" : (Randomly.getBoolean() ? "'!'" : "'~'"));
        }
        if (index >= 1 && (name.startsWith("JSON") || name.startsWith("JSONB_"))) {
            return jsonPath(boundary);
        }
        if (index >= 1 && ("NTILE".equals(name) || "NTH_VALUE".equals(name))) {
            return boundary ? "0" : Long.toString(Randomly.getNotCachedInteger(1, 4097));
        }
        if (index == 1 && ("LEFTSTR".equals(name) || "RIGHTSTR".equals(name) || "PADC".equals(name)
                || "PADL".equals(name) || "PADR".equals(name) || "REPLICATE".equals(name))) {
            if (boundary) {
                return Randomly.getBoolean() ? "-1" : Long.toString(Randomly.getNotCachedInteger(10000, 100001));
            }
            return Long.toString(Randomly.getNotCachedInteger(0, 4097));
        }
        if (index == 1 && name.startsWith("PERCENTILE")) {
            double bound = "PERCENTILE".equals(name) ? 100.0 : 1.0;
            if (boundary) {
                return Double.toString(-0.5 * bound);
            }
            return Double.toString(Math.round(Randomly.getNotCachedInteger(0, 1001) * bound / 1000.0 * 1000) / 1000.0);
        }
        if (index == 1 && "LIKELIHOOD".equals(name)) {
            return boundary ? "1.5" : Double.toString(Randomly.getNotCachedInteger(0, 1001) / 1000.0);
        }
        return null;
    }

    private static String pattern(boolean boundary) {
        if (boundary) {
            return Randomly.getBoolean() ? "'*[a-z'" : "'%" + repeat("%", 20) + "'";
        }
        StringBuilder sb = new StringBuilder("'");
        String chars = "abcXYZ01_";
        int parts = 1 + (int) Randomly.getNotCachedInteger(0, 4);
        for (int i = 0; i < parts; i++) {
            switch ((int) Randomly.getNotCachedInteger(0, 5)) {
            case 0:
                sb.append('%');
                break;
            case 1:
                sb.append('_');
                break;
            case 2:
                sb.append('*');
                break;
            case 3:
                sb.append('[').append(chars.charAt((int) Randomly.getNotCachedInteger(0, chars.length())))
                        .append("-z]");
                break;
            default:
                sb.append(chars.charAt((int) Randomly.getNotCachedInteger(0, chars.length())));
            }
        }
        return sb.append("'").toString();
    }

    private static String repeat(String s, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            sb.append(s);
        }
        return sb.toString();
    }

    private static String jsonPath(boolean boundary) {
        if (boundary) {
            switch ((int) Randomly.getNotCachedInteger(0, 4)) {
            case 0:
                return "'$..k'";
            case 1:
                return "'$['";
            case 2:
                return "'$.'";
            default:
                return "'$[999999]'";
            }
        }
        StringBuilder sb = new StringBuilder("'$");
        int parts = 1 + (int) Randomly.getNotCachedInteger(0, 4);
        for (int i = 0; i < parts; i++) {
            if (Randomly.getBoolean()) {
                sb.append('[').append(Randomly.getNotCachedInteger(0, 64)).append(']');
            } else {
                sb.append(".k").append(Randomly.getNotCachedInteger(0, 999));
            }
        }
        return sb.append("'").toString();
    }

    /** 在投影区间内收集列引用，同时记录该引用外层未闭合的调用深度。 */
    private static List<int[]> columnReferences(String sql, int start, int end) {
        List<int[]> out = new ArrayList<>();
        int depth = 0;
        for (int i = start; i < end; i++) {
            char c = sql.charAt(i);
            if (c == '\'' || c == '"') {
                i = skipQuoted(sql, i, c);
            } else if (c == '[') {
                int close = sql.indexOf(']', i);
                i = close < 0 ? end : close;
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            } else if (Character.isLetter(c) && (i == start || !isWordChar(sql.charAt(i - 1)))) {
                int j = i;
                while (j < end && isWordChar(sql.charAt(j))) {
                    j++;
                }
                if (j < end && sql.charAt(j) == '.') {
                    int k = j + 1;
                    while (k < end && isWordChar(sql.charAt(k))) {
                        k++;
                    }
                    if (k > j + 1 && !isReserved(sql.substring(j + 1, k))) {
                        out.add(new int[] { i, k, depth });
                        i = k - 1;
                    }
                } else if (j < end && sql.charAt(j) != '(' && sql.charAt(j) != '\'' && !isReserved(sql.substring(i, j))
                        && !isTypeOrCollation(sql, i)) {
                    out.add(new int[] { i, j, depth });
                    i = j - 1;
                }
            }
        }
        return out;
    }

    /** AS 后面的类型名与 COLLATE 后面的排序名不是列引用。 */
    private static boolean isTypeOrCollation(String sql, int at) {
        int i = at - 1;
        while (i >= 0 && Character.isWhitespace(sql.charAt(i))) {
            i--;
        }
        int end = i + 1;
        while (i >= 0 && isWordChar(sql.charAt(i))) {
            i--;
        }
        String previous = sql.substring(i + 1, end).toUpperCase(Locale.ROOT);
        return "AS".equals(previous) || "COLLATE".equals(previous);
    }

    private static boolean isReserved(String word) {
        String upper = word.toUpperCase(Locale.ROOT);
        return upper.startsWith("CURRENT_") || "NULL".equals(upper) || "TRUE".equals(upper) || "FALSE".equals(upper)
                || "DISTINCT".equals(upper) || "ALL".equals(upper) || "CASE".equals(upper) || "WHEN".equals(upper)
                || "THEN".equals(upper) || "ELSE".equals(upper) || "END".equals(upper) || "AND".equals(upper)
                || "OR".equals(upper) || "NOT".equals(upper) || "IS".equals(upper) || "IN".equals(upper)
                || "BETWEEN".equals(upper) || "LIKE".equals(upper) || "GLOB".equals(upper) || "COLLATE".equals(upper)
                || "CAST".equals(upper) || "AS".equals(upper) || "SELECT".equals(upper) || "FROM".equals(upper)
                || "WHERE".equals(upper) || "GROUP".equals(upper) || "ORDER".equals(upper) || "BY".equals(upper)
                || "HAVING".equals(upper) || "LIMIT".equals(upper) || "UNION".equals(upper) || "EXISTS".equals(upper)
                || "ON".equals(upper) || "JOIN".equals(upper) || "LEFT".equals(upper) || "RIGHT".equals(upper)
                || "INNER".equals(upper) || "OUTER".equals(upper) || "CROSS".equals(upper) || "USING".equals(upper)
                || "OVER".equals(upper) || "PARTITION".equals(upper) || "ISNULL".equals(upper)
                || "NOTNULL".equals(upper) || "ROWS".equals(upper) || "RANGE".equals(upper) || "GROUPS".equals(upper)
                || "PRECEDING".equals(upper) || "FOLLOWING".equals(upper) || "UNBOUNDED".equals(upper)
                || "CURRENT".equals(upper) || "TIES".equals(upper) || "EXCLUDE".equals(upper) || "OTHERS".equals(upper)
                || "ASC".equals(upper) || "DESC".equals(upper) || "NULLS".equals(upper) || "LAST".equals(upper)
                || "FIRST".equals(upper);
    }

    private static int indexOfKeyword(String sql, String keyword, int from) {
        int depth = 0;
        for (int i = from; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (c == '\'' || c == '"') {
                i = skipQuoted(sql, i, c);
            } else if (c == '[') {
                int close = sql.indexOf(']', i);
                i = close < 0 ? sql.length() : close;
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            } else if (depth == 0 && Character.isLetter(c) && isKeywordAt(sql, i, keyword)) {
                return i;
            }
        }
        return -1;
    }

    private static int skipQuoted(String sql, int start, char quote) {
        for (int i = start + 1; i < sql.length(); i++) {
            if (sql.charAt(i) == quote) {
                if (i + 1 < sql.length() && sql.charAt(i + 1) == quote) {
                    i++;
                } else {
                    return i;
                }
            }
        }
        return sql.length();
    }

    private static boolean isWordChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private static boolean isKeywordAt(String sql, int at, String keyword) {
        if (!sql.regionMatches(true, at, keyword, 0, keyword.length())) {
            return false;
        }
        if (at > 0 && isWordChar(sql.charAt(at - 1))) {
            return false;
        }
        int after = at + keyword.length();
        return after >= sql.length() || !isWordChar(sql.charAt(after));
    }
}
