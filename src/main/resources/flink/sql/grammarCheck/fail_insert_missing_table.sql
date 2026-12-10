-- 不通过：INSERT 的目标表不存在
CREATE TABLE src (
    id   BIGINT,
    name STRING
) WITH (
      'connector' = 'datagen',
      'fields.id.kind' = 'sequence',
      'fields.id.start' = '1',
      'fields.id.end' = '100'
      );

INSERT INTO ghost_sink
SELECT id, name
FROM src;
