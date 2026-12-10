-- 通过：DDL + 单条 INSERT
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

CREATE TABLE snk (
    id   BIGINT,
    name STRING
) WITH (
      'connector' = 'print',
      'print-identifier' = 'OK1'
      );

INSERT INTO snk
SELECT id, name
FROM src;
