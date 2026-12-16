package sqlancer.cockroachdb.PST;

import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** C7：原调用与变体比同值、同错、耗时。 */
public final class CockroachDB_PST_F_Judge {

    public static final class Obs {
        public final List<List<String>> rows;
        public final String error;
        public final long ms;
        /** 被看门狗掐断：两侧都不可比。 */
        public final boolean cut;
        /** 结果被行数/字节上限截断：结果不全，不能当"同值"也不能当"异值"。 */
        public final boolean truncated;

        Obs(List<List<String>> rows, String error, long ms, boolean cut, boolean truncated) {
            this.rows = rows;
            this.error = error;
            this.ms = ms;
            this.cut = cut;
            this.truncated = truncated;
        }
    }

    private static final int MAX_ROWS = 1000;
    private static final long MAX_CHARS = 32_000_000L;
    /** 单格上限：一格巨大 blob/文本不该单独把堆打爆，超了按整条观测截断处理。 */
    private static final int MAX_CELL_CHARS = Integer.getInteger("pstMaxCellChars", 8192);
    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    public static long sameValue;
    public static long sameError;
    public static long valueDiverge;
    public static long errorDiverge;
    public static long oneSideError;
    public static long cut;
    public static long truncated;
    /**
     * 截断的三种成因分开记（观测级计数：每个用例跑 base+mut 两次，因此约为 {@link #truncated} 的 2 倍）：
     * 分不清成因就答不了"截断有没有漏掉本该判异的用例"。
     */
    public static long truncatedCellObs;
    public static long truncatedRowsObs;
    public static long truncatedCharsObs;
    /** 归档复核（在副本上重跑）时关掉计数，避免把复核流量算进跑用例的统计。 */
    public static boolean silent;
    /** 只有一侧被看门狗掐断：另一侧的结果不可比，既不是同值也不是异值 */
    public static long oneSideCut;
    /** C6 出差异但 base 自身不稳定（含 base 本就在报错）：不归档，单独计数 */
    public static long c6Unstable;
    /** C5 出差异但两侧自身不稳定（时间/随机/虚表数据）：差异归不进函数，不归档 */
    public static long c5Unstable;
    public static long arbitrary;

    private static final String[] AGGS = { "max", "min", "sum", "avg", "total", "count", "group_concat", "listagg",
            "string_agg", "json_group_array", "json_group_object", "stddev", "variance" };

    private static final String[] STOPS = { "from", "where", "group", "having", "order", "limit", "union", "except",
            "intersect", "window", "into", "values" };

    private CockroachDB_PST_F_Judge() {
    }

    public static Obs run(Statement statement, String sql) {
        long start = System.nanoTime();
        try (ResultSet rs = statement.executeQuery(sql)) {
            ResultSetMetaData meta = rs.getMetaData();
            int columns = meta.getColumnCount();
            List<List<String>> rows = new ArrayList<>();
            long chars = 0;
            boolean truncated = false;
            while (rs.next()) {
                List<String> row = new ArrayList<>(columns);
                for (int i = 1; i <= columns; i++) {
                    // 预算在执行期就守：单格先按 MAX_CELL_CHARS 卡，再按整条观测剩余的 MAX_CHARS 卡。
                    // 以前是"整行拼完才检查总量"，一个巨大 blob 在检查之前就把堆打爆了（实测 OOM 停跑）。
                    String cell = typed(rs.getObject(i), Math.min(MAX_CELL_CHARS, MAX_CHARS - chars));
                    if (cell == null) {
                        truncated = true;      // 这一格超预算：结果不全，整条观测按截断处理
                        if (!silent) {
                            truncatedCellObs++;   // 单格超 MAX_CELL_CHARS：多出现在 blob/超大文本上
                        }
                        break;
                    }
                    row.add(cell);
                    chars += cell.length();
                }
                if (truncated) {
                    break;
                }
                rows.add(row);
                if (rows.size() >= MAX_ROWS || chars >= MAX_CHARS) {
                    truncated = true;
                    if (!silent) {
                        if (rows.size() >= MAX_ROWS) {
                            truncatedRowsObs++;   // 行数顶到 MAX_ROWS
                        } else {
                            truncatedCharsObs++;  // 整条观测累计超 MAX_CHARS
                        }
                    }
                    break;
                }
            }
            return new Obs(rows, null, millis(start), false, truncated);
        } catch (SQLException e) {
            return new Obs(null, message(e), millis(start), false, false);
        }
    }

    /** 两次观测的"结果形态"是否相同：都报同一个错，或行集合一致。 */
    public static boolean sameOutcome(Obs a, Obs b) {
        if (a == null || b == null) {
            return false;
        }
        if (a.error != null || b.error != null) {
            return a.error != null && b.error != null && a.error.equals(b.error);
        }
        return sameRows(a, b);
    }

    /** 两个观测的行集合是否相同（供编码轴等外部维度复用）。 */
    public static boolean sameRows(Obs a, Obs b) {
        if (a == null || b == null || a.rows == null || b.rows == null) {
            return false;
        }
        return bag(a.rows).equals(bag(b.rows));
    }

    /** SPEC 通道（文档性质）判出的疑似规范缺口。 */
    public static long specViolation;

    /** 单条语句层面异常（JDBC/连接/解析）被丢弃的次数：静默丢弃会让"变慢"没有任何信号。 */
    public static long oracleFail;

    public static boolean judge(String sql, Obs expected, Obs actual) {
        return judge(sql, expected, actual, true);
    }

    /**
     * @param counting 是否把本次判定计入 C5 统计。C6 的判定传 false：C6 是另一个轴的观测，
     *                 混进 same/valueDiverge 会让"同值率"这类数字失去意义。
     */
    public static boolean judge(String sql, Obs expected, Obs actual, boolean counting) {
        if (expected.error != null || actual.error != null) {
            if (expected.error != null && actual.error != null) {
                if (expected.error.equals(actual.error)) {
                    if (counting) {
                        sameError++;
                    }
                    return true;
                }
                if (counting) {
                    errorDiverge++;
                }
                return false;
            }
            if (counting) {
                oneSideError++;
            }
            return false;
        }
        if (expected.cut || actual.cut) {
            // 被掐断就没有结果可比：同值的分子分母里都不能出现它，否则"同值率"会虚高
            if (counting) {
                if (expected.cut && actual.cut) {
                    cut++;
                } else {
                    oneSideCut++;
                }
            }
            return true;
        }
        if (expected.truncated || actual.truncated) {
            // 结果不全就既不能判同也不能判异：单独计数，别混进 sameValue
            if (counting) {
                truncated++;
            }
            return true;
        }
        boolean equal = bag(expected.rows).equals(bag(actual.rows));
        if (equal) {
            if (counting) {
                sameValue++;
            }
        } else if (arbitrary(sql)) {
            if (counting) {
                arbitrary++;
            }
            return true;
        } else {
            if (counting) {
                valueDiverge++;
            }
        }
        return equal;
    }

    // ---- 性能轴（C7 第二条判据）：同值前提下比耗时 + 比计划。只测量、不解释、不写文件。
    /** 性能门限：2× 是实测选定的下限——#2 那类"优化器漏化简"缺陷只有 ~2×，5× 会把它们全部漏掉。 */
    public static final double PERF_RATIO = Double.parseDouble(System.getProperty("pstPerfRatio", "2"));
    /** 绝对下限：亚毫秒级查询的"倍率"只是噪声，测量下限抬到 0.8ms。 */
    public static final long PERF_MIN_US = Long.getLong("pstPerfMinUs", 800);

    /** 一次性能比对的结果。归档与否由调用方（Oracle/Archive）决定。 */
    public static final class Perf {
        public final long baseUs;
        public final long varUs;
        public final double ratio;
        public final boolean planMoved;
        public final boolean suspect;

        Perf(long baseUs, long varUs, double ratio, boolean planMoved) {
            this.baseUs = baseUs;
            this.varUs = varUs;
            this.ratio = ratio;
            this.planMoved = planMoved;
            // 必须"计划位移 + 同值 + 变慢"三者同时成立：只变慢不变计划，绝大多数是我们自己改写更重，不是优化器漏优化（#2 那类缺陷计划一定变）
            this.suspect = baseUs >= PERF_MIN_US && ratio >= PERF_RATIO && planMoved;
        }
    }

    public static long perfSuspect;

    /** 取 3 次最小值，抑制 GC/调度噪声。 */
    private static long micros(Statement statement, String sql) {
        long best = Long.MAX_VALUE;
        for (int i = 0; i < 3; i++) {
            long t0 = System.nanoTime();
            run(statement, sql);
            long d = System.nanoTime() - t0;
            if (d < best) {
                best = d;
            }
        }
        return best / 1000;
    }

    /** 同值已通过后再调用：比耗时与计划。返回纯数据，不做判定取舍。 */
    public static Perf perfCompare(Statement statement, String baseSql, String varSql) {
        long baseUs = micros(statement, baseSql);
        long varUs = micros(statement, varSql);
        double ratio = baseUs == 0 ? 1.0 : (double) varUs / baseUs;
        boolean planMoved = !CockroachDB_PST_F_Plan.of(statement, varSql)
                .equals(CockroachDB_PST_F_Plan.of(statement, baseSql));
        Perf p = new Perf(baseUs, varUs, ratio, planMoved);
        if (p.suspect) {
            perfSuspect++;
        }
        return p;
    }

    /**
     * 同一个 SELECT 列表里 ≥2 个聚合调用又有裸列引用：裸列取哪一行本就无定义（SQLite 只对单个
     * MIN/MAX 保证取自极值所在行），计划一变结果就变，不能当背离。
     */
    public static boolean arbitrary(String sql) {
        for (int i = 0; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (c == '\'' || c == '"' || c == '`') {
                i = quote(sql, i, sql.length());
                continue;
            }
            if (!ident(c)) {
                continue;
            }
            int start = i;
            while (i < sql.length() && ident(sql.charAt(i))) {
                i++;
            }
            if (!sql.substring(start, i).equalsIgnoreCase("select")) {
                i--;
                continue;
            }
            int end = listEnd(sql, i + 1);
            if (aggregate(sql, i + 1, end)) {
                return true;
            }
            i = end - 1;
        }
        // 计划相关的不确定性：窗口没有 ORDER BY（OVER () 或只带 PARTITION BY）时，取哪一行由执行计划决定；
        // LIMIT 不带 ORDER BY 时取哪几行同样不定。这类差异不能算背离——否则归档里全是"换个计划就变"的假信号
        // （TiDB 归档回放实测：15 份里 13 份重建后差异消失，全是 OVER () / LIMIT 形态）。
        String upper = sql.toUpperCase(java.util.Locale.ROOT);
        for (int at = upper.indexOf("OVER"); at >= 0; at = upper.indexOf("OVER", at + 4)) {
            int open = upper.indexOf('(', at);
            if (open < 0) {
                return true;
            }
            int close = upper.indexOf(')', open);
            if (close < 0) {
                return true;
            }
            if (upper.substring(open + 1, close).indexOf("ORDER BY") < 0) {
                return true;
            }
            at = close;
        }
        // COUNT_ROWS()/plan-dependent builtins 返回"扫了多少行"，换个计划就变，不能当背离。
        // CRDB 归档回放实测：两条 C6 档案都因 COUNT_ROWS 在被包进子查询后读到不同行数而消失。
        if (upper.contains("COUNT_ROWS") || upper.contains("PLAN_ROW_COUNT")) {
            return true;
        }
        if (upper.contains("LIMIT") && upper.indexOf("ORDER BY") < 0) {
            return true;
        }
        return false;
    }

    /** 扫描 [from,to) 的 SELECT 列表：聚合数 ≥2 且有裸列引用返回 true。 */
    private static boolean aggregate(String sql, int from, int to) {
        int aggregates = 0;
        boolean bare = false;
        int i = from;
        while (i < to) {
            char c = sql.charAt(i);
            if (c == '\'' || c == '"' || c == '`') {
                i = quote(sql, i, to) + 1;
                continue;
            }
            if (!ident(c)) {
                i++;
                continue;
            }
            int start = i;
            while (i < to && ident(sql.charAt(i))) {
                i++;
            }
            String word = sql.substring(start, i).toLowerCase();
            int next = i;
            while (next < to && Character.isWhitespace(sql.charAt(next))) {
                next++;
            }
            if (next < to && sql.charAt(next) == '.') {
                int dot = next + 1;
                while (dot < to && ident(sql.charAt(dot))) {
                    dot++;
                }
                if (dot > next + 1) {
                    bare = true;
                }
                i = dot;
                continue;
            }
            if (next < to && sql.charAt(next) == '(') {
                int close = matching(sql, next, to);
                if (close < 0) {
                    return false;
                }
                if (contains(AGGS, word)) {
                    aggregates++;
                    i = close + 1;
                    continue;
                }
            }
        }
        return aggregates >= 2 && bare;
    }

    private static int listEnd(String sql, int from) {
        int depth = 0;
        for (int i = from; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (c == '\'' || c == '"' || c == '`') {
                i = quote(sql, i, sql.length());
                continue;
            }
            if (c == '(') {
                depth++;
                continue;
            }
            if (c == ')') {
                if (depth == 0) {
                    return i;
                }
                depth--;
                continue;
            }
            if (depth > 0 || !ident(c)) {
                continue;
            }
            int start = i;
            while (i < sql.length() && ident(sql.charAt(i))) {
                i++;
            }
            if (contains(STOPS, sql.substring(start, i).toLowerCase())) {
                return start;
            }
            i--;
        }
        return sql.length();
    }

    private static int matching(String sql, int open, int limit) {
        int depth = 0;
        for (int i = open; i < limit; i++) {
            char c = sql.charAt(i);
            if (c == '\'' || c == '"' || c == '`') {
                i = quote(sql, i, limit);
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

    private static int quote(String sql, int from, int limit) {
        char q = sql.charAt(from);
        for (int i = from + 1; i < limit; i++) {
            if (sql.charAt(i) == q) {
                if (i + 1 < limit && sql.charAt(i + 1) == q) {
                    i++;
                    continue;
                }
                return i;
            }
        }
        return limit - 1;
    }

    private static boolean ident(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    private static boolean contains(String[] words, String word) {
        for (String w : words) {
            if (w.equals(word)) {
                return true;
            }
        }
        return false;
    }

    private static Map<List<String>, Integer> bag(List<List<String>> rows) {
        Map<List<String>, Integer> counts = new HashMap<>();
        for (List<String> row : rows) {
            List<String> key = new ArrayList<>(row.size());
            for (String cell : row) {
                // 不再折叠 -0.0：abs(-0.0) 保留负号是已确认缺陷，折叠会把差异抹平
                key.add(cell);
            }
            counts.merge(key, 1, Integer::sum);
        }
        return counts;
    }

    /**
     * 把一格值编码成可比较的字符串；编码后长度超出 budget 就返回 null（调用方按截断处理）。
     * <p>BLOB 用查表拼十六进制：以前是每字节一次 {@code String.format}，一个几十 MB 的 blob 会在
     * 编码阶段产生上亿次临时字符串，直接把堆打爆（OOM）。
     */
    private static String typed(Object value, long budget) {
        if (value == null) {
            return budget >= 4 ? "NULL" : null;
        }
        if (value instanceof byte[]) {
            byte[] bytes = (byte[]) value;
            if (4L + 2L * bytes.length > budget) {
                return null;
            }
            StringBuilder hex = new StringBuilder(4 + bytes.length * 2);
            hex.append("BLOB:");
            for (byte b : bytes) {
                int v = b & 0xFF;
                hex.append(HEX[v >>> 4]).append(HEX[v & 0x0F]);
            }
            return hex.toString();
        }
        if (value instanceof Float || value instanceof Double) {
            return budget >= 7 ? "REAL:" + Long.toHexString(Double.doubleToRawLongBits(((Number) value).doubleValue()))
                    : null;
        }
        if (value instanceof Number) {
            return "INTEGER:" + value;
        }
        String text = String.valueOf(value);
        return 5L + text.length() > budget ? null : "TEXT:" + text;
    }

    private static String message(SQLException e) {
        String text = e.getMessage();
        if (text == null) {
            return "";
        }
        text = text.replace("[SQLITE_ERROR] SQL error or missing database ", "").replaceAll("\\s+", " ").trim();
        return text;
    }

    private static long millis(long start) {
        return (System.nanoTime() - start) / 1000000L;
    }
}
