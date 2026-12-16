-- c10 LAST_INSERT_ID(expr) 直接传列与经 COALESCE 包裹结果不同
-- 组件：C5  期望：direct 与 wrapped 相同（都是 0，因为字符串不能转成整数）
DROP TABLE IF EXISTS t_c10;
CREATE TABLE t_c10 (c0 LONGTEXT);
INSERT INTO t_c10 (c0) VALUES ('\n69!q]');
SELECT t_c10.c0,
       COALESCE(t_c10.c0, t_c10.c0) AS co,
       LAST_INSERT_ID(t_c10.c0) AS direct,
       LAST_INSERT_ID(COALESCE(t_c10.c0, t_c10.c0)) AS wrapped
FROM t_c10;
