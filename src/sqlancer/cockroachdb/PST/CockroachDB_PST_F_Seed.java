package sqlancer.cockroachdb.PST;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import sqlancer.Randomly;
import sqlancer.SQLConnection;
import sqlancer.cockroachdb.CockroachDBProvider.CockroachDBGlobalState;
import sqlancer.cockroachdb.ast.CockroachDBSelect;
import sqlancer.cockroachdb.gen.CockroachDBRandomQuerySynthesizer;

public final class CockroachDB_PST_F_Seed {

    public static final class Seed {
        public final String sql;
        public final String body;

        Seed(String sql, String body) {
            this.sql = sql;
            this.body = body;
        }
    }

    private static final int MAX_TRIES = 8;
    static final int MAX_ROWS = 200;
    private static final int QUERY_TIMEOUT = 5;

    private static final Pattern NONDETERMINISTIC = Pattern
            .compile("(?i)\\b(randomblob|random|changes|total_changes|last_insert_rowid|unixepoch)\\s*\\(");
    private static final Pattern NONDETERMINISTIC_TIME = Pattern
            .compile("(?i)\\b(date|time|datetime|julianday|strftime)\\s*\\(\\s*'now'");
    private static final Pattern STAR_PROJECTION = Pattern.compile("(?i)\\bselect\\s+(distinct\\s+)?\\*");
    /** 单值留存量：一行再多列也不至于把堆撑爆。 */
    private static final int MAX_VALUE_CHARS = 4096;

    /** 超长值丢弃计数：丢弃率要可见，别静默。 */
    public static long dropped;

    /** 临时诊断：seed 为什么被拒。 */
    public static final java.util.Map<String, Long> REJECT = new java.util.concurrent.ConcurrentHashMap<>();

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> System.err.println("PST_SEED_REJECT " + REJECT)));
    }

    private static final Pattern COMPLEXITY = Pattern
            .compile("(?i)\\b(sum|avg|count|min|max|total|group_concat|string_agg)\\s*\\(|\\bover\\s*\\(|\\bgroup\\s+by\\b|\\b(union|intersect|except)\\b|\\bjoin\\b");

    private CockroachDB_PST_F_Seed() {
    }

    public static Seed generate(CockroachDBGlobalState state) {
        SQLConnection connection = state.getConnection();
        for (int attempt = 0; attempt < MAX_TRIES; attempt++) {
            CockroachDBSelect core;
            try {
                core = CockroachDBRandomQuerySynthesizer.generateSelect(state, Randomly.smallNumber() + 1);
            } catch (RuntimeException e) {
                long n0 = REJECT.merge("synth-exception", 1L, Long::sum);
                if (n0 <= 3) {
                    StackTraceElement[] st = e.getStackTrace();
                    System.err.println("PST_SYNTH_EX " + e + " @ "
                            + (st.length > 0 ? st[0] : "?") + " <- " + (st.length > 1 ? st[1] : "?"));
                }
                continue;
            }
            if (core == null) {
                REJECT.merge("synth-null",1L,Long::sum);
                continue;
            }
            String raw = core.asString().trim();
            if (raw.isEmpty()) {
                REJECT.merge("empty-raw",1L,Long::sum);
                continue;
            }
            if (raw.endsWith(";")) {
                raw = raw.substring(0, raw.length() - 1).trim();
            }
            if (NONDETERMINISTIC.matcher(raw).find() || NONDETERMINISTIC_TIME.matcher(raw).find()) {
                REJECT.merge("nondet",1L,Long::sum);
                continue;
            }
            String mask = mask(raw);
            if (STAR_PROJECTION.matcher(mask).find()) {
                REJECT.merge("star",1L,Long::sum);
                continue;
            }
            String sql = "SELECT * FROM (" + raw + ") AS __pst_d LIMIT " + MAX_ROWS;
            Attempt first = run(connection, sql);
            if (first == null) {
                REJECT.merge("run-null",1L,Long::sum);
                continue;
            }
            // SQLite 母本要求结果集非空（SQLite 侧表普遍有几十行数据）。MySQL 这边生成的表经常只有
            // 1 行，加上 WHERE 过滤后大量语句返回 0 行，继续用"非空"卡会丢掉几乎全部种子。
            // 空结果集照样是可比的：变体若改变结果行数（0 → 非 0）本身就是差异，判据不变。
            if (first.columns == 0) {
                REJECT.merge("empty-rows",1L,Long::sum);
                continue;
            }
            Attempt second = run(connection, sql);
            if (second == null || !first.rows.equals(second.rows)) {
                REJECT.merge("unstable",1L,Long::sum);
                continue;
            }
            if (first.columns < 2 && !COMPLEXITY.matcher(mask).find()) {
                REJECT.merge("single-column",1L,Long::sum);
                continue;
            }
            String finalSql = sql;
            String body = raw;
            if (Randomly.getBoolean() && Randomly.getBoolean()) {
                String nested = nest(core);
                if (nested != null) {
                    String nestedSql = "SELECT * FROM (" + nested + ") AS __pst_d LIMIT " + MAX_ROWS;
                    Attempt n1 = run(connection, nestedSql);
                    if (n1 != null && !n1.rows.isEmpty()) {
                        Attempt n2 = run(connection, nestedSql);
                        if (n2 != null && n1.rows.equals(n2.rows)) {
                            finalSql = nestedSql;
                            body = nested;
                            first = n1;
                        }
                    }
                }
            }
            return new Seed(finalSql, body);
        }
        return null;
    }

    /**
     * 套壳：在已序列化的 SELECT 外面再包一层派生表，制造"派生表 + 外层投影"的结构。
     * <p>SQLite 母本用 AST 的 {@code SQLite3Alias} 把投影列重命名成 c0..cN 再显式引用；
     * MySQL 的 AST 里没有"把子查询当表引用"的节点（{@code MySQLTableReference} 只接受
     * schema 里的 {@code MySQLTable}），但**不需要**：{@code SELECT *} 不必引用列名，
     * 所以直接在文本上包一层即可，效果等价（多一层派生表、列集合不变），也不用改动
     * MySQL 模块的 AST/Visitor。
     */
    private static String nest(CockroachDBSelect inner) {
        String text = inner.asString().trim();
        if (text.isEmpty()) {
            return null;
        }
        if (text.endsWith(";")) {
            text = text.substring(0, text.length() - 1).trim();
        }
        return "SELECT * FROM (" + text + ") AS __pst_d";
    }

    private static final class Attempt {
        final List<String> rows;
        final int columns;

        Attempt(List<String> rows, int columns) {
            this.rows = rows;
            this.columns = columns;
        }
    }

    private static Attempt run(SQLConnection connection, String sql) {

        try (Statement statement = connection.createStatement()) {
            statement.setQueryTimeout(QUERY_TIMEOUT);
            try (ResultSet resultSet = statement.executeQuery(sql)) {
                int columns = resultSet.getMetaData().getColumnCount();
                List<String> rows = new ArrayList<>();
                while (rows.size() < MAX_ROWS && resultSet.next()) {
                    StringBuilder builder = new StringBuilder();
                    for (int i = 1; i <= columns; i++) {
                        Object value = resultSet.getObject(i);
                        if (value == null) {
                            builder.append("<null>");
                        } else if (value instanceof String && ((String) value).length() > MAX_VALUE_CHARS) {
                            // 单个超长值曾把堆打爆；不截断（截断会把两侧差异抹平），直接放弃这条语句
                            dropped++;
                            return null;
                        } else {
                            builder.append(value.getClass().getSimpleName()).append(':').append(value);
                        }
                        builder.append('\u0001');
                    }
                    rows.add(builder.toString());
                }
                return new Attempt(rows, columns);
            }
        } catch (SQLException | RuntimeException e) {
            long n0 = REJECT.merge("run-error", 1L, Long::sum);
            if (n0 <= 6) {
                System.err.println("PST_RUN_ERR " + e.getMessage() + " || SQL=" + sql);
            }
            return null;
        }
    }

    private static String mask(String sql) {
        StringBuilder builder = new StringBuilder();
        int i = 0;
        int n = sql.length();
        while (i < n) {
            char c = sql.charAt(i);
            if (c == '\'') {
                builder.append("''");
                i++;
                while (i < n) {
                    if (sql.charAt(i) == '\'') {
                        if (i + 1 < n && sql.charAt(i + 1) == '\'') {
                            i += 2;
                            continue;
                        }
                        i++;
                        break;
                    }
                    i++;
                }
                continue;
            }
            if (c == '-' && i + 1 < n && sql.charAt(i + 1) == '-') {
                while (i < n && sql.charAt(i) != '\n') {
                    i++;
                }
                continue;
            }
            if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                int end = sql.indexOf("*/", i + 2);
                i = end < 0 ? n : end + 2;
                continue;
            }
            builder.append(c);
            i++;
        }
        return builder.toString();
    }
}
