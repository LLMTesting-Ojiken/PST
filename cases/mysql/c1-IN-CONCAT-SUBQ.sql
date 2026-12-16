-- c1 IN 与 CONCAT() + 标量子查询组合给出错误结果
-- 组件：C6（性质：派生表/子查询复杂化）  期望：r1 = 0
DROP TABLE IF EXISTS t_c1;
CREATE TABLE t_c1 (c1 DECIMAL);
INSERT INTO t_c1 (c1) VALUES (1);
SELECT 1 IN ('-1', CONCAT(1.0, (SELECT t_c1.c1 FROM t_c1))) AS r1 FROM t_c1;
SELECT CONCAT(1.0, (SELECT t_c1.c1 FROM t_c1)) AS concat_only;
