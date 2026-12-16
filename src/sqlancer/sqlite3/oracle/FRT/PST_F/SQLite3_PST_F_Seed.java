package sqlancer.sqlite3.oracle.FRT.PST_F;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import sqlancer.Randomly;
import sqlancer.SQLConnection;
import sqlancer.sqlite3.SQLite3GlobalState;
import sqlancer.sqlite3.SQLite3Visitor;
import sqlancer.sqlite3.ast.SQLite3Constant;
import sqlancer.sqlite3.ast.SQLite3Expression;
import sqlancer.sqlite3.ast.SQLite3Expression.SQLite3Alias;
import sqlancer.sqlite3.ast.SQLite3Expression.SQLite3ColumnName;
import sqlancer.sqlite3.ast.SQLite3Expression.SQLite3TableReference;
import sqlancer.sqlite3.ast.SQLite3Select;
import sqlancer.sqlite3.oracle.SQLite3RandomQuerySynthesizer;
import sqlancer.sqlite3.schema.SQLite3Schema.SQLite3Column;
import sqlancer.sqlite3.schema.SQLite3Schema.SQLite3Table;

public final class SQLite3_PST_F_Seed {

    public static final class Seed {
        public final String sql;
        public final String body;
        /** FROM 子句是否仅单表；多表笛卡尔上不注入窗口/聚合函数，避免乘积爆炸。 */
        public final boolean singleTable;

        Seed(String sql, String body) {
            this(sql, body, true);
        }

        Seed(String sql, String body, boolean singleTable) {
            this.sql = sql;
            this.body = body;
            this.singleTable = singleTable;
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
    /** 结构重型：集合运算、种子自带窗口函数；多表笛卡尔上叠加排序/窗口会让原生阶段长时间占满 CPU。 */
    private static final Pattern SET_OP = Pattern.compile("(?i)\\b(union|intersect|except)\\b");
    private static final Pattern SEED_WINDOW = Pattern.compile("(?i)\\bover\\s*\\(");
    private static final Pattern ORDER_BY = Pattern.compile("(?i)\\border\\s+by\\b");
    private static final int MAX_TABLES = 2;
    /** 单值留存量：一行再多列也不至于把堆撑爆。 */
    private static final int MAX_VALUE_CHARS = 4096;

    /** 超长值丢弃计数：丢弃率要可见，别静默。 */
    public static long dropped;

    private static final Pattern COMPLEXITY = Pattern
            .compile("(?i)\\b(sum|avg|count|min|max|total|group_concat|string_agg)\\s*\\(|\\bover\\s*\\(|\\bgroup\\s+by\\b|\\b(union|intersect|except)\\b|\\bjoin\\b");

    private SQLite3_PST_F_Seed() {
    }

    /**
     * RQ4 观测用轻量包装：不回库做两次一致性探测，直接把一条随机原始查询
     * 包成 Seed。仅用于覆盖对比 harness，正式 oracle 仍走 {@link #generate}。
     *
     * <p>生成侧安全过滤与正式 {@link #generate} 对齐：剔除非确定性函数与星投影。
     * 轻量路径不再回库做一致性探测；多表笛卡尔上的窗口/聚合注入由 Injector 侧规避，
     * 避免乘积爆炸后 {@code sqlite3_interrupt} 在原生阶段不能及时打断。
     */
    public static Seed lightweight(String body) {
        String raw = body.trim();
        if (raw.endsWith(";")) {
            raw = raw.substring(0, raw.length() - 1).trim();
        }
        if (raw.isEmpty()) {
            return null;
        }
        if (NONDETERMINISTIC.matcher(raw).find() || NONDETERMINISTIC_TIME.matcher(raw).find()) {
            return null;
        }
        if (STAR_PROJECTION.matcher(mask(raw)).find()) {
            return null;
        }
        if (SET_OP.matcher(raw).find() || SEED_WINDOW.matcher(raw).find()) {
            return null;
        }
        int tables = tableCount(raw);
        if (tables > MAX_TABLES) {
            return null;
        }
        boolean singleTable = tables == 1;
        if (!singleTable && ORDER_BY.matcher(raw).find()) {
            return null;
        }
        String sql = "SELECT * FROM (" + raw + ") LIMIT " + MAX_ROWS;
        return new Seed(sql, raw, singleTable);
    }

    /** 统计 FROM 子句顶层表个数；多表隐式笛卡尔不进入轻量观测，避免注入窗口/聚合后爆炸。 */
    private static int tableCount(String sql) {
        int from = -1;
        for (int i = 0; i < sql.length(); i++) {
            if (Character.isLetter(sql.charAt(i)) && sql.regionMatches(true, i, "FROM", 0, 4)
                    && (i == 0 || !isWord(sql.charAt(i - 1)))
                    && (i + 4 >= sql.length() || !isWord(sql.charAt(i + 4)))) {
                from = i;
                break;
            }
        }
        if (from < 0) {
            return 1;
        }
        int depth = 0;
        int commas = 0;
        for (int i = from + 4; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (c == '\'' || c == '"') {
                i = skipQuote(sql, i, c);
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            } else if (depth == 0) {
                if (isKw(sql, i, "WHERE") || isKw(sql, i, "GROUP") || isKw(sql, i, "ORDER")
                        || isKw(sql, i, "LIMIT") || isKw(sql, i, "UNION") || isKw(sql, i, "HAVING")
                        || isKw(sql, i, "OFFSET")) {
                    break;
                }
                if (c == ',') {
                    commas++;
                }
            }
        }
        return commas + 1;
    }

    private static boolean isWord(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private static boolean isKw(String sql, int at, String kw) {
        if (!sql.regionMatches(true, at, kw, 0, kw.length())) {
            return false;
        }
        return (at == 0 || !isWord(sql.charAt(at - 1)))
                && (at + kw.length() >= sql.length() || !isWord(sql.charAt(at + kw.length())));
    }

    private static int skipQuote(String sql, int start, char quote) {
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

    public static Seed generate(SQLite3GlobalState state) {
        SQLConnection connection = state.getConnection();
        for (int attempt = 0; attempt < MAX_TRIES; attempt++) {
            SQLite3Expression core;
            try {
                core = SQLite3RandomQuerySynthesizer.generate(state, Randomly.smallNumber() + 1);
            } catch (RuntimeException e) {
                continue;
            }
            if (core == null) {
                continue;
            }
            String raw = SQLite3Visitor.asString(core).trim();
            if (raw.isEmpty()) {
                continue;
            }
            if (raw.endsWith(";")) {
                raw = raw.substring(0, raw.length() - 1).trim();
            }
            if (NONDETERMINISTIC.matcher(raw).find() || NONDETERMINISTIC_TIME.matcher(raw).find()) {
                continue;
            }
            String mask = mask(raw);
            if (STAR_PROJECTION.matcher(mask).find()) {
                continue;
            }
            String sql = "SELECT * FROM (" + raw + ") LIMIT " + MAX_ROWS;
            Attempt first = run(connection, sql);
            if (first == null) {
                continue;
            }
            if (first.rows.isEmpty() || first.columns == 0) {
                continue;
            }
            Attempt second = run(connection, sql);
            if (second == null || !first.rows.equals(second.rows)) {
                continue;
            }
            if (first.columns < 2 && !COMPLEXITY.matcher(mask).find()) {
                continue;
            }
            String finalSql = sql;
            String body = raw;
            if (core instanceof SQLite3Select && Randomly.getBoolean() && Randomly.getBoolean()) {
                String nested = nest((SQLite3Select) core, first.columns);
                if (nested != null) {
                    String nestedSql = "SELECT * FROM (" + nested + ") LIMIT " + MAX_ROWS;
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

    private static String nest(SQLite3Select inner, int columns) {
        List<SQLite3Expression> fetch = inner.getFetchColumns();
        if (fetch == null || fetch.size() < columns || columns < 1) {
            return null;
        }
        List<SQLite3Column> exposed = new ArrayList<>();
        List<SQLite3Expression> aliased = new ArrayList<>();
        List<SQLite3Expression> outerFetch = new ArrayList<>();
        for (int i = 0; i < columns; i++) {
            SQLite3Column column = SQLite3Column.createDummy("c" + i);
            exposed.add(column);
            aliased.add(new SQLite3Alias(fetch.get(i), new SQLite3ColumnName(column, null)));
            outerFetch.add(new SQLite3ColumnName(column, null));
        }
        inner.setFetchColumns(aliased);
        SQLite3Table table = new SQLite3Table("__pst_d", exposed, SQLite3Table.TableKind.MAIN, false, true, false, true);
        SQLite3Select outer = new SQLite3Select();
        outer.setFromList(List.of(new SQLite3Alias(inner, new SQLite3TableReference(table))));
        outer.setFetchColumns(outerFetch);
        outer.setLimitClause(SQLite3Constant.createIntConstant(MAX_ROWS));
        return SQLite3Visitor.asString(outer);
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
