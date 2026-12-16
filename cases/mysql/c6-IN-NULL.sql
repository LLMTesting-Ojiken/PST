-- c6 IN() 在列表含 NULL 且无元素匹配时返回 1 而不是 NULL
-- 组件：C5（函数参数等价规则）  期望：第二行 NULL，第三行 NULL
DROP TABLE IF EXISTS t_c6;
SELECT 0 IN (NULL, '0.5') AS in_result;
SELECT (0 = NULL) OR (0 = '0.5') AS decomposed;
