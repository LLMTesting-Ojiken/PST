-- c3 JSON_ARRAY() 对等价 TRUE 表达式给出不同 JSON 类型（引用表的标量子查询变成数字 1）
-- 组件：C6（也是 C5 NULL_GUARD 能捕获的同一根因）  期望：三个 JSON_ARRAY() 都是 [true]
DROP TABLE IF EXISTS t_c3;
CREATE TABLE t_c3 (c0 BLOB NULL);
INSERT INTO t_c3 (c0) VALUES (1);
SELECT (TRUE), (SELECT TRUE), (SELECT TRUE FROM t_c3),
       JSON_ARRAY(TRUE),
       JSON_ARRAY((SELECT TRUE)),
       JSON_ARRAY((SELECT TRUE FROM t_c3))
FROM t_c3;
