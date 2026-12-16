package sqlancer.sqlite3.oracle.FRT.PST_F;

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
import java.util.ArrayList;
import java.util.List;

/** C8：C7 判出背离的案例落盘成可回放的最小档案。 */
public final class SQLite3_PST_F_Archive {

    private static final Path DIR = Paths.get(System.getProperty("pst.c8.dir", "pst-latest-bugs/sqlite3/c8"));
    private static final String STAMP = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
    private static final int MAX_ROWS = 200;
    /** VACUUM INTO 重试次数：主连接在写事务里时拿不到读锁，等一会儿再试。 */
    private static final int SNAP_RETRY = Integer.getInteger("pstSnapRetry", 3);
    private static long seq;

    private SQLite3_PST_F_Archive() {
    }

    public static synchronized void save(SQLConnection connection, String func, String baseSql,
            SQLite3_PST_F_Judge.Obs base, String mutSql, SQLite3_PST_F_Judge.Obs mut) {
        save(connection, func, baseSql, base, mutSql, mut, "VALUE");
    }

    /** reason: VALUE（值/错背离）或 PERF（性能疑似），便于在产物里区分两类。 */
    public static synchronized void save(SQLConnection connection, String func, String baseSql,
            SQLite3_PST_F_Judge.Obs base, String mutSql, SQLite3_PST_F_Judge.Obs mut, String reason) {
        save(connection, func, baseSql, base, mutSql, mut, reason, null);
    }

    /** 普通归档：变体只观测一次，第二观测传 null 即可。 */
    public static synchronized void save(SQLConnection connection, String func, String baseSql,
            SQLite3_PST_F_Judge.Obs base, String mutSql, SQLite3_PST_F_Judge.Obs mut, String reason, String rule) {
        save(connection, func, baseSql, base, mutSql, mut, reason, rule, null);
    }

    /**
     * 变体侧的第二观测：3.5 的 Alg 3 要求放大语句两遍复跑一致才归档，
     * 第二份观测随档案落盘，复核时能直接看出两次是不是同一个结果。
     */
    /** rule 为 C6 形态名（C5 变异由 ruleOf 自行反查）。 */
    public static synchronized void save(SQLConnection connection, String func, String baseSql,
            SQLite3_PST_F_Judge.Obs base, String mutSql, SQLite3_PST_F_Judge.Obs mut, String reason, String rule,
            SQLite3_PST_F_Judge.Obs mutAgain) {
        try {
            Files.createDirectories(DIR);
            String stem = STAMP + "-" + (++seq) + "-" + func;
            String file = stem + ".txt";
            String database = stem + ".sqlite";
            StringBuilder text = new StringBuilder();
            dumpLoss = false;
            text.append("FUNC=").append(func).append('\n');
            text.append("REASON=").append(reason).append('\n');
            text.append("TYPE=").append(base.error == null && mut.error == null ? "VALUE_DIFFERS"
                    : base.error != null && mut.error != null ? "ERROR_MESSAGE_DIFFERS" : "ONE_SIDE_ERRORS").append('\n');
            String ruleText = rule == null ? SQLite3_PST_F_Mutants.ruleOf(mutSql)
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
                text.append("DB version=").append(cell(statement, "SELECT sqlite_version()")).append('\n');
                text.append("DB encoding=").append(cell(statement, "PRAGMA encoding")).append('\n');
                String[] snapshot = snapshot(statement, database);
                // 内存库/快照失败都意味着"这份档案没有库副本"，必须在 REPRO 里说清楚，
                // 否则复核时跑出 no such table 会被当成"无差异"
                boolean noCopy = snapshot[0].isEmpty() || "NO-DB-PATH".equals(snapshot[0]);
                if (!noCopy) {
                    text.append("DB file=").append(snapshot[0]).append('\n');
                }
                int temps = dump(text, statement, "sqlite_temp_master", "temp.");
                text.append("DB temp objects=").append(temps).append('\n');
                // 可回放性必须是**实测**的，不能按"SQL 里出现 vtN 就不可复现"来猜：
                // 实测 10/10 标了 VTABLE 的归档在副本上都能跑通、且与归档记录一致
                // （虚表的数据在副本里，影子表 vt0_content/vt0_segdir 都在）。
                Path copyPath = Paths.get(snapshot[0]);
                if (!copyPath.isAbsolute()) {
                    copyPath = DIR.resolve(snapshot[0]).toAbsolutePath();   // snapshot[0] 只给文件名
                }
                String replayTag = noCopy ? "" : replayTag(copyPath, baseSql, mutSql, base, mut);
                String reproTag = repro(temps, snapshot[1]);
                text.append("REPRO=").append(noCopy ? "NO-DB-COPY+" + reproTag : reproTag
                        + (replayTag.isEmpty() ? "" : "+" + replayTag)
                        + (dumpLoss ? "+DUMP-LOSS" : "")).append('\n');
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

    /**
     * 回放契约：VACUUM INTO 只拷 main，temp 对象不在副本里。所以快照时顺手把 temp 对象
     * 连数据一起搬进副本（改副本是安全的，没动跑用例那个连接）。搬成功的副本自己就能回放；
     * 搬不动的（虚表要模块）在 REPRO 里显式标明，免得复核的人跑出 "no such table" 后
     * 把真缺陷当成"无差异"。
     *
     * @param inlined snapshot 里搬进副本的 temp 对象个数，形如 "inlined=2"；空串表示没快照成功
     */
    private static String repro(int temps, String inlined) {
        int moved = 0;
        if (inlined.startsWith("inlined=")) {
            try {
                moved = Integer.parseInt(inlined.substring("inlined=".length()));
            } catch (NumberFormatException ignored) {
                moved = 0;
            }
        }
        if (temps == 0) {
            return "PLAIN";
        }
        return moved >= temps ? "TEMP(inlined:self-contained)" : "TEMP(replay:apply-DDL " + moved + "/" + temps + ")";
    }

    /**
     * 在副本上真跑一遍 base/mut，比对是否与归档时的观测一致。标签的含义是"我验过了"，
     * 不是"我猜它应该能跑"。
     * <ul>
     * <li>{@code REPLAY(verified)}：两侧都与归档一致，这份档案可以拿去复核；</li>
     * <li>{@code REPLAY(differs)}：副本上的结果/错误与归档不一致，说明副本缺东西（
     * 例如依赖模块没加载），复核时别把"跑出来不一样"当成缺陷；</li>
     * <li>{@code REPLAY(no-module X)}：副本上直接缺表/缺函数，明确标注缺什么。</li>
     * </ul>
     */
    private static String replayTag(Path copy, String baseSql, String mutSql, SQLite3_PST_F_Judge.Obs base,
            SQLite3_PST_F_Judge.Obs mut) {
        if (!Files.exists(copy)) {
            return "REPLAY(no-copy)";
        }
        try (java.sql.Connection c = java.sql.DriverManager.getConnection("jdbc:sqlite:" + copy);
                Statement st = c.createStatement()) {
            SQLite3_PST_F_Judge.silent = true;   // 复核不计入跑用例的统计
            SQLite3_PST_F_Judge.Obs rb = SQLite3_PST_F_Judge.run(st, baseSql);
            SQLite3_PST_F_Judge.Obs rm = SQLite3_PST_F_Judge.run(st, mutSql);
            SQLite3_PST_F_Judge.silent = false;
            for (SQLite3_PST_F_Judge.Obs o : new SQLite3_PST_F_Judge.Obs[] { rb, rm }) {
                if (o.error != null && o.error.contains("no such")) {
                    return "REPLAY(no-module " + o.error.replaceAll("\\s+", " ") + ")";
                }
            }
            boolean ok = SQLite3_PST_F_Judge.sameOutcome(rb, base) && SQLite3_PST_F_Judge.sameOutcome(rm, mut);
            return ok ? "REPLAY(verified)" : "REPLAY(differs)";
        } catch (Throwable e) {
            return "REPLAY(error " + String.valueOf(e.getMessage()).replaceAll("\\s+", " ") + ")";
        }
    }

    /** 快照失败计数：以前这里把异常吞掉，结果跑了 30 分钟后所有归档都没有库副本，谁都不知道。 */
    public static long snapshotFail;

    /** 本次归档里 DDL/ROW 导出有没有失败过；失败过就在 REPRO 上加 {@code +DUMP-LOSS}。 */
    private static boolean dumpLoss;
    private static long dumpFailLog;

    /** 独立连接导出主库：在跑用例的连接上做全库备份会污染其临时文件状态。 */
    private static String[] snapshot(Statement statement, String database) {
        String path = cell(statement, "SELECT file FROM pragma_database_list WHERE name='main'");
        if (path.isEmpty()) {
            return new String[] { "NO-DB-PATH", "" };   // 内存库：副本本来就不存在，显式说明
        }
        Path target = DIR.resolve(database).toAbsolutePath();
        String url = "jdbc:sqlite:" + path;
        Throwable last = null;
        // 主连接可能在写事务里：VACUUM INTO 拿不到读锁就等一会儿重试，别直接放弃
        for (int attempt = 0; attempt < SNAP_RETRY; attempt++) {
            try (java.sql.Connection copy = java.sql.DriverManager.getConnection(url);
                    Statement st = copy.createStatement()) {
                st.execute("PRAGMA busy_timeout=2000");
                st.execute("VACUUM INTO '" + target.toString().replace("'", "''") + "'");
                last = null;
                break;
            } catch (Throwable e) {
                last = e;
                try {
                    Thread.sleep(150L * (attempt + 1));
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        if (last != null) {
            snapshotFail++;
            if (snapshotFail <= 5) {
                System.err.println("PST_SNAPSHOT_FAIL " + last);
            }
            return new String[] { "", "" };
        }
        // 第二步：把 temp 对象搬进副本。temp 表要连数据一起搬，否则回放出来是空表（同样会抹平差异）
        int moved = 0;
        try (java.sql.Connection copy = java.sql.DriverManager.getConnection("jdbc:sqlite:" + target);
                Statement st = copy.createStatement()) {
            moved = inlineTemp(statement, st);
        } catch (Throwable ignored) {
            moved = 0;
        }
        return new String[] { database, "inlined=" + moved };
    }

    /** 按 table → index → view 的顺序把 temp 对象重建进副本（view 依赖表，索引依赖表）。 */
    private static int inlineTemp(Statement live, Statement copy) {
        List<String[]> objects = new ArrayList<>();
        try (ResultSet rs = live.executeQuery("SELECT type, name, sql FROM sqlite_temp_master"
                + " WHERE sql IS NOT NULL AND type IN ('table','view','index')"
                + " ORDER BY CASE type WHEN 'table' THEN 0 WHEN 'index' THEN 1 ELSE 2 END")) {
            while (rs.next()) {
                String name = rs.getString(2);
                if (name == null || name.startsWith("sqlite_")) {
                    continue;
                }
                objects.add(new String[] { rs.getString(1), name, rs.getString(3) });
            }
        } catch (Throwable e) {
            return 0;
        }
        int moved = 0;
        for (String[] o : objects) {
            try {
                copy.execute(o[2]);
                if ("table".equals(o[0])) {
                    copyRows(live, copy, o[1]);
                }
                moved++;
            } catch (Throwable ignored) {
                // 单个对象建不出来（虚表要模块）不影响其它对象，交给 REPRO 标明
            }
        }
        return moved;
    }

    private static void copyRows(Statement live, Statement copy, String name) throws java.sql.SQLException {
        StringBuilder columns = new StringBuilder();
        try (ResultSet info = live.executeQuery("PRAGMA temp.table_info(" + name + ")")) {
            while (info.next()) {
                if (columns.length() > 0) {
                    columns.append(',');
                }
                columns.append("quote(\"").append(info.getString(2)).append("\")");
            }
        }
        if (columns.length() == 0) {
            return;
        }
        try (ResultSet values = live.executeQuery("SELECT " + columns + " FROM temp." + name)) {
            int width = values.getMetaData().getColumnCount();
            while (values.next()) {
                StringBuilder insert = new StringBuilder("INSERT INTO ").append(name).append(" VALUES (");
                for (int i = 1; i <= width; i++) {
                    if (i > 1) {
                        insert.append(',');
                    }
                    insert.append(values.getString(i));
                }
                insert.append(')');
                copy.execute(insert.toString());
            }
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

    /** @return 该 schema 下导出的对象个数（temp 对象为 0 说明副本自带全部对象，回放无需重建）。 */
    private static int dump(StringBuilder text, Statement statement, String schema, String prefix) {
        int count = 0;
        try (ResultSet tables = statement.executeQuery(
                "SELECT type, name, sql FROM " + schema
                        + " WHERE type IN ('table','view','index') AND sql IS NOT NULL ORDER BY type DESC")) {
            while (tables.next()) {
                String type = tables.getString(1);
                String name = tables.getString(2);
                if (name.startsWith("sqlite_")) {
                    continue;
                }
                count++;
                text.append("DDL ").append(name).append(" : ").append(esc(tables.getString(3))).append('\n');
                if ("table".equals(type)) {
                    rows(text, statement, name, prefix);
                }
            }
        } catch (Throwable t) {
            dumpLoss = true;   // 导出失败 = 档案缺 DDL/ROW，必须在 REPRO 里说出来
            if (dumpFailLog++ < 3) {
                System.err.println("PST_DUMP_FAIL schema=" + schema + " " + t);
            }
        }
        return count;
    }

    private static void rows(StringBuilder text, Statement statement, String name, String prefix) {
        try {
            StringBuilder columns = new StringBuilder();
            try (ResultSet info = statement.executeQuery("PRAGMA " + prefix + "table_info(" + name + ")")) {
                while (info.next()) {
                    if (columns.length() > 0) {
                        columns.append(',');
                    }
                    columns.append("quote(\"").append(info.getString(2)).append("\")");
                }
            }
            if (columns.length() == 0) {
                return;
            }
            try (ResultSet values = statement.executeQuery(
                    "SELECT " + columns + " FROM " + prefix + name + " LIMIT " + MAX_ROWS)) {
                int width = values.getMetaData().getColumnCount();
                while (values.next()) {
                    StringBuilder row = new StringBuilder("ROW ").append(name).append('(');
                    for (int i = 1; i <= width; i++) {
                        if (i > 1) {
                            row.append(',');
                        }
                        row.append(values.getString(i));
                    }
                    text.append(esc(row.toString())).append('\n');
                }
            }
        } catch (Throwable t) {
            dumpLoss = true;
            if (dumpFailLog++ < 3) {
                System.err.println("PST_DUMP_FAIL rows=" + name + " " + t);
            }
        }
    }
}
