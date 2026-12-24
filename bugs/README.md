# Reported bugs

`bugs.csv` lists the 52 unique bugs the campaign produced, one row each.

Columns: `id, dbms, title, status, new_bug, type, component, url`

- `dbms` is the engine that misbehaved: 21 SQLite, 10 MySQL, 11 CockroachDB, 10 TiDB.
- `status` is `Fixed` or `Verified`: 23 and 29 respectively.
- `new_bug` is `New` for 46 reports and `Duplicated` for 6 that matched a report
  already filed.
- `type` is `Logic Bug`, `Enhancement`, or `Crash`: 41 / 9 / 2.
- `component` is `C5` (Argument Rewriting, function-argument equivalence rules)
  or `C6` (Structural Amplification, function-argument subquery amplification):
  17 / 35 over all reports.
- `url` links each report to the tracker entry.

Count checks:

```bash
python3 -c "import csv,collections;r=list(csv.DictReader(open('bugs.csv')));print(collections.Counter(x['status'] for x in r),collections.Counter(x['type'] for x in r),collections.Counter(x['component'] for x in r))"
```


`repro.sql` holds reduced, self-contained reproductions for five SQLite rewrite
families; each block prints the observed result next to the expected one.

`sqlite-logic-profile.tsv` records, for each of the 12 SQLite logic bugs, the
function category it exercises and the arity of the call under test. It is the
file behind Tables 5(a) and 5(b) of the paper.
Run it against any SQLite build:

```bash
sqlite3 < repro.sql
```

A crash, a mismatch between the two lines of a block, or a query that returns in
visibly different time is a reproduction of the corresponding entry in `bugs.csv`.

## The 52 reports

Generated from `bugs.csv`; `cases/` holds the archived statement for each row
whose reduced form could be archived, keyed by the engine's own case letters
(`cases/sqlite3/` is named by bug id, the other three directories by letter).

| # | Engine | Type | Component | Status | Title | Tracker |
|---|---|---|---|---|---|---|
| 1 | SQLite | Logic Bug | C6 | Fixed | Rowid lookup with a REAL key near 2^63 disagrees with = comparison semantics | https://sqlite.org/bugs/info/f5d54eb0c51d6eea |
| 2 | SQLite | Logic Bug | C5 | Fixed | square() silently wraps on 64-bit integer overflow (extension-functions.c) | https://github.com/xerial/sqlite-jdbc/issues/1512 |
| 3 | SQLite | Logic Bug | C5 | Fixed | stdev()/variance() count non-numeric text as 0.0 and return 0.0 for empty/1-row input | https://github.com/xerial/sqlite-jdbc/issues/1514 |
| 4 | SQLite | Logic Bug | C5 | Fixed | substr(X,-9223372036854775808) returns length-1 characters | https://sqlite.org/bugs/forumpost/0c030e6b62 |
| 5 | SQLite | Logic Bug | C6 | Fixed | Adding a window function causes "misuse of aggregate" for MIN() referencing an outer query | https://sqlite.org/bugs/forumpost/99dc3e3ad1 |
| 6 | SQLite | Logic Bug | C6 | Fixed | Equivalent WHERE predicates produce different JSON value types in json_group_object() | https://sqlite.org/bugs/forumpost/1e1af66dab |
| 7 | SQLite | Logic Bug | C5 | Fixed | The NULL-Propagation Behavior of replace(X,Y,Z) Is Not Documented | https://sqlite.org/bugs/info/62a1ff35ccd1c95b |
| 8 | SQLite | Crash | C6 | Fixed | SIGSEGV (exit 134) in bundled rightstr() when the length argument is a large negative number | https://github.com/xerial/sqlite-jdbc/issues/1508 |
| 9 | SQLite | Logic Bug | C5 | Fixed | CAST(text AS NUMERIC) loses the fractional part in a UTF-16 database | https://sqlite.org/bugs/forumpost/7af2a18e9a |
| 10 | SQLite | Logic Bug | C5 | Fixed | Potential issue: abs(-0.0) preserves the negative zero sign | https://sqlite.org/bugs/info/2edd2883a1594511 |
| 11 | SQLite | Logic Bug | C5 | Verified | CONCAT produces extra trailing bytes for a BLOB argument in a UTF-16le database | https://sqlite.org/bugs/forumpost/c621e963a9 |
| 12 | SQLite | Logic Bug | C5 | Verified | Inconsistent BLOB Argument Handling in Two-Argument LOG() Function | https://github.com/xerial/sqlite-jdbc/issues/1503 |
| 13 | SQLite | Enhancement | C6 | Verified | DISTINCT causes a substantial slowdown when applied to the length of a window-generated string | https://sqlite.org/bugs/info/60dfcd29d5db0be8 |
| 14 | SQLite | Enhancement | C6 | Verified | Explicit EXCLUDE NO OTHERS causes a substantial slowdown in a COUNT window | https://sqlite.org/bugs/info/0cf112fb5137ae18 |
| 15 | SQLite | Enhancement | C6 | Verified | Outer ORDER BY causes a substantial slowdown when returning the length of a window-generated string | https://sqlite.org/bugs/info/97b283a3e397d926 |
| 16 | SQLite | Enhancement | C6 | Verified | Performance: correlated scalar subquery re-evaluated for every inner-loop row | https://sqlite.org/bugs/forumpost/ab40a3813b |
| 17 | SQLite | Enhancement | C6 | Verified | Query optimizer fails to eliminate a redundant correlated predicate, causing ~2x slowdown in a window-function query | https://sqlite.org/bugs/info/8bb67c8c5d3e5630 |
| 18 | SQLite | Enhancement | C6 | Verified | Significant slowdown when combining an EXCLUDE GROUP window with a window returning a long string | https://sqlite.org/bugs/info/25e749c74fc4f707 |
| 19 | SQLite | Enhancement | C6 | Verified | setQueryTimeout() has no effect on long-running statements (only sets busy_timeout) | https://github.com/xerial/sqlite-jdbc/issues/1523 |
| 20 | SQLite | Logic Bug | C5 | Fixed | rightstr(s, negative) triggers a huge allocation and returns SQLITE_NOMEM | https://github.com/xerial/sqlite-jdbc/issues/1513 |
| 21 | SQLite | Enhancement | C5 | Fixed | Three-argument substr() with an out-of-range negative start clips the requested length | https://sqlite.org/bugs/forumpost/2f93c31b428651541d9d357120afd7f13b555a71d630debb9475eb21e28a576f |
| 22 | MySQL | Logic Bug | C5 | Fixed | COUNT(DISTINCT ...) incorrectly counts a NULL result from AES_ENCRYPT() when its argument is a scalar subquery | https://bugs.mysql.com/bug.php?id=121270 |
| 23 | MySQL | Logic Bug | C6 | Fixed | Incorrect result from IN comparison involving CONCAT() and a scalar subquery | https://bugs.mysql.com/bug.php?id=121269 |
| 24 | MySQL | Logic Bug | C5 | Verified | LAST_INSERT_ID(expr) returns different results when the same non-NULL LONGTEXT value is passed directly or through a column reference | https://bugs.mysql.com/bug.php?id=121328 |
| 25 | MySQL | Logic Bug | C5 | Verified | Inconsistent handling of FLOAT ZEROFILL in UPPER() and CHARACTER_LENGTH() | https://bugs.mysql.com/bug.php?id=121311 |
| 26 | MySQL | Logic Bug | C5 | Verified | IN() returns 1 instead of NULL when no list element matches the left-hand expression and the list contains NULL | https://bugs.mysql.com/bug.php?id=121303 |
| 27 | MySQL | Logic Bug | C5 | Verified | NULLIF() returns different results for a NULL literal and a NULL-valued BIGINT | https://bugs.mysql.com/bug.php?id=121301 |
| 28 | MySQL | Logic Bug | C6 | Verified | DISTINCTROW causes REPEAT() with a scalar subquery to return an incorrectly duplicated value | https://bugs.mysql.com/bug.php?id=121312 |
| 29 | MySQL | Logic Bug | C6 | Verified | IN predicate returns TRUE even though every corresponding equality comparison returns FALSE | https://bugs.mysql.com/bug.php?id=121300 |
| 30 | MySQL | Logic Bug | C6 | Verified | JSON_ARRAY() returns different JSON types for equivalent TRUE expressions when one expression is a table-referencing scalar subquery | https://bugs.mysql.com/bug.php?id=121295 |
| 31 | MySQL | Logic Bug | C6 | Verified | REPLACE() Produces Different Results Depending on Whether GROUP BY Is Applied | https://bugs.mysql.com/bug.php?id=121313 |
| 32 | TiDB | Logic Bug | C6 | Verified | IFNULL() incorrectly changes the value of a DECIMAL column | https://github.com/pingcap/tidb/issues/71434 |
| 33 | TiDB | Logic Bug | C5 | Verified | JSON_ARRAY(COALESCE(v0.c0, v0.c0)) converts a VIEW boolean value to numeric 1 | https://github.com/pingcap/tidb/issues/71429 |
| 34 | TiDB | Logic Bug | C6 | Fixed | TiDB returns an incorrect REGEXP result when GREATEST() directly receives a DECIMAL column | https://github.com/pingcap/tidb/issues/71430 |
| 35 | TiDB | Logic Bug | C5 | Fixed | JSON_PRETTY(TRUE) is accepted by TiDB | https://github.com/pingcap/tidb/issues/71436 |
| 36 | TiDB | Logic Bug | C6 | Fixed | LEAST() expression produces inconsistent results with semantically related scalar subqueries | https://github.com/pingcap/tidb/issues/71553 |
| 37 | TiDB | Logic Bug | C6 | Fixed | NULLIF() returns an unexpected DECIMAL scale when the second argument is a NULL scalar subquery | https://github.com/pingcap/tidb/issues/71435 |
| 38 | TiDB | Logic Bug | C6 | Verified | ROUND() loses DECIMAL scale when the decimal-place argument is supplied by a scalar subquery | https://github.com/pingcap/tidb/issues/71432 |
| 39 | TiDB | Logic Bug | C6 | Verified | TiDB MOD() returns an incorrectly truncated result when operating on a TEXT value with a correlated scalar subquery | https://github.com/pingcap/tidb/issues/71644 |
| 40 | TiDB | Logic Bug | C6 | Fixed | TIMEDIFF() returns zero instead of NULL for an invalid scalar-subquery argument | https://github.com/pingcap/tidb/issues/71546 |
| 41 | TiDB | Logic Bug | C6 | Verified | TRUNCATE() incorrectly handles NULL scalar subquery results as zero | https://github.com/pingcap/tidb/issues/71433 |
| 42 | CockroachDB | Logic Bug | C6 | Verified | Correlated scalar subquery with VALUES causes optimizer error | https://github.com/cockroachdb/cockroach/issues/176219 |
| 43 | CockroachDB | Logic Bug | C6 | Fixed | COALESCE correlated scalar subquery duplicates result rows | https://github.com/cockroachdb/cockroach/issues/176217 |
| 44 | CockroachDB | Logic Bug | C6 | Verified | GREATEST() produces different STRING representations for an equivalent scalar subquery and numeric literal | https://github.com/cockroachdb/cockroach/issues/175702 |
| 45 | CockroachDB | Logic Bug | C6 | Fixed | IFNULL correlated scalar subquery duplicates integer rows | https://github.com/cockroachdb/cockroach/issues/176218 |
| 46 | CockroachDB | Logic Bug | C6 | Verified | LAG() produces different DISTINCT results for equivalent constant and scalar-subquery offsets in an unordered window | https://github.com/cockroachdb/cockroach/issues/175703 |
| 47 | CockroachDB | Logic Bug | C6 | Fixed | MD5 correlated scalar subquery duplicates hash results | https://github.com/cockroachdb/cockroach/issues/176221 |
| 48 | CockroachDB | Logic Bug | C6 | Fixed | NULLIF correlated scalar subquery duplicates result rows | https://github.com/cockroachdb/cockroach/issues/176220 |
| 49 | CockroachDB | Logic Bug | C6 | Verified | Window function produces different results after adding a tautological correlated predicate | https://github.com/cockroachdb/cockroach/issues/175947 |
| 50 | CockroachDB | Enhancement | C6 | Verified | Correlated scalar subquery with redundant NOT NULL predicate produces an unoptimized Apply Join | https://github.com/cockroachdb/cockroach/issues/176222 |
| 51 | CockroachDB | Crash | C6 | Verified | sql: DROP DATABASE CASCADE hangs indefinitely due to schema lock / orphaned transactions | https://github.com/cockroachdb/cockroach/issues/175884 |
| 52 | CockroachDB | Logic Bug | C6 | Verified | Correlated scalar subquery causes optimizer ordering overwrite error | https://github.com/cockroachdb/cockroach/issues/176216 |
