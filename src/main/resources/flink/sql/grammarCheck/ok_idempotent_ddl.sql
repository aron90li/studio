-- 通过：幂等 DDL（IF NOT EXISTS / IF EXISTS）
CREATE TABLE IF NOT EXISTS t (id BIGINT) WITH ('connector' = 'print');
CREATE TABLE IF NOT EXISTS t (id BIGINT) WITH ('connector' = 'print');
DROP TABLE IF EXISTS ghost_table;
