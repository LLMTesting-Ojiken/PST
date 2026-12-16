package sqlancer.cockroachdb.PST;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import sqlancer.Randomly;
import sqlancer.cockroachdb.PST.CockroachDB_PST_F_Laws.Law;

/** 在 S 的投影里随机挑一个列引用，把目标函数嵌套到该列上；函数按使用次数均匀轮流选中。 */
public final class CockroachDB_PST_F_Injector {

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
            // MySQL 要求派生表带别名（SQLite 不需要），否则整条 SQL 从 BASE 起就非法。
            this.sql = OUTER + body + ") AS __pst_d LIMIT " + CockroachDB_PST_F_Seed.MAX_ROWS;
        }
    }

    static final String OUTER = "SELECT * FROM (";

    private static final Map<String, Integer> USED = new HashMap<>();
    private static final Map<String, List<Law>> BY_NAME = new HashMap<>();

    private CockroachDB_PST_F_Injector() {
    }

    static synchronized void ensureTable() {
        if (BY_NAME.isEmpty()) {
            for (Law law : CockroachDB_PST_F_Laws.scalars()) {
                BY_NAME.computeIfAbsent(law.name, k -> new ArrayList<>()).add(law);
            }
        }
    }

    /**
     * 一次性签名普查：按 laws 里的每个 (函数, 元数) 发一条恒等探测（全 NULL 实参），
     * 服务端明确回 "Incorrect parameter count" 的元数直接标成结构性坏签名。
     * <p>
     * 为什么必须在开跑前做：laws 的元数是从 SQLite 母本抄来的，MySQL 里同名函数常常不同元数
     * （{@code LPAD} 要 3 个、{@code RPAD} 要 3 个、{@code TIMEDIFF} 要 2 个…）。运行时靠报错慢慢学，
     * 每分钟要白撞上千次，而且撞出来的失败还会污染"语法失败"计数。
     */
    static void census(sqlancer.SQLConnection connection) {
        if (CENSUS_DONE) {
            return;
        }
        CENSUS_DONE = true;
        ensureTable();
        try (java.sql.Statement statement = connection.createStatement()) {
            long checked = 0;
            for (Map.Entry<String, List<Law>> entry : BY_NAME.entrySet()) {
                for (Law law : entry.getValue()) {
                    for (int arity = law.min(); arity <= Math.min(law.arity(), 9); arity++) {
                        String args = "NULL" + ", NULL".repeat(Math.max(0, arity - 1));
                        try {
                            statement.execute("SELECT " + entry.getKey() + "(" + args + ")");
                        } catch (java.sql.SQLException e) {
                            if (String.valueOf(e.getMessage()).contains("Incorrect parameter count")) {
                                penalize(entry.getKey(), arity);
                            }
                        }
                        checked++;
                    }
                }
            }
            long dead = BAD_SIGNATURE.size();
            REJECT.put("signature-census", checked);
            REJECT.put("dead-functions", dead);
        } catch (java.sql.SQLException e) {
            // 普查失败不影响主流程：运行期还会靠 noteSyntaxError 慢慢学
        }
    }

    private static volatile boolean CENSUS_DONE;

    public static Injection inject(CockroachDB_PST_F_Seed.Seed seed) {
        ensureTable();
        if (BY_NAME.isEmpty() || seed == null) {
            REJECT.merge("laws-empty", 1L, Long::sum);
            return null;
        }
        String body = seed.body;
        int select = indexOfKeyword(body, "SELECT", 0);
        if (select < 0) {
            REJECT.merge("no-select", 1L, Long::sum);
            return null;
        }
        int projectionStart = select + "SELECT".length();
        int from = indexOfKeyword(body, "FROM", projectionStart);
        if (from < 0) {
            REJECT.merge("no-from", 1L, Long::sum);
            return null;
        }
        List<int[]> references = columnReferences(body, projectionStart, from);
        if (references.isEmpty()) {
            // MySQL 生成器经常产出"投影全是常量"的 SELECT（SELECT SUM(0.9) ... ），一个列引用都没有。
            // SQLite 母本在这种情况下放弃注入；这里改为把**投影表达式本身**当载体（ROUND(0.9) 这种
            // 注入是合法且可比的），否则 60% 的 checks 会直接空转。
            int[] fallback = projectionCarrier(body, projectionStart, from);
            if (fallback == null) {
                REJECT.merge("no-carrier", 1L, Long::sum);
                return null;
            }
            references = java.util.List.of(fallback);
        }
        int[] pick = null;
        String name = null;
        for (int attempt = 0; attempt < 4 && pick == null; attempt++) {
            int[] candidate = references.get((int) Randomly.getNotCachedInteger(0, references.size()));
            String candidateName = nextName(candidate[2] > 0);
            if (candidateName == null) {
                REJECT.merge("no-name", 1L, Long::sum);
                return null;
            }
            if (isOperatorName(candidateName) && !operandFree(body, candidate[0])) {
                continue;
            }
            pick = candidate;
            name = candidateName;
        }
        if (pick == null) {
            REJECT.merge("pick-null", 1L, Long::sum);
            return null;
        }
        Law law = null;
        int arity = 0;
        // 撞到坏签名就换一个函数重挑，而不是整轮放弃：黑名单里"参数个数不对"是结构性的，
        // 但它只该挡住那一个 (函数, 元数)，不该挡住这一轮的所有注入机会。
        String chosen = name;
        boolean nested = pick[2] > 0;
        for (int attempt = 0; attempt < 3 && law == null; attempt++) {
            USED.merge(chosen, 1, Integer::sum);
            List<Law> rows = BY_NAME.get(chosen);
            Law candidate = rows.get((int) Randomly.getNotCachedInteger(0, rows.size()));
            int lo = candidate.min();
            int candidateArity = lo
                    + (int) Randomly.getNotCachedInteger(0, Math.max(1, candidate.arity() - lo + 1));
            if (chosen.startsWith("JSON_OBJECT") || chosen.startsWith("JSONB_OBJECT")) {
                candidateArity = candidateArity % 2 == 0 ? candidateArity : candidateArity - 1;
            } else if (chosen.contains("_INSERT") || chosen.contains("_REPLACE") || chosen.contains("_SET")) {
                candidateArity = candidateArity % 2 == 1 ? candidateArity : candidateArity - 1;
            }
            candidateArity = Math.max(candidateArity, lo);
            for (int retry = 0; retry < 4 && signatureBad(chosen, candidateArity); retry++) {
                candidateArity = lo
                        + (int) Randomly.getNotCachedInteger(0, Math.max(1, candidate.arity() - lo + 1));
            }
            if (!signatureBad(chosen, candidateArity)) {
                name = chosen;
                law = candidate;
                arity = candidateArity;
                break;
            }
            String next = nextName(nested);
            if (next == null) {
                break;
            }
            chosen = next;
        }
        if (law == null) {
            REJECT.merge("bad-signature", 1L, Long::sum);
            return null;
        }
        List<String> args = new ArrayList<>();
        String carrier = body.substring(pick[0], pick[1]);
        // `TIMESTAMPTZ '1969-...'` 是类型前缀 + 字面量，把前缀本身换掉就剩下 `ROUND(...)'1969-...'` 的非法语法
        if (followedByQuotedLiteral(body, pick[1])) {
            REJECT.merge("typed-literal", 1L, Long::sum);
            return null;
        }
        // MySQL 允许聚合里写 COUNT(ALL expr)（ALL 是默认语义），但把 "ALL expr" 整个塞进
        // CASE WHEN (...) IS NULL 就会变成非法语法（ALL 只能出现在聚合括号里第一层）。
        // ALL 等价于缺省，去掉它不改语义，却让包裹出来的变体重新合法。DISTINCT 不能动，遇到就跳过。
        while (carrier.endsWith(" ")) {
            carrier = carrier.substring(0, carrier.length() - 1);
        }
        if (carrier.regionMatches(true, 0, "DISTINCT ", 0, "DISTINCT ".length())) {
            REJECT.merge("carrier-distinct", 1L, Long::sum);
            return null;
        }
        if (carrier.regionMatches(true, 0, "ALL ", 0, "ALL ".length())) {
            carrier = carrier.substring("ALL ".length()).trim();
        }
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
        // 类型族表是逗号分隔（"t,i"），早期按字符取值会把第二枚实参读到逗号上，等于没转换
        String[] families = TYPES.getOrDefault(name.toUpperCase(java.util.Locale.ROOT) + "/" + arity, "").split(",");
        char family = families.length > 0 && !families[0].isEmpty() ? families[0].charAt(0) : '?';
        args.add(labelled ? "CAST(" + carrier + " AS TEXT)" : typed(carrier, family));
        for (int i = 1; i < arity; i++) {
            String literal = restricted(name, i);
            char slot = i < families.length && !families[i].isEmpty() ? families[i].charAt(0) : family;
            if (literal != null) {
                args.add(slot == '?' ? literal : typed(literal, slot));
            } else {
                int[] other = references.get((int) Randomly.getNotCachedInteger(0, references.size()));
                String ref = body.substring(other[0], other[1]);
                if (ref.regionMatches(true, 0, "ALL ", 0, "ALL ".length())) {
                    ref = ref.substring("ALL ".length()).trim();
                }
                args.add(labelled && i % 2 == 0 ? "CAST(" + ref + " AS TEXT)" : typed(ref, slot));
            }
        }
        String bare = name + "(" + String.join(", ", args) + ")";
        String call = bare + (law.over ? " OVER ()" : "");
        String newBody = body.substring(0, pick[0]) + call + body.substring(pick[1]);
        if (!balanced(newBody)) {
            // 拼接把实参塞进了别人括号的缝隙里（`LOWER(x)'1969...'` 这种），发出去必然是语法错
            REJECT.merge("unbalanced", 1L, Long::sum);
            return null;
        }
        return new Injection(newBody, name, bare, args, pick[0]);
    }

    /** LIKE/GLOB 在中缀位置是运算符，把同名函数调用塞进它的右操作数会变成语法错。 */
    /**
     * 实参类型表（`pst-crdb-types.tsv`，由 pg_proc 离线导出）。CRDB 不做 MySQL 那样的隐式转换，
     * 把 {@code ABS(<varbit 列>)} 这种注入直接发过去就是 {@code unknown signature}——
     * 实测 base-error 占 55%。这里按函数声明的实参类型族给每一枚实参套上安全转换，
     * 让"注入"本身不再制造类型错误，剩下的差异才是真差异。
     */
    private static final java.util.Map<String, String> TYPES = loadTypes();

    private static java.util.Map<String, String> loadTypes() {
        java.util.Map<String, String> out = new java.util.HashMap<>();
        try {
            for (String line : java.nio.file.Files.readAllLines(
                    java.nio.file.Path.of(System.getProperty("pst.types", "pst-crdb-types.tsv")),
                    java.nio.charset.StandardCharsets.UTF_8)) {
                String[] f = line.split("\t", -1);
                if (f.length < 3 || "function".equals(f[0])) {
                    continue;
                }
                out.put(f[0].toUpperCase(java.util.Locale.ROOT) + "/" + f[1].trim(), f[2].trim());
            }
        } catch (Exception ignored) {
            // 读不到表＝没有类型信息，退回母本的"原样实参"，不影响主流程
        }
        return out;
    }

    /**
     * 安全转换：文本族直接 CAST 到 STRING；数值族先用正则挡掉解析不了的文本再 CAST，
     * 非数字文本落到 NULL（CRDB 的聚合/算术对 NULL 一律给 NULL，不会报错）。
     * 其余族（bool/json/时间/bytes）保持原样——它们出错概率低，套壳反而改语义。
     */
    private static String typed(String expr, char family) {
        if (family == 't') {
            return "CAST((" + expr + ") AS STRING)";
        }
        if (family == 'i') {
            return "CAST(CASE WHEN (CAST((" + expr + ") AS STRING)) ~ '^[-+]?[0-9]+$'"
                    + " THEN CAST((" + expr + ") AS STRING) ELSE NULL END AS INT8)";
        }
        if (family == 'r' || family == 'n') {
            // 三角函数只认 FLOAT8（acos(decimal) 会 unknown signature），其余浮点/定点走 DECIMAL
            String num = family == 'r' ? "FLOAT8" : "DECIMAL";
            return "CAST(CASE WHEN (CAST((" + expr + ") AS STRING)) ~ '^[-+]?([0-9]+(\\.[0-9]*)?|\\.[0-9]+)"
                    + "([eE][-+]?[0-9]+)?$' THEN CAST((" + expr + ") AS STRING) ELSE NULL END AS " + num + ")";
        }
        return expr;
    }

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

    /** 注入失败的分布：判定恒为 0 时靠它定位是哪一道检查卡住。 */
    static final java.util.Map<String, Long> REJECT = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 只记"结构性不合法"的签名：服务端说参数个数不对（或普查阶段直接探测出来）。
     * <p>
     * 这里刻意<b>不</b>按运行时报错做动态拉黑。实测：按"报错即拉黑"跑 3 分钟，
     * {@code bad-signature} 吃掉 169,354 次注入（占 inject 的 71%），而把有效期设成 1（等于
     * 不拉黑）后同一时长 {@code checks} 不变、{@code same} 从 21,091 涨到 43,371。
     * 原因是函数域里的运行期报错（{@code Invalid JSON text}、{@code out of range}…）说的是
     * "这次取值不合适"，换个取值就能正常跑；把它当成"签名装不进载体"会整片关掉合法签名，
     * 连 {@code NULLIF(2)} 这种正是缺陷检出点的签名也会被禁掉。
     */
    private static final java.util.Map<String, java.util.Map<Integer, Boolean>> BAD_SIGNATURE =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** 服务端明确说参数个数不对时把该 (函数, 元数) 记死。 */
    static void penalize(String func, int arity) {
        if (func == null) {
            return;
        }
        BAD_SIGNATURE.computeIfAbsent(func.toUpperCase(Locale.ROOT),
                k -> new java.util.concurrent.ConcurrentHashMap<>()).put(arity, Boolean.TRUE);
    }

    private static boolean permanentlyBad(String func, int arity) {
        java.util.Map<Integer, Boolean> bad = BAD_SIGNATURE.get(func.toUpperCase(Locale.ROOT));
        return bad != null && bad.containsKey(arity);
    }

    /** 该函数的所有候选元数都被判死：从选择池里彻底剔除，免得每轮白挑三次再放弃。 */
    private static boolean dead(String func) {
        List<Law> rows = BY_NAME.get(func);
        if (rows == null) {
            return true;
        }
        for (Law law : rows) {
            for (int arity = law.min(); arity <= Math.min(law.arity(), 9); arity++) {
                if (!permanentlyBad(func, arity)) {
                    return false;
                }
            }
        }
        return true;
    }

    static boolean signatureBad(String func, int arity) {
        return permanentlyBad(func, arity);
    }

    static String rejects() {
        return REJECT.isEmpty() ? "" : " injectReject=" + REJECT;
    }

    static String badSignatures() {
        return BAD_SIGNATURE.isEmpty() ? "" : " badSig=" + BAD_SIGNATURE;
    }

    private static String nextName(boolean nested) {
        int min = Integer.MAX_VALUE;
        List<String> candidates = new ArrayList<>();
        for (Map.Entry<String, List<Law>> entry : BY_NAME.entrySet()) {
            if (nested && entry.getValue().stream().anyMatch(law -> law.over)) {
                continue;
            }
            if (dead(entry.getKey())) {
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
        String measured = CockroachDB_PST_F_Ranges.pick(name, index, boundary);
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

    /**
     * 没有列引用时的退路：取投影里的第一个表达式（到顶层逗号或 {@code AS} 为止）。
     * 返回 {@code [start, end, depth]}，与 {@link #columnReferences} 的元素格式一致。
     */
    private static int[] projectionCarrier(String sql, int start, int end) {
        int i = start;
        while (i < end && Character.isWhitespace(sql.charAt(i))) {
            i++;
        }
        // 去掉 SELECT 后面的 DISTINCT / DISTINCTROW 前缀，它们不是表达式的一部分
        for (String keyword : new String[] { "DISTINCTROW", "DISTINCT" }) {
            if (sql.regionMatches(true, i, keyword, 0, keyword.length())) {
                int after = i + keyword.length();
                if (after >= end || !isWordChar(sql.charAt(after))) {
                    i = after;
                    while (i < end && Character.isWhitespace(sql.charAt(i))) {
                        i++;
                    }
                }
            }
        }
        int depth = 0;
        for (int k = i; k < end; k++) {
            char c = sql.charAt(k);
            if (c == '\'' || c == '"') {
                k = skipQuoted(sql, k, c);
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            } else if (depth == 0 && c == ',') {
                return trimCarrier(sql, i, k);
            } else if (depth == 0 && c == 'A' && sql.regionMatches(true, k, "AS ", 0, 3)
                    && (k == 0 || !isWordChar(sql.charAt(k - 1)))) {
                return trimCarrier(sql, i, k);
            }
        }
        return trimCarrier(sql, i, end);
    }

    private static int[] trimCarrier(String sql, int start, int end) {
        int lo = start;
        int hi = end;
        while (lo < hi && Character.isWhitespace(sql.charAt(lo))) {
            lo++;
        }
        while (hi > lo && Character.isWhitespace(sql.charAt(hi - 1))) {
            hi--;
        }
        return hi - lo < 2 ? null : new int[] { lo, hi, 0 };
    }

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
                        out.add(new int[] { i, castSuffix(sql, k, end), depth });
                        i = k - 1;
                    }
                } else if (j < end && sql.charAt(j) != '(' && sql.charAt(j) != '\'' && !isReserved(sql.substring(i, j))
                        && !isTypeOrCollation(sql, i)) {
                    out.add(new int[] { i, castSuffix(sql, j, end), depth });
                    i = j - 1;
                }
            }
        }
        return out;
    }

            /** 载体之后（跳过空白）紧跟字符串字面量，说明它是类型前缀而不是表达式。 */
    private static boolean followedByQuotedLiteral(String sql, int end) {
        int i = end;
        while (i < sql.length() && Character.isWhitespace(sql.charAt(i))) {
            i++;
        }
        return i < sql.length() && (sql.charAt(i) == '\'' || sql.charAt(i) == '"');
    }

/** 引号外的括号是否成对：不平衡就说明实参插错了位置。 */
    private static boolean balanced(String sql) {
        int depth = 0;
        for (int i = 0; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (c == '\'' || c == '"') {
                i = skipQuoted(sql, i, c);
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth < 0) {
                    return false;
                }
            }
        }
        return depth == 0;
    }

/** 把载体后面紧跟的 `::TYPE`（可能带括号修饰）一并并入范围：替换时整段换掉，不留孤立的冒号。 */
    private static int castSuffix(String sql, int from, int end) {
        int i = from;
        while (i < end && Character.isWhitespace(sql.charAt(i))) {
            i++;
        }
        while (i + 1 < end && sql.charAt(i) == ':' && sql.charAt(i + 1) == ':') {
            i += 2;
            while (i < end && Character.isWhitespace(sql.charAt(i))) {
                i++;
            }
            while (i < end && (isWordChar(sql.charAt(i)) || sql.charAt(i) == ' ')) {
                if (sql.charAt(i) == ' ' && (i + 1 >= end || !isWordChar(sql.charAt(i + 1)))) {
                    break;
                }
                i++;
            }
            if (i < end && sql.charAt(i) == '(') {
                int close = sql.indexOf(')', i);
                i = close < 0 ? end : close + 1;
            }
            while (i < end && Character.isWhitespace(sql.charAt(i))) {
                i++;
            }
        }
        return i;
    }

    /** AS 后面的类型名、COLLATE 后面的排序名、以及 Postgres 的 `::TYPE` 都不是列引用。 */
    private static boolean isTypeOrCollation(String sql, int at) {
        int before = at - 1;
        while (before >= 0 && Character.isWhitespace(sql.charAt(before))) {
            before--;
        }
        if (before >= 0 && sql.charAt(before) == ':') {
            // `(expr)::INT4` 里的 INT4 是类型名；不排除就会把它当载体，拼出 `:::ASIN(...)`
            return true;
        }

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
                || "FIRST".equals(upper)
                // MySQL 生成器会吐出 DISTINCTROW / BINARY / DIV 等关键字（SQLite 母本没有这些词），
                // 漏掉就会被当成列引用包进函数里，产出的 SQL 从 BASE 起就是非法的。
                || "DISTINCTROW".equals(upper) || "BINARY".equals(upper) || "NATURAL".equals(upper)
                || "STRAIGHT_JOIN".equals(upper) || "IGNORE".equals(upper) || "FORCE".equals(upper)
                || "USE".equals(upper) || "INTERVAL".equals(upper) || "WINDOW".equals(upper) || "ROW".equals(upper)
                || "ANY".equals(upper) || "SOME".equals(upper) || "DIV".equals(upper) || "MOD".equals(upper)
                || "XOR".equals(upper) || "ESCAPE".equals(upper) || "LEADING".equals(upper)
                || "TRAILING".equals(upper) || "BOTH".equals(upper) || "SEPARATOR".equals(upper)
                || "SQL_CALC_FOUND_ROWS".equals(upper) || "SQL_NO_CACHE".equals(upper);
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
