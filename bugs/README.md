# Reported bugs

`bugs.csv` lists the 52 unique bugs the campaign produced, one row each.

Columns: `id, dbms, title, status, new_bug, type, component`

- `dbms` is the engine that misbehaved: 21 SQLite, 10 MySQL, 11 CockroachDB, 10 TiDB.
- `status` is `Fixed` or `Verified`: 23 and 29 respectively.
- `new_bug` is `New` for 46 reports and `Duplicated` for 6 that matched a report
  already filed.
- `type` is `Logic`, `Perf.`, or `Crash`: 42 / 8 / 2.
- `component` is where the rewrite acted: `Struct. Ampl.` 35, `Equiv. Rewriting` 17.

Count checks:

```bash
python3 -c "import csv,collections;r=list(csv.DictReader(open('bugs.csv')));print(collections.Counter(x['status'] for x in r),collections.Counter(x['type'] for x in r),collections.Counter(x['component'] for x in r))"
```

Tracker links are omitted from this copy, so that the artifact reveals nothing
about who filed the reports. `cases/` holds the statements behind the rows.

`repro.sql` holds reduced, self-contained reproductions for the JSON, `ACOS`, and
`MIN` families; each block prints the observed result next to the expected one.
Run it against any SQLite build:

```bash
sqlite3 < repro.sql
```

A crash, a mismatch between the two lines of a block, or a query that returns in
visibly different time is a reproduction of the corresponding entry in `bugs.csv`.

## The 52 reports

Generated from `bugs.csv`; `cases/` holds the statement behind each row, keyed by the
engine's own case letters.

| # | Engine | Type | Status | Title |
|---|---|---|---|---|
| 1 | SQLite | Logic | Fixed | Rowid lookup with a REAL key near 2^63 disagrees with = comparison semantics |
| 2 | SQLite | Logic | Fixed | SQUARE() silently wraps on 64-bit integer overflow (extension-functions.c) |
| 3 | SQLite | Logic | Fixed | STDEV()/VARIANCE() count non-numeric text as 0.0 and return 0.0 for empty/1-row input |
| 4 | SQLite | Logic | Fixed | substr(X,-9223372036854775808) returns length-1 characters |
| 5 | SQLite | Logic | Fixed | Adding a window function causes "misuse of aggregate" for MIN() referencing an outer query |
| 6 | SQLite | Logic | Fixed | Equivalent WHERE predicates produce different JSON value types in json_group_object() |
| 7 | SQLite | Logic | Fixed | The NULL-Propagation Behavior of replace(X,Y,Z) Is Not Documented |
| 8 | SQLite | Crash | Fixed | SIGSEGV (exit 134) in bundled RIGHTSTR() when the length argument is a large negative number |
| 9 | SQLite | Logic | Fixed | CAST(text AS NUMERIC) loses the fractional part in a UTF-16 database |
| 10 | SQLite | Logic | Fixed | Potential issue: ABS(-0.0) preserves the negative zero sign |
| 11 | SQLite | Logic | Verified | CONCAT produces extra trailing bytes for a BLOB argument in a UTF-16le database |
| 12 | SQLite | Logic | Verified | Inconsistent BLOB Argument Handling in Two-Argument LOG() Function |
| 13 | SQLite | Perf. | Verified | DISTINCT causes a substantial slowdown when applied to the length of a window-generated string |
| 14 | SQLite | Perf. | Verified | Explicit EXCLUDE NO OTHERS causes a substantial slowdown in a COUNT window |
| 15 | SQLite | Perf. | Verified | Outer ORDER BY causes a substantial slowdown when returning the length of a window-generated string |
| 16 | SQLite | Perf. | Verified | Performance: correlated scalar subquery re-evaluated for every inner-loop row |
| 17 | SQLite | Perf. | Verified | Query optimizer fails to eliminate a redundant correlated predicate, causing \~2x slowdown in a window-function query |
| 18 | SQLite | Perf. | Verified | Significant slowdown when combining an EXCLUDE GROUP window with a window returning a long string |
| 19 | SQLite | Perf. | Verified | setQueryTimeout() has no effect on long-running statements (only sets busy_timeout) |
| 20 | SQLite | Logic | Fixed | RIGHTSTR(s, negative) triggers a huge allocation and returns SQLITE_NOMEM |
| 21 | SQLite | Logic | Fixed | Three-argument substr() with an out-of-range negative start clips the requested length |
| 22 | MySQL | Logic | Fixed | COUNT(DISTINCT ...) incorrectly counts a NULL result from AES_ENCRYPT() when its argument is a scalar subquery |
| 23 | MySQL | Logic | Fixed | Incorrect result from IN comparison involving CONCAT() and a scalar subquery |
| 24 | MySQL | Logic | Verified | LAST_INSERT_ID(expr) returns different results when the same non-NULL LONGTEXT value is passed directly or via a column reference |
| 25 | MySQL | Logic | Verified | Inconsistent handling of FLOAT ZEROFILL in UPPER() and CHARACTER_LENGTH() |
| 26 | MySQL | Logic | Verified | IN() returns 1 instead of NULL when no list element matches the left-hand expression and the list contains NULL |
| 27 | MySQL | Logic | Verified | NULLIF() returns different results for a NULL literal and a NULL-valued BIGINT |
| 28 | MySQL | Logic | Verified | DISTINCTROW causes REPEAT() with a scalar subquery to return an incorrectly duplicated value. |
| 29 | MySQL | Logic | Verified | IN predicate returns TRUE even though every corresponding equality comparison returns FALSE |
| 30 | MySQL | Logic | Verified | JSON_ARRAY() returns different JSON types for equivalent TRUE expressions when one is a table-referencing scalar subquery |
| 31 | MySQL | Logic | Verified | REPLACE() Produces Different Results Depending on Whether GROUP BY Is Applied |
| 32 | TiDB | Logic | Verified | IFNULL() incorrectly changes the value of a DECIMAL column |
| 33 | TiDB | Logic | Verified | JSON_ARRAY(COALESCE(v0.c0, v0.c0)) converts a VIEW boolean value to numeric 1 |
| 34 | TiDB | Logic | Fixed | TiDB returns an incorrect REGEXP result when GREATEST() directly receives a DECIMAL column |
| 35 | TiDB | Logic | Fixed | JSON_PRETTY(TRUE) is accepted by TiDB  |
| 36 | TiDB | Logic | Fixed | LEAST() expression produces inconsistent results with semantically related scalar subqueries |
| 37 | TiDB | Logic | Fixed | NULLIF() returns an unexpected DECIMAL scale when the second argument is a NULL scalar subquery |
| 38 | TiDB | Logic | Verified | ROUND() loses DECIMAL scale when the decimal-place argument is supplied by a scalar subquery |
| 39 | TiDB | Logic | Verified | TiDB MOD() returns an incorrectly truncated result when operating on a TEXT value with a correlated scalar subquery |
| 40 | TiDB | Logic | Fixed | TIMEDIFF() returns zero instead of NULL for an invalid scalar-subquery argument |
| 41 | TiDB | Logic | Verified | TRUNCATE() incorrectly handles NULL scalar subquery results as zero |
| 42 | CockroachDB | Logic | Verified | Correlated scalar subquery with VALUES causes optimizer error |
| 43 | CockroachDB | Logic | Fixed | COALESCE correlated scalar subquery duplicates result rows |
| 44 | CockroachDB | Logic | Verified | GREATEST() produces different STRING representations for an equivalent scalar subquery and numeric literal |
| 45 | CockroachDB | Logic | Fixed | IFNULL correlated scalar subquery duplicates integer rows |
| 46 | CockroachDB | Logic | Verified | LAG() produces different DISTINCT results for equivalent constant and scalar-subquery offsets in an unordered window |
| 47 | CockroachDB | Logic | Fixed | MD5 correlated scalar subquery duplicates hash results |
| 48 | CockroachDB | Logic | Fixed | NULLIF correlated scalar subquery duplicates result rows |
| 49 | CockroachDB | Logic | Verified | Window function produces different results after adding a tautological correlated predicate |
| 50 | CockroachDB | Perf. | Verified | Correlated scalar subquery with redundant NOT NULL predicate produces an unoptimized Apply Join |
| 51 | CockroachDB | Crash | Verified | sql: DROP DATABASE CASCADE hangs indefinitely due to schema lock / orphaned transactions |
| 52 | CockroachDB | Logic | Verified | Correlated scalar subquery causes optimizer ordering overwrite error |
