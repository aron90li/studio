-- 通过：CTAS 之后继续引用它建出来的表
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

CREATE TABLE ctas_sink
WITH (
      'connector' = 'print',
      'print-identifier' = 'OK_CTAS2'
      )
AS
SELECT id, name
FROM src;

INSERT INTO ctas_sink
SELECT id, name
FROM src;
