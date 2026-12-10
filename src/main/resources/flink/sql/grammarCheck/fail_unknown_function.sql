-- 不通过：调用了不存在的函数
CREATE TABLE src (
    id   BIGINT,
    name STRING
) WITH (
      'connector' = 'datagen',
      'fields.id.kind' = 'sequence',
      'fields.id.start' = '1',
      'fields.id.end' = '100'
      );

CREATE TABLE snk (id BIGINT, name STRING) WITH ('connector' = 'print');

INSERT INTO snk
SELECT id, no_such_function(name)
FROM src;
