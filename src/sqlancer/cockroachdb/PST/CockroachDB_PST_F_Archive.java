package sqlancer.cockroachdb.PST;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import sqlancer.SQLConnection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/** C8：C7 判出背离的案例落盘成可回放的最小档案。 */
public final class CockroachDB_PST_F_Archive {

    private static final Path DIR = Paths.get(System.getProperty("pst.c8.dir", "pst-latest-bugs/crdb/c8"));
    private static final String STAMP = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
    private static final int MAX_ROWS = 200;
    /** VACUUM INTO 重试次数：主连接在写事务里时拿不到读锁，等一会儿再试。 */
    private static long seq;

    private CockroachDB_PST_F_Archive() {
    }

    public static synchronized void save(SQLConnection connection, String func, String baseSql,
            CockroachDB_PST_F_Judge.Obs base, String mutSql, CockroachDB_PST_F_Judge.Obs mut) {
        save(connection, func, baseSql, base, mutSql, mut, "VALUE");
    }

    /** reason: VALUE（值/错背离）或 PERF（性能疑似），便于在产物里区分两类。 */
    public static synchronized void save(SQLConnection connection, String func, String baseSql,
            CockroachDB_PST_F_Judge.Obs base, String mutSql, CockroachDB_PST_F_Judge.Obs mut, String reason) {
        save(connection, func, baseSql, base, mutSql, mut, reason, null);
    }

    /** 普通归档：变体只观测一次，第二观测传 null 即可。 */
    public static synchronized void save(SQLConnection connection, String func, String baseSql,
            CockroachDB_PST_F_Judge.Obs base, String mutSql, CockroachDB_PST_F_Judge.Obs mut, String reason, String rule) {
        save(connection, func, baseSql, base, mutSql, mut, reason, rule, null);
    }

    /**
     * 变体侧的第二观测：3.5 的 Alg 3 要求放大语句两遍复跑一致才归档，
     * 第二份观测随档案落盘，复核时能直接看出两次是不是同一个结果。
     */
    /** rule 为 C6 形态名（C5 变异由 ruleOf 自行反查）。 */
    public static synchronized void save(SQLConnection connection, String func, String baseSql,
            CockroachDB_PST_F_Judge.Obs base, String mutSql, CockroachDB_PST_F_Judge.Obs mut, String reason, String rule,
            CockroachDB_PST_F_Judge.Obs mutAgain) {
        try {
            // 变异本身制造的错误不是数据库缺陷：CRDB 的类型比 MySQL 严，CASE 包裹/C6 派生表会让
            // 原本能跑的 JOIN hint 失去可用计划，或让实参落到无法隐式转换的类型上。
            // 这些一律不落档案（只计入 oneSideErr），否则档案里一半是"我们自己写坏了的 SQL"。
            String mutErr = mut.error == null ? "" : mut.error.toLowerCase(java.util.Locale.ROOT);
            for (String noise : new String[] { "conforming to the", "unknown signature", "ambiguous call",
                    "invalid cast", "cannot be cast", "is not a valid", "unsupported",
                    "no builtin aggregate", "no aggregate", "unknown column", "does not exist" }) {
                if (mutErr.contains(noise)) {
                    return;
                }
            }
            Files.createDirectories(DIR);
            String stem = STAMP + "-" + (++seq) + "-" + func;
            String file = stem + ".txt";
            StringBuilder text = new StringBuilder();
            dumpLoss = false;
            text.append("FUNC=").append(func).append('\n');
            text.append("REASON=").append(reason).append('\n');
            text.append("TYPE=").append(base.error == null && mut.error == null ? "VALUE_DIFFERS"
                    : base.error != null && mut.error != null ? "ERROR_MESSAGE_DIFFERS" : "ONE_SIDE_ERRORS").append('\n');
            String ruleText = rule == null ? CockroachDB_PST_F_Mutants.ruleOf(mutSql)
                    : "SPEC".equals(reason) ? "SPEC:" + rule : "C6:" + rule;
            text.append("RULE=").append(esc(ruleText)).append('\n');
            text.append("BASE=").append(esc(baseSql)).append('\n');
            text.append("MUT =").append(esc(mutSql)).append('\n');
            text.append("ERR base=").append(esc(base.error)).append('\n');
            text.append("ERR mut =").append(esc(mut.error)).append('\n');
            text.append("MS base=").append(base.ms).append(" mut=").append(mut.ms).append('\n');
            text.append("CUT base=").append(base.cut).append(" mut=").append(mut.cut).append('\n');
            text.append("RES base=").append(esc(String.valueOf(base.rows))).append('\n');
            text.append("RES mut =").append(esc(String.valueOf(mut.rows))).append('\n');
            if (mutAgain != null) {
                text.append("ERR mut2=").append(esc(mutAgain.error)).append('\n');
                text.append("MS mut2=").append(mutAgain.ms).append('\n');
                text.append("CUT mut2=").append(mutAgain.cut).append('\n');
                text.append("RES mut2=").append(esc(String.valueOf(mutAgain.rows))).append('\n');
            }
            try (Statement statement = connection.createStatement()) {
                text.append("DB version=").append(cell(statement, "SELECT VERSION()")).append('\n');
                text.append("DB charset=UTF8").append('\n');
                // MySQL 没有"拷库文件"这条路：直接把 DDL + 行数据内联进档案本身，
                // 复核者拿到 .txt 就能重建（REPRO 标 DUMP(inlined:self-contained)）。
                int objects = dumpAll(text, statement);
                text.append("DB objects=").append(objects).append('\n');
                text.append("REPRO=").append(objects == 0 ? "DUMP(empty)" : "DUMP(inlined:self-contained)")
                        .append(dumpLoss ? "+DUMP-LOSS" : "").append('\n');
            }
            Files.write(DIR.resolve(file), text.toString().getBytes(StandardCharsets.UTF_8));
            Files.write(DIR.resolve("index.tsv"),
                    (func + "\t" + ruleText + "\t" + file + "\n")
                            .getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (Throwable t) {
            if (t instanceof Error) {
                throw (Error) t;
            }
            // 归档失败必须可见：吞掉它等于"发现了却丢了"
            System.err.println("PST_ARCHIVE_FAIL " + t);
        }
    }

    /** 归档导出失败计数（MySQL 侧用内联 DUMP 代替 SQLite 的整库拷贝，对外仍报 snapFail）。 */
    public static long snapshotFail;

    /** 本次归档里 DDL/ROW 导出有没有失败过；失败过就在 REPRO 上加 {@code +DUMP-LOSS}。 */
    private static boolean dumpLoss;
    private static long dumpFailLog;

    /** 二进制列：blob 家族、binary/varbinary、bit 都按 {@code X'..'} 导出。 */
    private static boolean isBinary(String type) {
        String t = type == null ? "" : type.toLowerCase(java.util.Locale.ROOT);
        return t.contains("blob") || t.contains("binary") || "bit".equals(t);
    }

    /**
     * MySQL 的逻辑导出：把当前库里所有基表（不含视图、不含系统库）的 DDL 与行数据内联进档案。
     * 这替代了 SQLite 的"拷 .sqlite 文件"：MySQL 的库不是一个文件，KV/存储层不可拷，
     * 只能逻辑导出，且必须是**内联**的——外部副本文件一旦丢失，档案就不可回放。
     */

    private static int dumpAll(StringBuilder text, Statement statement) {
        int count = 0;
        try {
            // 先把表名读完再逐表导出：同一个 Statement 上继续发查询会关掉正在遍历的 ResultSet
            // （实测报 Operation not allowed after ResultSet closed，档案直接降级成 DUMP-LOSS）
            java.util.List<String> tables = new java.util.ArrayList<>();
            try (ResultSet names = statement.executeQuery(
                    "SELECT table_name FROM information_schema.tables WHERE table_schema=current_schema()"
                            + " AND table_type='BASE TABLE' ORDER BY table_name")) {
                while (names.next()) {
                    tables.add(names.getString(1));
                }
            }
            for (String name : tables) {
                count++;
                String ddl = dedupeCollate(cellAt(statement, "SHOW CREATE TABLE \"" + name + "\"", 2));
                text.append("DDL ").append(name).append(" : ").append(esc(ddl)).append('\n');
                rowsMySql(text, statement.getConnection(), name);
            }
        } catch (Throwable t) {
            dumpLoss = true;   // 导出失败 = 档案缺 DDL/ROW，必须在 REPRO 里说出来
            snapshotFail++;
            if (dumpFailLog++ < 3) {
                System.err.println("PST_DUMP_FAIL " + t);
            }
        }
        return count;
    }

    /**
     * 以 INSERT 形式把表的行导出。CRDB 没有 MySQL 的 {@code quote()} 和 {@code X'HEX'}，
     * 这里改为在客户端拼字面量：文本按 {@code ''} 双写转义，BYTES 走 {@code '\xHEX'::BYTES}，
     * NULL 显式写 NULL——不靠服务端函数，回放时不用再猜方言。
     */
    private static void rowsMySql(StringBuilder text, java.sql.Connection connection, String name) {
        try (Statement statement = connection.createStatement()) {
            StringBuilder columns = new StringBuilder();
            java.util.List<String> types = new java.util.ArrayList<>();
            java.util.List<String> names = new java.util.ArrayList<>();
            try (ResultSet info = statement.executeQuery(
                    "SELECT column_name, data_type FROM information_schema.columns"
                            + " WHERE table_schema=current_schema() AND table_name='" + name.replace("'", "''")
                            + "' ORDER BY ordinal_position")) {
                while (info.next()) {
                    String column = info.getString(1);
                    names.add(column);
                    types.add(info.getString(2));
                    if (columns.length() > 0) {
                        columns.append(',');
                    }
                    columns.append('"').append(column.replace("\"", "\"\"")).append('"');
                }
            }
            if (columns.length() == 0) {
                return;
            }
            try (ResultSet values = statement.executeQuery(
                    "SELECT " + columns + " FROM \"" + name + "\" LIMIT " + MAX_ROWS)) {
                StringBuilder rows = new StringBuilder();
                while (values.next()) {
                    StringBuilder row = new StringBuilder("(");
                    for (int i = 0; i < names.size(); i++) {
                        if (i > 0) {
                            row.append(',');
                        }
                        row.append(literal(values, i + 1, types.get(i)));
                    }
                    row.append(')');
                    if (rows.length() > 0) {
                        rows.append(',');
                    }
                    rows.append(row);
                }
                if (rows.length() > 0) {
                    text.append("ROW ").append(name).append(" : INSERT INTO \"").append(name).append("\" (")
                            .append(columns).append(") VALUES ").append(esc(rows.toString())).append('\n');
                }
            }
        } catch (Throwable t) {
            dumpLoss = true;
            if (dumpFailLog++ < 3) {
                System.err.println("PST_DUMP_FAIL rows " + name + " " + t);
            }
        }
    }

    /** 一个值的 SQL 字面量。二进制列整列按十六进制写，避免 0x00 把整行截断。 */
    private static String literal(ResultSet values, int index, String type) throws java.sql.SQLException {
        if (isBinary(type)) {
            byte[] bytes = values.getBytes(index);
            return bytes == null ? "NULL" : "'\\x" + hex(bytes) + "'::BYTES";
        }
        String value = values.getString(index);
        if (value == null) {
            return "NULL";
        }
        return "'" + value.replace("'", "''") + "'";
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    /** CRDB 的 SHOW CREATE TABLE 会把 DEFAULT 表达式的排序规则在列尾再写一遍
     *  （`c0 STRING COLLATE en NULL DEFAULT '':::STRING COLLATE en`），重放时报
     *  multiple COLLATE declarations；同一定义段里只保留第一次 COLLATE。 */
    private static String dedupeCollate(String ddl) {
        if (ddl == null) {
            return null;
        }
        String[] parts = ddl.split(",", -1);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("COLLATE \\w+").matcher(part);
            StringBuilder kept = new StringBuilder();
            boolean first = true;
            while (m.find()) {
                m.appendReplacement(kept, first ? m.group() : "");
                first = false;
            }
            m.appendTail(kept);
            if (i > 0) {
                out.append(',');
            }
            out.append(kept);
        }
        return out.toString();
    }

    /** 取第 n 列（1 起算）；SHOW CREATE TABLE 的语句在第二列。 */
    private static String cellAt(Statement statement, String sql, int column) {
        try (ResultSet result = statement.executeQuery(sql)) {
            return result.next() ? result.getString(column) : "";
        } catch (Throwable e) {
            return "";
        }
    }

    /** 换行 / 回车 / 反斜杠转义，保证每类信息占一行，回放时还原。 */
    private static String esc(String value) {
        return value == null ? ""
                : value.replace("\\", "\\\\").replace("\r", "\\r").replace("\n", "\\n");
    }

    private static String cell(Statement statement, String sql) {
        try (ResultSet result = statement.executeQuery(sql)) {
            return result.next() ? result.getString(1) : "";
        } catch (Throwable e) {
            return "";
        }
    }

}
