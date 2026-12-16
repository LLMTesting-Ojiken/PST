-- c5 NULLIF() 对 NULL 字面量与 NULL 值 BIGINT 结果不同
-- 组件：C5  期望：column_case 与 literal_case 都是 'str24'
DROP TABLE IF EXISTS t_c5;
CREATE TABLE t_c5 (c0 BIGINT(28));
INSERT INTO t_c5 (c0) VALUES (NULL);
SELECT NULLIF('str24', t_c5.c0) AS column_case,
       NULLIF('str24', NULL)       AS literal_case
FROM t_c5;
