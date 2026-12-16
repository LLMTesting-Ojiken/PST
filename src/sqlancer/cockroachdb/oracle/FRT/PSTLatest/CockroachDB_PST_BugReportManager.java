package sqlancer.cockroachdb.oracle.FRT.PSTLatest;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.lang.reflect.Field;
import java.sql.SQLException;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * 📁 PST 全局单例 Bug 报告与批次归档管理器 (CockroachDB 适配版 - 包含 Database 识别与导出增强)
 */
public class CockroachDB_PST_BugReportManager {

    private static String globalBatchDir = null;
    private static File globalSummaryTxtFile = null;
    private static final Map<String, Integer> archivedExceptionSignatures = new ConcurrentHashMap<>();
    private static final int MAX_ARCHIVES_PER_EXCEPTION_SIGNATURE = Math.max(1,
            Integer.getInteger("pst.cockroachdb.maxArchivesPerExceptionSignature", 3));

    private final sqlancer.cockroachdb.CockroachDBProvider.CockroachDBGlobalState state;

    public CockroachDB_PST_BugReportManager(sqlancer.cockroachdb.CockroachDBProvider.CockroachDBGlobalState state) {
        this.state = state;
        initGlobalBatchDirIfNeeded();
    }

    private final SimpleDateFormat dateFormat = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
    private final SimpleDateFormat fileTimestampFormat = new SimpleDateFormat("HHmmss_SSS");

    public CockroachDB_PST_BugReportManager() {
        this.state = null;
        initGlobalBatchDirIfNeeded();
    }

    private static synchronized void initGlobalBatchDirIfNeeded() {
        if (globalBatchDir == null) {
            String batchTimestamp = new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss").format(new Date());
            globalBatchDir = "pst_cockroachdb_bug" + File.separator + batchTimestamp;
            File dir = new File(globalBatchDir);
            if (!dir.exists()) {
                dir.mkdirs();
            }
            globalSummaryTxtFile = new File(globalBatchDir, "bug_statements.txt");
        }
    }

    /* ================= 📦 演化链 Stage 数据结构定义 ================= */
    public static class StageResult {
        public final String stageName;
        public final String sql;
        public final Object resultObj;
        public final long durationMs;

        public StageResult(String stageName, String sql, Object resultObj, long durationMs) {
            this.stageName = stageName;
            this.sql = sql;
            this.resultObj = resultObj;
            this.durationMs = durationMs;
        }

        public StageResult(String stageName, String sql, Object resultObj) {
            this(stageName, sql, resultObj, 0);
        }
    }

    /* ================= 🚀 Bug 导出核心 API ================= */

    /**
     * 主接口：输出完整演化链 (Lineage Trace) 报告（含 Database 序号提取）
     */
    public synchronized String saveBugArtifact(
            Function<String, Object> execFunction,
            List<StageResult> lineageTrace,
            String tag
    ) {
        initGlobalBatchDirIfNeeded();

        String exceptionSignature = exceptionSignature(lineageTrace);
        if (exceptionSignature != null) {
            int archived = archivedExceptionSignatures.getOrDefault(exceptionSignature, 0);
            if (archived >= MAX_ARCHIVES_PER_EXCEPTION_SIGNATURE) {
                return null;
            }
            archivedExceptionSignatures.put(exceptionSignature, archived + 1);
        }

        String uniqueId = UUID.randomUUID().toString().substring(0, 8);
        String timeSuffix = fileTimestampFormat.format(new Date());
        String scriptFileName = String.format("pst_bug_%s_%s.sql", timeSuffix, uniqueId);
        String scriptFilePath = globalBatchDir + File.separator + scriptFileName;

        // 获取当前连接的 Database 名称（如 database0 / database1 等）
        String currentDbName = fetchCurrentDatabaseName(execFunction);

        // Always retain the trace even if the schema/data snapshot fails.
        Exception snapshotFailure = null;
        // A. 导出目标数据库 Schema/数据复现脚本文件
        try {
            if (execFunction != null) {
                exportDatabaseReproducerScript(execFunction, scriptFilePath, lineageTrace, currentDbName);
            }
        } catch (Exception e) {
            snapshotFailure = e;
            // A partial SQL file must not appear to be a complete reproducer.
            File partial = new File(scriptFilePath);
            if (partial.exists()) {
                try {
                    java.nio.file.Files.move(partial.toPath(), new File(scriptFilePath + ".incomplete").toPath(),
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException moveError) { e.addSuppressed(moveError); }
            }
        }

        // B. 将整条 Lineage Trace 追加格式化到 bug_statements.txt 中
        try (PrintWriter out = new PrintWriter(new FileWriter(globalSummaryTxtFile, true))) {
            out.println("================================================================================");
            out.println("🕒 Timestamp   : " + dateFormat.format(new Date()));
            out.println("🗄️ Database    : " + currentDbName);
            out.println("🏷️ Bug Tag     : " + tag);
            out.println("💾 Dump Script : " + (snapshotFailure == null ? scriptFileName : scriptFileName + ".incomplete"));
            out.println("Snapshot status: " + (snapshotFailure == null ? "COMPLETE" : "FAILED - trace retained"));
            if (snapshotFailure != null) {
                out.println("[Snapshot failure with causes]:");
                snapshotFailure.printStackTrace(out);
            }
            out.println("--------------------------------------------------------------------------------");
            out.println("🧬 MUTATION LINEAGE TRACE:");
            out.println();

            if (lineageTrace != null && !lineageTrace.isEmpty()) {
                for (int idx = 0; idx < lineageTrace.size(); idx++) {
                    StageResult sr = lineageTrace.get(idx);
                    boolean hasEx = hasException(sr.resultObj);
                    String statusHeader = hasEx ? "❌ [EXCEPTION]" : "✅ [SUCCESS]";

                    out.printf("--- [Step %d] %s  %s  (Time: %d ms) ---\n", idx, sr.stageName, statusHeader, sr.durationMs);
                    out.println("[SQL]:");
                    out.println(sr.sql != null ? sr.sql.trim() : "<NULL>");
                    out.println("➡️ [Result]:");
                    out.println(formatMutatedResult(sr.resultObj));
                    out.println();
                }
            } else {
                out.println("⚠️ Warning: No Stage Lineage trace recorded.");
            }

            out.println("================================================================================");
            out.println();
        } catch (IOException e) {
            throw new IllegalStateException("Trace archive failed", e);
        }

        if (snapshotFailure != null) {
            throw new IllegalStateException("Snapshot failed; query trace saved to " + globalSummaryTxtFile,
                    snapshotFailure);
        }
        return scriptFileName;
    }

    /**
     * 兼容重载接口（单比对 API）
     */
    public synchronized String saveBugArtifact(
            Function<String, Object> execFunction,
            String baselineSQL,
            Object baselineResult,
            String mutatedSQL,
            Object mutatedResult,
            String tag
    ) {
        List<StageResult> trace = Arrays.asList(
                new StageResult("Stage 0 (Baseline)", baselineSQL, baselineResult),
                new StageResult("Mutated (Final)", mutatedSQL, mutatedResult)
        );
        return saveBugArtifact(execFunction, trace, tag);
    }

    /* ================= 🛠️ 辅助方法 ================= */

    /**
     * 执行 SELECT current_database(); 获取数据库名称
     */
    private String fetchCurrentDatabaseName(Function<String, Object> execFunction) {
        if (execFunction == null) {
            return "UNKNOWN_DB";
        }

        try {
            Object res = execFunction.apply("SELECT current_database();");
            if (res == null) {
                return "UNKNOWN_DB";
            }

            Class<?> clazz = res.getClass();
            Field columnsField = clazz.getDeclaredField("columns");
            columnsField.setAccessible(true);
            Object columnsObj = columnsField.get(res);

            if (columnsObj instanceof List) {
                List<?> rows = (List<?>) columnsObj;
                if (!rows.isEmpty()) {
                    Object firstRow = rows.get(0);
                    if (firstRow instanceof List) {
                        List<?> rowList = (List<?>) firstRow;
                        if (!rowList.isEmpty()) {
                            return String.valueOf(rowList.get(0));
                        }
                    } else if (firstRow != null) {
                        String str = firstRow.toString().replaceAll("\\[|\\]", "").trim();
                        if (!str.isEmpty()) {
                            return str;
                        }
                    }
                }
            }
            return res.toString();
        } catch (Exception e) {
            return "UNKNOWN_DB";
        }
    }

    private void exportDatabaseReproducerScript(
            Function<String, Object> execFunction,
            String scriptFilePath,
            List<StageResult> lineageTrace,
            String currentDbName
    ) {
        try (PrintWriter scriptOut = new PrintWriter(new FileWriter(scriptFilePath))) {
            scriptOut.println("-- PST Automated Reproducer Script (CockroachDB)");
            scriptOut.println("-- Generated at: " + dateFormat.format(new Date()));
            scriptOut.println("-- Target Database: " + currentDbName);
            scriptOut.println();
            scriptOut.println("-- Run in an empty scratch database using the same server/session settings.");
            scriptOut.println("SET standard_conforming_strings = on;");
            exportSnapshot(scriptOut);
            if (state != null) {
                scriptOut.println("-- Original session SET statements:");
                for (sqlancer.common.query.Query<?> q : state.getState().getStatements()) {
                    String text = q.getQueryString().trim();
                    if (text.toUpperCase(java.util.Locale.ROOT).startsWith("SET ")) scriptOut.println(text + (text.endsWith(";") ? "" : ";"));
                }
            }
            scriptOut.println();

            scriptOut.println("-- Step 1: SQL Lineage Trace Statements");
            if (lineageTrace != null) {
                for (StageResult sr : lineageTrace) {
                    if (sr.sql != null && !sr.sql.trim().isEmpty()) {
                        scriptOut.println("-- Stage: " + sr.stageName);
                        scriptOut.println(sr.sql.trim() + ";");
                        scriptOut.println();
                    }
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("SQL archive failed", e);
        }
    }

    private static String identifier(String s) { return "\"" + s.replace("\"", "\"\"") + "\""; }
    private static String literal(String s) { return s == null ? "NULL" : "'" + s.replace("'", "''") + "'"; }

    private void exportSnapshot(PrintWriter out) {
        if (state == null) throw new IllegalStateException("Global state required for snapshot");
        String context = "reading database schema";
        try {
            List<sqlancer.cockroachdb.CockroachDBSchema.CockroachDBTable> tables = state.getSchema().getDatabaseTables();
            for (sqlancer.cockroachdb.CockroachDBSchema.CockroachDBTable table : tables) {
                if (table.isView()) continue;
                context = "table DDL: " + table.getName();
                try (java.sql.Statement st = state.getConnection().createStatement();
                     java.sql.ResultSet rs = st.executeQuery("SHOW CREATE TABLE " + identifier(table.getName()))) {
                    if (!rs.next()) throw new SQLException("Missing table DDL");
                    out.println(rs.getString(2) + ";");
                }
            }
            for (sqlancer.cockroachdb.CockroachDBSchema.CockroachDBTable table : tables) {
                if (table.isView()) continue;
                context = "computed-column metadata: " + table.getName();
                java.util.Set<String> computed = new java.util.HashSet<>();
                try (java.sql.Statement st = state.getConnection().createStatement();
                     java.sql.ResultSet rs = st.executeQuery("SELECT column_name FROM information_schema.columns WHERE table_schema = current_schema() AND table_name = "
                             + literal(table.getName()) + " AND is_generated = 'ALWAYS'")) {
                    while (rs.next()) computed.add(rs.getString(1));
                }
                List<sqlancer.cockroachdb.CockroachDBSchema.CockroachDBColumn> columns = new java.util.ArrayList<>();
                List<String> names = new java.util.ArrayList<>();
                List<String> expressions = new java.util.ArrayList<>();
                for (sqlancer.cockroachdb.CockroachDBSchema.CockroachDBColumn col : table.getColumns()) {
                    if (computed.contains(col.getName())) continue;
                    columns.add(col); names.add(identifier(col.getName()));
                    expressions.add(col.getType().getPrimitiveDataType() == sqlancer.cockroachdb.CockroachDBSchema.CockroachDBDataType.BYTES
                            ? "encode(" + identifier(col.getName()) + ", 'hex')" : identifier(col.getName()) + "::STRING");
                }
                if (columns.isEmpty()) throw new SQLException("No insertable columns in " + table.getName());
                context = "row data: " + table.getName();
                try (java.sql.Statement st = state.getConnection().createStatement();
                     java.sql.ResultSet rs = st.executeQuery("SELECT " + String.join(", ", expressions) + " FROM " + identifier(table.getName()))) {
                    while (rs.next()) {
                        List<String> values = new java.util.ArrayList<>();
                        for (int i = 0; i < columns.size(); i++) {
                            String value = rs.getString(i + 1);
                            String type = columns.get(i).getType().toString();
                            if (columns.get(i).getType().getPrimitiveDataType() == sqlancer.cockroachdb.CockroachDBSchema.CockroachDBDataType.SERIAL) type = "INT8";
                            values.add(value == null ? "NULL" : columns.get(i).getType().getPrimitiveDataType() == sqlancer.cockroachdb.CockroachDBSchema.CockroachDBDataType.BYTES
                                    ? "decode(" + literal(value) + ", 'hex')" : literal(value) + "::" + type);
                        }
                        out.println("INSERT INTO " + identifier(table.getName()) + " (" + String.join(", ", names) + ") VALUES (" + String.join(", ", values) + ");");
                    }
                }
            }
            for (sqlancer.cockroachdb.CockroachDBSchema.CockroachDBTable table : tables) {
                if (!table.isView()) continue;
                context = "view DDL: " + table.getName();
                try (java.sql.Statement st = state.getConnection().createStatement();
                     java.sql.ResultSet rs = st.executeQuery("SHOW CREATE VIEW " + identifier(table.getName()))) {
                    if (!rs.next()) throw new SQLException("Missing view DDL");
                    out.println(rs.getString(2) + ";");
                }
            }
            if (out.checkError()) throw new IOException("Snapshot output failed");
        } catch (Exception ex) { throw new IllegalStateException("Snapshot incomplete at " + context, ex); }
    }

    private boolean hasException(Object resultObj) {
        if (resultObj == null) return false;
        try {
            Field exField = resultObj.getClass().getDeclaredField("ex");
            exField.setAccessible(true);
            return exField.get(resultObj) != null;
        } catch (Exception ignored) {
            return false;
        }
    }

    /**
     * Collapses repeated instances of the same database exception without suppressing detection,
     * rechecking, counters, or the first few independently reproducible SQL snapshots.
     */
    private String exceptionSignature(List<StageResult> lineageTrace) {
        if (lineageTrace == null || lineageTrace.isEmpty()) return null;
        Object result = lineageTrace.get(lineageTrace.size() - 1).resultObj;
        if (!hasException(result)) return null;
        try {
            Field exField = result.getClass().getDeclaredField("ex");
            exField.setAccessible(true);
            Object value = exField.get(result);
            if (!(value instanceof Throwable)) return normalizeExceptionText(String.valueOf(value));
            Throwable throwable = (Throwable) value;
            String sqlState = "unknown";
            Throwable cursor = throwable;
            while (cursor != null) {
                if (cursor instanceof SQLException && ((SQLException) cursor).getSQLState() != null) {
                    sqlState = ((SQLException) cursor).getSQLState();
                    break;
                }
                cursor = cursor.getCause();
            }
            return sqlState + ":" + normalizeExceptionText(throwable.getMessage());
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    static String normalizeExceptionText(String message) {
        if (message == null) return "<null>";
        String firstLine = message.split("\\R", 2)[0];
        return firstLine.toLowerCase(java.util.Locale.ROOT)
                .replaceAll("(?i)0x[0-9a-f]+", "<hex>")
                .replaceAll("\\b[0-9a-f]{8}-[0-9a-f-]{27,}\\b", "<uuid>")
                .replaceAll("\\b\\d+(?:\\.\\d+)?(?:ms|s|µs|ns)?\\b", "<n>")
                .replaceAll("\\s+", " ").trim();
    }

    private String formatMutatedResult(Object resultObj) {
        if (resultObj == null) {
            return "null (Execution failed or returned nothing)";
        }

        try {
            Class<?> clazz = resultObj.getClass();

            try {
                Field exField = clazz.getDeclaredField("ex");
                exField.setAccessible(true);
                Object ex = exField.get(resultObj);
                if (ex != null) {
                    if (ex instanceof Throwable) {
                        Throwable t = (Throwable) ex;
                        StringBuilder sb = new StringBuilder();
                        sb.append("[Exception Thrown]: ").append(t.getClass().getName()).append(": ").append(t.getMessage()).append("\n");

                        if (t instanceof SQLException) {
                            SQLException sqle = (SQLException) t;
                            sb.append(" └─ [CockroachDB ErrorCode]: ").append(sqle.getErrorCode()).append("\n");
                            sb.append(" └─ [SQLState]: ").append(sqle.getSQLState()).append("\n");
                        }

                        Throwable cause = t.getCause();
                        while (cause != null) {
                            sb.append(" └─ [Caused By]: ").append(cause.getClass().getName()).append(": ").append(cause.getMessage()).append("\n");
                            if (cause instanceof SQLException) {
                                SQLException sqle = (SQLException) cause;
                                sb.append("     └─ [CockroachDB ErrorCode]: ").append(sqle.getErrorCode()).append("\n");
                                sb.append("     └─ [SQLState]: ").append(sqle.getSQLState()).append("\n");
                            }
                            cause = cause.getCause();
                        }

                        StackTraceElement[] trace = t.getStackTrace();
                        if (trace != null && trace.length > 0) {
                            sb.append(" [Trace Top]:\n");
                            for (int i = 0; i < Math.min(3, trace.length); i++) {
                                sb.append("     at ").append(trace[i].toString()).append("\n");
                            }
                        }
                        return sb.toString().trim();
                    }
                    return "[Exception Thrown]: " + ex.toString();
                }
            } catch (Exception ignored) {
            }

            try {
                Field columnsField = clazz.getDeclaredField("columns");
                columnsField.setAccessible(true);
                Object columns = columnsField.get(resultObj);
                if (columns != null) {
                    return "Rows / Columns Data: " + columns.toString();
                }
            } catch (Exception ignored) {
            }

            return resultObj.toString();
        } catch (Exception e) {
            return "Failed to parse result object: " + e.getMessage();
        }
    }
}
