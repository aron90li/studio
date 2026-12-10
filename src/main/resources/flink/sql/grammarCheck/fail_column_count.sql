-- 不通过：INSERT 列数与目标表不匹配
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

INSERT INTO snk (id)
SELECT id, name
FROM src;
