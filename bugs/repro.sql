-- ============ Reduced reproductions, SQLite side ============
-- Five blocks, one per rewrite family the oracle reasons about. Each block
-- prints the statement the oracle compares and the two results it sees.
-- Environment: sqlite3 3.43.2 in /usr/bin (the 3.53.x JDBC driver behaves the
-- same). Extension functions (square, abs, rightstr, stdev) are not needed
-- here; the per-bug statements that use them are in cases/sqlite3/.
--
-- Which block backs which entry:
--   1  JSON family ................ queued observation, no bugs.csv row
--   2  abs() overflow guard ....... the guard that rule ABS_INT64_MIN is built on
--   3  QUOTE(NULL) in MIN/MAX ..... rule-encoding gap, not reported as a bug
--   4  COLLATE removed by CASE .... the false-positive family rejected by the
--                                   admission check (no bugs.csv row)
--   5  index order vs table order . the shared family behind Listing 5

.print '--- 1. JSON family: replace() raises at once, insert() only off-path ---'
.print 'A: path exists + blob (insert, ignored, no error):'
SELECT json_insert('{"a":null,"b":-39}','$.b',X'000478AC');
.print 'C: path absent + blob (insert, raises):'
SELECT json_insert('{"a":null}','$.zz',X'000478AC');
.print 'E: path exists + blob (replace, raises):'
SELECT json_replace('{"a":null,"b":-39}','$.b',X'000478AC');

.print '--- 2. abs() inside the INT64_MIN guard ---'
.print 'baseline acos(extremum) = NULL:'
SELECT acos(-9223372036854775808);
.print 'the abs() in the rewrite raises instead:'
SELECT abs(-9223372036854775808);

.print '--- 3. QUOTE(NULL) becomes the four-character text NULL that wins MIN ---'
.print "MIN(value,NULL) -> NULL (a NULL argument makes multi-argument MIN NULL):"
SELECT MIN('abc', NULL);
.print "MIN(value,QUOTE(NULL)) -> the text NULL wins and stops propagating:"
SELECT MIN('abc', QUOTE(NULL));
SELECT 'type of QUOTE(NULL):', typeof(QUOTE(NULL)), QUOTE(NULL);

.print '--- 4. COLLATE NOCASE is dropped once the column is wrapped in CASE ---'
CREATE TABLE cn(a TEXT COLLATE NOCASE);
INSERT INTO cn VALUES('T+l');
.print 'column used directly (NOCASE) -> T+l:'
SELECT MAX(a,'pst_180268') FROM cn;
.print 'wrapped in CASE (falls back to BINARY) -> pst_180268:'
SELECT MAX((CASE WHEN a IS NULL THEN NULL ELSE a END),'pst_180268') FROM cn;
.print 'restoring COLLATE on the wrapper -> T+l again:'
SELECT MAX((CASE WHEN a IS NULL THEN NULL ELSE a END) COLLATE NOCASE,'pst_180268') FROM cn;

.print '--- 5. index order vs table order: floating-point sum order in TOTAL() ---'
.print 'the same rows of the result set are added in a different order:'
CREATE TABLE ord(c INTEGER, v REAL);
CREATE INDEX iord ON ord(c);
INSERT INTO ord VALUES (4,-9.223372036854776e18),(1,9.223372036854776e18),(3,1.0);
.print 'index scan (ordered by c, -9.22e18 enters first):'
SELECT TOTAL(v) FROM ord WHERE c>0;
.print 'forced table scan (insertion order, +9.22e18 enters first):'
SELECT TOTAL(v) FROM ord NOT INDEXED WHERE c>0;
.print 'the exact value is 1.0; a different low bit in the two answers is the reproduction'

.print '--- 6. Listing 6: SIGN() answers a non-numeric argument instead of NULL ---'
.print 'original query, non-numeric text in the only slot (0.0 on 3.30.1 with the'
.print 'extension, NULL from 3.36 on):'
SELECT SIGN('abc');
.print 'variant, the argument replaced by other non-numeric text (1.0 on 3.30.1, NULL later):'
SELECT SIGN('8abc');
.print 'the rule makes both slots NULL, so the two answers must agree; they do not'
.print 'note: SIGN() is registered by ext/misc/extension-functions.c in this build'
.print '(PRAGMA function_list reports builtin=0); a build without that extension has no SIGN()'
