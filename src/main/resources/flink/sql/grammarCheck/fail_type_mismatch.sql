-- 不通过：写入类型与目标列类型不匹配（STRING -> BIGINT）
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

INSERT INTO snk (id, name)
SELECT name, id
FROM src;
