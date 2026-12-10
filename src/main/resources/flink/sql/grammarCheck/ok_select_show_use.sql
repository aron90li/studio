-- 通过：非作业语句（SHOW / USE / SELECT / EXPLAIN）
CREATE TABLE src (
    id   BIGINT,
    name STRING
) WITH (
      'connector' = 'datagen',
      'rows-per-second' = '1',
      'fields.id.kind' = 'sequence',
      'fields.id.start' = '1',
      'fields.id.end' = '100'
      );

SHOW TABLES;

USE CATALOG default_catalog;

SELECT * FROM src;

EXPLAIN SELECT * FROM src;
