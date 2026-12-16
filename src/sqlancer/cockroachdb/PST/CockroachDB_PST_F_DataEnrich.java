package sqlancer.cockroachdb.PST;

import java.sql.ResultSet;
import java.sql.Statement;
import sqlancer.common.query.SQLQueryAdapter;
import sqlancer.cockroachdb.CockroachDBProvider.CockroachDBGlobalState;

public final class CockroachDB_PST_F_DataEnrich {

    public static final String ARGS = "pstarg";
    
    public static final String TYPES = "psttypes";

    private static final int ROWS = 25;

    private static final String[] ARG_COLUMNS = { "d", "dt", "mo", "ft", "pf", "pt", "jp", "js", "nu", "lg", "em",
            "un", "b0", "bz", "i1", "i2", "i3", "cp", "nm" };
    private static final String[] ARG_TYPES = { "TEXT", "TEXT", "TEXT", "TEXT", "TEXT", "TEXT", "TEXT", "TEXT",
            "TEXT", "TEXT", "TEXT", "TEXT", "BYTES", "BYTES", "INTEGER", "INTEGER", "INTEGER", "INTEGER", "DOUBLE" };

    private static final String[] DATES = { lit("2024-02-29"), lit("2025-05-29"), lit("2023-12-31"),
            lit("0000-01-01"), lit("2024-13-01"), lit("2024-02-30"), lit("9999-12-31") };
    private static final String[] DATETIMES = { lit("2025-05-29 14:16:00"), lit("2025-05-29T14:16:00"),
            lit("2025-05-29 14:16:00.123"), lit("2025-05-29 14:16:00Z"), lit("2025-05-29 14:16:00+08:00"),
            lit("2025-05-29T14:16") };
    private static final String[] MODIFIERS = { lit("now"), lit("+1 day"), lit("-2.5 hours"), lit("3 months"),
            lit("+1 year"), lit("ceiling"), lit("floor"), lit("start of month"), lit("start of year"),
            lit("start of day"), lit("end of month"), lit("end of year"), lit("end of day"), lit("weekday 0"),
            lit("weekday -6"), lit("+00:30"), lit("-05:00:30.500"), lit("unixepoch"), lit("julianday"), lit("auto"),
            lit("localtime"), lit("utc"), lit("subsec"), lit("+2024-01-01"), lit("-0001-12-31 23:59:59.999") };
    private static final String[] STRFTIME = { lit("%d"), lit("%e"), lit("%f"), lit("%F"), lit("%H:%M:%S"),
            lit("%J"), lit("%s"), lit("%S"), lit("%u"), lit("%w"), lit("%W"), lit("%Y-%m-%d"), lit("%j"), lit("%p"),
            lit("%P"), lit("%m"), lit("%M"), lit("%%"), lit("%z") };
    private static final String[] PRINTF = { lit("%d"), lit("%s"), lit("%q"), lit("%Q"), lit("%n"), lit("%x"),
            lit("%X"), lit("%p"), lit("%z"), lit("%5.2f"), lit("%.3s"), lit("%c"), lit("%i"), lit("%o"),
            lit("%-+08d") };
    private static final String[] PATTERNS = { lit("%a%"), lit("a_"), lit("*a*"), lit("[a-z]"), lit("%"), lit("_"),
            lit("**"), lit("a%b%c"), lit("[^a]") };
    private static final String[] JSON_PATHS = { lit("$"), lit("$.a"), lit("$[0]"), lit("$[#-1]"), lit("$.a[2].b"),
            lit("$.\"x y\""), lit("$[0][1]") };
    private static final String[] JSON_TEXTS = { lit("{}"), lit("[]"), lit("{\"a\":1}"), lit("[1,2,3]"),
            lit("{\"a\":[1,2]}"), lit("{\"a\":1,}") };
    /** CRDB 没有 CHAR(n) 类型的函数写法，等价的是 chr(n)；NUL 字节仍用来试"字符串中间出现 0x00"。 */
    private static final String[] NU = { "(CONCAT(CHR(0),'pst'))", "(CHR(0))", "(CONCAT(CHR(0),'a',CHR(0),'b'))" };
    private static final String[] LONG = { lit(longText(512)), lit(longText(150)), lit(longText(300)) };
    private static final String[] EMPTY = { "''" };
    private static final String[] UNICODE = { lit("中文"), lit("é"), lit("𝕏"), lit("Ünïcødé"), lit("日本語テキスト") };
    private static final String[] EMPTY_BLOB = { "''::BYTES" };
    private static final String[] ZERO_BLOB = { "'\\x00'::BYTES", "'\\x00ff0000'::BYTES", "'\\xff0001'::BYTES",
            "'\\x0000'::BYTES" };
    private static final String[] INT_MIN = { "-9223372036854775808" };
    private static final String[] INT_MAX = { "9223372036854775807" };
    private static final String[] TWO_POW_53 = { "9007199254740993", "9007199254740992", "9007199254740994" };
    private static final String[] CODE_POINT = { "1114111", "55296", "0" };
    /**
     * SQLite 的 REAL 能把 {@code 1e400} 解析成 Inf，MySQL 在解析阶段就报
     * {@code ERROR 1367 Illegal double '1e400'}（非严格模式也拒）。这里换成 DBL_MAX，
     * 保留"极大值"这一边界，不改为 0 也不用 NULL。
     */
    private static final String[] NUMERIC = { "1", "'000123'", "2.5", "'abc'", "1.7976931348623157e308", "'-0.0'",
            "0" };

    private static final String[][] ARG_VALUES = { DATES, DATETIMES, MODIFIERS, STRFTIME, PRINTF, PATTERNS, JSON_PATHS,
            JSON_TEXTS, NU, LONG, EMPTY, UNICODE, EMPTY_BLOB, ZERO_BLOB, INT_MIN, INT_MAX, TWO_POW_53, CODE_POINT,
            NUMERIC };

    /**
     * SQLite 的类型名（NUM/REAL）MySQL 不认，建表会直接报错，这里换成等价列型：
     * NUM→DOUBLE（亲和性覆盖整/浮点）、REAL→DOUBLE、BOOLEAN/INT/BLOB 沿用。
     */
    private static final String[] TYPE_NAMES = { "DOUBLE", "BOOLEAN", "INT8", "DOUBLE", "BYTES" };
    
    private static final String[] TYPE_VALUES = { "1", "'2024-02-29'", "2.5", "'000123'" };

    static {
        if (ARG_COLUMNS.length != ARG_TYPES.length || ARG_COLUMNS.length != ARG_VALUES.length) {
            throw new IllegalStateException("pstarg column spec mismatch");
        }
    }

    private CockroachDB_PST_F_DataEnrich() {
    }

    public static void ensure(CockroachDBGlobalState state) throws Exception {
        if (exists(state, ARGS)) {
            return;
        }
        try {
            state.executeStatement(new SQLQueryAdapter(createArgs()));
            state.executeStatement(new SQLQueryAdapter(insert(ARGS, ARG_COLUMNS, ARG_VALUES)));
            state.executeStatement(new SQLQueryAdapter(createTypes()));
            state.executeStatement(new SQLQueryAdapter(insertTypes()));
            // 不调 updateSchema()：MySQLSchema 的类型映射不认识 blob/binary（getColumnType 会 assert），
            // 而 pstarg 只是实参载体，不需要出现在随机查询的 schema 里。
        } catch (Throwable t) {
            // 准备失败不能静默：pstarg/psttypes 建不出来，后面跑的全是无意义的语句
            enrichFail++;
            if (failLog++ < 3) {
                // 只打前三帧：定位是"建表语法/驱动解析/判定器"哪一层，避免整段堆栈刷屏
                StackTraceElement[] frames = t.getStackTrace();
                StringBuilder where = new StringBuilder();
                for (int i = 0; i < Math.min(3, frames.length); i++) {
                    where.append(i == 0 ? "" : " <- ").append(frames[i]);
                }
                System.err.println("PST_ENRICH_FAIL " + t + " @ " + where);
            }
        }
    }

    /** 数据准备失败次数：静默失败 = 整轮实验在缺表状态下跑，统计再好看也不作数。 */
    public static long enrichFail;

    private static long failLog;

    private static boolean exists(CockroachDBGlobalState state, String table) throws Exception {
        try (Statement statement = state.getConnection().createStatement();
                ResultSet rows = statement.executeQuery(
                        "SELECT 1 FROM information_schema.tables WHERE table_schema=current_schema()"
                                + " AND table_name='" + table + "'")) {
            return rows.next();
        }
    }

    private static String createArgs() {
        StringBuilder sb = new StringBuilder("CREATE TABLE ").append(ARGS).append('(');
        for (int i = 0; i < ARG_COLUMNS.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(ARG_COLUMNS[i]).append(' ').append(ARG_TYPES[i]);
        }
        return sb.append(')').toString();
    }

    private static String createTypes() {
        StringBuilder sb = new StringBuilder("CREATE TABLE ").append(TYPES).append("(id INTEGER");
        for (int i = 0; i < TYPE_NAMES.length; i++) {
            sb.append(',').append('c').append(i).append(' ').append(TYPE_NAMES[i]);
        }
        return sb.append(')').toString();
    }

    private static String insert(String table, String[] columns, String[][] families) {
        StringBuilder sb = new StringBuilder("INSERT INTO ").append(table);
        sb.append('(').append(columns[0]);
        for (int i = 1; i < columns.length; i++) {
            sb.append(',').append(columns[i]);
        }
        sb.append(") VALUES ");
        for (int row = 0; row < ROWS; row++) {
            if (row > 0) {
                sb.append(',');
            }
            sb.append('(');
            for (int i = 0; i < families.length; i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append(families[i][row % families[i].length]);
            }
            sb.append(')');
        }
        return sb.toString();
    }

    private static String insertTypes() {
        StringBuilder sb = new StringBuilder("INSERT INTO ").append(TYPES).append("(id");
        for (int i = 0; i < TYPE_NAMES.length; i++) {
            sb.append(",c").append(i);
        }
        sb.append(") VALUES ");
        for (int row = 0; row < TYPE_VALUES.length; row++) {
            if (row > 0) {
                sb.append(',');
            }
            sb.append('(').append(row + 1);
            for (int i = 0; i < TYPE_NAMES.length; i++) {
                sb.append(',').append(TYPE_VALUES[row]);
            }
            sb.append(')');
        }
        return sb.toString();
    }

    private static String lit(String text) {
        return "'" + text.replace("'", "''") + "'";
    }

    private static String longText(int length) {
        StringBuilder text = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            text.append((char) ('a' + i % 26));
        }
        return text.toString();
    }
}
