package sqlancer.sqlite3.oracle.FRT.PST_BRANCH;

import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import sqlancer.SQLConnection;

/**
 * Boundary rows for ordinary PST tables.
 *
 * <p>PST compares one query against a rewrite of the same query, so every boundary a rewrite can
 * expose has to exist in the data first.  The schema generator only inserts small random integers
 * and short strings, which leaves {@code INT64_MIN/MAX}, {@code 2^53+1}, {@code -0.0}, NUL-bearing
 * text and long text unreachable - expression-level boundaries were therefore only hit by
 * accident.</p>
 *
 * <p>Purely additive: no schema, seed, rule or oracle change.  Three sentinel rows are appended per
 * table, guarded by one negative-rowid lookup so the work happens once per table per database.
 * Failures (NOT NULL, CHECK, UNIQUE) are ignored; such a table keeps its original data.</p>
 */
public final class SQLite3_PST_BoundaryData {

    private static final long SENTINEL = -9223372036854775807L;
    private static final long[] ROWID_SENTINELS = {SENTINEL, SENTINEL + 1, SENTINEL + 2};

    private static final String[] INTEGERS = {"-9223372036854775808", "9223372036854775807",
            "9007199254740993"};
    private static final String[] REALS = {"-0.0", "9.2233720368547758e18", "4503599627370497.0"};
    private static final String[] TEXTS = {"''", "(char(0)||'pst_boundary')", "'" + longText() + "'"};
    private static final String[] BLOBS = {"X'00ff0000'", "X''", "X'ff0001'"};

    private SQLite3_PST_BoundaryData() {
    }

    private static String longText() {
        StringBuilder text = new StringBuilder(512);
        for (int i = 0; i < 512; i++) {
            text.append((char) ('a' + i % 26));
        }
        return text.toString();
    }

    /** Appends boundary rows to every named table that does not carry the sentinel row yet. */
    public static void ensure(SQLConnection connection, Iterable<String> tables) {
        if (connection == null || tables == null) {
            return;
        }
        for (String table : tables) {
            if (table == null || table.isEmpty() || table.startsWith("sqlite_")
                    || table.startsWith("__pst")) {
                continue;
            }
            try {
                if (alreadySeeded(connection, table)) {
                    continue;
                }
                seed(connection, table);
            } catch (Exception ignored) {
                // A table whose constraints reject boundary values keeps its own data.
            }
        }
    }

    private static boolean alreadySeeded(SQLConnection connection, String table) throws Exception {
        String sql = "SELECT 1 FROM " + quote(table) + " WHERE rowid=" + SENTINEL + " LIMIT 1";
        try (Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery(sql)) {
            return rows.next();
        }
    }

    private static void seed(SQLConnection connection, String table) throws Exception {
        List<String> names = new ArrayList<>();
        List<String> types = new ArrayList<>();
        try (Statement statement = connection.createStatement();
                ResultSet info = statement.executeQuery("PRAGMA table_info(" + quote(table) + ")")) {
            while (info.next()) {
                names.add(info.getString("name"));
                String type = info.getString("type");
                types.add(type == null ? "" : type.toUpperCase(java.util.Locale.ROOT));
            }
        }
        if (names.isEmpty()) {
            return;
        }
        for (int row = 0; row < ROWID_SENTINELS.length; row++) {
            StringBuilder sql = new StringBuilder("INSERT INTO ").append(quote(table))
                    .append("(rowid");
            for (String name : names) {
                sql.append(',').append(quote(name));
            }
            sql.append(") VALUES(").append(ROWID_SENTINELS[row]);
            for (String type : types) {
                sql.append(',').append(value(type, row));
            }
            sql.append(')');
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate(sql.toString());
            } catch (Exception ignored) {
                // Rejected by a constraint; the next sentinel row is still attempted.
            }
        }
    }

    private static String value(String type, int row) {
        if (type.contains("INT")) {
            return INTEGERS[row];
        }
        if (type.contains("REAL") || type.contains("FLOA") || type.contains("DOUB")) {
            return REALS[row];
        }
        if (type.contains("BLOB")) {
            return BLOBS[row];
        }
        if (type.contains("CHAR") || type.contains("CLOB") || type.contains("TEXT")) {
            return TEXTS[row];
        }
        // NUMERIC or an undeclared type: rotate the storage class to probe affinity itself.
        if (row == 0) {
            return INTEGERS[1];
        }
        return row == 1 ? "'000123'" : "-0.0";
    }

    private static String quote(String identifier) {
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }
}
