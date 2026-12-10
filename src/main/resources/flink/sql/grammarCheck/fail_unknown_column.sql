-- 不通过：列不存在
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
SELECT id, not_exist_column
FROM src;
