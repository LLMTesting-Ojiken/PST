package sqlancer.cockroachdb.PST;

import java.sql.Statement;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.Set;

/**
 * C6：C5 之后的复杂化层。把 C5 变体实参里的标量表达式包成"同值但结构复杂"的表达式。
 * 纯变异：只看语句文本与计划，不读结果、不判定（判定归 C7）。差异大才选：计划位移 × 结构新颖度。
 */
public final class CockroachDB_PST_F_Complex {

    /** 名字后紧跟左括号 = 函数调用（PRED 用它判"可能抛错的谓词"）。 */
    private static final Pattern FUNC_CALL = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*\\s*\\(");

    /** 选择阈值：低于它的候选与已有样本太像，不值得花一次执行。 */
    private static final double THETA = Double.parseDouble(System.getProperty("pstC6Theta", "0.15"));
    private static final double WP = 0.6;   // 计划位移权重
    private static final double WD = 0.4;   // 结构新颖度权重
    private static final int MAX_ARG = 300;
    private static final int SIM_SAMPLES = 8;
    private static final int RECENT_CAP = 60;

    /**
     * AGG_SUBQ（把裸聚合包成标量子查询）默认关闭。
     * <p>论文正文只报告五族形态，不含这一族：它把聚合换进另一个查询块，在 DISTINCT 与
     * MIN/LIMIT 下改变基数，不满足“包裹保值”的前提，所以默认不生成。
     * <p>它是 #4（窗口 + 外层聚合的作用域冲突）的来源形态，但这条形态本身**在语义上不等价**，
     * 违反的是两条文档语义（见 https://sqlite.org/lang_select.html ）：
     * <ol>
     * <li>“没有 GROUP BY 的聚合查询永远只返回恰好一行”—— 聚合被包进子查询后，外层块失去聚合查询
     * 属性，1 行变 N 行；</li>
     * <li>“输入数据在没有 FROM 子句时隐式地是一行 0 列”—— 子查询把 FROM 留在外层，内层成了无 FROM
     * 的聚合，于是 COUNT(*) 恒为 1（实测 SELECT (SELECT COUNT(*)) FROM t 对 5 行表返回 5 个 1）。</li>
     * </ol>
     * 实测 1,556 条归档无一例外都是这两条造成的：1,538 条基数变化，18 条被 DISTINCT 折掉基数但值仍是 1。
     * <p>所以默认关掉：留着它只会让 #4 反复触发、把归档淹掉。要用（例如复查 #4）
     * 加 {@code -DpstC6AggSubq=true}。
     */
    private static final boolean AGG_SUBQ_ON = Boolean.parseBoolean(System.getProperty("pstC6AggSubq", "false"));

    /**
     * 打印 {@code C6-FORM <形态>} 追踪行：每选中一个非 AST 形态（CORR/PRED/EXCLUDE/AGG_SUBQ）打一行，
     * 用于观察形态选择偏好。它在"选中包裹时"就打印，**不代表发现问题**，只说明用哪个形态包了一层。
     * 默认关掉，避免污染控制台；排查形态分布时加 {@code -DpstC6Trace=true}。
     */
    private static final boolean TRACE = Boolean.parseBoolean(System.getProperty("pstC6Trace", "false"));

    private static final ArrayDeque<String[]> RECENT = new ArrayDeque<>();
    private static final Set<String> NON_LIFT = new HashSet<>(Arrays.asList("HIGHLIGHT", "SNIPPET", "OFFSETS", "BM25", "LIKELIHOOD"));
    private static final java.util.regex.Pattern AGG = java.util.regex.Pattern.compile(
            "(?i)\\b(count|sum|sum_int|avg|min|max|total|group_concat|string_agg|any_value|arbitrary|bool_and|bool_or|stddev|stddev_pop|stddev_samp|variance|var_pop|var_samp|median|array_agg|grouping)\\s*(distinct\\s+)?\\(");
    /** 要求字面常量的实参：包装后 SQLite 直接拒绝，不 lift。 */
    private static final java.util.Map<String, Set<Integer>> LITERAL_ONLY = java.util.Map.of(
            "LIKELIHOOD", Set.of(2), "NTILE", Set.of(1), "NTH_VALUE", Set.of(2), "PERCENTILE", Set.of(2),
            "PERCENTILE_CONT", Set.of(2), "PERCENTILE_DISC", Set.of(2), "LAG", Set.of(2), "LEAD", Set.of(2));

    private static final java.util.regex.Pattern OVER = java.util.regex.Pattern.compile("(?i)\\bover\\s*\\(");

    private CockroachDB_PST_F_Complex() {
    }


    /**
     * C6 判出"base 报错、变体不报错"的次数。C6 包裹本身是等价的（值不变），消失的是"求值发生了没有"，
     * 属数据库侧的短路/常量折叠行为。按"等价生成"口径：照常生成、照常归档，只是单独计数便于后续分辨。
     */
    public static long errSwallowed;

    /** 返回 {变体 SQL, 形态名}；没有值得跑的候选就返回 null。形态名进归档，用于归因。 */
    public static String[] lift(Statement statement, CockroachDB_PST_F_Folder.Fold fold) {
        if (fold.slots.isEmpty() || NON_LIFT.contains(fold.func.toUpperCase(Locale.ROOT))) {
            return null;
        }
        // 语句里的窗口没有 ORDER BY：FIRST_VALUE/NTH_VALUE/LAG 这类"第几行"的结果取决于读入顺序，
        // 放大改的正是计划，换计划就可能换一行。实测 MySQL 上一条 FIRST_VALUE(t2.c0) OVER () 的
        // 语句，加谓词层后取到的行变了，两侧都稳定复现，属顺序不确定而非引擎不等价，因此不放大。
        if (hasUnorderedWindow(fold.sql)) {
            return null;
        }
        Set<String> planBase = CockroachDB_PST_F_Plan.of(statement, fold.sql);
        int n = fold.slots.size();
        int start = ThreadLocalRandom(0, n);
        String best = null;
        String bestForm = "";
        double bestScore = THETA;
        for (int k = 0; k < Math.min(3, n); k++) {
            CockroachDB_PST_F_Folder.Slot slot = fold.slots.get((start + k) % n);
            Set<Integer> literal = LITERAL_ONLY.get(fold.func.toUpperCase(Locale.ROOT));
            if (literal != null && literal.contains(slot.index + 1)) {
                continue;
            }
            String e = slot.text;
            if (e.isEmpty() || e.length() > MAX_ARG || AGG.matcher(e).find() || OVER.matcher(e).find()
                    || e.toLowerCase(Locale.ROOT).contains("select") || insideCall(fold.sql, slot.start)) {
                continue;
            }
            // 注：这里**不**因为"实参在 AND/OR/WHEN 短路上"就跳过。实测把等价的
            // （select c0）替换掉裸列 c0 之后，原本必报的 malformed JSON 不再出现：
            //   select (~json_array_length(c0)) or (c3 collate rtrim)            -> malformed JSON
            //   select (~json_array_length((select c0))) or (c3 collate rtrim)   -> 1,1,1,1
            // 但两侧逐行取值仍然是同一个值（MIN/DISTINCT/LIMIT 1 都是对单行子查询取值），
            // 也就是说 C6 这层是**等价**的，消失的是"求值发生了没有"，属数据库侧的短路/折叠行为。
            // 按"等价生成"的口径，这种形态必须照常生成、照常归档，只在归档里标注出来供后续分辨。
            for (String[] cand : candidates(fold, slot, e, planBase, statement)) {
                double novelty = 1.0 - maxSim(cand[0]);
                double score = WP * Double.parseDouble(cand[2]) + WD * novelty;
                if (score > bestScore) {
                    bestScore = score;
                    best = cand[0];
                    bestForm = cand[1];
                }
            }
        }
        if (best != null) {
            remember(bestForm, best);
            if (TRACE && !"WIN_SIB".equals(bestForm) && !bestForm.startsWith("AST:")) {
                System.out.println("C6-FORM " + bestForm);
            }
            return new String[] { best, bestForm };
        }
        return null;
    }

    /** 候选：三层 AST 组合 × 窗口同族包装。返回 {SQL, 形态, 计划位移}。 */
    private static List<String[]> candidates(CockroachDB_PST_F_Folder.Fold fold, CockroachDB_PST_F_Folder.Slot slot, String e,
            Set<String> planBase, Statement statement) {
        List<String[]> out = new ArrayList<>(3);
        String[] depths = { "2", "4" };
        String upSql = fold.sql.toUpperCase(Locale.ROOT);
        // 带 GROUP BY 时不许用 AST 层：派生表/单例 join 会把 e 里的列物化一次，MySQL 在分组查询里
        // 对这种没进分组键的列取的是组内任意一行，改写后取到的可能不是被检那一行（实测 base -10 / mut -1）。
        // CORR 是逐行相关子查询、PRED 是谓词层，都不改变取值来源。
        boolean grouped = upSql.contains("GROUP BY");
        for (String d : depths) {
            if (grouped) {
                break;
            }
            StringBuilder seq = new StringBuilder();
            String text = compose(e, (long) fold.sql.hashCode() * 0x9E3779B97F4A7C15L + d.hashCode() * 131L,
                    Integer.parseInt(d), seq);
            String sql = fold.sql.substring(0, slot.start) + text + fold.sql.substring(slot.end);
            out.add(new String[] { sql, "AST:" + seq, String.valueOf(distance(statement, planBase, sql)) });
        }
        // 分组查询里 CORR 也会变：相关子查询引用的是"组内某一行"的列，而不是分组键那一行
        // （实测 OCTET_LENGTH 的 base=22 / mut=1）。所以 AST 与 CORR 在 GROUP BY 下一并关闭。
        String corr = grouped ? null : correlated(e);
        if (corr != null) {
            String sql = fold.sql.substring(0, slot.start) + corr + fold.sql.substring(slot.end);
            out.add(new String[] { sql, "CORR", String.valueOf(distance(statement, planBase, sql)) });
        }
        String pred = predicateLayer(fold.sql);
        if (pred != null) {
            out.add(new String[] { pred, "PRED", String.valueOf(distance(statement, planBase, pred)) });
        }
        String excl = excludeFrame(fold.sql);
        if (excl != null) {
            out.add(new String[] { excl, "EXCLUDE", String.valueOf(distance(statement, planBase, excl)) });
        }
        if (AGG_SUBQ_ON) {
            String aggSub = aggregateInSubquery(fold.sql);
            if (aggSub != null) {
                out.add(new String[] { aggSub, "AGG_SUBQ", String.valueOf(distance(statement, planBase, aggSub)) });
            }
        }
        String up = fold.sql.toUpperCase(Locale.ROOT);
        // 加窗口会把"普通块"变成"窗口查询块"：带聚合/分组/去重/已有窗口的语句结果会变（实测变体 0 行），不准入
        // CASE 分支是短路求值：塞进窗口会让被跳过的分支被强制求值（实测 em 全为非法 JSON 时误报）
        if (!up.contains("GROUP BY") && !up.contains("DISTINCT") && !OVER.matcher(fold.sql).find()
                && !AGG.matcher(fold.sql).find() && !insideCase(fold.sql, slot.start)) {
            String win = "CASE WHEN COUNT(*) OVER () >= 0 THEN " + e + " ELSE " + e + " END";
            String sql = fold.sql.substring(0, slot.start) + win + fold.sql.substring(slot.end);
            out.add(new String[] { sql, "WIN_SIB", String.valueOf(distance(statement, planBase, sql)) });
        }
        return out;
    }

    /** 位置是否落在 CASE 表达式内部（CASE..END，含 WHEN/THEN 各分支）。 */
    private static boolean insideCase(String s, int at) {
        int depth = 0;
        for (int i = 0; i < at; i++) {
            char c = s.charAt(i);
            if (c == '\'') {
                i = s.indexOf('\'', i + 1);
                if (i < 0) {
                    return false;
                }
                continue;
            }
            if (!Character.isLetter(c)) {
                continue;
            }
            int j = i;
            while (j < s.length() && (Character.isLetterOrDigit(s.charAt(j)) || s.charAt(j) == '_')) {
                j++;
            }
            String w = s.substring(i, j).toUpperCase(Locale.ROOT);
            if (w.equals("CASE")) {
                depth++;
            } else if (w.equals("END") && depth > 0) {
                depth--;
            }
            i = j - 1;
        }
        return depth > 0;
    }

    /** 位置是否落在单引号字符串内部。 */
    private static boolean inQuote(String s, int at) {
        boolean inside = false;
        for (int i = 0; i < at; i++) {
            if (s.charAt(i) == '\'') {
                inside = !inside;
            }
        }
        return inside;
    }

    /**
     * 相关化：把实参塞进一个引用外层列的子查询，值不变（X IS X 恒真，含 NULL），
     * 但把表达式从"当前层求值"变成"每个外层行一次相关求值"——#12 那类重复求值的入口。
     */
    static String correlated(String e) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("[A-Za-z_][A-Za-z0-9_]*\\.[A-Za-z_][A-Za-z0-9_]*")
                .matcher(e);
        while (m.find()) {
            if (inQuote(e, m.start())) {
                continue;   // JSON 路径之类字符串里的 "a.b" 不是列引用
            }
            String ref = m.group();
            // 母本用 SQLite 的 "X IS X"（空安全等值，恒真）；MySQL 的 IS 只接受 NULL/TRUE/FALSE/UNKNOWN，
            // 空安全等值要写成 <=>，否则整条变体语法错。
            return "(SELECT " + e + " FROM (SELECT 1) AS c6c WHERE " + ref + " <=> " + ref + " LIMIT 1)";
        }
        return null;
    }

    /**
     * 谓词层等价改写：E 与 E AND (E IS NULL OR E IS NOT NULL) 同值（NULL 传播也对齐），
     * 只改 WHERE 的求值形态，是 #3 那类"等价谓词不同结果"的入口。
     */
    static String predicateLayer(String sql) {
        String up = sql.toUpperCase(Locale.ROOT);
        int at = up.indexOf("WHERE ");
        if (at < 0) {
            return null;
        }
        int level = depthAt(sql, at);
        int from = at + 6;
        int end = sql.length();
        int d = level;
        for (int i = from; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (c == '\'') {
                int j = i + 1;
                while (j < sql.length() && sql.charAt(j) != '\'') {
                    j++;
                }
                i = j;
                continue;
            }
            if (c == '(') {
                d++;
                continue;
            }
            if (c == ')') {
                if (d == level) {
                    end = i;
                    break;
                }
                d--;
                continue;
            }
            if (d == level) {
                for (String stop : new String[] { " UNION ", " INTERSECT ", " EXCEPT ", " GROUP BY ", " ORDER BY ",
                        " HAVING ", " LIMIT ", " WINDOW " }) {
                    if (up.startsWith(stop, i)) {
                        end = i;
                        i = sql.length();
                        break;
                    }
                }
            }
        }
        if (end <= from) {
            return null;
        }
        String e = sql.substring(from, end).trim();
        if (e.isEmpty()) {
            return null;
        }
        // E 里有函数调用就可能抛错，而 IS NULL 会强制求值 E（实测 load_extension / json_* 被短路跳过时会翻成报错）
        if (FUNC_CALL.matcher(e).find()) {
            return null;
        }
        String rep = "(" + e + ") AND ((" + e + ") IS NULL OR (" + e + ") IS NOT NULL)";
        return sql.substring(0, from) + " " + rep + sql.substring(end);
    }

    /** 语句前缀里的括号深度，用来把改写锁在同一 SELECT 层。 */
    private static int depthAt(String sql, int at) {
        int d = 0;
        for (int i = 0; i < at; i++) {
            char c = sql.charAt(i);
            if (c == '\'') {
                int j = i + 1;
                while (j < at && sql.charAt(j) != '\'') {
                    j++;
                }
                i = j;
            } else if (c == '(') {
                d++;
            } else if (c == ')') {
                d--;
            }
        }
        return d;
    }

    /**
     * 帧等价补充：默认帧不提行，等价于显式 EXCLUDE NO OTHERS。
     * 已有帧就把 EXCLUDE 补在帧后；没有帧就补成"默认帧 + NO OTHERS"。结果集不变，只改窗口求值器的分支。
     */
    static String excludeFrame(String sql) {
        int at = sql.toUpperCase(Locale.ROOT).indexOf("OVER (");
        if (at < 0) {
            return null;
        }
        int open = sql.indexOf('(', at);
        int close = matching(sql, open);
        if (close < 0) {
            return null;
        }
        String inner = sql.substring(open + 1, close);
        String up = inner.toUpperCase(Locale.ROOT);
        if (up.contains("EXCLUDE")) {
            return null;
        }
        // MySQL 不支持窗口帧 EXCLUDE（26.7.0 实测：This version of MySQL doesn't yet support 'EXCLUDE'），
        // 这条形态在 MySQL 侧没有对应表达式，直接放弃该形态，不产出必然报错的变体。
        return null;
    }

    private static final String[] AGGS = { "MIN(", "MAX(", "SUM(", "AVG(", "COUNT(", "TOTAL(", "GROUP_CONCAT(" };

    /**
     * 聚合作用域搬家：把顶层的聚合调用整体包进标量子查询 —— MIN(t.x) 变成 (SELECT MIN(t.x))。
     * 值不变（SQLite 仍把该聚合归到外层作用域），但聚合所属的查询块变了 —— #4 那类
     * "聚合作用域 × 窗口"缺陷的入口。只作用于最外层的聚合调用：已在子查询内、在 CASE 内、
     * 或语句本身带 GROUP BY / HAVING / 已有窗口的，一律不许入（那些情形结果会真的变）。
     */
    static String aggregateInSubquery(String sql) {
        String up = sql.toUpperCase(Locale.ROOT);
        // 注意：这里**不能**排除含窗口的语句 —— #4 的 base 恰恰是"窗口 + 外层聚合"，
        // 而缺陷只在"把该聚合包进标量子查询"之后才暴露（窗口与子查询聚合的作用域冲突）。
        // 真正的窗口调用（SUM(x) OVER ...）由下面的 after.startsWith("OVER") 跳过，不会误包。
        if (up.contains("GROUP BY") || up.contains("HAVING")) {
            return null;
        }
        for (String agg : AGGS) {
            int at = up.indexOf(agg);
            while (at >= 0) {
                if (!inQuote(sql, at) && !insideCase(sql, at)) {   // 聚合多数嵌在派生表里，不能要求最外层
                    int close = matching(sql, at + agg.length() - 1);
                    if (close > 0) {
                        String after = sql.substring(close + 1).stripLeading().toUpperCase(Locale.ROOT);
                        if (!after.startsWith("OVER") && !after.startsWith("FILTER")) {
                            return sql.substring(0, at) + "(SELECT " + sql.substring(at, close + 1) + ")"
                                    + sql.substring(close + 1);
                        }
                    }
                }
                at = up.indexOf(agg, at + 1);
            }
        }
        return null;
    }

    /**
     * 语句里是否存在没有 ORDER BY 的窗口定义（OVER (...) 内不含 ORDER BY）。
     * 这类语句的结果取决于读取顺序，被放大改掉计划后换一行是正常的，不能当成引擎差异。
     */
    private static boolean hasUnorderedWindow(String sql) {
        String up = sql.toUpperCase(Locale.ROOT);
        int at = up.indexOf("OVER (");
        while (at >= 0) {
            int open = sql.indexOf('(', at);
            int close = matching(sql, open);
            if (close < 0 || !up.substring(open, close).contains("ORDER BY")) {
                return true;
            }
            at = up.indexOf("OVER (", close);
        }
        return false;
    }

    private static int matching(String sql, int open) {
        int depth = 0;
        for (int i = open; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (c == '\'') {
                int j = i + 1;
                while (j < sql.length() && sql.charAt(j) != '\'') {
                    j++;
                }
                i = j;
                continue;
            }
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    /** 槽位落在聚合/窗口调用的实参里：再加一层包装会把实参改成非法形状（实测变体返回空集）。 */
    private static boolean insideCall(String sql, int at) {
        int depth = 0;
        for (int i = at - 1; i >= 0; i--) {
            char c = sql.charAt(i);
            if (c == ')') {
                depth++;
            } else if (c == '(') {
                if (depth == 0) {
                    int j = i - 1;
                    while (j >= 0 && (Character.isLetterOrDigit(sql.charAt(j)) || sql.charAt(j) == '_')) {
                        j--;
                    }
                    String name = sql.substring(j + 1, i).toUpperCase(Locale.ROOT);
                    if (AGG.matcher(name + "(").find() || name.equals("OVER") || name.equals("FILTER")) {
                        return true;
                    }
                    i = j + 1;   // 继续向外看一层
                    continue;
                }
                depth--;
            }
        }
        return false;
    }

    private static double distance(Statement statement, Set<String> planBase, String sql) {
        return CockroachDB_PST_F_Plan.distance(planBase, CockroachDB_PST_F_Plan.of(statement, sql));
    }

    private static int ThreadLocalRandom(int origin, int bound) {
        return java.util.concurrent.ThreadLocalRandom.current().nextInt(origin, bound);
    }

    // ===== 组合式 AST 复杂化：三层可叠加的单层包装 =====
    private static final String[] PROD = { "DERIVED", "CTE", "CASE_PART", "EXISTS_GUARD", "SINGLETON_JOIN",
            "LAYER_WHERE", "LAYER_ORDER", "DISTINCT_COLLAPSE", "ORDER_LIMIT", "SINGLETON_AGG", "FILTERED_AGG",
            "NULL_FALLBACK", "VALUES_PROJECT", "DEAD_UNION", "SINGLETON_WINDOW", "RECURSIVE_CTE" };

    private static String compose(String e, long seed, int depth, StringBuilder seq) {
        String cur = e;
        String prev = null;
        for (int layer = 0; layer < depth; layer++) {
            List<String> pool = new ArrayList<>(PROD.length);
            for (String pr : PROD) {
                if (pr.equals(prev) || ("ORDER_LIMIT".equals(pr) && e.toUpperCase(Locale.ROOT).contains("COLLATE"))) {
                    continue;
                }
                pool.add(pr);
            }
            if (pool.isEmpty()) {
                break;
            }
            int salt = (int) (seed ^ ((long) layer << 32) ^ (long) cur.hashCode());
            cur = layer(pool.get(Math.floorMod(salt, pool.size())), cur,
                    "__c6_" + Integer.toUnsignedString(salt, 36) + "_" + layer, salt);
            if (cur == null) {
                return e;
            }
            prev = pool.get(Math.floorMod(salt, pool.size()));
            seq.append(seq.length() == 0 ? "" : "_").append(prev);
        }
        return cur;
    }

    /** 单层包装：输入是保值的标量子表达式，输出同值。 */
    private static String layer(String prod, String in, String a, int salt) {
        String v = a + ".v";
        String t = total(v, salt);
        switch (prod) {
            case "LAYER_WHERE":
                return "(SELECT v FROM (SELECT " + in + " AS v) AS " + a + " WHERE (" + v + " IS NULL OR " + v
                        + " IS NOT NULL))";
            case "LAYER_ORDER":
                return "(SELECT v FROM (SELECT " + in + " AS v) AS " + a + " ORDER BY (" + v + " IS NULL))";
            case "DERIVED":
                return "(SELECT " + v + " FROM (SELECT " + in + " AS v) AS " + a + " WHERE " + t + ")";
            case "CTE":
                return "(WITH " + a + "(v) AS (SELECT " + in + ") SELECT v FROM " + a + " WHERE " + total("v", salt + 1)
                        + ")";
            case "CASE_PART":
                return "(SELECT CASE WHEN " + part(v, salt) + " THEN " + v + " ELSE " + v
                        + " END FROM (SELECT " + in + " AS v) AS " + a + ")";
            case "EXISTS_GUARD":
                return "(SELECT " + v + " FROM (SELECT " + in + " AS v) AS " + a + " WHERE EXISTS (SELECT 1 FROM (SELECT "
                        + w(salt) + " AS w) AS " + a + "_w WHERE " + total(a + "_w.w", salt + 2) + "))";
            case "SINGLETON_JOIN":
                return "(SELECT " + v + " FROM (SELECT " + in + " AS v) AS " + a + " JOIN (SELECT " + w(salt)
                        + " AS k) AS " + a + "_o ON " + total(a + "_o.k", salt + 3) + ")";
            case "DISTINCT_COLLAPSE":
                return "(SELECT DISTINCT v FROM (SELECT " + in + " AS v UNION ALL SELECT " + in + ") AS " + a + ")";
            case "ORDER_LIMIT":
                return "(SELECT " + v + " FROM (SELECT " + in + " AS v) AS " + a + " ORDER BY CASE WHEN "
                        + part(v, salt) + " THEN " + ok(salt) + " ELSE " + ok(salt) + " END LIMIT 1 OFFSET 0)";
            case "SINGLETON_AGG":
                return "(SELECT MIN(v) FROM (SELECT " + in + " AS v) AS " + a + ")";
            case "FILTERED_AGG":
                return "(SELECT MIN(CASE WHEN live=" + wi(salt) + " THEN v END) FROM (SELECT " + in + " AS v, "
                        + wi(salt) + " AS live UNION ALL SELECT NULL, " + wi(salt + 1) + ") AS " + a + ")";
            case "NULL_FALLBACK":
                return "COALESCE((SELECT " + w(salt) + " WHERE " + falsity(w(salt), salt) + "), " + in + ")";
            case "VALUES_PROJECT":
                return "(SELECT v FROM (SELECT " + in + " AS v) AS " + a + ")";
            case "DEAD_UNION":
                return "(SELECT v FROM (SELECT " + in + " AS v UNION ALL SELECT " + w(salt + 1) + " AS v WHERE "
                        + falsity(w(salt + 1), salt) + ") AS " + a + ")";
            case "SINGLETON_WINDOW":
                return "(SELECT FIRST_VALUE(v) OVER (ORDER BY k ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED"
                        + " FOLLOWING) FROM (SELECT " + in + " AS v, " + ok(salt) + " AS k) AS " + a + ")";
            case "RECURSIVE_CTE":
                return "(WITH RECURSIVE " + a + "(v,n) AS (SELECT " + in + ",0 UNION ALL SELECT v,n+1 FROM " + a
                        + " WHERE n<0) SELECT v FROM " + a + " WHERE n=0)";
            default:
                return null;
        }
    }

    private static String total(String v, int salt) {
        switch (Math.floorMod(salt, 5)) {
            case 0:
                return "(" + v + " IS NULL OR " + v + " IS NOT NULL)";
            case 1:
                return "((" + v + ") IS NULL OR LENGTH(CAST(" + v + " AS CHAR))>=0)";
            case 2:
                return "(CASE WHEN " + v + " IS NULL THEN " + w(salt) + " ELSE " + w(salt) + " END)=" + w(salt);
            case 3:
                // SQLite 的 quote() MySQL 没有；这里只需要一条不因类型而失败的恒真谓词
                return "LENGTH(CAST(" + v + " AS CHAR))>=0";
            default:
                return "((" + v + ") IS NULL OR LENGTH(CAST(" + v + " AS CHAR))>=0)";
        }
    }

    private static String part(String v, int salt) {
        switch (Math.floorMod(salt, 3)) {
            case 0:
                return v + " IS NOT NULL";
            case 1:
                return "(" + v + " IS NULL OR " + v + " IS NOT NULL)";
            default:
                return "LENGTH(CAST(" + v + " AS CHAR))>=0";
        }
    }

    private static String falsity(String v, int salt) {
        return Math.floorMod(salt, 2) == 0 ? "(" + v + " IS NOT NULL AND " + v + " IS NULL)"
                : "0 AND (" + v + " IS NULL)";
    }

    private static String w(int salt) {
        return String.valueOf(wi(salt));
    }

    private static int wi(int salt) {
        return Math.floorMod(salt, 7) - 3;
    }

    private static String ok(int salt) {
        return String.valueOf(Math.floorMod(salt, 2));
    }

    // ===== 选择器：结构相似度（production 序列 LCS + SQL token Jaccard）=====
    private static void remember(String form, String sql) {
        RECENT.addLast(new String[] { form, sql });
        while (RECENT.size() > RECENT_CAP) {
            RECENT.removeFirst();
        }
    }

    private static double maxSim(String sql) {
        double max = 0;
        int seen = 0;
        for (String[] old : RECENT) {
            max = Math.max(max, tokSim(sql, old[1]));
            if (++seen >= SIM_SAMPLES) {
                break;
            }
        }
        return max;
    }

    private static double tokSim(String a, String b) {
        Set<String> ta = tokens(a);
        Set<String> tb = tokens(b);
        if (ta.isEmpty() || tb.isEmpty()) {
            return 0;
        }
        int inter = 0;
        for (String t : ta) {
            if (tb.contains(t)) {
                inter++;
            }
        }
        return (double) inter / (ta.size() + tb.size() - inter);
    }

    private static Set<String> tokens(String sql) {
        Set<String> out = new HashSet<>();
        for (String tok : sql.toUpperCase(Locale.ROOT).split("[^A-Z0-9_]+")) {
            if (!tok.isEmpty()) {
                out.add(tok);
            }
        }
        return out;
    }
}
