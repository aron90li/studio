-- 通过：多条 INSERT 合并成一个作业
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

CREATE TABLE snk1 (id BIGINT, name STRING) WITH ('connector' = 'print', 'print-identifier' = 'OK2');
CREATE TABLE snk2 (id BIGINT, name STRING) WITH ('connector' = 'print', 'print-identifier' = 'OK3');

INSERT INTO snk1 SELECT id, name FROM src;
INSERT INTO snk2 SELECT id, name FROM src;
