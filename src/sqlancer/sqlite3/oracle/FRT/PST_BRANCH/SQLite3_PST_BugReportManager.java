
package sqlancer.sqlite3.oracle.FRT.PST_BRANCH;

import sqlancer.SQLConnection;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class SQLite3_PST_BugReportManager {

    public void appendTransformationPlan(Path report,SQLite3_PST_TransformationPlan plan,
            java.util.Map<String,String> placeholders,java.util.Map<String,Long> effective,
            java.util.Map<String,Long> rejected) throws IOException {
        String text="\nPATENT TRANSFORMATION PLAN\n"+plan
                +"\nParameter placeholder mapping: "+placeholders
                +"\nEffective coverage snapshot: "+effective
                +"\nRejected-state snapshot: "+rejected
                +"\nDerived SQL:\n"+plan.derivedSQL+"\n";
        Files.write(report,text.getBytes(StandardCharsets.UTF_8),StandardOpenOption.APPEND);
    }

    public void appendSemanticContext(Path report, SQLite3_PST_MutatorEngine.SemanticPair pair) throws IOException {
        String text="\nSEMANTIC CONSTRUCTION\nRule: "+pair.rule.id+" / "+pair.rule.caseId
                +"\nCategory: "+pair.rule.category+"\nSource: "+pair.source
                +"\nExecution plan: "+pair.contractPlan
                +"\nProof obligation: "+pair.rule.proof+"\nRestriction: "+pair.rule.restriction
                +"\nOriginal seed (provenance only, not comparison baseline):\n"+pair.originalSQL+"\n";
        Files.write(report,text.getBytes(StandardCharsets.UTF_8),StandardOpenOption.APPEND);
    }

    public void appendParameterPlan(Path report,SQLite3_PST_MutatorEngine.ParameterPair pair) throws IOException {
        String text="\nPARAMETER PLAN\n"+pair+"\nOriginal seed (provenance only):\n"+pair.originalSQL+"\n";
        Files.write(report,text.getBytes(StandardCharsets.UTF_8),StandardOpenOption.APPEND);
        appendBatchSummary(report,text);
    }

    private final Path directory;
    private static final String BATCH_TIMESTAMP=java.time.LocalDateTime.now().format(
            java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss"));
    private static final java.util.Map<Path,Path> BATCH_DIRECTORIES=new java.util.HashMap<>();

    /** One directory per output root per JVM invocation, shared across all Oracle instances. */
    public static synchronized Path batchDirectory(Path root) throws IOException {
        Path normalized=root.toAbsolutePath().normalize();
        Path existing=BATCH_DIRECTORIES.get(normalized);
        if(existing!=null)return existing;
        Files.createDirectories(normalized);
        for(int suffix=0;;suffix++) {
            Path candidate=normalized.resolve(BATCH_TIMESTAMP+(suffix==0?"":"_"+suffix));
            try {
                Files.createDirectory(candidate);
                BATCH_DIRECTORIES.put(normalized,candidate);
                System.err.println("[SQLite PST] Batch directory: "+candidate);
                return candidate;
            } catch(java.nio.file.FileAlreadyExistsException collision) {
                // Another JVM started within the same second; never merge its batch.
            }
        }
    }

    public Path batchDirectory() throws IOException { return batchDirectory(directory); }

    public static synchronized void appendBatchSummary(Path report,String text) {
        try {
            Files.write(report.getParent().resolve("bug_statements.txt"),
                    ("\n========== "+report.getFileName()+" ==========\n"+text).getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE,StandardOpenOption.APPEND);
        } catch(IOException ex) {
            System.err.println("[SQLite PST] Cannot append batch summary: "+ex.getMessage());
        }
    }


    private static final Pattern DATABASE_ID =
            Pattern.compile(
                    "(?i)(?<![A-Za-z0-9_])"
                            + "(database[0-9]+)"
                            + "(?![A-Za-z0-9_])"
            );

    public SQLite3_PST_BugReportManager() {
        this(Paths.get("pst-latest-bugs", "sqlite3"));
    }

    public SQLite3_PST_BugReportManager(Path directory) {
        this.directory = directory;
    }

    public static final class ExecutionSnapshot {

        public final String sql;
        public final String exception;
        public final List<List<String>> rows;
        public final long elapsedMillis;

        public ExecutionSnapshot(
                String sql,
                List<List<String>> rows,
                String exception,
                long elapsedMillis) {

            this.sql = sql;
            this.rows = rows;
            this.exception = exception;
            this.elapsedMillis = elapsedMillis;
        }
    }

    public static final class MutationStep {

        public final String stage;
        public final String classification;
        public final ExecutionSnapshot execution;

        public MutationStep(
                String stage,
                String classification,
                ExecutionSnapshot execution) {

            this.stage = stage;
            this.classification = classification;
            this.execution = execution;
        }
    }

    /**
     * Extract a SQLancer database identifier, such as database17.
     *
     * This method does not generate database numbers.
     */
    private static String extractDatabaseId(String text) {

        if (text == null || text.trim().isEmpty()) {
            return null;
        }

        Matcher matcher = DATABASE_ID.matcher(text);

        if (!matcher.find()) {
            return null;
        }

        return matcher.group(1).toLowerCase(Locale.ROOT);
    }

    /**
     * Stable, filename-safe label for a database whose name or path carries no databaseN token
     * (custom --database-prefix, in-memory databases, temp files).  Returns null when nothing
     * usable is left.
     */
    private static String fallbackDatabaseId(String text) {

        if (text == null || text.trim().isEmpty()) {
            return null;
        }

        String value = text.trim();

        // "file:/path/db.sqlite?mode=ro" and plain paths both reduce to the last component.
        int slash = Math.max(value.lastIndexOf('/'), value.lastIndexOf('\\'));
        value = slash >= 0 ? value.substring(slash + 1) : value;

        int query = value.indexOf('?');
        if (query >= 0) {
            value = value.substring(0, query);
        }

        value = value.replaceFirst("\\.(sqlite3?|db|db3)$", "");

        value = value.replaceAll("[^A-Za-z0-9_]+", "_");
        value = value.replaceAll("^_+|_+$", "");

        return value.isEmpty() ? null : value.toLowerCase(Locale.ROOT);
    }

    /**
     * Resolve the actual databaseX name.
     *
     * Priority:
     * 1. Database name explicitly supplied by SQLancer.
     * 2. SQLite PRAGMA database_list main database path.
     *
     * SQLConnection does not need getMetaData().
     */
    public static String resolveDatabaseName(
            SQLConnection connection,
            String preferredName) {

        String fromState = extractDatabaseId(preferredName);

        if (fromState != null) {
            return fromState;
        }

        // A custom --database-prefix ("pstbench_0") carries no databaseN token, so keep the
        // prefix as a fallback label instead of failing the snapshot altogether.
        String fallback = fallbackDatabaseId(preferredName);

        if (connection == null) {
            return fallback;
        }

        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(
                     "PRAGMA database_list")) {

            while (rs.next()) {

                String schemaName = rs.getString("name");

                if (!"main".equalsIgnoreCase(schemaName)) {
                    continue;
                }

                String databasePath = rs.getString("file");

                String resolved = extractDatabaseId(databasePath);

                if (resolved != null) {
                    return resolved;
                }

                String fromPath = fallbackDatabaseId(databasePath);

                if (fromPath != null) {
                    fallback = fromPath;
                }
            }

        } catch (SQLException e) {

            System.err.println(
                    "[SQLite PST] Failed to resolve database name: "
                            + e.getMessage()
            );
        }

        return fallback;
    }

    /**
     * Write the baseline and all detected mutation steps
     * into one report.
     */
    public Path report(
            String function,
            String original,
            ExecutionSnapshot baseline,
            List<MutationStep> steps) throws IOException {

        Path batch = batchDirectory();

        String id = UUID.randomUUID()
                .toString()
                .substring(0, 8);

        String filename =
                "sqlite_pst_"
                        + System.currentTimeMillis()
                        + "_"
                        + id
                        + ".txt";

        Path reportPath = batch.resolve(filename);

        StringBuilder builder = new StringBuilder();

        builder.append("SQLite PST Candidate\n");
        builder.append("Function: ").append(function).append('\n');
        builder.append("Original SQL:\n");
        builder.append(original).append('\n');

        append(
                builder,
                "Stage 0 (Baseline)",
                "BASELINE",
                baseline
        );

        if (steps != null) {
            for (MutationStep step : steps) {
                append(
                        builder,
                        step.stage,
                        step.classification,
                        step.execution
                );
            }
        }

        Files.write(
                reportPath,
                builder.toString().getBytes(StandardCharsets.UTF_8),
                StandardOpenOption.CREATE_NEW
        );

        appendBatchSummary(reportPath,builder.toString());
        return reportPath;
    }

    /**
     * Backward-compatible entry point.
     *
     * When no database name is supplied, the manager attempts
     * to recover databaseX from PRAGMA database_list.
     */
    public String saveDatabaseSnapshot(
            SQLConnection connection,
            Path reportPath) {

        return saveDatabaseSnapshot(
                connection,
                reportPath,
                null
        );
    }

    /**
     * Save the live SQLite main database.
     *
     * Example:
     *
     * SQLancer database name: database17
     *
     * Snapshot filename:
     * sqlite_pst_<timestamp>_<id>_database17.sqlite
     *
     * A random database identifier is never generated.
     */
    public String saveDatabaseSnapshot(SQLConnection connection, Path reportPath, String databaseName) {
        if(reportPath==null || connection==null)return "FAILED: missing connection/report path";
        String name=resolveDatabaseName(connection,databaseName);
        if(name==null)return "FAILED: cannot determine databaseX identifier";
        Path parent=reportPath.toAbsolutePath().getParent();
        String stem=reportPath.getFileName().toString().replaceFirst("\\.txt$", "");
        return saveSnapshotBundle(connection,parent.resolve(stem+"_"+name+".sqlite"),
                parent.resolve(stem+"_session.sql"),parent.resolve(stem+"_environment.txt"));
    }

    /** Main-file backup plus a same-connection TEMP/session replay script. */
    public String saveSnapshotBundle(SQLConnection connection, Path database, Path session, Path environment) {
        List<String> problems = new java.util.ArrayList<>();
        StringBuilder info = new StringBuilder("SQLite PST reproduction environment\n");
        boolean mainSaved = false, sessionSaved = false;
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(
                Math.max(1,Integer.getInteger("pst.sqlite.archiveTimeoutSeconds",30)));
        Path partial = session.resolveSibling(session.getFileName() + ".partial");
        try {
            Files.createDirectories(database.toAbsolutePath().getParent());
            if (Files.exists(database) || Files.exists(session) || Files.exists(environment) || Files.exists(partial))
                return "FAILED: refusing to overwrite existing reproduction artifacts";
            try (Archive archive = new Archive(connection,deadline)) {
                java.util.LinkedHashMap<String,String> settings = new java.util.LinkedHashMap<>();
                archive.use(st -> {
                    try (ResultSet rs = st.executeQuery("SELECT sqlite_version(),sqlite_source_id()")) {
                        if (rs.next()) info.append("version: ").append(rs.getString(1)).append("\nsource_id: ").append(rs.getString(2)).append('\n');
                    }
                    return null;
                });
                archive.use(st -> {
                    try (ResultSet rs = st.executeQuery("PRAGMA database_list")) {
                        while (rs.next()) {
                            String schema = rs.getString(2);
                            info.append("database: ").append(schema).append(" file=").append(rs.getString(3)).append('\n');
                            if (!schema.equals("main") && !schema.equals("temp")) problems.add("attached schema not archived: " + schema);
                        }
                    }
                    return null;
                });
                for (String name : new String[]{"foreign_keys","recursive_triggers","automatic_index","reverse_unordered_selects",
                        "ignore_check_constraints","trusted_schema","legacy_alter_table","read_uncommitted","query_only",
                        "cache_size","temp.cache_size","temp_store","cache_spill","temp.cache_spill","mmap_size","threads","busy_timeout"}) {
                    try {
                        String value = archive.use(st -> {
                            try (ResultSet rs = st.executeQuery("PRAGMA " + name)) { return rs.next() ? rs.getString(1) : null; }
                        });
                        if (value != null && value.matches("-?[0-9]+")) settings.put(name,value);
                        else info.append("unavailable pragma: ").append(name).append('\n');
                    } catch (SQLException ex) { info.append("unavailable pragma: ").append(name).append(" (").append(ex.getMessage()).append(")\n"); }
                }
                String caseLike = archive.use(st -> {
                    try (ResultSet rs=st.executeQuery("SELECT 'a' LIKE 'A'")) { return rs.next() && rs.getInt(1)==0 ? "1" : "0"; }
                });
                settings.put("case_sensitive_like",caseLike);
                for (java.util.Map.Entry<String,String> entry : settings.entrySet())
                    info.append("pragma ").append(entry.getKey()).append('=').append(entry.getValue()).append('\n');
                archive.use(st -> {
                    try (ResultSet rs=st.executeQuery("PRAGMA compile_options")) {
                        while(rs.next())info.append("compile_option: ").append(rs.getString(1)).append('\n');
                    }
                    return null;
                });
                archive.use(st -> {
                    try(ResultSet rs=st.executeQuery("PRAGMA encoding")){if(rs.next())info.append("encoding: ").append(rs.getString(1)).append('\n');}
                    return null;
                });
                List<TempObject> objects = new java.util.ArrayList<>();
                List<TempObject> internalTables = new java.util.ArrayList<>();
                java.util.Set<String> shadows = new java.util.HashSet<>();
                java.util.Set<String> withoutRowid = new java.util.HashSet<>();
                archive.use(st -> {
                    try(ResultSet rs=st.executeQuery("PRAGMA temp.table_list")) {
                        while(rs.next()) {
                            if("shadow".equals(rs.getString("type")))shadows.add(rs.getString("name"));
                            if(rs.getInt("wr")!=0)withoutRowid.add(rs.getString("name"));
                        }
                    }
                    return null;
                });
                archive.use(st -> {
                    try(ResultSet rs=st.executeQuery("SELECT type,name,tbl_name,sql FROM sqlite_temp_schema WHERE sql IS NOT NULL ORDER BY rowid")) {
                        while(rs.next()) {
                            String name=rs.getString(2),table=rs.getString(3);
                            if(shadows.contains(name) || shadows.contains(table))continue;
                            if(name.startsWith("sqlite_")) {
                                if(rs.getString(1).equals("table") && java.util.Arrays.asList("sqlite_sequence","sqlite_stat1","sqlite_stat4").contains(name))
                                    internalTables.add(new TempObject("table",name,rs.getString(4)));
                                else problems.add("TEMP internal object not archived: "+name);
                                continue;
                            }
                            objects.add(new TempObject(rs.getString(1),name,rs.getString(4)));
                        }
                    }
                    return null;
                });
                try (java.io.BufferedWriter writer=Files.newBufferedWriter(partial,StandardCharsets.UTF_8,StandardOpenOption.CREATE_NEW)) {
                    archive.write(writer,"-- Open the accompanying main .sqlite in a NEW connection, then execute this script.\n"
                            +"-- Only restores TEMP objects and selected connection settings. No .open command is required.\n");
                    if(settings.containsKey("temp_store"))archive.write(writer,"PRAGMA temp_store="+settings.get("temp_store")+";\n");
                    archive.write(writer,"PRAGMA query_only=OFF;\nPRAGMA foreign_keys=OFF;\nPRAGMA ignore_check_constraints=ON;\n");
                    // All tables precede their data; triggers are restored only after inserts.
                    for(TempObject object:objects)if(object.type.equals("table"))archive.write(writer,tempDDL(object)+";\n");
                    for(TempObject object:objects)if(object.type.equals("table"))
                        dumpTempRows(archive,writer,object,withoutRowid.contains(object.name));
                    for(String kind:new String[]{"view","index"})
                        for(TempObject object:objects)if(object.type.equals(kind))archive.write(writer,tempDDL(object)+";\n");
                    if(internalTables.stream().anyMatch(t->t.name.startsWith("sqlite_stat")))
                        archive.write(writer,"ANALYZE temp;\n");
                    for(TempObject object:internalTables) {
                        archive.write(writer,"DELETE FROM temp."+identifier(object.name)+";\n");
                        dumpTempRows(archive,writer,object,false);
                    }
                    if(!internalTables.isEmpty())archive.write(writer,"ANALYZE temp.sqlite_schema; -- reload saved statistics\n");
                    for(TempObject object:objects)if(object.type.equals("trigger"))archive.write(writer,tempDDL(object)+";\n");
                    for(java.util.Map.Entry<String,String> entry:settings.entrySet()) {
                        if(entry.getKey().equals("temp_store") || entry.getKey().equals("query_only"))continue;
                        archive.write(writer,"PRAGMA "+entry.getKey()+"="+entry.getValue()+";\n");
                    }
                    if(settings.containsKey("query_only"))archive.write(writer,"PRAGMA query_only="+settings.get("query_only")+";\n");
                }
                Files.move(partial,session);
                sessionSaved=true;
                info.append("temp_objects: ").append(objects.size()).append("\ntemp_rows: ").append(archive.rows).append('\n');
                try {
                    archive.use(st -> { st.execute("VACUUM main INTO '"+database.toAbsolutePath().toString().replace("'","''")+"'");return null; });
                    mainSaved=Files.isRegularFile(database) && Files.size(database)>0;
                    if(!mainSaved)problems.add("main snapshot missing or empty");
                } catch(Exception ex) { problems.add("main snapshot failed: "+ex.getMessage()); }
            }
        } catch(Exception ex) { problems.add(ex.getClass().getSimpleName()+": "+ex.getMessage()); }
        // A TEMP export failure must not prevent a still-possible main backup.
        if(!mainSaved && !Files.exists(database) && connection!=null) {
            try(Archive fallback=new Archive(connection,deadline)) {
                fallback.use(st->{st.execute("VACUUM main INTO '"+database.toAbsolutePath().toString().replace("'","''")+"'");return null;});
                mainSaved=Files.isRegularFile(database)&&Files.size(database)>0;
            }catch(Exception ex){problems.add("fallback main backup failed: "+ex.getMessage());}
        }
        String status=mainSaved && sessionSaved && problems.isEmpty() ? "COMPLETE_MAIN_TEMP" : "PARTIAL";
        info.append("status: ").append(status).append('\n');
        for(String problem:problems)info.append("problem: ").append(problem).append('\n');
        info.append("Scope: main data, TEMP objects/data, selected PRAGMAs. Custom functions/collations, extensions,\n"
                +"OS/cache state and uncommitted transaction state are not recreated by this bundle.\n");
        try { Files.write(environment,info.toString().getBytes(StandardCharsets.UTF_8),StandardOpenOption.CREATE_NEW); }
        catch(IOException ex) { return "PARTIAL: environment write failed: "+ex.getMessage(); }
        return status+": main="+database.toAbsolutePath()+"; session="+(sessionSaved?session.toAbsolutePath():partial.toAbsolutePath())
                +"; environment="+environment.toAbsolutePath()+(problems.isEmpty()?"":"; "+String.join("; ",problems));
    }

    private static final class TempObject {
        final String type,name,sql;
        TempObject(String type,String name,String sql){this.type=type;this.name=name;this.sql=sql;}
    }
    private static String identifier(String name){return "\""+name.replace("\"","\"\"")+"\"";}
    private static String tempDDL(TempObject object) throws SQLException {
        String name="(?:\"(?:[^\"]|\"\")*\"|`(?:[^`]|``)*`|\\[[^\\]]*\\]|[^\\s(]+)";
        String prefix;
        if(object.type.equals("table"))prefix="CREATE\\s+(?:VIRTUAL\\s+)?TABLE";
        else if(object.type.equals("index"))prefix="CREATE\\s+(?:UNIQUE\\s+)?INDEX";
        else prefix="CREATE\\s+"+object.type;
        Matcher matcher=Pattern.compile("(?is)^"+prefix+"\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?"+name).matcher(object.sql);
        if(!matcher.find())throw new SQLException("Cannot rewrite TEMP DDL for "+object.name);
        boolean virtual=object.sql.toUpperCase(Locale.ROOT).matches("(?s)^CREATE\\s+VIRTUAL\\s+TABLE.*");
        String head=object.type.equals("index")
                ?(object.sql.toUpperCase(Locale.ROOT).matches("(?s)^CREATE\\s+UNIQUE.*")?"CREATE UNIQUE INDEX temp.":"CREATE INDEX temp.")
                :virtual?"CREATE VIRTUAL TABLE temp.":"CREATE TEMP "+object.type.toUpperCase(Locale.ROOT)+" ";
        return head+identifier(object.name)+object.sql.substring(matcher.end());
    }
    private static void dumpTempRows(Archive archive,java.io.BufferedWriter writer,TempObject object,boolean withoutRowid) throws Exception {
        List<String> columns=new java.util.ArrayList<>();
        java.util.Set<String> allColumns=new java.util.HashSet<>();
        archive.use(st -> {
            try(ResultSet rs=st.executeQuery("PRAGMA temp.table_xinfo("+identifier(object.name)+")")) {
                while(rs.next()) {
                    allColumns.add(rs.getString("name").toLowerCase(Locale.ROOT));
                    if(rs.getInt("hidden")==0)columns.add(rs.getString("name"));
                }
            }
            return null;
        });
        if(!withoutRowid) {
            String rowid=null;
            for(String candidate:new String[]{"rowid","_rowid_","oid"})if(!allColumns.contains(candidate)){rowid=candidate;break;}
            if(rowid==null)throw new SQLException("All rowid aliases shadowed in TEMP table "+object.name);
            columns.add(0,rowid);
        }
        if(columns.isEmpty())throw new SQLException("No writable TEMP columns: "+object.name);
        StringBuilder names=new StringBuilder(),select=new StringBuilder();
        int cellLimit=Math.max(1024,Integer.getInteger("pst.sqlite.archiveMaxCellBytes",4194304));
        for(String column:columns) {
            if(names.length()>0){names.append(',');select.append(',');}
            String q=identifier(column);names.append(q);
            select.append("typeof(").append(q).append("),length(CAST(").append(q).append(" AS BLOB)),")
                .append("CASE WHEN length(CAST(").append(q).append(" AS BLOB))>").append(cellLimit).append(" THEN NULL ELSE ")
                .append("CASE typeof(").append(q).append(") WHEN 'null' THEN 'NULL' WHEN 'text' THEN 'CAST(X'''||hex(CAST(")
                .append(q).append(" AS BLOB))||''' AS TEXT)' WHEN 'blob' THEN 'X'''||hex(").append(q)
                .append(")||'''' ELSE quote(").append(q).append(") END END");
        }
        archive.use(st -> {
            try(ResultSet rs=st.executeQuery("SELECT "+select+" FROM temp."+identifier(object.name))) {
                while(rs.next()) {
                    if(++archive.rows>archive.maxRows)throw new SQLException("TEMP row archive budget exceeded");
                    StringBuilder values=new StringBuilder();
                    for(int i=0;i<columns.size();i++) {
                        if(rs.getLong(3*i+2)>cellLimit)throw new SQLException("TEMP cell archive budget exceeded: "+object.name);
                        if(i>0)values.append(',');values.append(rs.getString(3*i+3));
                    }
                    archive.write(writer,"INSERT INTO temp."+identifier(object.name)+"("+names+") VALUES("+values+");\n");
                }
            }
            return null;
        });
    }
    @FunctionalInterface private interface ArchiveWork<T>{T run(Statement statement) throws Exception;}
    private static final class Archive implements AutoCloseable {
        final SQLConnection connection;
        final java.util.concurrent.ScheduledExecutorService timer=java.util.concurrent.Executors.newSingleThreadScheduledExecutor(task->{
            Thread thread=new Thread(task,"pst-archive-watchdog");thread.setDaemon(true);return thread;
        });
        final long deadline;
        final long maxChars=Math.max(4096,Integer.getInteger("pst.sqlite.archiveMaxChars",67108864));
        final long maxRows=Math.max(1,Integer.getInteger("pst.sqlite.archiveMaxTempRows",100000));
        long chars,rows;
        Archive(SQLConnection connection,long deadline){this.connection=connection;this.deadline=deadline;}
        <T> T use(ArchiveWork<T> work) throws Exception {
            long remaining=deadline-System.nanoTime();if(remaining<=0)throw new SQLException("Archive time budget exceeded");
            try(Statement st=connection.createStatement()) {
                // A watchdog bounds execution without changing the connection busy_timeout.
                java.util.concurrent.ScheduledFuture<?> watchdog=timer.schedule(()->{try{st.cancel();}catch(SQLException ignored){}},remaining,java.util.concurrent.TimeUnit.NANOSECONDS);
                try{return work.run(st);}finally{watchdog.cancel(false);}
            }
        }
        void write(java.io.BufferedWriter writer,String sql) throws Exception {
            chars+=sql.length();if(chars>maxChars)throw new SQLException("TEMP text archive budget exceeded");
            if(System.nanoTime()>deadline)throw new SQLException("Archive time budget exceeded");
            writer.write(sql);
        }
        public void close(){timer.shutdownNow();}
    }

    /**
     * Append the snapshot result to the original bug report.
     */
    public void appendSnapshotStatus(
            Path reportPath,
            String status) {

        if (reportPath == null) {
            return;
        }

        String content =
                "\nDatabase snapshot: "
                        + status
                        + "\n";

        try {

            Files.write(
                    reportPath,
                    content.getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.APPEND
            );

        } catch (IOException e) {

            System.err.println(
                    "[SQLite PST] Cannot append snapshot status: "
                            + e.getMessage()
            );
        }
    }

    /**
     * Format a single execution step.
     */
    private void append(
            StringBuilder builder,
            String stage,
            String classification,
            ExecutionSnapshot snapshot) {

        builder.append("\n--- ");
        builder.append(stage);
        builder.append(" [");
        builder.append(classification);
        builder.append("] ---\n");

        if (snapshot == null) {

            builder.append("Execution snapshot: null\n");
            return;
        }

        builder.append("SQL: ");
        builder.append(snapshot.sql);
        builder.append('\n');

        builder.append("Rows: ");
        builder.append(snapshot.rows);
        builder.append('\n');

        builder.append("Exception: ");
        builder.append(snapshot.exception);
        builder.append('\n');

        builder.append("Elapsed ms: ");
        builder.append(snapshot.elapsedMillis);
        builder.append('\n');
    }
}
