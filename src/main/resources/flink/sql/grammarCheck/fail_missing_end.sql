-- 不通过：EXECUTE STATEMENT SET 缺少 END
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

EXECUTE STATEMENT SET
BEGIN
    INSERT INTO snk SELECT * FROM src;
