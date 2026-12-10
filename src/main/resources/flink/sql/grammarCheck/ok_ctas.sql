-- 通过：CREATE TABLE AS SELECT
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
      'print-identifier' = 'OK_CTAS'
      )
AS
SELECT id, name
FROM src;
