-- c4 IN 谓词返回 TRUE，但列表中每个等值比较都是 FALSE
-- 组件：C6  期望：re2 = 0
DROP TABLE IF EXISTS t_c4;
CREATE TABLE t_c4 (c0 MEDIUMTEXT);
INSERT INTO t_c4 (c0) VALUES ('1');
SELECT '' = TIMEDIFF((SELECT '1' WHERE (IFNULL(t_c4.c0, 251) >= 0)), 1) AS re0,
       '' = 'None' AS re1,
       ('' IN (TIMEDIFF((SELECT '1' WHERE (IFNULL(t_c4.c0, 251) >= 0)), 1), 'None')) AS re2
FROM t_c4;
