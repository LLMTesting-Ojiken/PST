-- The four clause-level root causes P10-P13 of the overlap experiment (Fig. 2b), one block each.
-- Each block carries its own reference inside the same statement, so a block is a defect
-- judgement on the single version it runs on; comparing versions only says whether it is fixed.
-- Run with:  sqlite3 < clause-level-roots.sql      (or through sqlite-jdbc 3.30.1)
-- The .print lines are CLI-only; through a JDBC driver run the SELECT statements alone.
-- Measured: 3.30.1 reproduces all four; 3.54.1 and 3.55.0 reproduce only N4; a trunk build
-- from 2026-12-27 reproduces none. See ../evaluation/extra-roots-3301-3560.tsv.

.print '--- P10: date() leaves an out-of-range day unnormalized unless a modifier forces the conversion ---'
.print 'the second form applies a zero time shift, which changes nothing semantically,'
.print 'so both must print the same day:'
SELECT date('2021-02-30');
SELECT date('2021-02-30', '+0 days');
.print 'the value is already normalized internally, only the printed day is not:'
SELECT julianday('2021-02-30'), julianday('2021-02-30', '+0 days');
.print 'on 3.30.1 and 3.54.1 the same asymmetry survives the start-of-day modifier:'
SELECT date('2021-06-31'), date('2021-06-31', 'start of day');

.print '--- P11: round(X,Y) reads Y as a 32-bit integer, so an out-of-range precision wraps ---'
.print 'lang_corefunc: Y above 30 behaves as 30, Y below 0 behaves as 0, so both pairs must agree:'
SELECT round(123.456, 2147483648) = round(123.456, 30);
SELECT round(1.5, -2147483649) = round(1.5, 0);
.print 'the wrap itself: 4294967298 reads as 2, so the result keeps two decimals:'
SELECT round(123.456, 4294967298);

.print '--- P12: windowed GROUP_CONCAT() returns NULL when the frame holds only empty strings ---'
.print 'plain aggregate and window over the same single row must agree:'
SELECT group_concat('') FROM (SELECT 1);
SELECT group_concat('') OVER (ORDER BY 1) FROM (SELECT 1);
.print 'EXCLUDE NO OTHERS is documented as the default frame, so it must not change the value:'
SELECT group_concat('') OVER (ORDER BY 1 ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW EXCLUDE NO OTHERS) FROM (SELECT 1);

.print '--- P13: windowed SUM() keeps a floating-point accumulator after a REAL leaves the frame ---'
.print 'rows 3 has only the INTEGER inputs 3 and 4 in its frame, so SUM() must return INTEGER 7;'
.print 'the second window writes the documented default frame explicitly and must agree:'
WITH t(i, x) AS (VALUES (1, 0.5), (2, 3), (3, 4))
SELECT sum(x) OVER (ORDER BY i ROWS BETWEEN 1 PRECEDING AND CURRENT ROW),
       typeof(sum(x) OVER (ORDER BY i ROWS BETWEEN 1 PRECEDING AND CURRENT ROW)),
       sum(x) OVER (ORDER BY i ROWS BETWEEN 1 PRECEDING AND CURRENT ROW EXCLUDE NO OTHERS),
       typeof(sum(x) OVER (ORDER BY i ROWS BETWEEN 1 PRECEDING AND CURRENT ROW EXCLUDE NO OTHERS))
FROM t;
.print 'with a value beyond 2^53 the two windows differ in value, not only in storage class:'
WITH t(i, x) AS (VALUES (1, 0.5), (2, 9007199254740992), (3, 1))
SELECT sum(x) OVER (ORDER BY i ROWS BETWEEN 1 PRECEDING AND CURRENT ROW),
       sum(x) OVER (ORDER BY i ROWS BETWEEN 1 PRECEDING AND CURRENT ROW EXCLUDE NO OTHERS)
FROM t LIMIT 1 OFFSET 2;
SELECT 9007199254740992.0 = 9007199254740993;
