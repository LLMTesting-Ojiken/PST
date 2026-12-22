-- ============ 最小复现集合: SQLite 侧的四类改写差异 ============
-- 覆盖: JSON insert/replace、abs 溢出守卫、QUOTE(NULL) 参与 MAX/MIN、COLLATE 被 CASE 吃掉
-- 环境: /usr/bin/sqlite3 3.43.2 (JDBC 驱动 3.53.4 行为一致)

.print '--- ① JSON 族: replace 立即报错 / insert 仅在路径不存在时报错 ---'
.print 'A 路径存在+blob (insert, 被忽略不报错):'
SELECT json_insert('{"a":null,"b":-39}','$.b',X'000478AC');
.print 'C 路径不存在+blob (insert, 报错):'
SELECT json_insert('{"a":null}','$.zz',X'000478AC');
.print 'E 路径存在+blob (replace, 报错):'
SELECT json_replace('{"a":null,"b":-39}','$.b',X'000478AC');

.print '--- ② ACOS/P205: abs(INT64_MIN) 溢出 ---'
.print '基线 acos(极值)=NULL:'
SELECT acos(-9223372036854775808);
.print '改写守卫里的 abs() 直接报错:'
SELECT abs(-9223372036854775808);

.print '--- ③ MIN/P036: QUOTE(NULL) 变成文本 NULL 参与比较 ---'
.print 'MIN(原值,NULL) -> NULL（多参 MAX/MIN 任一参数为 NULL 则结果 NULL）:'
SELECT MIN('abc', NULL);
.print 'MIN(原值,QUOTE(NULL)) -> 文本 NULL 胜出且不再传播 NULL:'
SELECT MIN('abc', QUOTE(NULL));
SELECT 'QUOTE(NULL) 的类型:', typeof(QUOTE(NULL)), QUOTE(NULL);

.print '--- ④ MAX/P163 与 P156: COLLATE NOCASE 被 CASE 吃掉 ---'
CREATE TABLE cn(a TEXT COLLATE NOCASE);
INSERT INTO cn VALUES('T+l');
.print '列直用(NOCASE) -> T+l:'
SELECT MAX(a,'pst_180268') FROM cn;
.print 'CASE 包装(退 BINARY) -> pst_180268:'
SELECT MAX((CASE WHEN a IS NULL THEN NULL ELSE a END),'pst_180268') FROM cn;
.print '补回 COLLATE 才复原 -> T+l:'
SELECT MAX((CASE WHEN a IS NULL THEN NULL ELSE a END) COLLATE NOCASE,'pst_180268') FROM cn;

.print '--- ⑤ 索引序 vs 表序: TOTAL() 的浮点累加顺序 ---'
.print '同一 WHERE 条件下，索引扫与全表扫行序不同，累加顺序不同:'
CREATE TABLE ord(c INTEGER, v REAL);
CREATE INDEX iord ON ord(c);
INSERT INTO ord VALUES (4,-9.223372036854776e18),(1,9.223372036854776e18),(3,1.0);
.print '走索引（按 c 排序，-9.22e18 先入）:'
SELECT TOTAL(v) FROM ord WHERE c>0;
.print '强制全表扫（插入序，+9.22e18 先入）:'
SELECT TOTAL(v) FROM ord NOT INDEXED WHERE c>0;
.print '精确值应为 1.0；两条语句给出不同的低字节即复现'
