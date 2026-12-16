# Reported bugs

`bugs.csv` lists the 51 unique bugs the campaign produced, one row each.

Columns: `id, dbms, title, status, new_bug, type, component`

- `dbms` is the engine that misbehaved: 21 SQLite, 10 MySQL, 10 CockroachDB, 10 TiDB.
- `status` is `Fixed` or `Verified`: 13 and 38 respectively.
- `new_bug` is `New` for 49 reports and `Duplicated` for 2 that matched a report
  already open.
- `type` is `Logic`, `Perf.`, or `Crash`: 41 / 8 / 2.
- `component` is where the rewrite acted: `Struct. Ampl.` 32, `Equiv. Rewriting` 18,
  `Driver` 1.

Count checks:

```bash
awk -F, 'NR>1{print $6}' bugs.csv | sort | uniq -c
awk -F, 'NR>1{print $4}' bugs.csv | sort | uniq -c
awk -F, 'NR>1{print $2}' bugs.csv | sort | uniq -c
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

## The 51 reports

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
| 19 | MySQL | Logic | Fixed | COUNT(DISTINCT ...) incorrectly counts a NULL result from AES_ENCRYPT() when its argument is a scalar subquery |
| 20 | MySQL | Logic | Fixed | Incorrect result from IN comparison involving CONCAT() and a scalar subquery |
| 21 | MySQL | Logic | Verified | LAST_INSERT_ID(expr) returns different results when the same non-NULL LONGTEXT value is passed directly or via a column reference |
| 22 | MySQL | Logic | Verified | Inconsistent handling of FLOAT ZEROFILL in UPPER() and CHARACTER_LENGTH() |
| 23 | MySQL | Logic | Verified | IN() returns 1 instead of NULL when no list element matches the left-hand expression and the list contains NULL |
| 24 | MySQL | Logic | Verified | NULLIF() returns different results for a NULL literal and a NULL-valued BIGINT |
| 25 | MySQL | Logic | Verified | DISTINCTROW causes REPEAT() with a scalar subquery to return an incorrectly duplicated value. |
| 26 | MySQL | Logic | Verified | IN predicate returns TRUE even though every corresponding equality comparison returns FALSE |
| 27 | MySQL | Logic | Verified | JSON_ARRAY() returns different JSON types for equivalent TRUE expressions when one is a table-referencing scalar subquery |
| 28 | MySQL | Logic | Verified | REPLACE() Produces Different Results Depending on Whether GROUP BY Is Applied |
| 29 | TiDB | Logic | Verified | IFNULL() incorrectly changes the value of a DECIMAL column |
| 30 | TiDB | Logic | Verified | JSON_ARRAY(COALESCE(v0.c0, v0.c0)) converts a VIEW boolean value to numeric 1 |
| 31 | TiDB | Logic | Verified | TiDB returns an incorrect REGEXP result when GREATEST() directly receives a DECIMAL column |
| 32 | TiDB | Logic | Verified | JSON_PRETTY(TRUE) is accepted by TiDB but rejected by MySQL |
| 33 | TiDB | Logic | Verified | LEAST() expression produces inconsistent results with semantically related scalar subqueries |
| 34 | TiDB | Logic | Verified | NULLIF() returns an unexpected DECIMAL scale when the second argument is a NULL scalar subquery |
| 35 | TiDB | Logic | Verified | ROUND() loses DECIMAL scale when the decimal-place argument is supplied by a scalar subquery |
| 36 | TiDB | Logic | Verified | TiDB MOD() returns an incorrectly truncated result when operating on a TEXT value with a correlated scalar subquery |
| 37 | TiDB | Logic | Verified | TIMEDIFF() returns zero instead of NULL for an invalid scalar-subquery argument |
| 38 | TiDB | Logic | Verified | TRUNCATE() incorrectly handles NULL scalar subquery results as zero |
| 39 | CockroachDB | Logic | Verified | Correlated scalar subquery with VALUES causes optimizer error |
| 40 | CockroachDB | Logic | Verified | COALESCE correlated scalar subquery duplicates result rows |
| 41 | CockroachDB | Logic | Verified | GREATEST() produces different STRING representations for an equivalent scalar subquery and numeric literal |
| 42 | CockroachDB | Logic | Fixed | IFNULL correlated scalar subquery duplicates integer rows |
| 43 | CockroachDB | Logic | Verified | LAG() produces different DISTINCT results for equivalent constant and scalar-subquery offsets in an unordered window |
| 44 | CockroachDB | Logic | Verified | MD5 correlated scalar subquery duplicates hash results |
| 45 | CockroachDB | Logic | Verified | NULLIF correlated scalar subquery duplicates result rows |
| 46 | CockroachDB | Logic | Verified | Window function produces different results after adding a tautological correlated predicate |
| 47 | CockroachDB | Perf. | Verified | Correlated scalar subquery with redundant NOT NULL predicate produces an unoptimized Apply Join |
| 48 | CockroachDB | Crash | Verified | sql: DROP DATABASE CASCADE hangs indefinitely due to schema lock / orphaned transactions |
| 49 | SQLite | Logic | Verified | cot(0)/coth(0) return Infinity while SQLite's own division returns NULL |
| 50 | SQLite | Logic | Verified | RIGHTSTR(s, negative) triggers a huge allocation and returns SQLITE_NOMEM |
| 51 | SQLite | Perf. | Verified | setQueryTimeout() has no effect on long-running statements (only sets busy_timeout) |
